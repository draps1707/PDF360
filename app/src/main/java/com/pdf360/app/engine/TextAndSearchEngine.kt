package com.pdf360.app.engine

import android.content.Context
import android.net.Uri
import android.util.LruCache
import com.pdf360.app.model.ChapterNode
import com.pdf360.app.model.ChapterSearchGroup
import com.pdf360.app.model.SearchHit
import com.pdf360.app.model.WordBox
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

sealed class UnlockResult {
    data object NotEncrypted : UnlockResult()
    data object NeedsPassword : UnlockResult()
    data class Unlocked(val unlockedUri: Uri) : UnlockResult()
    data class WrongPassword(val message: String) : UnlockResult()
}

/**
 * v7.0 Persistent Reader Text, Word-Coordinate & Full-Book Search Engine:
 * - Keeps ONE disk-backed PDDocument session open per active book so text selection,
 *   Reflow, TOC, and Search respond in ~50 ms instead of reloading 500 MB+ on every tap.
 * - Extracts exact per-word bounding boxes for true on-page direct text selection & yellow search highlights.
 * - Searches the current page first, then scans the entire book (no 500-page cap) streaming live hits.
 */
class TextAndSearchEngine(private val context: Context) {

    private val sessionMutex = Mutex()
    private var sessionUri: String? = null
    private var sessionDoc: PDDocument? = null
    private var sessionTempDir: File? = null

    private val wordBoxCache = object : LruCache<Int, List<WordBox>>(24) {}
    private val pageTextCache = ConcurrentHashMap<Int, String>()

    /**
     * Opens (or reuses) a single disk-backed PDDocument session for the currently viewed book.
     * Uses at most 20 MB RAM for index structures + isolated disk temp dir deleted on closeSession().
     */
    suspend fun ensureSession(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        sessionMutex.withLock {
            if (sessionUri == uri.toString() && sessionDoc != null) {
                return@withContext true
            }
            closeSessionInternal()
            val dir = File(context.cacheDir, "pdf360_reader_session_${UUID.randomUUID()}").apply { mkdirs() }
            sessionTempDir = dir
            val memSetting = MemoryUsageSetting.setupMixed(20L * 1024L * 1024L).setTempDir(dir)

            val doc = runCatching {
                if (uri.scheme == "file" && uri.path != null) {
                    PDDocument.load(File(uri.path!!), memSetting)
                } else {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        PDDocument.load(stream, memSetting)
                    }
                }
            }.getOrNull()

            if (doc != null) {
                sessionDoc = doc
                sessionUri = uri.toString()
                true
            } else {
                closeSessionInternal()
                false
            }
        }
    }

    fun closeSession() {
        closeSessionInternal()
    }

    private fun closeSessionInternal() {
        wordBoxCache.evictAll()
        pageTextCache.clear()
        runCatching { sessionDoc?.close() }
        sessionDoc = null
        sessionUri = null
        runCatching { sessionTempDir?.deleteRecursively() }
        sessionTempDir = null
    }

    /**
     * Checks if a PDF requires a password, and if a password is supplied,
     * writes a temporary unlocked copy in app cache so Android's 64-bit PdfRenderer can view it.
     */
    suspend fun checkOrUnlock(uri: Uri, password: String? = null): UnlockResult =
        withContext(Dispatchers.IO) {
            try {
                StorageManager.withScratchDir(context) { memSetting ->
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val doc = if (password == null) {
                            PDDocument.load(stream, memSetting)
                        } else {
                            PDDocument.load(stream, password, memSetting)
                        }
                        doc.use { pd ->
                            if (password == null) {
                                return@withScratchDir UnlockResult.NotEncrypted
                            }
                            pd.isAllSecurityToBeRemoved = true
                            val unlockedDir = File(context.cacheDir, "pdf360_unlocked").apply { mkdirs() }
                            val unlockedFile = File(unlockedDir, "unlocked_${uri.toString().hashCode()}.pdf")
                            pd.save(unlockedFile)
                            return@withScratchDir UnlockResult.Unlocked(Uri.fromFile(unlockedFile))
                        }
                    } ?: UnlockResult.NotEncrypted
                }
            } catch (_: InvalidPasswordException) {
                if (password == null) UnlockResult.NeedsPassword
                else UnlockResult.WrongPassword("Incorrect password. Please try again.")
            } catch (_: Exception) {
                UnlockResult.NotEncrypted
            }
        }

    /**
     * Reads Table of Contents directly from the already-open reader session (instant!).
     */
    suspend fun readOutlineFromSession(uri: Uri, totalPages: Int): List<ChapterNode> =
        withContext(Dispatchers.IO) {
            if (!ensureSession(uri)) return@withContext emptyList()
            sessionMutex.withLock {
                val doc = sessionDoc ?: return@withContext emptyList()
                val outline = doc.documentCatalog?.documentOutline ?: return@withContext emptyList()
                val rawItems = mutableListOf<Triple<String, Int, Int>>()

                fun walk(item: PDOutlineItem?, depth: Int) {
                    var curr = item
                    while (curr != null) {
                        val title = curr.title?.trim().orEmpty()
                        val destPage = runCatching {
                            val page = curr.findDestinationPage(doc)
                            if (page != null) doc.pages.indexOf(page) + 1 else -1
                        }.getOrDefault(-1)

                        if (title.isNotEmpty() && destPage in 1..totalPages.coerceAtLeast(1)) {
                            rawItems.add(Triple(title, destPage, depth))
                        }
                        if (curr.hasChildren() && depth < 3) {
                            walk(curr.firstChild, depth + 1)
                        }
                        curr = curr.nextSibling
                    }
                }

                walk(outline.firstChild, 0)
                if (rawItems.isEmpty()) return@withContext emptyList()

                val safeTotal = totalPages.coerceAtLeast(doc.numberOfPages).coerceAtLeast(1)
                rawItems.mapIndexed { idx, (title, startPage, depth) ->
                    var endPage = safeTotal
                    for (j in (idx + 1) until rawItems.size) {
                        val (_, nextStart, nextDepth) = rawItems[j]
                        if (nextDepth <= depth && nextStart >= startPage) {
                            endPage = (nextStart - 1).coerceAtLeast(startPage)
                            break
                        }
                    }
                    ChapterNode(
                        title = title,
                        startPage = startPage,
                        endPage = endPage.coerceIn(startPage, safeTotal),
                        depth = depth,
                        orderIndex = idx + 1
                    )
                }
            }
        }

    /**
     * Extracts exact word bounding boxes (normalized 0f..1f in full PDF page space) for direct on-page selection.
     */
    suspend fun extractPageWords(uri: Uri, pageIndexZeroBased: Int): List<WordBox> =
        withContext(Dispatchers.IO) {
            wordBoxCache.get(pageIndexZeroBased)?.let { return@withContext it }
            if (!ensureSession(uri)) return@withContext emptyList()

            val page1 = pageIndexZeroBased + 1
            sessionMutex.withLock {
                wordBoxCache.get(pageIndexZeroBased)?.let { return@withContext it }
                val doc = sessionDoc ?: return@withContext emptyList()
                if (page1 !in 1..doc.numberOfPages) return@withContext emptyList()

                val words = mutableListOf<WordBox>()
                runCatching {
                    val stripper = object : PDFTextStripper() {
                        override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                            if (textPositions.isNullOrEmpty()) return
                            val buf = StringBuilder()
                            val glyphGroup = mutableListOf<TextPosition>()

                            fun flushWord() {
                                val wText = buf.toString().trim()
                                if (wText.isNotEmpty() && glyphGroup.isNotEmpty()) {
                                    val first = glyphGroup.first()
                                    val pw = first.pageWidth.coerceAtLeast(1f)
                                    val ph = first.pageHeight.coerceAtLeast(1f)
                                    var minX = Float.MAX_VALUE
                                    var maxX = 0f
                                    var minTop = Float.MAX_VALUE
                                    var maxBot = 0f

                                    for (tp in glyphGroup) {
                                        val x1 = tp.xDirAdj
                                        val x2 = x1 + tp.widthDirAdj.coerceAtLeast(1f)
                                        val h = tp.heightDir.coerceAtLeast(6f)
                                        val yBot = tp.yDirAdj + h * 0.22f
                                        val yTop = tp.yDirAdj - h * 1.05f
                                        if (x1 < minX) minX = x1
                                        if (x2 > maxX) maxX = x2
                                        if (yTop < minTop) minTop = yTop
                                        if (yBot > maxBot) maxBot = yBot
                                    }

                                    if (maxX > minX && maxBot > minTop) {
                                        words.add(
                                            WordBox(
                                                text = wText,
                                                leftFrac = (minX / pw).coerceIn(0f, 1f),
                                                topFrac = (minTop / ph).coerceIn(0f, 1f),
                                                rightFrac = (maxX / pw).coerceIn(0f, 1f),
                                                bottomFrac = (maxBot / ph).coerceIn(0f, 1f)
                                            )
                                        )
                                    }
                                }
                                buf.clear()
                                glyphGroup.clear()
                            }

                            for (tp in textPositions) {
                                val u = tp.unicode ?: ""
                                if (u.isBlank()) {
                                    flushWord()
                                } else {
                                    buf.append(u)
                                    glyphGroup.add(tp)
                                }
                            }
                            flushWord()
                        }
                    }.apply {
                        startPage = page1
                        endPage = page1
                        sortByPosition = true
                    }
                    stripper.getText(doc)
                }

                wordBoxCache.put(pageIndexZeroBased, words)
                words
            }
        }

    /**
     * Finds exact on-page WordBoxes matching a single-word or multi-word search query (for yellow highlights).
     */
    suspend fun findQueryBoxesOnPage(uri: Uri, pageIndexZeroBased: Int, query: String): List<WordBox> {
        val needle = query.trim().lowercase()
        if (needle.length < 2) return emptyList()
        val words = extractPageWords(uri, pageIndexZeroBased)
        if (words.isEmpty()) return emptyList()

        val tokens = needle.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()

        val matched = mutableListOf<WordBox>()
        if (tokens.size == 1) {
            val tok = tokens.first()
            words.forEach { wb ->
                if (wb.text.lowercase().contains(tok)) matched.add(wb)
            }
        } else {
            for (i in 0..(words.size - tokens.size)) {
                var allMatch = true
                for (k in tokens.indices) {
                    val wLower = words[i + k].text.lowercase().replace(Regex("""^[^a-z0-9]+|[^a-z0-9]+$"""), "")
                    val tClean = tokens[k].replace(Regex("""^[^a-z0-9]+|[^a-z0-9]+$"""), "")
                    if (tClean.isNotEmpty() && !wLower.contains(tClean)) {
                        allMatch = false
                        break
                    }
                }
                if (allMatch) {
                    for (k in tokens.indices) matched.add(words[i + k])
                }
            }
        }
        return matched
    }

    /**
     * Extracts readable reflowed paragraphs for a single page using the open session (~50 ms).
     */
    suspend fun extractPageReflowText(uri: Uri, pageIndexZeroBased: Int): String =
        withContext(Dispatchers.IO) {
            pageTextCache[pageIndexZeroBased]?.let { return@withContext it }
            if (!ensureSession(uri)) return@withContext ""

            val page1 = pageIndexZeroBased + 1
            sessionMutex.withLock {
                pageTextCache[pageIndexZeroBased]?.let { return@withContext it }
                val doc = sessionDoc ?: return@withContext ""
                if (page1 !in 1..doc.numberOfPages) return@withContext ""
                val raw = runCatching {
                    val stripper = PDFTextStripper().apply {
                        startPage = page1
                        endPage = page1
                        sortByPosition = true
                    }
                    stripper.getText(doc) ?: ""
                }.getOrDefault("")
                val cleaned = cleanReflowText(raw)
                pageTextCache[pageIndexZeroBased] = cleaned
                cleaned
            }
        }

    /**
     * Full-book streaming search:
     * - Starts on currentPage1Based FIRST (instant match on the page you're viewing)
     * - Scans forward to the end, then wraps around 1..(currentPage1Based - 1) so NO page is skipped
     * - Streams hits live via onHitFound so the reader's < Prev | Next > bar lights up immediately
     */
    suspend fun searchFullBook(
        uri: Uri,
        query: String,
        chapters: List<ChapterNode>,
        currentPage1Based: Int = 1,
        maxHits: Int = 250,
        onHitFound: (SearchHit) -> Unit = {},
        onScanProgress: (scanned: Int, total: Int) -> Unit = { _, _ -> }
    ): List<SearchHit> = withContext(Dispatchers.IO) {
        val needle = query.trim()
        if (needle.length < 2) return@withContext emptyList()
        if (!ensureSession(uri)) return@withContext emptyList()

        val hits = mutableListOf<SearchHit>()
        val chapterCandidates = chapters.filter { it.depth == 1 }.ifEmpty { chapters }

        fun chapterForPage(page1: Int): String {
            return chapterCandidates
                .lastOrNull { page1 in it.startPage..it.endPage }
                ?.title
                ?: "Pages ${((page1 - 1) / 50) * 50 + 1}–${((page1 - 1) / 50 + 1) * 50}"
        }

        val totalPages = sessionMutex.withLock { sessionDoc?.numberOfPages ?: 0 }
        if (totalPages <= 0) return@withContext emptyList()

        val startP = currentPage1Based.coerceIn(1, totalPages)
        val scanOrder = buildList(totalPages) {
            for (p in startP..totalPages) add(p)
            for (p in 1 until startP) add(p)
        }

        val stripper = PDFTextStripper().apply { sortByPosition = true }

        for ((stepIdx, p) in scanOrder.withIndex()) {
            coroutineContext.ensureActive()
            if (stepIdx % 12 == 0) {
                onScanProgress(stepIdx, totalPages)
            }

            val pageZero = p - 1
            val pageText = pageTextCache[pageZero] ?: sessionMutex.withLock {
                val doc = sessionDoc ?: return@withContext hits
                stripper.startPage = p
                stripper.endPage = p
                val raw = runCatching { stripper.getText(doc) ?: "" }.getOrDefault("")
                val cleaned = cleanReflowText(raw)
                pageTextCache[pageZero] = cleaned
                cleaned
            }

            val idx = pageText.indexOf(needle, ignoreCase = true)
            if (idx >= 0) {
                val snippetStart = (idx - 45).coerceAtLeast(0)
                val snippetEnd = (idx + needle.length + 75).coerceAtMost(pageText.length)
                val snippet = pageText.substring(snippetStart, snippetEnd)
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                val hit = SearchHit(
                    pageIndexZeroBased = pageZero,
                    chapterTitle = chapterForPage(p),
                    snippet = "…$snippet…"
                )
                hits.add(hit)
                onHitFound(hit)
                if (hits.size >= maxHits) break
            }
        }
        onScanProgress(totalPages, totalPages)
        hits
    }

    fun groupHitsByChapter(hits: List<SearchHit>): List<ChapterSearchGroup> {
        return hits.groupBy { it.chapterTitle }
            .map { (title, list) -> ChapterSearchGroup(chapterTitle = title, hits = list) }
    }

    private fun cleanReflowText(raw: String): String {
        return raw
            .replace("-\n", "")
            .replace(Regex("""\r\n?"""), "\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }
}

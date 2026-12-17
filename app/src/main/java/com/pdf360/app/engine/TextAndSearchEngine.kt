package com.pdf360.app.engine

import android.content.Context
import android.net.Uri
import com.pdf360.app.model.ChapterNode
import com.pdf360.app.model.ChapterSearchGroup
import com.pdf360.app.model.SearchHit
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

sealed class UnlockResult {
    data object NotEncrypted : UnlockResult()
    data object NeedsPassword : UnlockResult()
    data class Unlocked(val unlockedUri: Uri) : UnlockResult()
    data class WrongPassword(val message: String) : UnlockResult()
}

/**
 * Phase 2 Pro Reader Engine:
 * - Password-protected PDF detection & local unlock (works even from WhatsApp/Files)
 * - Clean Text Reflow (E-Book mode) per page
 * - Chapter-Grouped Search across large books
 */
class TextAndSearchEngine(private val context: Context) {

    private fun diskMemorySetting(): MemoryUsageSetting {
        StorageManager.clearAllScratchCache(context)
        val scratchDir = File(context.cacheDir, StorageManager.SCRATCH_ROOT_NAME).apply { mkdirs() }
        return MemoryUsageSetting.setupTempFileOnly().setTempDir(scratchDir)
    }

    /**
     * Checks if a PDF requires a password, and if a password is supplied,
     * writes a temporary unlocked copy in app cache so Android's 64-bit PdfRenderer can view it.
     */
    suspend fun checkOrUnlock(uri: Uri, password: String? = null): UnlockResult =
        withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val doc = if (password == null) {
                        PDDocument.load(stream, diskMemorySetting())
                    } else {
                        PDDocument.load(stream, password, diskMemorySetting())
                    }
                    doc.use { pd ->
                        if (password == null) {
                            return@withContext UnlockResult.NotEncrypted
                        }
                        pd.isAllSecurityToBeRemoved = true
                        val unlockedDir = File(context.cacheDir, "pdf360_unlocked").apply { mkdirs() }
                        val unlockedFile = File(unlockedDir, "unlocked_${uri.toString().hashCode()}.pdf")
                        pd.save(unlockedFile)
                        return@withContext UnlockResult.Unlocked(Uri.fromFile(unlockedFile))
                    }
                }
                UnlockResult.NotEncrypted
            } catch (_: InvalidPasswordException) {
                if (password == null) UnlockResult.NeedsPassword
                else UnlockResult.WrongPassword("Incorrect password. Please try again.")
            } catch (_: Exception) {
                UnlockResult.NotEncrypted
            }
        }

    /**
     * Extracts readable reflowed paragraphs for a single page (E-book / Liquid mode).
     */
    suspend fun extractPageReflowText(uri: Uri, pageIndexZeroBased: Int): String =
        withContext(Dispatchers.IO) {
            val page1 = pageIndexZeroBased + 1
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    PDDocument.load(stream, diskMemorySetting()).use { doc ->
                        if (page1 !in 1..doc.numberOfPages) return@withContext ""
                        val stripper = PDFTextStripper().apply {
                            startPage = page1
                            endPage = page1
                            sortByPosition = true
                        }
                        val raw = stripper.getText(doc) ?: ""
                        cleanReflowText(raw)
                    }
                } ?: ""
            }.getOrDefault("")
        }

    /**
     * Chapter-Grouped Search:
     * Searches pages and groups every hit under its matching Chapter title.
     * Supports searching a focused page window around the current page or the full book.
     */
    suspend fun searchGroupedByChapter(
        uri: Uri,
        query: String,
        chapters: List<ChapterNode>,
        startPage1Based: Int = 1,
        maxPagesToScan: Int = 400,
        maxHits: Int = 120,
        onScanProgress: (scanned: Int, total: Int) -> Unit = { _, _ -> }
    ): List<ChapterSearchGroup> = withContext(Dispatchers.IO) {
        val needle = query.trim()
        if (needle.length < 2) return@withContext emptyList()

        val hits = mutableListOf<SearchHit>()
        val chapterCandidates = chapters.filter { it.depth == 1 }.ifEmpty { chapters }

        fun chapterForPage(page1: Int): String {
            return chapterCandidates
                .lastOrNull { page1 in it.startPage..it.endPage }
                ?.title
                ?: "Pages ${((page1 - 1) / 50) * 50 + 1}–${((page1 - 1) / 50 + 1) * 50}"
        }

        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                PDDocument.load(stream, diskMemorySetting()).use { doc ->
                    val totalPages = doc.numberOfPages
                    val fromPage = startPage1Based.coerceIn(1, totalPages.coerceAtLeast(1))
                    val toPage = (fromPage + maxPagesToScan - 1).coerceAtMost(totalPages)
                    val scanCount = (toPage - fromPage + 1).coerceAtLeast(1)
                    val stripper = PDFTextStripper().apply { sortByPosition = true }

                    for (p in fromPage..toPage) {
                        coroutineContext.ensureActive()
                        if ((p - fromPage) % 10 == 0) {
                            onScanProgress(p - fromPage, scanCount)
                        }
                        stripper.startPage = p
                        stripper.endPage = p
                        val pageText = runCatching { stripper.getText(doc) }.getOrDefault("")
                        val idx = pageText.indexOf(needle, ignoreCase = true)
                        if (idx >= 0) {
                            val snippetStart = (idx - 45).coerceAtLeast(0)
                            val snippetEnd = (idx + needle.length + 75).coerceAtMost(pageText.length)
                            val snippet = pageText.substring(snippetStart, snippetEnd)
                                .replace(Regex("""\s+"""), " ")
                                .trim()
                            hits.add(
                                SearchHit(
                                    pageIndexZeroBased = p - 1,
                                    chapterTitle = chapterForPage(p),
                                    snippet = "…$snippet…"
                                )
                            )
                            if (hits.size >= maxHits) break
                        }
                    }
                    onScanProgress(scanCount, scanCount)
                }
            }
        }

        hits.groupBy { it.chapterTitle }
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

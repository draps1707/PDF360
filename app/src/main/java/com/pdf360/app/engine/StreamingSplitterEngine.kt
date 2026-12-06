package com.pdf360.app.engine

import android.content.Context
import android.net.Uri
import com.pdf360.app.model.ChapterNode
import com.pdf360.app.model.ExportedFileItem
import com.pdf360.app.data.AnnotationStore
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.model.BookAnnotations
import com.pdf360.app.model.SplitNamingConfig
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Disk-backed PDF outline reader, chapter splitter, Study Pack merger, and page editor.
 * Uses MemoryUsageSetting.setupTempFileOnly() so temporary buffers live on phone storage
 * instead of exhausting Java heap RAM on massive textbooks.
 */
class StreamingSplitterEngine(private val context: Context) : PdfCoreEngine {

    private val exportRoot: File
        get() = File(context.getExternalFilesDir(null), "PDF360_Exports").apply { mkdirs() }

    private fun diskMemorySetting(): MemoryUsageSetting {
        val scratchDir = File(context.cacheDir, "pdf360_scratch").apply { mkdirs() }
        return MemoryUsageSetting.setupTempFileOnly().setTempDir(scratchDir)
    }

    override suspend fun readOutline(uri: Uri, totalPages: Int): List<ChapterNode> =
        withContext(Dispatchers.IO) {
            val rawNodes = mutableListOf<Triple<String, Int, Int>>() // (title, startPage1Based, depth)

            context.contentResolver.openInputStream(uri)?.use { stream ->
                PDDocument.load(stream, diskMemorySetting()).use { doc ->
                    val rootOutline = doc.documentCatalog?.documentOutline
                    val pageTotal = doc.numberOfPages.coerceAtLeast(totalPages)

                    if (rootOutline != null) {
                        fun walk(item: PDOutlineItem?, depth: Int) {
                            var current = item
                            while (current != null) {
                                val title = current.title?.trim().orEmpty()
                                val destPage = runCatching { current.findDestinationPage(doc) }.getOrNull()
                                val pageIdx = if (destPage != null) doc.pages.indexOf(destPage) else -1
                                if (title.isNotBlank() && pageIdx >= 0) {
                                    rawNodes.add(Triple(title, pageIdx + 1, depth.coerceAtMost(2)))
                                }
                                if (current.hasChildren()) {
                                    walk(current.firstChild, depth + 1)
                                }
                                current = current.nextSibling
                            }
                        }
                        walk(rootOutline.firstChild, 0)
                    }

                    // If the book has no embedded bookmarks, generate clean 50-page fallback sections
                    // (Phase 3's Small AI TOC reader plugs directly in here!)
                    if (rawNodes.isEmpty() && pageTotal > 0) {
                        val chunk = if (pageTotal > 1000) 100 else 25
                        var p = 1
                        var idx = 1
                        while (p <= pageTotal) {
                            val end = (p + chunk - 1).coerceAtMost(pageTotal)
                            rawNodes.add(Triple("Section $idx (Pages $p-$end)", p, 1))
                            p = end + 1
                            idx++
                        }
                    }

                    return@withContext computeEndPages(rawNodes, pageTotal)
                }
            }
            emptyList()
        }

    /**
     * Calculates exact inclusive end pages per depth level so Parts, Chapters,
     * and Subtopics each end right before the next peer or parent boundary.
     */
    private fun computeEndPages(
        raw: List<Triple<String, Int, Int>>,
        totalPages: Int
    ): List<ChapterNode> {
        return raw.mapIndexed { i, (title, startPage, depth) ->
            var nextBoundary = totalPages + 1
            for (j in (i + 1) until raw.size) {
                val (_, nextStart, nextDepth) = raw[j]
                if (nextDepth <= depth && nextStart >= startPage) {
                    nextBoundary = nextStart
                    break
                }
            }
            val endPage = (nextBoundary - 1).coerceIn(startPage, totalPages.coerceAtLeast(startPage))
            ChapterNode(
                title = title,
                startPage = startPage,
                endPage = endPage,
                depth = depth,
                orderIndex = i + 1
            )
        }
    }

    override suspend fun extractChapters(
        sourceUri: Uri,
        chapters: List<ChapterNode>,
        config: SplitNamingConfig,
        mergeIntoSingleFile: Boolean,
        onProgress: (completed: Int, total: Int, currentTitle: String) -> Unit
    ): List<ExportedFileItem> = withContext(Dispatchers.IO) {
        if (chapters.isEmpty()) return@withContext emptyList()

        val bookFolder = File(exportRoot, FilenameFormatter.sanitize(config.shortBookName).ifBlank { "PDF360_Book" })
            .apply { mkdirs() }
        val results = mutableListOf<ExportedFileItem>()

        context.contentResolver.openInputStream(sourceUri)?.use { stream ->
            PDDocument.load(stream, diskMemorySetting()).use { sourceDoc ->
                val maxPage = sourceDoc.numberOfPages
                val bookId = BookIndexStore(context).loadBooks().find { it.uriString == sourceUri.toString() }?.id
                val savedAnnotations = if (bookId != null) AnnotationStore(context).load(bookId) else BookAnnotations()

                if (mergeIntoSingleFile) {
                    onProgress(0, chapters.size, "Building Study Pack...")
                    PDDocument(diskMemorySetting()).use { mergedDoc ->
                        chapters.forEachIndexed { idx, ch ->
                            onProgress(idx, chapters.size, ch.title)
                            val from = (ch.startPage - 1).coerceIn(0, maxPage - 1)
                            val to = (ch.endPage - 1).coerceIn(from, maxPage - 1)
                            for (p in from..to) {
                                val imported = mergedDoc.importPage(sourceDoc.getPage(p))
                                StudyExportEngine.bakeAnnotationsOntoPage(mergedDoc, imported, p, savedAnnotations)
                            }
                        }
                        val first = chapters.first()
                        val last = chapters.last()
                        val packNode = ChapterNode(
                            title = "Study Pack (${chapters.size} Chapters)",
                            startPage = first.startPage,
                            endPage = last.endPage,
                            depth = 1,
                            orderIndex = 1
                        )
                        val fileName = FilenameFormatter.buildFileName(packNode, config)
                        val outFile = uniqueFile(bookFolder, fileName)
                        mergedDoc.save(outFile)
                        onProgress(chapters.size, chapters.size, fileName)
                        results.add(
                            ExportedFileItem(
                                fileName = outFile.name,
                                filePath = outFile.absolutePath,
                                sizeBytes = outFile.length(),
                                pageRangeLabel = "${chapters.size} chapters merged"
                            )
                        )
                    }
                } else {
                    chapters.forEachIndexed { idx, ch ->
                        onProgress(idx, chapters.size, ch.title)
                        val fileName = FilenameFormatter.buildFileName(ch, config)
                        val outFile = uniqueFile(bookFolder, fileName)

                        PDDocument(diskMemorySetting()).use { outDoc ->
                            val from = (ch.startPage - 1).coerceIn(0, maxPage - 1)
                            val to = (ch.endPage - 1).coerceIn(from, maxPage - 1)
                            for (p in from..to) {
                                val imported = outDoc.importPage(sourceDoc.getPage(p))
                                StudyExportEngine.bakeAnnotationsOntoPage(outDoc, imported, p, savedAnnotations)
                            }
                            outDoc.save(outFile)
                        }

                        results.add(
                            ExportedFileItem(
                                fileName = outFile.name,
                                filePath = outFile.absolutePath,
                                sizeBytes = outFile.length(),
                                pageRangeLabel = "p${ch.startPage}-${ch.endPage}"
                            )
                        )
                    }
                    onProgress(chapters.size, chapters.size, "Done")
                }
            }
        }
        results
    }

    override suspend fun rotateOrDeletePage(
        sourceUri: Uri,
        outputBookName: String,
        pageIndexZeroBased: Int,
        rotateDegrees: Int,
        deletePage: Boolean
    ): ExportedFileItem = withContext(Dispatchers.IO) {
        val editedFolder = File(exportRoot, "Edited_Books").apply { mkdirs() }
        val cleanName = FilenameFormatter.sanitize(outputBookName).ifBlank { "Edited_Book" }
        val suffix = if (deletePage) "deleted_p${pageIndexZeroBased + 1}" else "rotated_p${pageIndexZeroBased + 1}"
        val outFile = uniqueFile(editedFolder, "${cleanName}_${suffix}.pdf")

        context.contentResolver.openInputStream(sourceUri)?.use { stream ->
            PDDocument.load(stream, diskMemorySetting()).use { doc ->
                if (pageIndexZeroBased in 0 until doc.numberOfPages) {
                    if (deletePage && doc.numberOfPages > 1) {
                        doc.removePage(pageIndexZeroBased)
                    } else if (rotateDegrees != 0) {
                        val page = doc.getPage(pageIndexZeroBased)
                        page.rotation = (page.rotation + rotateDegrees) % 360
                    }
                }
                doc.save(outFile)
            }
        }

        ExportedFileItem(
            fileName = outFile.name,
            filePath = outFile.absolutePath,
            sizeBytes = outFile.length(),
            pageRangeLabel = if (deletePage) "Page ${pageIndexZeroBased + 1} removed" else "Page ${pageIndexZeroBased + 1} rotated"
        )
    }

    private fun uniqueFile(dir: File, desiredName: String): File {
        var candidate = File(dir, desiredName)
        if (!candidate.exists()) return candidate
        val base = desiredName.substringBeforeLast('.')
        val ext = desiredName.substringAfterLast('.', "pdf")
        var n = 2
        while (candidate.exists()) {
            candidate = File(dir, "$base ($n).$ext")
            n++
        }
        return candidate
    }
}

package com.pdf360.app.engine

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import com.pdf360.app.data.AnnotationStore
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.model.*
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Phase 4 Master Splitter & Toolkit Engine:
 * - Preserves nested Sub-Bookmarks inside split chapter PDFs
 * - Strips unused book-wide AcroForm & structure-tree bloat so split chapters stay tiny
 * - Supports all 5 split modes (Chapters, Custom Ranges, Every X Pages, Max MB, Visual Scissors)
 * - Auto-bakes saved sidecar annotations into extracted chapters
 * - Multi-Book Study Pack Merger + Photos-to-PDF converter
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
            val rawNodes = mutableListOf<Triple<String, Int, Int>>()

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

        val store = BookIndexStore(context)
        val matchedBook = store.loadBooks().find { it.uriString == sourceUri.toString() }
        val savedAnnotations = if (matchedBook != null) AnnotationStore(context).load(matchedBook.id) else BookAnnotations()
        val fullOutline = if (matchedBook != null) store.loadCachedOutline(matchedBook.id).orEmpty() else emptyList()

        context.contentResolver.openInputStream(sourceUri)?.use { stream ->
            PDDocument.load(stream, diskMemorySetting()).use { sourceDoc ->
                val maxPage = sourceDoc.numberOfPages

                if (mergeIntoSingleFile) {
                    onProgress(0, chapters.size, "Building Study Pack...")
                    PDDocument(diskMemorySetting()).use { mergedDoc ->
                        val outline = PDDocumentOutline()
                        mergedDoc.documentCatalog.documentOutline = outline

                        chapters.forEachIndexed { idx, ch ->
                            onProgress(idx, chapters.size, ch.title)
                            val from = (ch.startPage - 1).coerceIn(0, maxPage - 1)
                            val to = (ch.endPage - 1).coerceIn(from, maxPage - 1)
                            var firstImported: PDPage? = null
                            for (p in from..to) {
                                val imported = mergedDoc.importPage(sourceDoc.getPage(p))
                                if (firstImported == null) firstImported = imported
                                StudyExportEngine.bakeAnnotationsOntoPage(mergedDoc, imported, p, savedAnnotations)
                            }
                            firstImported?.let { dest ->
                                val item = PDOutlineItem().apply {
                                    title = ch.title
                                    setDestination(dest)
                                }
                                outline.addLast(item)
                            }
                        }
                        stripUnusedBloat(mergedDoc)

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
                            val pageMap = mutableMapOf<Int, PDPage>() // 1-based original page -> imported PDPage

                            for (p in from..to) {
                                val imported = outDoc.importPage(sourceDoc.getPage(p))
                                pageMap[p + 1] = imported
                                StudyExportEngine.bakeAnnotationsOntoPage(outDoc, imported, p, savedAnnotations)
                            }

                            // Preserve nested Sub-Bookmarks that fall inside this chapter's page range!
                            val subBookmarks = fullOutline.filter {
                                it.startPage in ch.startPage..ch.endPage &&
                                    (it.depth > ch.depth || it.id == ch.id)
                            }
                            if (subBookmarks.isNotEmpty()) {
                                val outline = PDDocumentOutline()
                                outDoc.documentCatalog.documentOutline = outline
                                subBookmarks.forEach { sub ->
                                    val targetPage = pageMap[sub.startPage]
                                    if (targetPage != null) {
                                        val oi = PDOutlineItem().apply {
                                            title = sub.title
                                            setDestination(targetPage)
                                        }
                                        outline.addLast(oi)
                                    }
                                }
                            }

                            stripUnusedBloat(outDoc)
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

    /**
     * Phase 4: Multi-Book Study Pack Merger — combines selected chapters or page ranges
     * from multiple different textbooks into a single bookmarked revision PDF.
     */
    suspend fun mergeMultipleBooks(
        items: List<MultiBookMergeItem>,
        outputTitle: String
    ): ExportedFileItem = withContext(Dispatchers.IO) {
        val folder = File(exportRoot, "Study_Packs").apply { mkdirs() }
        val cleanName = FilenameFormatter.sanitize(outputTitle).ifBlank { "Multi-Book Study Pack" }
        val outFile = uniqueFile(folder, "$cleanName.pdf")
        var totalMergedPages = 0

        PDDocument(diskMemorySetting()).use { outDoc ->
            val outline = PDDocumentOutline()
            outDoc.documentCatalog.documentOutline = outline

            items.forEach { entry ->
                val uri = Uri.parse(entry.book.uriString)
                val savedAnn = AnnotationStore(context).load(entry.book.id)

                context.contentResolver.openInputStream(uri)?.use { stream ->
                    PDDocument.load(stream, diskMemorySetting()).use { src ->
                        val maxP = src.numberOfPages
                        val ranges = parsePageRanges(entry.pageRangeText, maxP)
                            .ifEmpty { listOf(1 to maxP) }

                        var firstPageForBook: PDPage? = null
                        ranges.forEach { (start1, end1) ->
                            val from = (start1 - 1).coerceIn(0, maxP - 1)
                            val to = (end1 - 1).coerceIn(from, maxP - 1)
                            for (p in from..to) {
                                val imported = outDoc.importPage(src.getPage(p))
                                if (firstPageForBook == null) firstPageForBook = imported
                                StudyExportEngine.bakeAnnotationsOntoPage(outDoc, imported, p, savedAnn)
                                totalMergedPages++
                            }
                        }

                        firstPageForBook?.let { dest ->
                            val oi = PDOutlineItem().apply {
                                title = entry.book.shortBookName
                                setDestination(dest)
                            }
                            outline.addLast(oi)
                        }
                    }
                }
            }

            stripUnusedBloat(outDoc)
            outDoc.save(outFile)
        }

        ExportedFileItem(
            fileName = outFile.name,
            filePath = outFile.absolutePath,
            sizeBytes = outFile.length(),
            pageRangeLabel = "${items.size} books • $totalMergedPages pages"
        )
    }

    /**
     * Phase 4: Photos-to-PDF Converter — converts selected gallery photos (notes, tables, scans)
     * into a crisp A4 PDF cleanly scaled with aspect ratio preserved.
     */
    suspend fun createPdfFromImages(
        imageUris: List<Uri>,
        outputTitle: String
    ): ExportedFileItem = withContext(Dispatchers.IO) {
        val folder = File(exportRoot, "Photo_Scans").apply { mkdirs() }
        val cleanName = FilenameFormatter.sanitize(outputTitle).ifBlank { "PDF360_Photo_Notes" }
        val outFile = uniqueFile(folder, "$cleanName.pdf")

        PDDocument(diskMemorySetting()).use { doc ->
            imageUris.forEach { uri ->
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val bmp = BitmapFactory.decodeStream(input) ?: return@use
                    val page = PDPage(PDRectangle.A4)
                    doc.addPage(page)

                    val pdImage = JPEGFactory.createFromImage(doc, bmp, 0.88f)
                    val margin = 24f
                    val availW = page.mediaBox.width - margin * 2
                    val availH = page.mediaBox.height - margin * 2
                    val scale = minOf(availW / bmp.width.toFloat(), availH / bmp.height.toFloat())
                    val drawW = bmp.width * scale
                    val drawH = bmp.height * scale
                    val x = (page.mediaBox.width - drawW) / 2f
                    val y = (page.mediaBox.height - drawH) / 2f

                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(pdImage, x, y, drawW, drawH)
                    }
                    bmp.recycle()
                }
            }
            doc.save(outFile)
        }

        ExportedFileItem(
            fileName = outFile.name,
            filePath = outFile.absolutePath,
            sizeBytes = outFile.length(),
            pageRangeLabel = "${imageUris.size} photo page(s)"
        )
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

    private fun stripUnusedBloat(doc: PDDocument) {
        runCatching {
            doc.documentCatalog.acroForm = null
            doc.documentCatalog.structureTreeRoot = null
        }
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

    companion object {
        /**
         * Parses user input like "1-15, 42-60, 99" into 1-based inclusive (start, end) pairs.
         */
        fun parsePageRanges(raw: String, maxPages: Int): List<Pair<Int, Int>> {
            if (raw.isBlank() || maxPages <= 0) return emptyList()
            val out = mutableListOf<Pair<Int, Int>>()
            raw.split(",", ";").forEach { token ->
                val clean = token.trim()
                if (clean.contains("-")) {
                    val parts = clean.split("-")
                    val a = parts.getOrNull(0)?.trim()?.toIntOrNull()
                    val b = parts.getOrNull(1)?.trim()?.toIntOrNull()
                    if (a != null && b != null) {
                        val s = minOf(a, b).coerceIn(1, maxPages)
                        val e = maxOf(a, b).coerceIn(s, maxPages)
                        out.add(s to e)
                    }
                } else {
                    val single = clean.toIntOrNull()
                    if (single != null) {
                        val p = single.coerceIn(1, maxPages)
                        out.add(p to p)
                    }
                }
            }
            return out
        }

        /**
         * Computes clean ChapterNodes for "Split Every X Pages".
         */
        fun buildEveryXNodes(stepPages: Int, totalPages: Int): List<ChapterNode> {
            val step = stepPages.coerceAtLeast(1)
            val list = mutableListOf<ChapterNode>()
            var p = 1
            var idx = 1
            while (p <= totalPages) {
                val end = (p + step - 1).coerceAtMost(totalPages)
                list.add(ChapterNode(title = "Part $idx", startPage = p, endPage = end, depth = 1, orderIndex = idx))
                p = end + 1
                idx++
            }
            return list
        }

        /**
         * Computes clean ChapterNodes for "Split by Max MB" (e.g. 25 MB for WhatsApp)
         * using the book's byte-per-page ratio with a 15% safety margin.
         */
        fun buildMaxMbNodes(maxMb: Int, fileSizeBytes: Long, totalPages: Int): List<ChapterNode> {
            if (totalPages <= 0) return emptyList()
            val targetBytes = maxMb.coerceAtLeast(2) * 1024L * 1024L * 85L / 100L
            val avgBytesPerPage = (fileSizeBytes / totalPages.coerceAtLeast(1)).coerceAtLeast(30_000L)
            val pagesPerChunk = (targetBytes / avgBytesPerPage).toInt().coerceIn(1, totalPages)
            return buildEveryXNodes(pagesPerChunk, totalPages)
        }
    }
}

package com.pdf360.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.pdf360.app.data.AnnotationStore
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.model.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Disk-backed PDF Splitter, Merger & Photo-to-PDF Engine:
 * - Saves all outputs directly to public Downloads/PDF360/<SubFolder>/
 * - Automatically cleans up per-job scratch cache in finally {} blocks
 * - Keeps source PDDocuments open until merged output is saved (prevents PDFBox closed-scratch crash)
 * - Downsamples high-MP photos cleanly so 200 MP camera shots never spike RAM
 */
class StreamingSplitterEngine(private val context: Context) : PdfCoreEngine {

    override suspend fun readOutline(uri: Uri, totalPages: Int): List<ChapterNode> =
        withContext(Dispatchers.IO) {
            val rawNodes = mutableListOf<Triple<String, Int, Int>>()

            StorageManager.withScratchDir(context) { memSetting ->
                val stream = context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Cannot read PDF file. Please re-link it.")
                stream.use { input ->
                    PDDocument.load(input, memSetting).use { doc ->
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
            }
        }

    private fun computeEndPages(
        raw: List<Triple<String, Int, Int>>,
        totalPages: Int
    ): List<ChapterNode> {
        val cleaned = mutableListOf<Triple<String, Int, Int>>()
        var maxSeenPage = 0
        for (node in raw) {
            val startPage = node.second
            if (cleaned.isNotEmpty() && startPage == 1 && maxSeenPage > 5) {
                continue
            }
            cleaned.add(node)
            if (startPage > maxSeenPage) maxSeenPage = startPage
        }

        return cleaned.mapIndexed { i, (title, startPage, depth) ->
            var nextBoundary = totalPages + 1
            for (j in (i + 1) until cleaned.size) {
                val (_, nextStart, nextDepth) = cleaned[j]
                if (nextDepth <= depth && nextStart >= startPage) {
                    nextBoundary = if (nextStart == startPage) startPage + 1 else nextStart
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
    ): List<ExportedFileItem> = extractChaptersCancellable(
        sourceUri = sourceUri,
        chapters = chapters,
        config = config,
        mergeIntoSingleFile = mergeIntoSingleFile,
        shouldCancel = { false },
        onProgress = onProgress
    )

    suspend fun extractChaptersCancellable(
        sourceUri: Uri,
        chapters: List<ChapterNode>,
        config: SplitNamingConfig,
        mergeIntoSingleFile: Boolean,
        shouldCancel: () -> Boolean,
        onProgress: (completed: Int, total: Int, currentTitle: String) -> Unit
    ): List<ExportedFileItem> = withContext(Dispatchers.IO) {
        if (chapters.isEmpty()) return@withContext emptyList()

        val bookSubFolder = FilenameFormatter.sanitize(config.shortBookName).ifBlank { "PDF360_Book" }
        val results = mutableListOf<ExportedFileItem>()

        val store = BookIndexStore(context)
        val matchedBook = store.loadBooks().find { it.uriString == sourceUri.toString() }
        val savedAnnotations = if (matchedBook != null) AnnotationStore(context).load(matchedBook.id) else BookAnnotations()
        val fullOutline = if (matchedBook != null) store.loadCachedOutline(matchedBook.id).orEmpty() else emptyList()

        StorageManager.withScratchDir(context) { srcMemSetting ->
            val stream = context.contentResolver.openInputStream(sourceUri)
                ?: throw IOException("File permission expired. Please tap Re-link File on this book.")

            stream.use { input ->
                PDDocument.load(input, srcMemSetting).use { sourceDoc ->
                    val maxPage = sourceDoc.numberOfPages

                    if (mergeIntoSingleFile) {
                        onProgress(0, chapters.size, "Merging ${chapters.size} chapters...")
                        val tempFile = StorageManager.createTempWorkFile(context, "pack")
                        StorageManager.withScratchDir(context) { outMem ->
                            PDDocument(outMem).use { mergedDoc ->
                                val outline = PDDocumentOutline()
                                mergedDoc.documentCatalog.documentOutline = outline

                                chapters.forEachIndexed { idx, ch ->
                                    if (shouldCancel()) return@withContext results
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
                                mergedDoc.save(tempFile)
                            }
                        }

                        val first = chapters.first()
                        val last = chapters.last()
                        val packNode = ChapterNode(
                            title = "Combined (${chapters.size} Chapters)",
                            startPage = first.startPage,
                            endPage = last.endPage,
                            depth = 1,
                            orderIndex = 1
                        )
                        val fileName = FilenameFormatter.buildFileName(packNode, config)
                        val saved = StorageManager.savePdfToPublicDownloads(context, tempFile, bookSubFolder, fileName)
                        onProgress(chapters.size, chapters.size, saved.fileName)
                        results.add(
                            ExportedFileItem(
                                fileName = saved.fileName,
                                filePath = saved.filePath,
                                contentUri = saved.contentUri,
                                displayFolder = saved.displayFolder,
                                sizeBytes = saved.sizeBytes,
                                pageRangeLabel = "${chapters.size} chapters merged"
                            )
                        )
                    } else {
                        chapters.forEachIndexed { idx, ch ->
                            if (shouldCancel()) return@withContext results
                            onProgress(idx, chapters.size, ch.title)
                            val fileName = FilenameFormatter.buildFileName(ch, config)
                            val tempFile = StorageManager.createTempWorkFile(context, "ch_$idx")

                            StorageManager.withScratchDir(context) { outMem ->
                                PDDocument(outMem).use { outDoc ->
                                    val from = (ch.startPage - 1).coerceIn(0, maxPage - 1)
                                    val to = (ch.endPage - 1).coerceIn(from, maxPage - 1)
                                    val pageMap = mutableMapOf<Int, PDPage>()

                                    for (p in from..to) {
                                        val imported = outDoc.importPage(sourceDoc.getPage(p))
                                        pageMap[p + 1] = imported
                                        StudyExportEngine.bakeAnnotationsOntoPage(outDoc, imported, p, savedAnnotations)
                                    }

                                    val subBookmarks = fullOutline.filter {
                                        it.startPage in ch.startPage..ch.endPage &&
                                            (it.depth > ch.depth || it.id == ch.id || ch.depth == 0)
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
                                    outDoc.save(tempFile)
                                }
                            }

                            val saved = StorageManager.savePdfToPublicDownloads(context, tempFile, bookSubFolder, fileName)
                            results.add(
                                ExportedFileItem(
                                    fileName = saved.fileName,
                                    filePath = saved.filePath,
                                    contentUri = saved.contentUri,
                                    displayFolder = saved.displayFolder,
                                    sizeBytes = saved.sizeBytes,
                                    pageRangeLabel = "p${ch.startPage}-${ch.endPage}"
                                )
                            )
                            onProgress(idx + 1, chapters.size, ch.title)
                        }
                        onProgress(chapters.size, chapters.size, "Done")
                    }
                }
            }
        }
        results
    }

    /**
     * Merges multiple PDFs safely into one bookmarked PDF.
     * IMPORTANT: All source PDDocuments remain open on disk until outDoc.save(tempFile) completes,
     * because PDFBox importPage() reads page streams lazily during save().
     */
    suspend fun mergeMultipleBooks(
        items: List<MultiBookMergeItem>,
        outputTitle: String
    ): ExportedFileItem = withContext(Dispatchers.IO) {
        val stamp = SimpleDateFormat("ddMMM_HHmm", Locale.US).format(Date())
        val cleanName = FilenameFormatter.sanitize(outputTitle).ifBlank { "Merged_$stamp" }
        val tempFile = StorageManager.createTempWorkFile(context, "merge")
        var totalMergedPages = 0

        StorageManager.withScratchDir(context) { sharedMem ->
            val openSources = mutableListOf<PDDocument>()
            try {
                PDDocument(sharedMem).use { outDoc ->
                    val outline = PDDocumentOutline()
                    outDoc.documentCatalog.documentOutline = outline

                    items.forEach { entry ->
                        val uri = Uri.parse(entry.book.uriString)
                        val savedAnn = AnnotationStore(context).load(entry.book.id)

                        val input = context.contentResolver.openInputStream(uri)
                            ?: throw IOException("Cannot read \"${entry.book.shortBookName}\". Please pick it again from your phone.")

                        val src = input.use { stream ->
                            PDDocument.load(stream, sharedMem)
                        }
                        openSources.add(src)

                        val maxP = src.numberOfPages
                        if (maxP <= 0) return@forEach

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

                    if (totalMergedPages == 0) {
                        throw IOException("No pages could be read from the selected PDFs.")
                    }

                    stripUnusedBloat(outDoc)
                    outDoc.save(tempFile)
                }
            } finally {
                openSources.forEach { doc -> runCatching { doc.close() } }
            }
        }

        val saved = StorageManager.savePdfToPublicDownloads(context, tempFile, "Merged_PDFs", "$cleanName.pdf")
        ExportedFileItem(
            fileName = saved.fileName,
            filePath = saved.filePath,
            contentUri = saved.contentUri,
            displayFolder = saved.displayFolder,
            sizeBytes = saved.sizeBytes,
            pageRangeLabel = "${items.size} PDFs • $totalMergedPages pages"
        )
    }

    /**
     * Converts selected gallery photos into a crisp A4 PDF while safely downsampling
     * high-megapixel camera shots (e.g. 200 MP S23 Ultra) so RAM never spikes.
     */
    suspend fun createPdfFromImages(
        imageUris: List<Uri>,
        outputTitle: String
    ): ExportedFileItem = withContext(Dispatchers.IO) {
        val stamp = SimpleDateFormat("ddMMM_HHmm", Locale.US).format(Date())
        val cleanName = FilenameFormatter.sanitize(outputTitle).ifBlank { "Photo_Notes_$stamp" }
        val tempFile = StorageManager.createTempWorkFile(context, "photos")
        var addedPages = 0

        StorageManager.withScratchDir(context) { memSetting ->
            PDDocument(memSetting).use { doc ->
                imageUris.forEach { uri ->
                    val bmp = decodeSampledBitmap(uri, maxDimPx = 2000) ?: return@forEach
                    try {
                        val page = PDPage(PDRectangle.A4)
                        doc.addPage(page)

                        val pdImage = JPEGFactory.createFromImage(doc, bmp, 0.86f)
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
                        addedPages++
                    } finally {
                        bmp.recycle()
                    }
                }
                if (addedPages == 0) {
                    throw IOException("Could not decode any selected photos.")
                }
                doc.save(tempFile)
            }
        }

        val saved = StorageManager.savePdfToPublicDownloads(context, tempFile, "Photo_Scans", "$cleanName.pdf")
        ExportedFileItem(
            fileName = saved.fileName,
            filePath = saved.filePath,
            contentUri = saved.contentUri,
            displayFolder = saved.displayFolder,
            sizeBytes = saved.sizeBytes,
            pageRangeLabel = "$addedPages photo page(s)"
        )
    }

    private fun decodeSampledBitmap(uri: Uri, maxDimPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }
        val origW = bounds.outWidth
        val origH = bounds.outHeight
        if (origW <= 0 || origH <= 0) return null

        var sample = 1
        while (origW / (sample * 2) >= maxDimPx || origH / (sample * 2) >= maxDimPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, opts)
        }
    }

    override suspend fun rotateOrDeletePage(
        sourceUri: Uri,
        outputBookName: String,
        pageIndexZeroBased: Int,
        rotateDegrees: Int,
        deletePage: Boolean
    ): ExportedFileItem = withContext(Dispatchers.IO) {
        val cleanName = FilenameFormatter.sanitize(outputBookName).ifBlank { "Edited_Book" }
        val suffix = if (deletePage) "deleted_p${pageIndexZeroBased + 1}" else "rotated_p${pageIndexZeroBased + 1}"
        val tempFile = StorageManager.createTempWorkFile(context, "edit")

        StorageManager.withScratchDir(context) { memSetting ->
            context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                PDDocument.load(stream, memSetting).use { doc ->
                    if (pageIndexZeroBased in 0 until doc.numberOfPages) {
                        if (deletePage && doc.numberOfPages > 1) {
                            doc.removePage(pageIndexZeroBased)
                        } else if (rotateDegrees != 0) {
                            val page = doc.getPage(pageIndexZeroBased)
                            page.rotation = (page.rotation + rotateDegrees) % 360
                        }
                    }
                    doc.save(tempFile)
                }
            }
        }

        val saved = StorageManager.savePdfToPublicDownloads(context, tempFile, "Edited_Books", "${cleanName}_${suffix}.pdf")
        ExportedFileItem(
            fileName = saved.fileName,
            filePath = saved.filePath,
            contentUri = saved.contentUri,
            displayFolder = saved.displayFolder,
            sizeBytes = saved.sizeBytes,
            pageRangeLabel = if (deletePage) "Page ${pageIndexZeroBased + 1} removed" else "Page ${pageIndexZeroBased + 1} rotated"
        )
    }

    private fun stripUnusedBloat(doc: PDDocument) {
        runCatching {
            doc.documentCatalog.acroForm = null
            doc.documentCatalog.structureTreeRoot = null
        }
    }

    companion object {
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

        fun buildEveryXNodes(stepPages: Int, totalPages: Int): List<ChapterNode> {
            if (totalPages <= 0) return emptyList()
            val step = stepPages.coerceAtLeast(1)
            val list = mutableListOf<ChapterNode>()
            var p = 1
            var idx = 1
            while (p <= totalPages) {
                val end = (p + step - 1).coerceAtMost(totalPages)
                list.add(ChapterNode(title = "Part $idx", startPage = p, endPage = end, depth = 0, orderIndex = idx))
                p = end + 1
                idx++
            }
            return list
        }

        fun buildMaxMbNodes(maxMb: Int, fileSizeBytes: Long, totalPages: Int): List<ChapterNode> {
            if (totalPages <= 0) return emptyList()
            val targetBytes = maxMb.coerceAtLeast(2) * 1024L * 1024L * 85L / 100L
            val avgBytesPerPage = (fileSizeBytes / totalPages.coerceAtLeast(1)).coerceAtLeast(30_000L)
            val pagesPerChunk = (targetBytes / avgBytesPerPage).toInt().coerceIn(1, totalPages)
            return buildEveryXNodes(pagesPerChunk, totalPages)
        }

        fun buildNBalancedParts(
            partCount: Int,
            chapters: List<ChapterNode>,
            totalPages: Int
        ): List<ChapterNode> {
            if (totalPages <= 0) return emptyList()
            val n = partCount.coerceIn(2, totalPages.coerceAtMost(50))

            val sortedChapters = chapters
                .filter { it.startPage in 1..totalPages }
                .distinctBy { it.startPage }
                .sortedBy { it.startPage }

            if (sortedChapters.size < n) {
                val pagesPerPart = ((totalPages + n - 1) / n).coerceAtLeast(1)
                return buildEveryXNodes(pagesPerPart, totalPages)
            }

            val cutStartPages = mutableListOf<Int>()
            for (k in 1 until n) {
                val targetPage = (totalPages.toDouble() * k / n).toInt()
                val minAllowed = (cutStartPages.lastOrNull() ?: 1) + 1
                val best = sortedChapters
                    .filter { it.startPage >= minAllowed && it.startPage <= totalPages }
                    .minByOrNull { kotlin.math.abs(it.startPage - targetPage) }
                if (best != null) {
                    cutStartPages.add(best.startPage)
                }
            }

            if (cutStartPages.isEmpty()) {
                val pagesPerPart = ((totalPages + n - 1) / n).coerceAtLeast(1)
                return buildEveryXNodes(pagesPerPart, totalPages)
            }

            val parts = mutableListOf<ChapterNode>()
            var currentStart = 1
            cutStartPages.forEachIndexed { idx, nextStart ->
                val endP = (nextStart - 1).coerceIn(currentStart, totalPages)
                parts.add(
                    ChapterNode(
                        title = "Part ${idx + 1} of ${cutStartPages.size + 1}",
                        startPage = currentStart,
                        endPage = endP,
                        depth = 0,
                        orderIndex = idx + 1
                    )
                )
                currentStart = nextStart
            }
            if (currentStart <= totalPages) {
                parts.add(
                    ChapterNode(
                        title = "Part ${parts.size + 1} of ${cutStartPages.size + 1}",
                        startPage = currentStart,
                        endPage = totalPages,
                        depth = 0,
                        orderIndex = parts.size + 1
                    )
                )
            }
            return parts
        }
    }
}

package com.pdf360.app.engine

import android.content.Context
import android.net.Uri
import com.pdf360.app.model.*
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Phase 3 Study & Editor Export Engine:
 * - Exports a clean Revision Summary PDF from all saved highlights & sticky notes
 * - Bakes saved sidecar highlights, underlines, ink, and signatures onto exported PDF pages
 * - Executes Page Organizer operations (reorder, delete, rotate, insert blank note page)
 */
class StudyExportEngine(private val context: Context) {

    private val exportRoot: File
        get() = File(context.getExternalFilesDir(null), "PDF360_Exports").apply { mkdirs() }

    private fun diskMemorySetting(): MemoryUsageSetting {
        val scratchDir = File(context.cacheDir, "pdf360_scratch").apply { mkdirs() }
        return MemoryUsageSetting.setupTempFileOnly().setTempDir(scratchDir)
    }

    /**
     * Generates a clean, printable Revision Summary PDF listing all sticky notes & highlighted pages.
     */
    suspend fun exportRevisionSummaryPdf(
        book: BookItem,
        annotations: BookAnnotations
    ): ExportedFileItem = withContext(Dispatchers.IO) {
        val folder = File(exportRoot, "Revision_Summaries").apply { mkdirs() }
        val cleanName = FilenameFormatter.sanitize(book.shortBookName).ifBlank { "Book" }
        val outFile = File(folder, "Revision Summary - $cleanName.pdf")

        PDDocument(diskMemorySetting()).use { doc ->
            var page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            var cs = PDPageContentStream(doc, page)
            var y = 780f
            val left = 48f

            fun newPageIfNeeded(needed: Float = 40f) {
                if (y < needed + 40f) {
                    cs.close()
                    page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    cs = PDPageContentStream(doc, page)
                    y = 780f
                }
            }

            fun drawLine(text: String, bold: Boolean = false, size: Float = 11f, step: Float = 16f) {
                val safe = text.replace(Regex("""[^\x20-\x7E]"""), " ")
                val chunks = safe.chunked(84)
                for (chunk in chunks) {
                    newPageIfNeeded(step)
                    cs.beginText()
                    cs.setFont(if (bold) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, size)
                    cs.newLineAtOffset(left, y)
                    cs.showText(chunk)
                    cs.endText()
                    y -= step
                }
            }

            drawLine("PDF360 Revision Summary: ${book.shortBookName}", bold = true, size = 16f, step = 24f)
            drawLine("Notes: ${annotations.notes.size}  |  Highlights: ${annotations.highlights.size}  |  Ink Markings: ${annotations.strokes.size}", size = 10f, step = 22f)

            if (annotations.notes.isNotEmpty()) {
                drawLine("STICKY NOTES", bold = true, size = 13f, step = 20f)
                annotations.notes.sortedBy { it.pageIndex }.forEach { n ->
                    drawLine("Page ${n.pageIndex + 1}: ${n.text}", size = 11f, step = 16f)
                    y -= 4f
                }
            }

            if (annotations.highlights.isNotEmpty()) {
                y -= 8f
                drawLine("HIGHLIGHTED & UNDERLINED PAGES", bold = true, size = 13f, step = 20f)
                annotations.highlights.groupBy { it.pageIndex }.toSortedMap().forEach { (pIdx, items) ->
                    val kind = if (items.any { it.isUnderline }) "Highlights / Underlines" else "Highlights"
                    drawLine("Page ${pIdx + 1} — ${items.size} $kind", size = 11f, step = 16f)
                }
            }

            cs.close()
            doc.save(outFile)
        }

        ExportedFileItem(
            fileName = outFile.name,
            filePath = outFile.absolutePath,
            sizeBytes = outFile.length(),
            pageRangeLabel = "${annotations.notes.size} notes, ${annotations.highlights.size} highlights"
        )
    }

    /**
     * Applies Page Organizer edits (reorder, rotate, delete, insert blank note page) on a page range
     * and writes a clean edited PDF.
     */
    suspend fun exportOrganizedPages(
        sourceUri: Uri,
        shortBookName: String,
        pageSpecs: List<OrganizerPageSpec>
    ): ExportedFileItem = withContext(Dispatchers.IO) {
        val folder = File(exportRoot, "Organized_PDFs").apply { mkdirs() }
        val cleanName = FilenameFormatter.sanitize(shortBookName).ifBlank { "Book" }
        val outFile = File(folder, "Organized - $cleanName (${pageSpecs.size} pages).pdf")

        context.contentResolver.openInputStream(sourceUri)?.use { stream ->
            PDDocument.load(stream, diskMemorySetting()).use { src ->
                PDDocument(diskMemorySetting()).use { out ->
                    pageSpecs.forEach { spec ->
                        if (spec.isBlankNotePage) {
                            out.addPage(PDPage(PDRectangle.A4))
                        } else if (spec.sourcePageIndex in 0 until src.numberOfPages) {
                            val imported = out.importPage(src.getPage(spec.sourcePageIndex))
                            if (spec.extraRotationDeg != 0) {
                                imported.rotation = (imported.rotation + spec.extraRotationDeg) % 360
                            }
                        }
                    }
                    out.save(outFile)
                }
            }
        }

        ExportedFileItem(
            fileName = outFile.name,
            filePath = outFile.absolutePath,
            sizeBytes = outFile.length(),
            pageRangeLabel = "${pageSpecs.size} organized pages"
        )
    }

    companion object {
        /**
         * Draws saved sidecar highlights, underlines, ink strokes, and signatures directly onto
         * an exported PDF page (used when extracting annotated chapters).
         */
        fun bakeAnnotationsOntoPage(
            doc: PDDocument,
            page: PDPage,
            sourcePageIndex: Int,
            annotations: BookAnnotations
        ) {
            val pageH = annotations.highlights.filter { it.pageIndex == sourcePageIndex }
            val pageS = annotations.strokes.filter { it.pageIndex == sourcePageIndex }
            val pageSig = annotations.signatures.filter { it.pageIndex == sourcePageIndex }
            val pageTextBoxes = annotations.textBoxes.filter { it.pageIndex == sourcePageIndex }
            if (pageH.isEmpty() && pageS.isEmpty() && pageSig.isEmpty() && pageTextBoxes.isEmpty()) return

            val box = page.mediaBox ?: PDRectangle.A4
            val w = box.width
            val h = box.height

            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                // Semi-transparent highlights & underlines
                if (pageH.isNotEmpty()) {
                    val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0.35f }
                    cs.setGraphicsStateParameters(gs)
                    pageH.forEach { hl ->
                        val r = ((hl.colorArgb shr 16) and 0xFF).toInt()
                        val g = ((hl.colorArgb shr 8) and 0xFF).toInt()
                        val b = (hl.colorArgb and 0xFF).toInt()
                        cs.setNonStrokingColor(r, g, b)
                        val x = hl.leftFrac * w
                        val rectW = (hl.rightFrac - hl.leftFrac) * w
                        val pdfBottomY = h - (hl.bottomFrac * h)
                        val rectH = if (hl.isUnderline) 3f else (hl.bottomFrac - hl.topFrac) * h
                        cs.addRect(x, pdfBottomY, rectW, rectH)
                        cs.fill()
                    }
                }

                // Opaque ink strokes & signatures
                val opaque = PDExtendedGraphicsState().apply { strokingAlphaConstant = 1.0f }
                cs.setGraphicsStateParameters(opaque)
                cs.setLineWidth(2.2f)

                pageS.forEach { stroke ->
                    if (stroke.pointsFrac.size > 1) {
                        cs.setStrokingColor(217, 56, 41)
                        val first = stroke.pointsFrac.first()
                        cs.moveTo(first.first * w, h - first.second * h)
                        stroke.pointsFrac.drop(1).forEach { (xf, yf) ->
                            cs.lineTo(xf * w, h - yf * h)
                        }
                        cs.stroke()
                    }
                }

                pageSig.forEach { sig ->
                    cs.setStrokingColor(20, 45, 95)
                    val sigW = w * 0.24f
                    val sigH = h * 0.08f
                    val baseX = (sig.xFrac * w) - sigW / 2f
                    val baseY = (h - sig.yFrac * h) - sigH / 2f
                    sig.strokesFrac.forEach { stroke ->
                        if (stroke.size > 1) {
                            val first = stroke.first()
                            cs.moveTo(baseX + first.first * sigW, baseY + (1f - first.second) * sigH)
                            stroke.drop(1).forEach { (xf, yf) ->
                                cs.lineTo(baseX + xf * sigW, baseY + (1f - yf) * sigH)
                            }
                            cs.stroke()
                        }
                    }
                }

                pageTextBoxes.forEach { tb ->
                    val safe = tb.text.replace(Regex("""[^\x20-\x7E]"""), " ")
                    cs.setNonStrokingColor(20, 45, 95)
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 11f)
                    cs.newLineAtOffset(tb.xFrac * w, h - tb.yFrac * h)
                    cs.showText(safe.take(90))
                    cs.endText()
                }
            }
        }
    }
}

data class OrganizerPageSpec(
    val id: String,
    val sourcePageIndex: Int, // -1 for blank note page
    val extraRotationDeg: Int = 0,
    val isBlankNotePage: Boolean = false
)

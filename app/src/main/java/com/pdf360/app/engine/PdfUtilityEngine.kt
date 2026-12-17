package com.pdf360.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.pdf360.app.model.ExportedFileItem
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.io.IOException

/**
 * PDF Utilities:
 * - Compress / Shrink heavy scanned PDFs (saved to Downloads/PDF360/Compressed_PDFs)
 * - Lock / Password-Protect any PDF file (saved to Downloads/PDF360/Locked_PDFs)
 * - Direct Android PrintManager integration
 */
class PdfUtilityEngine(private val context: Context) {

    suspend fun lockPdfWithPassword(
        sourceItem: ExportedFileItem,
        password: String
    ): ExportedFileItem = withContext(Dispatchers.IO) {
        val base = sourceItem.fileName.substringBeforeLast('.')
        val tempFile = StorageManager.createTempWorkFile(context, "locked")

        StorageManager.withScratchDir(context) { memSetting ->
            val stream = StorageManager.openExportInputStream(context, sourceItem)
                ?: throw IOException("Could not open source PDF")
            stream.use { input ->
                PDDocument.load(input, memSetting).use { doc ->
                    val ap = AccessPermission()
                    val spp = StandardProtectionPolicy(password, password, ap).apply {
                        encryptionKeyLength = 128
                    }
                    doc.protect(spp)
                    doc.save(tempFile)
                }
            }
        }

        val saved = StorageManager.savePdfToPublicDownloads(context, tempFile, "Locked_PDFs", "${base}_Locked.pdf")
        ExportedFileItem(
            fileName = saved.fileName,
            filePath = saved.filePath,
            contentUri = saved.contentUri,
            displayFolder = saved.displayFolder,
            sizeBytes = saved.sizeBytes,
            pageRangeLabel = "Password-Protected"
        )
    }

    suspend fun compressPdfFile(
        sourceItem: ExportedFileItem,
        jpegQuality: Float = 0.62f,
        maxWidthPx: Int = 1100
    ): ExportedFileItem = withContext(Dispatchers.IO) {
        val base = sourceItem.fileName.substringBeforeLast('.')
        val tempFile = StorageManager.createTempWorkFile(context, "compressed")

        val pfd = StorageManager.openExportPfd(context, sourceItem)
            ?: throw IOException("Could not open source PDF")

        StorageManager.withScratchDir(context) { memSetting ->
            pfd.use { fd ->
                PdfRenderer(fd).use { renderer ->
                    PDDocument(memSetting).use { outDoc ->
                        for (i in 0 until renderer.pageCount) {
                            renderer.openPage(i).use { rPage ->
                                val aspect = rPage.height.toFloat() / rPage.width.coerceAtLeast(1).toFloat()
                                val w = maxWidthPx.coerceIn(600, 1400)
                                val h = (w * aspect).toInt().coerceIn(600, 2200)
                                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                Canvas(bmp).drawColor(Color.WHITE)
                                rPage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                                val pdPage = PDPage(PDRectangle(rPage.width.toFloat(), rPage.height.toFloat()))
                                outDoc.addPage(pdPage)
                                val pdImg = JPEGFactory.createFromImage(outDoc, bmp, jpegQuality)
                                PDPageContentStream(outDoc, pdPage).use { cs ->
                                    cs.drawImage(pdImg, 0f, 0f, pdPage.mediaBox.width, pdPage.mediaBox.height)
                                }
                                bmp.recycle()
                            }
                        }
                        outDoc.save(tempFile)
                    }
                }
            }
        }

        val saved = StorageManager.savePdfToPublicDownloads(context, tempFile, "Compressed_PDFs", "${base}_Compressed.pdf")
        ExportedFileItem(
            fileName = saved.fileName,
            filePath = saved.filePath,
            contentUri = saved.contentUri,
            displayFolder = saved.displayFolder,
            sizeBytes = saved.sizeBytes,
            pageRangeLabel = "Compressed (${(jpegQuality * 100).toInt()}%)"
        )
    }

    fun printPdf(uri: Uri, jobTitle: String) {
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes?,
                cancellationSignal: CancellationSignal?,
                callback: LayoutResultCallback?,
                extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback?.onLayoutCancelled()
                    return
                }
                val info = PrintDocumentInfo.Builder("$jobTitle.pdf")
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .build()
                callback?.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<out PageRange>?,
                destination: ParcelFileDescriptor?,
                cancellationSignal: CancellationSignal?,
                callback: WriteResultCallback?
            ) {
                try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(destination?.fileDescriptor).use { output ->
                            input.copyTo(output)
                        }
                    }
                    callback?.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback?.onWriteFailed(e.message)
                }
            }
        }
        printManager.print("PDF360 - $jobTitle", adapter, null)
    }
}

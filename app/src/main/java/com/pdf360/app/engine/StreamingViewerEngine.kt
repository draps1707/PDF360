package com.pdf360.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * High-performance viewer engine built for 4 GB - 10 GB / 10,000+ page PDFs.
 *
 * Key design principles:
 * 1. Opens the book directly via 64-bit ParcelFileDescriptor (zero file copy into RAM).
 * 2. Keeps only a tiny LRU cache (5 rendered pages max) so RAM usage stays flat regardless
 *    of whether the book is 20 MB or 10 GB.
 * 3. Supports automatic white-margin detection (Margin Crop) for comfortable phone reading.
 */
class StreamingViewerEngine(private val context: Context) {

    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val renderMutex = Mutex()

    // Keep max 5 full pages in memory at once
    private val pageCache = object : LruCache<String, Bitmap>(5) {
        override fun entryRemoved(evicted: Boolean, key: String?, oldValue: Bitmap?, newValue: Bitmap?) {
            // Let GC reclaim evicted bitmaps safely without Compose draw crashes
        }
    }

    val pageCount: Int
        get() = renderer?.pageCount ?: 0

    suspend fun open(uri: Uri): Int = withContext(Dispatchers.IO) {
        renderMutex.withLock {
            closeInternal()
            val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IllegalStateException("Cannot open PDF file from storage")
            pfd = descriptor
            renderer = PdfRenderer(descriptor)
            renderer?.pageCount ?: 0
        }
    }

    suspend fun renderPage(
        pageIndex: Int,
        targetWidthPx: Int,
        cropMargins: Boolean
    ): Bitmap? = withContext(Dispatchers.IO) {
        val cacheKey = "${pageIndex}_${targetWidthPx}_${cropMargins}"
        pageCache.get(cacheKey)?.let { return@withContext it }

        renderMutex.withLock {
            pageCache.get(cacheKey)?.let { return@withContext it }
            val r = renderer ?: return@withContext null
            if (pageIndex < 0 || pageIndex >= r.pageCount) return@withContext null

            r.openPage(pageIndex).use { page ->
                val aspect = page.height.toFloat() / page.width.coerceAtLeast(1).toFloat()
                val width = targetWidthPx.coerceIn(320, 2200)
                val height = (width * aspect).toInt().coerceIn(320, 3600)

                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                val finalBitmap = if (cropMargins) cropWhiteMargins(bitmap) else bitmap
                pageCache.put(cacheKey, finalBitmap)
                finalBitmap
            }
        }
    }

    suspend fun renderThumbnail(pageIndex: Int, widthPx: Int = 260): Bitmap? = withContext(Dispatchers.IO) {
        renderMutex.withLock {
            val r = renderer ?: return@withContext null
            if (pageIndex < 0 || pageIndex >= r.pageCount) return@withContext null
            r.openPage(pageIndex).use { page ->
                val aspect = page.height.toFloat() / page.width.coerceAtLeast(1).toFloat()
                val w = widthPx.coerceIn(120, 600)
                val h = (w * aspect).toInt().coerceIn(140, 900)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                Canvas(bmp).drawColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }
    }

    /**
     * Fast stride-sampled margin detector that trims empty white margins around textbook pages.
     */
    private fun cropWhiteMargins(source: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        val step = 6
        var minX = w
        var minY = h
        var maxX = 0
        var maxY = 0

        for (y in 0 until h step step) {
            for (x in 0 until w step step) {
                val px = source.getPixel(x, y)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                if (r < 242 || g < 242 || b < 242) {
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                }
            }
        }

        if (minX >= maxX || minY >= maxY) return source

        val pad = (w * 0.025f).toInt()
        val cropLeft = (minX - pad).coerceAtLeast(0)
        val cropTop = (minY - pad).coerceAtLeast(0)
        val cropRight = (maxX + pad).coerceAtMost(w)
        val cropBottom = (maxY + pad).coerceAtMost(h)
        val cropW = cropRight - cropLeft
        val cropH = cropBottom - cropTop

        if (cropW < w * 0.35f || cropH < h * 0.35f) return source
        return Bitmap.createBitmap(source, cropLeft, cropTop, cropW, cropH)
    }

    fun close() {
        closeInternal()
    }

    private fun closeInternal() {
        pageCache.evictAll()
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
        renderer = null
        pfd = null
    }
}

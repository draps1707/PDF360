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
import java.util.concurrent.ConcurrentHashMap

data class PageCropBounds(
    val leftFrac: Float = 0f,
    val topFrac: Float = 0f,
    val widthFrac: Float = 1f,
    val heightFrac: Float = 1f
)

/**
 * 120 Hz high-performance viewer engine built for 4 GB - 10 GB / 10,000+ page PDFs.
 * - Opens directly via 64-bit ParcelFileDescriptor (zero file copy into RAM)
 * - 8-page LRU cache + single-slot high-DPI zoom cache (sharp zoomed tables, zero RAM bloat)
 * - Tracks exact crop bounds so on-page text selection and search highlights align pixel-perfectly
 */
class StreamingViewerEngine(private val context: Context) {

    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val renderMutex = Mutex()

    private val pageCache = object : LruCache<String, Bitmap>(8) {}
    private var hiResCacheKey: String? = null
    private var hiResBitmap: Bitmap? = null

    private val cropBoundsMap = ConcurrentHashMap<Int, PageCropBounds>()

    val pageCount: Int
        get() = renderer?.pageCount ?: 0

    fun getCropBounds(pageIndex: Int, cropMargins: Boolean): PageCropBounds {
        if (!cropMargins) return PageCropBounds()
        return cropBoundsMap[pageIndex] ?: PageCropBounds()
    }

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
        val clampedWidth = targetWidthPx.coerceIn(360, 2600)
        val isHiRes = clampedWidth > 1800
        val cacheKey = "${pageIndex}_${clampedWidth}_${cropMargins}"

        if (isHiRes) {
            if (hiResCacheKey == cacheKey && hiResBitmap != null) return@withContext hiResBitmap
        } else {
            pageCache.get(cacheKey)?.let { return@withContext it }
        }

        renderMutex.withLock {
            if (isHiRes) {
                if (hiResCacheKey == cacheKey && hiResBitmap != null) return@withContext hiResBitmap
            } else {
                pageCache.get(cacheKey)?.let { return@withContext it }
            }

            val r = renderer ?: return@withContext null
            if (pageIndex < 0 || pageIndex >= r.pageCount) return@withContext null

            r.openPage(pageIndex).use { page ->
                val aspect = page.height.toFloat() / page.width.coerceAtLeast(1).toFloat()
                val width = clampedWidth
                val height = (width * aspect).toInt().coerceIn(360, 4400)

                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                Canvas(bitmap).drawColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                val finalBitmap = if (cropMargins) {
                    val (cropped, bounds) = cropWhiteMarginsWithBounds(bitmap)
                    cropBoundsMap[pageIndex] = bounds
                    cropped
                } else {
                    bitmap
                }

                if (isHiRes) {
                    hiResCacheKey = cacheKey
                    hiResBitmap = finalBitmap
                } else {
                    pageCache.put(cacheKey, finalBitmap)
                }
                finalBitmap
            }
        }
    }

    fun clearHiResCache() {
        hiResCacheKey = null
        hiResBitmap = null
    }

    suspend fun prefetchAround(currentPageIndex: Int, targetWidthPx: Int, cropMargins: Boolean) {
        withContext(Dispatchers.IO) {
            val total = pageCount
            val clampedWidth = targetWidthPx.coerceIn(360, 1800)
            val targets = listOf(currentPageIndex + 1, currentPageIndex + 2, currentPageIndex - 1)
            for (idx in targets) {
                if (idx in 0 until total) {
                    val key = "${idx}_${clampedWidth}_${cropMargins}"
                    if (pageCache.get(key) == null) {
                        runCatching { renderPage(idx, clampedWidth, cropMargins) }
                    }
                }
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

    suspend fun renderCrispRegionCrop(
        pageIndex: Int,
        leftFrac: Float,
        topFrac: Float,
        rightFrac: Float,
        bottomFrac: Float
    ): Bitmap? = withContext(Dispatchers.IO) {
        renderMutex.withLock {
            val r = renderer ?: return@withContext null
            if (pageIndex < 0 || pageIndex >= r.pageCount) return@withContext null
            r.openPage(pageIndex).use { page ->
                val hiW = 2000
                val aspect = page.height.toFloat() / page.width.coerceAtLeast(1).toFloat()
                val hiH = (hiW * aspect).toInt().coerceIn(800, 3600)
                val full = Bitmap.createBitmap(hiW, hiH, Bitmap.Config.ARGB_8888)
                Canvas(full).drawColor(Color.WHITE)
                page.render(full, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)

                val l = (minOf(leftFrac, rightFrac).coerceIn(0f, 0.98f) * hiW).toInt()
                val t = (minOf(topFrac, bottomFrac).coerceIn(0f, 0.98f) * hiH).toInt()
                val rPx = (maxOf(leftFrac, rightFrac).coerceIn(0.02f, 1f) * hiW).toInt()
                val bPx = (maxOf(topFrac, bottomFrac).coerceIn(0.02f, 1f) * hiH).toInt()
                val cw = (rPx - l).coerceAtLeast(40).coerceAtMost(hiW - l)
                val ch = (bPx - t).coerceAtLeast(40).coerceAtMost(hiH - t)
                Bitmap.createBitmap(full, l, t, cw, ch)
            }
        }
    }

    private fun cropWhiteMarginsWithBounds(source: Bitmap): Pair<Bitmap, PageCropBounds> {
        val w = source.width
        val h = source.height
        val step = 8
        var minX = w
        var minY = h
        var maxX = 0
        var maxY = 0

        for (y in 0 until h step step) {
            for (x in 0 until w step step) {
                val px = source.getPixel(x, y)
                if (Color.red(px) < 242 || Color.green(px) < 242 || Color.blue(px) < 242) {
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                }
            }
        }

        if (minX >= maxX || minY >= maxY) return source to PageCropBounds()

        val pad = (w * 0.025f).toInt()
        val cropLeft = (minX - pad).coerceAtLeast(0)
        val cropTop = (minY - pad).coerceAtLeast(0)
        val cropRight = (maxX + pad).coerceAtMost(w)
        val cropBottom = (maxY + pad).coerceAtMost(h)
        val cropW = cropRight - cropLeft
        val cropH = cropBottom - cropTop

        if (cropW < w * 0.35f || cropH < h * 0.35f) return source to PageCropBounds()

        val bounds = PageCropBounds(
            leftFrac = cropLeft.toFloat() / w.toFloat(),
            topFrac = cropTop.toFloat() / h.toFloat(),
            widthFrac = cropW.toFloat() / w.toFloat(),
            heightFrac = cropH.toFloat() / h.toFloat()
        )
        return Bitmap.createBitmap(source, cropLeft, cropTop, cropW, cropH) to bounds
    }

    fun close() {
        closeInternal()
    }

    private fun closeInternal() {
        pageCache.evictAll()
        clearHiResCache()
        cropBoundsMap.clear()
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
        renderer = null
        pfd = null
    }
}

package com.pdf360.app.worker

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.pdf360.app.Pdf360Application
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.StreamingSplitterEngine
import com.pdf360.app.model.ChapterNode
import com.pdf360.app.model.SplitNamingConfig
import org.json.JSONArray

class BackgroundSplitWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_URI = "source_uri"
        const val KEY_CHAPTERS_JSON = "chapters_json"
        const val KEY_SHORT_BOOK_NAME = "short_book_name"
        const val KEY_USE_PRINTED_PAGES = "use_printed_pages"
        const val KEY_PRINTED_OFFSET = "printed_offset"
        const val KEY_INCLUDE_ORDER_PREFIX = "include_order_prefix"
        const val KEY_MERGE_SINGLE = "merge_single"

        const val PROGRESS_DONE = "progress_done"
        const val PROGRESS_TOTAL = "progress_total"
        const val PROGRESS_LABEL = "progress_label"
    }

    override suspend fun doWork(): Result {
        val uriString = inputData.getString(KEY_URI) ?: return Result.failure()
        val chaptersJson = inputData.getString(KEY_CHAPTERS_JSON) ?: return Result.failure()
        val shortBookName = inputData.getString(KEY_SHORT_BOOK_NAME) ?: "Book"
        val usePrinted = inputData.getBoolean(KEY_USE_PRINTED_PAGES, false)
        val offset = inputData.getInt(KEY_PRINTED_OFFSET, 0)
        val includePrefix = inputData.getBoolean(KEY_INCLUDE_ORDER_PREFIX, false)
        val mergeSingle = inputData.getBoolean(KEY_MERGE_SINGLE, false)

        val chapters = parseChapters(chaptersJson)
        if (chapters.isEmpty()) return Result.failure()

        setForeground(createForegroundInfo(0, chapters.size, "Starting PDF360 split..."))

        val engine = StreamingSplitterEngine(applicationContext)
        val store = BookIndexStore(applicationContext)
        val config = SplitNamingConfig(
            shortBookName = shortBookName,
            usePrintedPageNumbers = usePrinted,
            printedPageOffset = offset,
            includeOrderPrefix = includePrefix
        )

        return runCatching {
            val exported = engine.extractChapters(
                sourceUri = Uri.parse(uriString),
                chapters = chapters,
                config = config,
                mergeIntoSingleFile = mergeSingle
            ) { done, total, currentTitle ->
                setProgressAsync(
                    workDataOf(
                        PROGRESS_DONE to done,
                        PROGRESS_TOTAL to total,
                        PROGRESS_LABEL to currentTitle
                    )
                )
                setForegroundAsync(createForegroundInfo(done, total, currentTitle))
            }

            exported.forEach { store.recordExport(it) }
            Result.success(
                workDataOf(
                    PROGRESS_DONE to chapters.size,
                    PROGRESS_TOTAL to chapters.size,
                    PROGRESS_LABEL to "Saved ${exported.size} file(s)"
                )
            )
        }.getOrElse {
            Result.failure(workDataOf(PROGRESS_LABEL to (it.message ?: "Split failed")))
        }
    }

    private fun parseChapters(raw: String): List<ChapterNode> {
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            ChapterNode(
                id = o.getString("id"),
                title = o.getString("title"),
                startPage = o.getInt("startPage"),
                endPage = o.getInt("endPage"),
                depth = o.getInt("depth"),
                orderIndex = o.optInt("orderIndex", i + 1)
            )
        }
    }

    private fun createForegroundInfo(done: Int, total: Int, label: String): ForegroundInfo {
        val notification: Notification = NotificationCompat.Builder(
            applicationContext,
            Pdf360Application.SPLIT_CHANNEL_ID
        )
            .setContentTitle("PDF360 Splitting ($done / $total)")
            .setContentText(label)
            .setSmallIcon(android.R.drawable.ic_menu_save)
            .setOngoing(true)
            .setProgress(total.coerceAtLeast(1), done, false)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(3601, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(3601, notification)
        }
    }
}

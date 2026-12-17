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
import com.pdf360.app.engine.StorageManager
import com.pdf360.app.engine.StreamingSplitterEngine
import com.pdf360.app.model.ChapterNode
import com.pdf360.app.model.SplitNamingConfig
import org.json.JSONArray
import java.io.File

class BackgroundSplitWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val UNIQUE_WORK_NAME = "pdf360_active_split"

        const val KEY_URI = "source_uri"
        const val KEY_JOB_FILE_PATH = "job_file_path"
        const val KEY_SHORT_BOOK_NAME = "short_book_name"
        const val KEY_USE_PRINTED_PAGES = "use_printed_pages"
        const val KEY_PRINTED_OFFSET = "printed_offset"
        const val KEY_INCLUDE_ORDER_PREFIX = "include_order_prefix"
        const val KEY_MERGE_SINGLE = "merge_single"

        const val PROGRESS_DONE = "progress_done"
        const val PROGRESS_TOTAL = "progress_total"
        const val PROGRESS_LABEL = "progress_label"
        const val OUTPUT_COUNT = "output_count"
        const val OUTPUT_FOLDER = "output_folder"
    }

    override suspend fun doWork(): Result {
        val uriString = inputData.getString(KEY_URI)
            ?: return Result.failure(workDataOf(PROGRESS_LABEL to "Missing source PDF URI"))
        val jobFilePath = inputData.getString(KEY_JOB_FILE_PATH)
            ?: return Result.failure(workDataOf(PROGRESS_LABEL to "Missing split job file"))
        val shortBookName = inputData.getString(KEY_SHORT_BOOK_NAME) ?: "Book"
        val usePrinted = inputData.getBoolean(KEY_USE_PRINTED_PAGES, false)
        val offset = inputData.getInt(KEY_PRINTED_OFFSET, 0)
        val includePrefix = inputData.getBoolean(KEY_INCLUDE_ORDER_PREFIX, false)
        val mergeSingle = inputData.getBoolean(KEY_MERGE_SINGLE, false)

        val jobFile = File(jobFilePath)
        val chapters = runCatching { parseChapters(jobFile.readText()) }.getOrDefault(emptyList())
        if (chapters.isEmpty()) {
            runCatching { jobFile.delete() }
            return Result.failure(workDataOf(PROGRESS_LABEL to "No chapters selected to split"))
        }

        // Sweep any old scratch cache before starting
        StorageManager.clearAllScratchCache(applicationContext)

        // Wrap foreground promotion in runCatching so denied notification permission never kills splitting
        runCatching { setForeground(createForegroundInfo(0, chapters.size, "Starting split...")) }
        setProgressAsync(
            workDataOf(
                PROGRESS_DONE to 0,
                PROGRESS_TOTAL to chapters.size,
                PROGRESS_LABEL to "Starting split..."
            )
        )

        val engine = StreamingSplitterEngine(applicationContext)
        val store = BookIndexStore(applicationContext)
        val config = SplitNamingConfig(
            shortBookName = shortBookName,
            usePrintedPageNumbers = usePrinted,
            printedPageOffset = offset,
            includeOrderPrefix = includePrefix
        )

        return try {
            val exported = engine.extractChaptersCancellable(
                sourceUri = Uri.parse(uriString),
                chapters = chapters,
                config = config,
                mergeIntoSingleFile = mergeSingle,
                shouldCancel = { isStopped }
            ) { done, total, currentTitle ->
                setProgressAsync(
                    workDataOf(
                        PROGRESS_DONE to done,
                        PROGRESS_TOTAL to total,
                        PROGRESS_LABEL to currentTitle
                    )
                )
                runCatching { setForegroundAsync(createForegroundInfo(done, total, currentTitle)) }
            }

            exported.forEach { store.recordExport(it) }
            val folder = exported.firstOrNull()?.displayFolder ?: "Downloads/PDF360"
            Result.success(
                workDataOf(
                    PROGRESS_DONE to chapters.size,
                    PROGRESS_TOTAL to chapters.size,
                    OUTPUT_COUNT to exported.size,
                    OUTPUT_FOLDER to folder,
                    PROGRESS_LABEL to "Saved ${exported.size} file(s) to $folder"
                )
            )
        } catch (e: Exception) {
            val msg = e.message?.take(140) ?: "Split failed. Please re-link the file and try again."
            Result.failure(workDataOf(PROGRESS_LABEL to msg))
        } finally {
            runCatching { jobFile.delete() }
            StorageManager.clearAllScratchCache(applicationContext)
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

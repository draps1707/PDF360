package com.pdf360.app.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.pdf360.app.model.ExportedFileItem
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import java.io.File
import java.io.InputStream
import java.util.UUID

data class SavedPdfLocation(
    val fileName: String,
    val contentUri: String,
    val filePath: String,
    val displayFolder: String,
    val sizeBytes: Long
)

/**
 * Centralized storage & cache manager:
 * - Saves all exported PDFs directly to public Downloads/PDF360/<SubFolder>/ so they appear in Files app.
 * - Isolates PDFBox scratch files per job and deletes them immediately in finally {} blocks.
 */
object StorageManager {

    const val SCRATCH_ROOT_NAME = "pdf360_scratch"

    inline fun <T> withScratchDir(context: Context, block: (MemoryUsageSetting) -> T): T {
        val jobDir = File(File(context.cacheDir, SCRATCH_ROOT_NAME), "job_${UUID.randomUUID()}")
        jobDir.mkdirs()
        return try {
            val setting = MemoryUsageSetting.setupTempFileOnly().setTempDir(jobDir)
            block(setting)
        } finally {
            runCatching { jobDir.deleteRecursively() }
        }
    }

    fun createTempWorkFile(context: Context, prefix: String = "pdf360_out"): File {
        val dir = File(context.cacheDir, SCRATCH_ROOT_NAME).apply { mkdirs() }
        return File(dir, "${prefix}_${UUID.randomUUID()}.pdf")
    }

    fun clearAllScratchCache(context: Context): Long {
        val before = getCacheSizeBytes(context)
        runCatching {
            File(context.cacheDir, SCRATCH_ROOT_NAME).deleteRecursively()
            context.cacheDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("PDFBox") || f.name.endsWith(".tmp") || f.name.startsWith("pdf360_reader_session_")) {
                    f.deleteRecursively()
                }
            }
        }
        val after = getCacheSizeBytes(context)
        return (before - after).coerceAtLeast(0L)
    }

    fun getCacheSizeBytes(context: Context): Long {
        return folderSize(context.cacheDir)
    }

    private fun folderSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var total = 0L
        dir.listFiles()?.forEach { child ->
            total += if (child.isDirectory) folderSize(child) else child.length()
        }
        return total
    }

    fun savePdfToPublicDownloads(
        context: Context,
        tempPdfFile: File,
        subFolder: String,
        desiredFileName: String
    ): SavedPdfLocation {
        val cleanSub = FilenameFormatter.sanitize(subFolder).ifBlank { "General" }
        val cleanName = if (desiredFileName.endsWith(".pdf", ignoreCase = true)) {
            desiredFileName
        } else {
            "$desiredFileName.pdf"
        }
        val sizeBytes = tempPdfFile.length()
        val displayFolder = "Downloads/PDF360/$cleanSub"

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val relPath = "${Environment.DIRECTORY_DOWNLOADS}/PDF360/$cleanSub"
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, cleanName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                    put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val insertedUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (insertedUri != null) {
                    try {
                        resolver.openOutputStream(insertedUri)?.use { out ->
                            tempPdfFile.inputStream().use { input ->
                                input.copyTo(out)
                            }
                        } ?: throw IllegalStateException("Could not write to Downloads folder")

                        val doneValues = ContentValues().apply {
                            put(MediaStore.Downloads.IS_PENDING, 0)
                        }
                        resolver.update(insertedUri, doneValues, null, null)

                        return SavedPdfLocation(
                            fileName = cleanName,
                            contentUri = insertedUri.toString(),
                            filePath = "",
                            displayFolder = displayFolder,
                            sizeBytes = sizeBytes
                        )
                    } catch (e: Exception) {
                        runCatching { resolver.delete(insertedUri, null, null) }
                        throw e
                    }
                }
            }

            @Suppress("DEPRECATION")
            val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = runCatching {
                File(publicDownloads, "PDF360/$cleanSub").apply { mkdirs() }
            }.getOrNull()?.takeIf { it.exists() && it.canWrite() }
                ?: File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "PDF360/$cleanSub").apply { mkdirs() }

            val outFile = uniqueFile(targetDir, cleanName)
            tempPdfFile.copyTo(outFile, overwrite = true)

            return SavedPdfLocation(
                fileName = outFile.name,
                contentUri = "",
                filePath = outFile.absolutePath,
                displayFolder = displayFolder,
                sizeBytes = outFile.length()
            )
        } finally {
            runCatching { tempPdfFile.delete() }
        }
    }

    fun deleteExport(context: Context, item: ExportedFileItem): Boolean {
        if (item.contentUri.isNotBlank()) {
            return runCatching {
                context.contentResolver.delete(Uri.parse(item.contentUri), null, null) > 0
            }.getOrDefault(false)
        }
        if (item.filePath.isNotBlank()) {
            return runCatching { File(item.filePath).delete() }.getOrDefault(false)
        }
        return false
    }

    fun resolveExportUri(context: Context, item: ExportedFileItem): Uri? {
        if (item.contentUri.isNotBlank()) {
            return runCatching { Uri.parse(item.contentUri) }.getOrNull()
        }
        if (item.filePath.isNotBlank()) {
            val file = File(item.filePath)
            if (file.exists()) {
                return runCatching {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                }.getOrNull()
            }
        }
        return null
    }

    fun exportExists(context: Context, item: ExportedFileItem): Boolean {
        if (item.contentUri.isNotBlank()) {
            return runCatching {
                val uri = Uri.parse(item.contentUri)
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
        }
        if (item.filePath.isNotBlank()) {
            return File(item.filePath).exists()
        }
        return false
    }

    fun openExportInputStream(context: Context, item: ExportedFileItem): InputStream? {
        if (item.contentUri.isNotBlank()) {
            return runCatching { context.contentResolver.openInputStream(Uri.parse(item.contentUri)) }.getOrNull()
        }
        if (item.filePath.isNotBlank()) {
            val f = File(item.filePath)
            if (f.exists()) return f.inputStream()
        }
        return null
    }

    fun openExportPfd(context: Context, item: ExportedFileItem): ParcelFileDescriptor? {
        if (item.contentUri.isNotBlank()) {
            return runCatching {
                context.contentResolver.openFileDescriptor(Uri.parse(item.contentUri), "r")
            }.getOrNull()
        }
        if (item.filePath.isNotBlank()) {
            val f = File(item.filePath)
            if (f.exists()) return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        return null
    }

    fun canReadUri(context: Context, uri: Uri): Boolean {
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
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

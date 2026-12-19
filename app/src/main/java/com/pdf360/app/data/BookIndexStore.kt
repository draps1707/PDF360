package com.pdf360.app.data

import android.content.Context
import com.pdf360.app.engine.StorageManager
import com.pdf360.app.model.BookItem
import com.pdf360.app.model.ChapterNode
import com.pdf360.app.model.ExportedFileItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class BookIndexStore(private val context: Context) {

    private val storeDir = File(context.filesDir, "pdf360_index").apply { mkdirs() }
    private val booksFile = File(storeDir, "books.json")
    private val exportsFile = File(storeDir, "exports.json")

    fun loadBooks(): List<BookItem> {
        if (!booksFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(booksFile.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                BookItem(
                    id = o.getString("id"),
                    uriString = o.getString("uriString"),
                    displayName = o.getString("displayName"),
                    shortBookName = o.optString("shortBookName", o.getString("displayName")),
                    fileSizeBytes = o.optLong("fileSizeBytes", 0L),
                    pageCount = o.optInt("pageCount", 0),
                    lastReadPage = o.optInt("lastReadPage", 0),
                    printedPageOffset = o.optInt("printedPageOffset", 0),
                    lastOpenedEpochMs = o.optLong("lastOpenedEpochMs", System.currentTimeMillis())
                )
            }.sortedByDescending { it.lastOpenedEpochMs }
        }.getOrDefault(emptyList())
    }

    fun saveBook(book: BookItem) {
        val current = loadBooks().filterNot { it.uriString == book.uriString || it.id == book.id }
        writeBooks(listOf(book) + current)
    }

    fun updateBookUri(bookId: String, newUriString: String): BookItem? {
        var updatedBook: BookItem? = null
        val updatedList = loadBooks().map { b ->
            if (b.id == bookId) {
                b.copy(uriString = newUriString, lastOpenedEpochMs = System.currentTimeMillis()).also {
                    updatedBook = it
                }
            } else b
        }
        writeBooks(updatedList)
        return updatedBook
    }

    fun removeBook(bookId: String) {
        val remaining = loadBooks().filterNot { it.id == bookId }
        writeBooks(remaining)
        File(storeDir, "outline_${bookId}.json").delete()
    }

    fun updateReadingProgress(bookId: String, lastPage: Int) {
        val books = loadBooks().map {
            if (it.id == bookId) it.copy(
                lastReadPage = lastPage,
                lastOpenedEpochMs = System.currentTimeMillis()
            ) else it
        }
        writeBooks(books)
    }

    private fun writeBooks(list: List<BookItem>) {
        val arr = JSONArray()
        list.forEach { b ->
            arr.put(JSONObject().apply {
                put("id", b.id)
                put("uriString", b.uriString)
                put("displayName", b.displayName)
                put("shortBookName", b.shortBookName)
                put("fileSizeBytes", b.fileSizeBytes)
                put("pageCount", b.pageCount)
                put("lastReadPage", b.lastReadPage)
                put("printedPageOffset", b.printedPageOffset)
                put("lastOpenedEpochMs", b.lastOpenedEpochMs)
            })
        }
        booksFile.writeText(arr.toString())
    }

    fun saveCachedOutline(bookId: String, chapters: List<ChapterNode>) {
        val f = File(storeDir, "outline_${bookId}.json")
        val arr = JSONArray()
        chapters.forEach { c ->
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("title", c.title)
                put("startPage", c.startPage)
                put("endPage", c.endPage)
                put("depth", c.depth)
                put("orderIndex", c.orderIndex)
            })
        }
        f.writeText(arr.toString())
    }

    fun loadCachedOutline(bookId: String): List<ChapterNode>? {
        val f = File(storeDir, "outline_${bookId}.json")
        if (!f.exists()) return null
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { i ->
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
        }.getOrNull()
    }

    fun loadExports(): List<ExportedFileItem> {
        if (!exportsFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(exportsFile.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val item = ExportedFileItem(
                    id = o.getString("id"),
                    fileName = o.getString("fileName"),
                    filePath = o.optString("filePath", ""),
                    contentUri = o.optString("contentUri", ""),
                    displayFolder = o.optString("displayFolder", "Downloads/PDF360"),
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    pageRangeLabel = o.optString("pageRangeLabel", ""),
                    createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis())
                )
                if (!StorageManager.exportExists(context, item)) return@mapNotNull null
                item
            }.sortedByDescending { it.createdAtMs }
        }.getOrDefault(emptyList())
    }

    fun recordExport(item: ExportedFileItem) {
        val updated = listOf(item) + loadExports().filterNot {
            (item.contentUri.isNotBlank() && it.contentUri == item.contentUri) ||
                (item.filePath.isNotBlank() && it.filePath == item.filePath)
        }
        writeExports(updated.take(300))
    }

    fun removeExport(exportId: String) {
        val remaining = loadExports().filterNot { it.id == exportId }
        writeExports(remaining)
    }

    private fun writeExports(list: List<ExportedFileItem>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("fileName", e.fileName)
                put("filePath", e.filePath)
                put("contentUri", e.contentUri)
                put("displayFolder", e.displayFolder)
                put("sizeBytes", e.sizeBytes)
                put("pageRangeLabel", e.pageRangeLabel)
                put("createdAtMs", e.createdAtMs)
            })
        }
        exportsFile.writeText(arr.toString())
    }
}

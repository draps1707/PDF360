package com.pdf360.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.FilenameFormatter
import com.pdf360.app.engine.StreamingViewerEngine
import com.pdf360.app.model.AppThemeMode
import com.pdf360.app.model.BookItem
import com.pdf360.app.ui.screens.ExportQueueScreen
import com.pdf360.app.ui.screens.LibraryScreen
import com.pdf360.app.ui.screens.ReaderEditorScreen
import com.pdf360.app.ui.screens.SplitterScreen
import kotlinx.coroutines.launch

sealed class Pdf360Screen {
    data object Library : Pdf360Screen()
    data class Reader(val book: BookItem) : Pdf360Screen()
    data class Splitter(val book: BookItem) : Pdf360Screen()
    data object Exports : Pdf360Screen()
}

@Composable
fun Pdf360App(
    themeMode: AppThemeMode,
    onThemeModeChange: (AppThemeMode) -> Unit,
    incomingPdfUri: Uri?,
    onIncomingUriConsumed: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { BookIndexStore(context) }

    var books by remember { mutableStateOf(store.loadBooks()) }
    var currentScreen by remember { mutableStateOf<Pdf360Screen>(Pdf360Screen.Library) }

    fun importAndOpenBook(uri: Uri, openSplitterDirectly: Boolean = false) {
        scope.launch {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val (name, size) = queryFileMeta(context, uri)
            val viewer = StreamingViewerEngine(context)
            val pages = runCatching { viewer.open(uri) }.getOrDefault(0)
            viewer.close()

            val existing = store.loadBooks().find { it.uriString == uri.toString() }
            val book = existing?.copy(
                pageCount = pages.coerceAtLeast(existing.pageCount),
                fileSizeBytes = size.coerceAtLeast(existing.fileSizeBytes),
                lastOpenedEpochMs = System.currentTimeMillis()
            ) ?: BookItem(
                uriString = uri.toString(),
                displayName = name,
                shortBookName = FilenameFormatter.suggestShortBookName(name),
                fileSizeBytes = size,
                pageCount = pages
            )
            store.saveBook(book)
            books = store.loadBooks()
            currentScreen = if (openSplitterDirectly) {
                Pdf360Screen.Splitter(book)
            } else {
                Pdf360Screen.Reader(book)
            }
        }
    }

    LaunchedEffect(incomingPdfUri) {
        if (incomingPdfUri != null) {
            importAndOpenBook(incomingPdfUri, openSplitterDirectly = false)
            onIncomingUriConsumed()
        }
    }

    when (val screen = currentScreen) {
        is Pdf360Screen.Library -> {
            LibraryScreen(
                books = books,
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
                onPickPdf = { uri -> importAndOpenBook(uri, openSplitterDirectly = false) },
                onOpenReader = { book -> currentScreen = Pdf360Screen.Reader(book) },
                onOpenSplitter = { book -> currentScreen = Pdf360Screen.Splitter(book) },
                onOpenExports = { currentScreen = Pdf360Screen.Exports }
            )
        }

        is Pdf360Screen.Reader -> {
            ReaderEditorScreen(
                book = screen.book,
                store = store,
                onBack = {
                    books = store.loadBooks()
                    currentScreen = Pdf360Screen.Library
                },
                onOpenSplitter = {
                    books = store.loadBooks()
                    val fresh = books.find { it.id == screen.book.id } ?: screen.book
                    currentScreen = Pdf360Screen.Splitter(fresh)
                },
                onOpenExports = { currentScreen = Pdf360Screen.Exports }
            )
        }

        is Pdf360Screen.Splitter -> {
            SplitterScreen(
                book = screen.book,
                store = store,
                onBack = {
                    books = store.loadBooks()
                    currentScreen = Pdf360Screen.Library
                },
                onOpenReaderAtPage = { pageZeroBased ->
                    store.updateReadingProgress(screen.book.id, pageZeroBased)
                    books = store.loadBooks()
                    val fresh = books.find { it.id == screen.book.id } ?: screen.book.copy(lastReadPage = pageZeroBased)
                    currentScreen = Pdf360Screen.Reader(fresh)
                },
                onOpenExports = { currentScreen = Pdf360Screen.Exports }
            )
        }

        is Pdf360Screen.Exports -> {
            ExportQueueScreen(
                store = store,
                onBack = { currentScreen = Pdf360Screen.Library }
            )
        }
    }
}

private fun queryFileMeta(context: android.content.Context, uri: Uri): Pair<String, Long> {
    var name = "Textbook.pdf"
    var size = 0L
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (cursor.moveToFirst()) {
            if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
            if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
        }
    }
    return name to size
}

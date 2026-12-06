package com.pdf360.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.FilenameFormatter
import com.pdf360.app.engine.StreamingViewerEngine
import com.pdf360.app.engine.TextAndSearchEngine
import com.pdf360.app.engine.UnlockResult
import com.pdf360.app.model.AppThemeMode
import com.pdf360.app.model.BookItem
import com.pdf360.app.ui.screens.ExportQueueScreen
import com.pdf360.app.ui.screens.LibraryScreen
import com.pdf360.app.ui.screens.MultiBookMergeScreen
import com.pdf360.app.ui.screens.PageOrganizerScreen
import com.pdf360.app.engine.StreamingSplitterEngine
import com.pdf360.app.ui.screens.ReaderEditorScreen
import com.pdf360.app.ui.screens.SplitterScreen
import kotlinx.coroutines.launch

sealed class Pdf360Screen {
    data object Library : Pdf360Screen()
    data class Reader(val book: BookItem) : Pdf360Screen()
    data class Splitter(val book: BookItem) : Pdf360Screen()
    data class Organizer(val book: BookItem, val startPage: Int) : Pdf360Screen()
    data object MultiBookMerge : Pdf360Screen()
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
    val textSearchEngine = remember { TextAndSearchEngine(context) }

    var books by remember { mutableStateOf(store.loadBooks()) }
    var currentScreen by remember { mutableStateOf<Pdf360Screen>(Pdf360Screen.Library) }

    // Phase 2: Multi-Tab Open Books (switch between multiple textbooks instantly!)
    val openTabs = remember { mutableStateListOf<BookItem>() }

    // Phase 2: Password-Protected PDF unlock state
    var lockedUri by remember { mutableStateOf<Uri?>(null) }
    var lockedError by remember { mutableStateOf<String?>(null) }

    fun addOrSelectTab(book: BookItem) {
        val idx = openTabs.indexOfFirst { it.id == book.id }
        if (idx >= 0) openTabs[idx] = book else openTabs.add(book)
        currentScreen = Pdf360Screen.Reader(book)
    }

    fun finishOpeningBook(uri: Uri, originalDisplayName: String?, originalSize: Long, openSplitterDirectly: Boolean) {
        scope.launch {
            val (queriedName, queriedSize) = queryFileMeta(context, uri)
            val name = originalDisplayName ?: queriedName
            val size = if (originalSize > 0L) originalSize else queriedSize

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
            if (openSplitterDirectly) {
                currentScreen = Pdf360Screen.Splitter(book)
            } else {
                addOrSelectTab(book)
            }
        }
    }

    fun importAndOpenBook(uri: Uri, openSplitterDirectly: Boolean = false) {
        scope.launch {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val (name, size) = queryFileMeta(context, uri)

            // Try opening directly with 64-bit PdfRenderer first (instant for 4-10 GB files!)
            val viewer = StreamingViewerEngine(context)
            val directPages = runCatching { viewer.open(uri) }.getOrElse { -1 }
            viewer.close()

            if (directPages > 0) {
                finishOpeningBook(uri, name, size, openSplitterDirectly)
            } else {
                // Likely password-protected: check cleanly
                when (textSearchEngine.checkOrUnlock(uri, null)) {
                    is UnlockResult.NeedsPassword -> {
                        lockedUri = uri
                        lockedError = null
                    }
                    else -> finishOpeningBook(uri, name, size, openSplitterDirectly)
                }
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
                onOpenReader = { book -> addOrSelectTab(book) },
                onOpenSplitter = { book -> currentScreen = Pdf360Screen.Splitter(book) },
                onOpenOrganizer = { currentPage -> currentScreen = Pdf360Screen.Organizer(screen.book, currentPage) },
                onOpenMultiBookMerge = { currentScreen = Pdf360Screen.MultiBookMerge },
                onPickPhotosToPdf = { uris ->
                    scope.launch {
                        val exported = StreamingSplitterEngine(context).createPdfFromImages(uris, "Photo_Notes_${System.currentTimeMillis() / 1000}")
                        store.recordExport(exported)
                        currentScreen = Pdf360Screen.Exports
                    }
                },
                onOpenExports = { currentScreen = Pdf360Screen.Exports }
            )
        }

        is Pdf360Screen.Reader -> {
            ReaderEditorScreen(
                book = screen.book,
                openTabs = openTabs,
                store = store,
                onSwitchTab = { tabBook ->
                    val fresh = store.loadBooks().find { it.id == tabBook.id } ?: tabBook
                    addOrSelectTab(fresh)
                },
                onCloseTab = { tabBook ->
                    openTabs.removeAll { it.id == tabBook.id }
                    if (tabBook.id == screen.book.id) {
                        val fallback = openTabs.lastOrNull()
                        currentScreen = if (fallback != null) Pdf360Screen.Reader(fallback) else Pdf360Screen.Library
                    }
                },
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
                    addOrSelectTab(fresh)
                },
                onOpenExports = { currentScreen = Pdf360Screen.Exports }
            )
        }

        is Pdf360Screen.Organizer -> {
            PageOrganizerScreen(
                book = screen.book,
                startAroundPageZeroBased = screen.startPage,
                store = store,
                onBack = { currentScreen = Pdf360Screen.Reader(screen.book) },
                onExported = { currentScreen = Pdf360Screen.Exports }
            )
        }

        is Pdf360Screen.MultiBookMerge -> {
            MultiBookMergeScreen(
                books = books,
                store = store,
                onBack = { currentScreen = Pdf360Screen.Library },
                onMerged = { currentScreen = Pdf360Screen.Exports }
            )
        }

        is Pdf360Screen.Exports -> {
            ExportQueueScreen(
                store = store,
                onBack = { currentScreen = Pdf360Screen.Library }
            )
        }
    }

    // Phase 2: Password-Protected PDF Unlock Dialog
    lockedUri?.let { uri ->
        var password by remember { mutableStateOf("") }
        var isUnlocking by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!isUnlocking) lockedUri = null },
            title = { Text("Password-Protected PDF") },
            text = {
                Column {
                    Text("Enter the password to unlock and open this PDF in PDF360.")
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("PDF Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    lockedError?.let { err ->
                        Spacer(Modifier.height(6.dp))
                        Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isUnlocking && password.isNotEmpty(),
                    onClick = {
                        isUnlocking = true
                        scope.launch {
                            val (origName, origSize) = queryFileMeta(context, uri)
                            when (val res = textSearchEngine.checkOrUnlock(uri, password)) {
                                is UnlockResult.Unlocked -> {
                                    lockedUri = null
                                    finishOpeningBook(res.unlockedUri, origName, origSize, false)
                                }
                                is UnlockResult.WrongPassword -> {
                                    lockedError = res.message
                                }
                                else -> {
                                    lockedUri = null
                                    finishOpeningBook(uri, origName, origSize, false)
                                }
                            }
                            isUnlocking = false
                        }
                    }
                ) {
                    Text(if (isUnlocking) "Unlocking..." else "Unlock")
                }
            },
            dismissButton = {
                TextButton(enabled = !isUnlocking, onClick = { lockedUri = null }) {
                    Text("Cancel")
                }
            }
        )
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

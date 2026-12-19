package com.pdf360.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pdf360.app.engine.StorageManager
import com.pdf360.app.model.AppThemeMode
import com.pdf360.app.model.BookItem
import com.pdf360.app.model.formatFileSize
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    books: List<BookItem>,
    themeMode: AppThemeMode,
    isConvertingPhotos: Boolean = false,
    onThemeModeChange: (AppThemeMode) -> Unit,
    onPickPdf: (Uri) -> Unit,
    onOpenReader: (BookItem) -> Unit,
    onOpenSplitter: (BookItem) -> Unit,
    onRemoveBook: (BookItem) -> Unit,
    onOpenMultiBookMerge: () -> Unit,
    onPickPhotosToPdf: (List<Uri>, String) -> Unit,
    onOpenExports: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var pendingPhotoUris by remember { mutableStateOf<List<Uri>?>(null) }

    val pdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onPickPdf(uri)
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) pendingPhotoUris = uris
    }

    var shelfSearch by remember { mutableStateOf("") }
    var showCacheDialog by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableLongStateOf(0L) }

    val filteredBooks = remember(books, shelfSearch) {
        if (shelfSearch.isBlank()) books
        else books.filter {
            it.shortBookName.contains(shelfSearch, ignoreCase = true) ||
                it.displayName.contains(shelfSearch, ignoreCase = true)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("PDF360", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = {
                        cacheBytes = StorageManager.getCacheSizeBytes(context)
                        showCacheDialog = true
                    }) {
                        Icon(Icons.Default.CleaningServices, contentDescription = "Clear Cache")
                    }
                    IconButton(onClick = onOpenExports) {
                        Icon(Icons.Default.FolderCopy, contentDescription = "Exports")
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("Open Book", maxLines = 1, softWrap = false) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            if (isConvertingPhotos) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp))
            }

            // Single-line scrollable theme strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = themeMode == mode,
                        onClick = { onThemeModeChange(mode) },
                        label = {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    )
                }
            }

            // Single-line toolkit strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onOpenMultiBookMerge,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Default.MergeType, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Merge", maxLines = 1, softWrap = false)
                }
                FilledTonalButton(
                    enabled = !isConvertingPhotos,
                    onClick = { photoPicker.launch(arrayOf("image/*")) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Default.PhotoLibrary, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isConvertingPhotos) "Creating..." else "Photos → PDF", maxLines = 1, softWrap = false)
                }
            }

            if (books.isNotEmpty()) {
                OutlinedTextField(
                    value = shelfSearch,
                    onValueChange = { shelfSearch = it },
                    placeholder = { Text("Search books...") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                )
            }

            if (filteredBooks.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        Icon(Icons.Default.MenuBook, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = if (books.isEmpty()) "No books yet" else "No matching books",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (books.isEmpty()) "Tap Open Book to add a PDF." else "Try a different search.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 92.dp, top = 4.dp)
                ) {
                    items(filteredBooks, key = { it.id }) { book ->
                        BookCard(
                            book = book,
                            onRead = { onOpenReader(book) },
                            onSplit = { onOpenSplitter(book) },
                            onRemove = { onRemoveBook(book) }
                        )
                    }
                }
            }
        }
    }

    pendingPhotoUris?.let { uris ->
        val defaultStamp = remember(uris) {
            "Photo_Notes_" + SimpleDateFormat("ddMMM_HHmm", Locale.US).format(Date())
        }
        var pdfName by remember(uris) { mutableStateOf(defaultStamp) }
        AlertDialog(
            onDismissRequest = { pendingPhotoUris = null },
            title = { Text("Save ${uris.size} Photo(s) as PDF") },
            text = {
                OutlinedTextField(
                    value = pdfName,
                    onValueChange = { pdfName = it },
                    label = { Text("PDF filename") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    val chosenName = pdfName.trim().ifBlank { defaultStamp }
                    pendingPhotoUris = null
                    onPickPhotosToPdf(uris, chosenName)
                }) { Text("Create PDF") }
            },
            dismissButton = {
                TextButton(onClick = { pendingPhotoUris = null }) { Text("Cancel") }
            }
        )
    }

    if (showCacheDialog) {
        AlertDialog(
            onDismissRequest = { showCacheDialog = false },
            title = { Text("Clear Temp Cache") },
            text = {
                Text(
                    "Temporary cache size: ${formatFileSize(cacheBytes)}.\nClearing cache removes leftover scratch files and never touches your PDFs, notes, or Downloads/PDF360 exports."
                )
            },
            confirmButton = {
                Button(onClick = {
                    val freed = StorageManager.clearAllScratchCache(context)
                    showCacheDialog = false
                    scope.launch {
                        snackbarHostState.showSnackbar("Cleared ${formatFileSize(freed)} of temp cache.")
                    }
                }) {
                    Text("Clear Now")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCacheDialog = false }) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
private fun BookCard(
    book: BookItem,
    onRead: () -> Unit,
    onSplit: () -> Unit,
    onRemove: () -> Unit
) {
    val progress = if (book.pageCount > 0) (book.lastReadPage + 1).toFloat() / book.pageCount.toFloat() else 0f

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = book.shortBookName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Remove", modifier = Modifier.size(18.dp))
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${book.pageCount} pages  •  ${formatFileSize(book.fileSizeBytes)}  •  p.${book.lastReadPage + 1}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = onRead,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Default.ChromeReaderMode, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Read / Edit", maxLines = 1, softWrap = false)
                }
                FilledTonalButton(
                    onClick = onSplit,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Default.ContentCut, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Split", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

package com.pdf360.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pdf360.app.model.AppThemeMode
import com.pdf360.app.model.BookItem
import com.pdf360.app.model.formatFileSize

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    books: List<BookItem>,
    themeMode: AppThemeMode,
    onThemeModeChange: (AppThemeMode) -> Unit,
    onPickPdf: (Uri) -> Unit,
    onOpenReader: (BookItem) -> Unit,
    onOpenSplitter: (BookItem) -> Unit,
    onRemoveBook: (BookItem) -> Unit,
    onOpenMultiBookMerge: () -> Unit,
    onPickPhotosToPdf: (List<Uri>) -> Unit,
    onOpenExports: () -> Unit
) {
    val pdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onPickPdf(uri)
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) onPickPhotosToPdf(uris)
    }

    var shelfSearch by remember { mutableStateOf("") }
    val filteredBooks = remember(books, shelfSearch) {
        if (shelfSearch.isBlank()) books
        else books.filter {
            it.shortBookName.contains(shelfSearch, ignoreCase = true) ||
                it.displayName.contains(shelfSearch, ignoreCase = true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("PDF360", fontWeight = FontWeight.Bold)
                        Text(
                            "120 Hz • 4–10 GB Ready • Complete Edition",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenExports) {
                        Icon(Icons.Default.FolderCopy, contentDescription = "Exports")
                    }
                    IconButton(onClick = {
                        val next = when (themeMode) {
                            AppThemeMode.AUTO -> AppThemeMode.DEEP_AMOLED
                            AppThemeMode.DEEP_AMOLED -> AppThemeMode.WARM_PAPER
                            AppThemeMode.WARM_PAPER -> AppThemeMode.AUTO
                        }
                        onThemeModeChange(next)
                    }) {
                        Icon(
                            imageVector = when (themeMode) {
                                AppThemeMode.DEEP_AMOLED -> Icons.Default.DarkMode
                                AppThemeMode.WARM_PAPER -> Icons.Default.LightMode
                                AppThemeMode.AUTO -> Icons.Default.BrightnessAuto
                            },
                            contentDescription = "Switch Theme"
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("Open Book") }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            // Theme quick strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = themeMode == mode,
                        onClick = { onThemeModeChange(mode) },
                        label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) }
                    )
                }
            }

            // Toolkit strip
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(onClick = onOpenMultiBookMerge, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.MergeType, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Merge Books")
                }
                FilledTonalButton(onClick = { photoPicker.launch(arrayOf("image/*")) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.PhotoLibrary, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Photos → PDF")
                }
            }

            // Bookshelf Search Bar
            if (books.isNotEmpty()) {
                OutlinedTextField(
                    value = shelfSearch,
                    onValueChange = { shelfSearch = it },
                    placeholder = { Text("Search your bookshelf...") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
                )
            }

            if (filteredBooks.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        Icon(Icons.Default.MenuBook, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(16.dp))
                        Text("Your PDF360 Bookshelf", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Open any massive textbook (even 4 GB – 10 GB / 10,000+ pages). PDF360 reads directly from phone storage with zero upload and zero subscription.",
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
                    Icon(Icons.Default.Close, contentDescription = "Remove from shelf", modifier = Modifier.size(18.dp))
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
                Button(onClick = onRead, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.ChromeReaderMode, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Read / Edit")
                }
                FilledTonalButton(onClick = onSplit, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.ContentCut, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Split Chapters")
                }
            }
        }
    }
}

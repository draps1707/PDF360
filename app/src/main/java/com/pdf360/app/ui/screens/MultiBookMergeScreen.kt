package com.pdf360.app.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.FilenameFormatter
import com.pdf360.app.engine.StorageManager
import com.pdf360.app.engine.StreamingSplitterEngine
import com.pdf360.app.engine.StreamingViewerEngine
import com.pdf360.app.model.BookItem
import com.pdf360.app.model.MultiBookMergeItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultiBookMergeScreen(
    books: List<BookItem>,
    store: BookIndexStore,
    onBack: () -> Unit,
    onMerged: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val engine = remember { StreamingSplitterEngine(context) }

    var outputName by remember { mutableStateOf("Merged_PDF") }
    val selectedItems = remember { mutableStateListOf<MultiBookMergeItem>() }
    var isMerging by remember { mutableStateOf(false) }
    var isAddingFiles by remember { mutableStateOf(false) }

    val multiPdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        isAddingFiles = true
        scope.launch {
            var addedCount = 0
            uris.forEach { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                val (displayName, sizeBytes, pageCount) = withContext(Dispatchers.IO) {
                    var name = "Document.pdf"
                    var size = 0L
                    runCatching {
                        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                            val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                            if (c.moveToFirst()) {
                                if (nIdx >= 0) name = c.getString(nIdx) ?: name
                                if (sIdx >= 0) size = c.getLong(sIdx)
                            }
                        }
                    }
                    val viewer = StreamingViewerEngine(context)
                    val pages = runCatching { viewer.open(uri) }.getOrDefault(0)
                    viewer.close()
                    Triple(name, size, pages)
                }
                val itemBook = BookItem(
                    uriString = uri.toString(),
                    displayName = displayName,
                    shortBookName = FilenameFormatter.suggestShortBookName(displayName),
                    fileSizeBytes = sizeBytes,
                    pageCount = pageCount
                )
                selectedItems.add(MultiBookMergeItem(book = itemBook))
                addedCount++
            }
            isAddingFiles = false
            if (addedCount > 0) {
                snackbarHostState.showSnackbar("Added $addedCount PDF(s)")
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Merge PDFs", fontWeight = FontWeight.SemiBold) }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 6.dp) {
                Button(
                    enabled = !isMerging && !isAddingFiles && selectedItems.size >= 2,
                    onClick = {
                        // Verify all selected PDFs are readable before starting
                        val unreadable = selectedItems.firstOrNull { !StorageManager.canReadUri(context, Uri.parse(it.book.uriString)) }
                        if (unreadable != null) {
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    "Access expired for \"${unreadable.book.shortBookName}\". Remove it and pick it from Phone."
                                )
                            }
                            return@Button
                        }

                        isMerging = true
                        scope.launch {
                            runCatching {
                                val exported = engine.mergeMultipleBooks(selectedItems.toList(), outputName)
                                store.recordExport(exported)
                                exported
                            }.onSuccess {
                                isMerging = false
                                onMerged()
                            }.onFailure { err ->
                                isMerging = false
                                snackbarHostState.showSnackbar(err.message ?: "Could not merge these PDFs.")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(16.dp)
                ) {
                    Text(
                        text = when {
                            isMerging -> "Merging PDFs..."
                            selectedItems.size < 2 -> "Add at least 2 PDFs"
                            else -> "Merge ${selectedItems.size} PDFs"
                        },
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            if (isMerging || isAddingFiles) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
            }

            OutlinedTextField(
                value = outputName,
                onValueChange = { outputName = it },
                label = { Text("Output filename") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(10.dp))

            FilledTonalButton(
                enabled = !isMerging && !isAddingFiles,
                onClick = { multiPdfPicker.launch(arrayOf("application/pdf")) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.NoteAdd, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Add PDFs from Phone", maxLines = 1, softWrap = false)
            }

            Spacer(Modifier.height(10.dp))

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                if (selectedItems.isNotEmpty()) {
                    item {
                        Text(
                            "Selected PDFs (${selectedItems.size}):",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    itemsIndexed(selectedItems, key = { _, it -> it.id }) { idx, item ->
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "${idx + 1}. ${item.book.shortBookName}",
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        enabled = idx > 0,
                                        onClick = {
                                            val moved = selectedItems.removeAt(idx)
                                            selectedItems.add(idx - 1, moved)
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move up", modifier = Modifier.size(20.dp))
                                    }
                                    IconButton(
                                        enabled = idx < selectedItems.lastIndex,
                                        onClick = {
                                            val moved = selectedItems.removeAt(idx)
                                            selectedItems.add(idx + 1, moved)
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move down", modifier = Modifier.size(20.dp))
                                    }
                                    IconButton(
                                        onClick = { selectedItems.removeAt(idx) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Remove", modifier = Modifier.size(18.dp))
                                    }
                                }
                                OutlinedTextField(
                                    value = item.pageRangeText,
                                    onValueChange = { txt -> selectedItems[idx] = item.copy(pageRangeText = txt) },
                                    label = { Text("Pages (blank = all ${item.book.pageCount}p, e.g. 1-5)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                if (books.isNotEmpty()) {
                    item {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Or add from your shelf:",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    itemsIndexed(books, key = { _, b -> "avail_${b.id}" }) { _, book ->
                        OutlinedCard(
                            onClick = { selectedItems.add(MultiBookMergeItem(book = book)) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.AddCircleOutline, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    "${book.shortBookName} (${book.pageCount}p)",
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

package com.pdf360.app.ui.screens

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
import androidx.compose.ui.unit.dp
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.StreamingSplitterEngine
import com.pdf360.app.model.BookItem
import com.pdf360.app.model.MultiBookMergeItem
import kotlinx.coroutines.launch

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
    val engine = remember { StreamingSplitterEngine(context) }

    var packName by remember { mutableStateOf("Combined Study Pack") }
    val selectedItems = remember { mutableStateListOf<MultiBookMergeItem>() }
    var isMerging by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Multi-Book Study Pack", fontWeight = FontWeight.SemiBold) }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 6.dp) {
                Button(
                    enabled = !isMerging && selectedItems.size >= 2,
                    onClick = {
                        isMerging = true
                        scope.launch {
                            val exported = engine.mergeMultipleBooks(selectedItems.toList(), packName)
                            store.recordExport(exported)
                            isMerging = false
                            onMerged()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(16.dp)
                ) {
                    Text(
                        if (isMerging) "Merging Study Pack..."
                        else if (selectedItems.size < 2) "Add at least 2 Books"
                        else "Merge ${selectedItems.size} Books into 1 PDF"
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
            OutlinedTextField(
                value = packName,
                onValueChange = { packName = it },
                label = { Text("Study Pack Filename") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            Text("Tap books below to add to your pack (optional page ranges):", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(8.dp))

            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                itemsIndexed(selectedItems, key = { _, it -> it.id }) { idx, item ->
                    Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${idx + 1}. ${item.book.shortBookName}", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                IconButton(onClick = { selectedItems.removeAt(idx) }) {
                                    Icon(Icons.Default.Close, contentDescription = "Remove")
                                }
                            }
                            OutlinedTextField(
                                value = item.pageRangeText,
                                onValueChange = { txt -> selectedItems[idx] = item.copy(pageRangeText = txt) },
                                label = { Text("Pages (blank = all ${item.book.pageCount}p, or e.g. 120-150)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                item {
                    Spacer(Modifier.height(6.dp))
                    Text("Available Books on Your Shelf:", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }

                itemsIndexed(books, key = { _, b -> "avail_${b.id}" }) { _, book ->
                    OutlinedCard(
                        onClick = { selectedItems.add(MultiBookMergeItem(book = book)) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.AddCircleOutline, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(10.dp))
                            Text("${book.shortBookName} (${book.pageCount}p)", modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

package com.pdf360.app.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.PdfUtilityEngine
import com.pdf360.app.model.ExportedFileItem
import com.pdf360.app.model.formatFileSize
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportQueueScreen(
    store: BookIndexStore,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val utilityEngine = remember { PdfUtilityEngine(context) }

    var exports by remember { mutableStateOf(store.loadExports()) }
    var isWorking by remember { mutableStateOf(false) }
    var lockTarget by remember { mutableStateOf<ExportedFileItem?>(null) }

    fun sharePdf(item: ExportedFileItem) {
        val file = File(item.filePath)
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Share ${item.fileName}"))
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
                title = { Text("Exported PDFs & Tools", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = { exports = store.loadExports() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (isWorking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (exports.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "No exported PDFs yet. Split chapters, merge books, or scan photos and they will appear here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp)
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 12.dp)
                ) {
                    items(exports, key = { it.id }) { item ->
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text(
                                    text = item.fileName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = "${item.pageRangeLabel}  •  ${formatFileSize(item.sizeBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(
                                        onClick = { sharePdf(item) },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Share")
                                    }
                                    OutlinedButton(
                                        enabled = !isWorking,
                                        onClick = {
                                            isWorking = true
                                            scope.launch {
                                                val compressed = utilityEngine.compressPdfFile(File(item.filePath))
                                                store.recordExport(compressed)
                                                exports = store.loadExports()
                                                isWorking = false
                                                snackbarHostState.showSnackbar("Compressed: ${formatFileSize(compressed.sizeBytes)}")
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.Compress, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Shrink")
                                    }
                                    OutlinedButton(
                                        enabled = !isWorking,
                                        onClick = { lockTarget = item },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.Lock, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Lock")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    lockTarget?.let { target ->
        var pwd by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { lockTarget = null },
            title = { Text("Lock PDF with Password") },
            text = {
                OutlinedTextField(
                    value = pwd,
                    onValueChange = { pwd = it },
                    label = { Text("Enter password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
            },
            confirmButton = {
                Button(
                    enabled = pwd.isNotEmpty() && !isWorking,
                    onClick = {
                        isWorking = true
                        val file = File(target.filePath)
                        lockTarget = null
                        scope.launch {
                            val locked = utilityEngine.lockPdfWithPassword(file, pwd)
                            store.recordExport(locked)
                            exports = store.loadExports()
                            isWorking = false
                            snackbarHostState.showSnackbar("Locked PDF saved: ${locked.fileName}")
                        }
                    }
                ) { Text("Lock PDF") }
            },
            dismissButton = {
                TextButton(onClick = { lockTarget = null }) { Text("Cancel") }
            }
        )
    }
}

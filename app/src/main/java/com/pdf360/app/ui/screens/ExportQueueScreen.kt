package com.pdf360.app.ui.screens

import android.content.Intent
import android.net.Uri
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
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.PdfUtilityEngine
import com.pdf360.app.engine.StorageManager
import com.pdf360.app.model.ExportedFileItem
import com.pdf360.app.model.formatFileSize
import com.pdf360.app.worker.BackgroundSplitWorker
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportQueueScreen(
    store: BookIndexStore,
    onBack: () -> Unit,
    onOpenInReader: (Uri) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val utilityEngine = remember { PdfUtilityEngine(context) }

    val workInfos by remember(context) {
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(BackgroundSplitWorker.UNIQUE_WORK_NAME)
    }.collectAsState(initial = emptyList())
    val activeWork = workInfos.firstOrNull()

    var exports by remember { mutableStateOf(store.loadExports()) }
    var isWorking by remember { mutableStateOf(false) }
    var lockTarget by remember { mutableStateOf<ExportedFileItem?>(null) }
    var deleteTarget by remember { mutableStateOf<ExportedFileItem?>(null) }

    LaunchedEffect(activeWork?.state) {
        if (activeWork?.state == WorkInfo.State.SUCCEEDED) {
            exports = store.loadExports()
        }
    }

    fun sharePdf(item: ExportedFileItem) {
        val uri = StorageManager.resolveExportUri(context, item) ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Share ${item.fileName}"))
    }

    fun openPdfInApp(item: ExportedFileItem) {
        val uri = StorageManager.resolveExportUri(context, item) ?: return
        onOpenInReader(uri)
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
                title = { Text("Exports", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = { exports = store.loadExports() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (activeWork != null && (activeWork.state == WorkInfo.State.RUNNING || activeWork.state == WorkInfo.State.ENQUEUED || activeWork.state == WorkInfo.State.FAILED)) {
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    SplitStatusBanner(
                        workInfo = activeWork,
                        onCancel = {
                            WorkManager.getInstance(context).cancelUniqueWork(BackgroundSplitWorker.UNIQUE_WORK_NAME)
                        },
                        onOpenExports = { exports = store.loadExports() }
                    )
                }
            }
            if (isWorking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (exports.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "No exported PDFs yet.\nSaved files appear here and in Downloads/PDF360.",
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
                                Row(verticalAlignment = Alignment.Top) {
                                    Column(modifier = Modifier.weight(1f)) {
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
                                        Text(
                                            text = item.displayFolder,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    IconButton(
                                        onClick = { deleteTarget = item },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.DeleteOutline,
                                            contentDescription = "Delete",
                                            modifier = Modifier.size(18.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(
                                        onClick = { openPdfInApp(item) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.ChromeReaderMode, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Open", maxLines = 1, softWrap = false)
                                    }
                                    FilledTonalButton(
                                        onClick = { sharePdf(item) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Share", maxLines = 1, softWrap = false)
                                    }
                                    OutlinedButton(
                                        enabled = !isWorking,
                                        onClick = {
                                            isWorking = true
                                            scope.launch {
                                                runCatching {
                                                    val compressed = utilityEngine.compressPdfFile(item)
                                                    store.recordExport(compressed)
                                                    exports = store.loadExports()
                                                    snackbarHostState.showSnackbar("Compressed: ${formatFileSize(compressed.sizeBytes)}")
                                                }.onFailure {
                                                    snackbarHostState.showSnackbar(it.message ?: "Compress failed")
                                                }
                                                isWorking = false
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("Shrink", maxLines = 1, softWrap = false)
                                    }
                                    OutlinedButton(
                                        enabled = !isWorking,
                                        onClick = { lockTarget = item },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("Lock", maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete Exported PDF?") },
            text = { Text("This will delete \"${target.fileName}\" from ${target.displayFolder}.") },
            confirmButton = {
                Button(onClick = {
                    StorageManager.deleteExport(context, target)
                    store.removeExport(target.id)
                    exports = store.loadExports()
                    deleteTarget = null
                    scope.launch { snackbarHostState.showSnackbar("Deleted ${target.fileName}") }
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            }
        )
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
                        lockTarget = null
                        scope.launch {
                            runCatching {
                                val locked = utilityEngine.lockPdfWithPassword(target, pwd)
                                store.recordExport(locked)
                                exports = store.loadExports()
                                snackbarHostState.showSnackbar("Locked PDF saved to Downloads/PDF360")
                            }.onFailure {
                                snackbarHostState.showSnackbar(it.message ?: "Lock failed")
                            }
                            isWorking = false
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

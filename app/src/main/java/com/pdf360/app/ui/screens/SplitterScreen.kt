package com.pdf360.app.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.FilenameFormatter
import com.pdf360.app.engine.StreamingSplitterEngine
import com.pdf360.app.engine.StreamingViewerEngine
import com.pdf360.app.model.*
import com.pdf360.app.worker.BackgroundSplitWorker
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitterScreen(
    book: BookItem,
    store: BookIndexStore,
    onBack: () -> Unit,
    onOpenReaderAtPage: (Int) -> Unit,
    onOpenExports: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val splitterEngine = remember { StreamingSplitterEngine(context) }
    val previewViewer = remember(book.uriString) { StreamingViewerEngine(context) }

    var allChapters by remember { mutableStateOf<List<ChapterNode>>(emptyList()) }
    var isScanning by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedDepth by remember { mutableStateOf(SplitDepthLevel.CHAPTERS) }
    val selectedIds = remember { mutableStateMapOf<String, Boolean>() }

    // Naming configuration (Exact format: Chapter Name - Book Name - Page Range.pdf)
    var shortBookName by remember { mutableStateOf(book.shortBookName) }
    var usePrintedPages by remember { mutableStateOf(false) }
    var printedOffset by remember { mutableIntStateOf(book.printedPageOffset) }
    var includeOrderPrefix by remember { mutableStateOf(false) }
    var showNamingSheet by remember { mutableStateOf(false) }

    // 1-Second Start & End Page Peek modal
    var peekChapter by remember { mutableStateOf<ChapterNode?>(null) }

    val namingConfig = SplitNamingConfig(
        shortBookName = shortBookName,
        usePrintedPageNumbers = usePrintedPages,
        printedPageOffset = printedOffset,
        includeOrderPrefix = includeOrderPrefix
    )

    LaunchedEffect(book.uriString) {
        isScanning = true
        runCatching { previewViewer.open(Uri.parse(book.uriString)) }
        val cached = store.loadCachedOutline(book.id)
        allChapters = if (!cached.isNullOrEmpty()) {
            cached
        } else {
            val fresh = runCatching {
                splitterEngine.readOutline(Uri.parse(book.uriString), book.pageCount)
            }.getOrDefault(emptyList())
            if (fresh.isNotEmpty()) store.saveCachedOutline(book.id, fresh)
            fresh
        }
        isScanning = false
    }

    DisposableEffect(book.uriString) {
        onDispose { previewViewer.close() }
    }

    val filteredChapters = remember(allChapters, selectedDepth, searchQuery) {
        val byDepth = allChapters.filter { it.depth == selectedDepth.depthIndex }
            .ifEmpty { allChapters }
        if (searchQuery.isBlank()) byDepth
        else byDepth.filter { it.title.contains(searchQuery, ignoreCase = true) }
    }

    val checkedChapters = remember(allChapters, selectedIds.toMap()) {
        allChapters.filter { selectedIds[it.id] == true }
    }

    val previewSampleChapter = checkedChapters.firstOrNull() ?: filteredChapters.firstOrNull()

    fun enqueueBackgroundSplit(targets: List<ChapterNode>, mergeSingle: Boolean) {
        if (targets.isEmpty()) return
        val arr = JSONArray()
        targets.forEach { ch ->
            arr.put(JSONObject().apply {
                put("id", ch.id)
                put("title", ch.title)
                put("startPage", ch.startPage)
                put("endPage", ch.endPage)
                put("depth", ch.depth)
                put("orderIndex", ch.orderIndex)
            })
        }
        val req = OneTimeWorkRequestBuilder<BackgroundSplitWorker>()
            .setInputData(
                workDataOf(
                    BackgroundSplitWorker.KEY_URI to book.uriString,
                    BackgroundSplitWorker.KEY_CHAPTERS_JSON to arr.toString(),
                    BackgroundSplitWorker.KEY_SHORT_BOOK_NAME to shortBookName,
                    BackgroundSplitWorker.KEY_USE_PRINTED_PAGES to usePrintedPages,
                    BackgroundSplitWorker.KEY_PRINTED_OFFSET to printedOffset,
                    BackgroundSplitWorker.KEY_INCLUDE_ORDER_PREFIX to includeOrderPrefix,
                    BackgroundSplitWorker.KEY_MERGE_SINGLE to mergeSingle
                )
            )
            .build()
        WorkManager.getInstance(context).enqueue(req)
        scope.launch {
            val label = if (mergeSingle) "Study Pack" else "${targets.size} chapter(s)"
            snackbarHostState.showSnackbar("Splitting $label in background… Check Exports!")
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
                title = { Text("Chapter Splitter", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = { showNamingSheet = true }) {
                        Icon(Icons.Default.Tune, contentDescription = "Naming Options")
                    }
                    IconButton(onClick = onOpenExports) {
                        Icon(Icons.Default.FolderCopy, contentDescription = "Exports")
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 6.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (checkedChapters.size >= 2) {
                        OutlinedButton(
                            onClick = { enqueueBackgroundSplit(checkedChapters, mergeSingle = true) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Merge Pack")
                        }
                    } else {
                        OutlinedButton(
                            onClick = { enqueueBackgroundSplit(filteredChapters, mergeSingle = false) },
                            enabled = filteredChapters.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Split All (${filteredChapters.size})")
                        }
                    }

                    Button(
                        onClick = { enqueueBackgroundSplit(checkedChapters, mergeSingle = false) },
                        enabled = checkedChapters.isNotEmpty(),
                        modifier = Modifier.weight(1.3f)
                    ) {
                        Text(
                            if (checkedChapters.isEmpty()) "Select Chapters"
                            else "Extract ${checkedChapters.size} Chapter${if (checkedChapters.size > 1) "s" else ""}"
                        )
                    }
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
            // Search Chapters bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search Chapters") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(10.dp))

            // Parts / Chapters / Subtopics depth toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SplitDepthLevel.entries.forEach { level ->
                    FilterChip(
                        selected = selectedDepth == level,
                        onClick = { selectedDepth = level },
                        label = { Text(level.label) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Live filename preview pill (matches our visual mockup!)
            if (previewSampleChapter != null) {
                val previewFileName = FilenameFormatter.buildFileName(previewSampleChapter, namingConfig)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.secondary, RoundedCornerShape(16.dp))
                        .clickable { showNamingSheet = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Description,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = previewFileName,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Edit Naming",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            if (isScanning) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(10.dp))
                        Text("Reading book chapter map...")
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(filteredChapters, key = { it.id }) { chapter ->
                        val checked = selectedIds[chapter.id] == true
                        ChapterRowCard(
                            chapter = chapter,
                            checked = checked,
                            onToggle = { selectedIds[chapter.id] = !checked },
                            onPeek = { peekChapter = chapter }
                        )
                    }
                }
            }
        }
    }

    // 1-Second Start & End Page Peek Dialog
    peekChapter?.let { ch ->
        StartEndPeekDialog(
            chapter = ch,
            viewer = previewViewer,
            onDismiss = { peekChapter = null },
            onJumpToReader = {
                peekChapter = null
                onOpenReaderAtPage((ch.startPage - 1).coerceAtLeast(0))
            }
        )
    }

    // Naming & Page Offset Dialog
    if (showNamingSheet) {
        var tempShortName by remember { mutableStateOf(shortBookName) }
        var tempOffset by remember { mutableStateOf(printedOffset.toString()) }
        AlertDialog(
            onDismissRequest = { showNamingSheet = false },
            title = { Text("Filename & Page Numbering") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = tempShortName,
                        onValueChange = { tempShortName = it },
                        label = { Text("Short Book Name") },
                        singleLine = true
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = usePrintedPages, onCheckedChange = { usePrintedPages = it })
                        Text("Use printed book page numbers")
                    }
                    if (usePrintedPages) {
                        OutlinedTextField(
                            value = tempOffset,
                            onValueChange = { tempOffset = it.filter { c -> c.isDigit() || c == '-' } },
                            label = { Text("Page Offset (PDF page - Printed page)") },
                            singleLine = true
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = includeOrderPrefix, onCheckedChange = { includeOrderPrefix = it })
                        Text("Add chapter order number at start")
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    shortBookName = tempShortName.trim().ifBlank { book.shortBookName }
                    printedOffset = tempOffset.toIntOrNull() ?: 0
                    store.saveBook(book.copy(shortBookName = shortBookName, printedPageOffset = printedOffset))
                    showNamingSheet = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showNamingSheet = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ChapterRowCard(
    chapter: ChapterNode,
    checked: Boolean,
    onToggle: () -> Unit,
    onPeek: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = checked, onCheckedChange = { onToggle() })
            Spacer(Modifier.width(6.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = chapter.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "p${chapter.startPage}-${chapter.endPage}  (${chapter.pageSpan} pages)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FilledTonalIconButton(onClick = onPeek) {
                Icon(Icons.Default.Visibility, contentDescription = "Peek First & Last Page")
            }
        }
    }
}

@Composable
private fun StartEndPeekDialog(
    chapter: ChapterNode,
    viewer: StreamingViewerEngine,
    onDismiss: () -> Unit,
    onJumpToReader: () -> Unit
) {
    var startBmp by remember(chapter.id) { mutableStateOf<Bitmap?>(null) }
    var endBmp by remember(chapter.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(chapter.id) {
        startBmp = viewer.renderThumbnail(chapter.startPage - 1, widthPx = 360)
        endBmp = viewer.renderThumbnail(chapter.endPage - 1, widthPx = 360)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(chapter.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        text = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    Text("Start • p${chapter.startPage}", style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(6.dp))
                    startBmp?.let {
                        Image(
                            bitmap = it.asImageBitmap(),
                            contentDescription = "First page",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.height(190.dp)
                        )
                    } ?: CircularProgressIndicator(Modifier.size(28.dp))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    Text("End • p${chapter.endPage}", style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(6.dp))
                    endBmp?.let {
                        Image(
                            bitmap = it.asImageBitmap(),
                            contentDescription = "Last page",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.height(190.dp)
                        )
                    } ?: CircularProgressIndicator(Modifier.size(28.dp))
                }
            }
        },
        confirmButton = {
            Button(onClick = onJumpToReader) { Text("Open in Reader") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

package com.pdf360.app.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.pdf360.app.engine.*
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
    val aiBrain = remember { SmallAiBrainEngine(context) }

    var activeSplitMode by remember { mutableStateOf(SplitMode.BOOKMARKS) }

    // Mode 1 (Bookmarks + Small AI) state
    var allChapters by remember { mutableStateOf<List<ChapterNode>>(emptyList()) }
    var isScanning by remember { mutableStateOf(true) }
    var isAiBusy by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedDepth by remember { mutableStateOf(SplitDepthLevel.CHAPTERS) }
    val selectedIds = remember { mutableStateMapOf<String, Boolean>() }
    val verifications = remember { mutableStateMapOf<String, ChapterVerificationResult>() }

    // Modes 2–5 state
    var customRangesText by remember { mutableStateOf("1-25, 26-50") }
    var everyXPagesText by remember { mutableStateOf("50") }
    var maxMbTarget by remember { mutableIntStateOf(25) }
    var scissorsStartPage by remember { mutableIntStateOf(1) }
    val cutAfterPages = remember { mutableStateListOf<Int>() }

    // Naming configuration (Exact format: Chapter Name - Book Name - Page Range.pdf)
    var shortBookName by remember { mutableStateOf(book.shortBookName) }
    var usePrintedPages by remember { mutableStateOf(false) }
    var printedOffset by remember { mutableIntStateOf(book.printedPageOffset) }
    var includeOrderPrefix by remember { mutableStateOf(false) }
    var showNamingSheet by remember { mutableStateOf(false) }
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

    // Phase 5: Meaning-Based / Concept + Typo-Tolerant Search!
    val filteredChapters = remember(allChapters, selectedDepth, searchQuery) {
        val byDepth = allChapters.filter { it.depth == selectedDepth.depthIndex }.ifEmpty { allChapters }
        SmallAiBrainEngine.semanticFilterChapters(byDepth, searchQuery)
    }

    val checkedChapters by remember(allChapters) {
        derivedStateOf { allChapters.filter { selectedIds[it.id] == true } }
    }

    val customRangeNodes = remember(customRangesText, book.pageCount) {
        StreamingSplitterEngine.parsePageRanges(customRangesText, book.pageCount)
            .mapIndexed { idx, (s, e) ->
                ChapterNode(title = "Section ${idx + 1}", startPage = s, endPage = e, depth = 1, orderIndex = idx + 1)
            }
    }

    val everyXNodes = remember(everyXPagesText, book.pageCount) {
        val step = (everyXPagesText.toIntOrNull() ?: 50).coerceAtLeast(1)
        StreamingSplitterEngine.buildEveryXNodes(step, book.pageCount)
    }

    val maxMbNodes = remember(maxMbTarget, book.fileSizeBytes, book.pageCount) {
        StreamingSplitterEngine.buildMaxMbNodes(maxMbTarget, book.fileSizeBytes, book.pageCount)
    }

    val visualScissorsNodes by remember(book.pageCount) {
        derivedStateOf {
            val sortedCuts = cutAfterPages.distinct().filter { it in 1 until book.pageCount }.sorted()
            if (sortedCuts.isEmpty()) emptyList()
            else {
                val out = mutableListOf<ChapterNode>()
                var start = 1
                sortedCuts.forEachIndexed { i, cutAt ->
                    out.add(ChapterNode(title = "Cut ${i + 1}", startPage = start, endPage = cutAt, depth = 1, orderIndex = i + 1))
                    start = cutAt + 1
                }
                if (start <= book.pageCount) {
                    out.add(ChapterNode(title = "Cut ${out.size + 1}", startPage = start, endPage = book.pageCount, depth = 1, orderIndex = out.size + 1))
                }
                out
            }
        }
    }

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
            val label = if (mergeSingle) "Study Pack" else "${targets.size} file(s)"
            snackbarHostState.showSnackbar("Splitting $label in background… Check Exports!")
        }
    }

    val previewSampleChapter = when (activeSplitMode) {
        SplitMode.BOOKMARKS -> checkedChapters.firstOrNull() ?: filteredChapters.firstOrNull()
        SplitMode.CUSTOM_RANGES -> customRangeNodes.firstOrNull()
        SplitMode.EVERY_X_PAGES -> everyXNodes.firstOrNull()
        SplitMode.MAX_MB -> maxMbNodes.firstOrNull()
        SplitMode.VISUAL_SCISSORS -> visualScissorsNodes.firstOrNull()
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
                title = { Text("Master Splitter • AI", fontWeight = FontWeight.SemiBold) },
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
                    when (activeSplitMode) {
                        SplitMode.BOOKMARKS -> {
                            if (checkedChapters.size >= 2) {
                                OutlinedButton(
                                    onClick = { enqueueBackgroundSplit(checkedChapters, mergeSingle = true) },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Merge Pack") }
                            } else {
                                OutlinedButton(
                                    onClick = { enqueueBackgroundSplit(filteredChapters, mergeSingle = false) },
                                    enabled = filteredChapters.isNotEmpty(),
                                    modifier = Modifier.weight(1f)
                                ) { Text("Split All (${filteredChapters.size})") }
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

                        SplitMode.CUSTOM_RANGES -> {
                            Button(
                                enabled = customRangeNodes.isNotEmpty(),
                                onClick = { enqueueBackgroundSplit(customRangeNodes, mergeSingle = false) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Split ${customRangeNodes.size} Custom Range(s)") }
                        }

                        SplitMode.EVERY_X_PAGES -> {
                            Button(
                                enabled = everyXNodes.isNotEmpty(),
                                onClick = { enqueueBackgroundSplit(everyXNodes, mergeSingle = false) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Split Into ${everyXNodes.size} Files") }
                        }

                        SplitMode.MAX_MB -> {
                            Button(
                                enabled = maxMbNodes.isNotEmpty(),
                                onClick = { enqueueBackgroundSplit(maxMbNodes, mergeSingle = false) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Split Under ${maxMbTarget} MB (${maxMbNodes.size} Files)") }
                        }

                        SplitMode.VISUAL_SCISSORS -> {
                            Button(
                                enabled = visualScissorsNodes.isNotEmpty(),
                                onClick = { enqueueBackgroundSplit(visualScissorsNodes, mergeSingle = false) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    if (visualScissorsNodes.isEmpty()) "Tap Scissors Between Pages"
                                    else "Split Into ${visualScissorsNodes.size} Cut Parts"
                                )
                            }
                        }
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
            // 5-Mode Selector Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SplitMode.entries.forEach { mode ->
                    FilterChip(
                        selected = activeSplitMode == mode,
                        onClick = { activeSplitMode = mode },
                        label = { Text(mode.label) }
                    )
                }
            }

            // Live filename preview pill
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
                        Icon(Icons.Default.Description, null, tint = MaterialTheme.colorScheme.secondary)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = previewFileName,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(Icons.Default.Edit, contentDescription = "Edit Naming", modifier = Modifier.size(16.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            when (activeSplitMode) {
                SplitMode.BOOKMARKS -> {
                    // Concept-Aware Search bar
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Smart Search (e.g. high blood pressure, heart attack)") },
                        leadingIcon = { Icon(Icons.Default.AutoAwesome, null) },
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))

                    // Phase 5: Small AI Assistant Bar (100% Offline)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AssistChip(
                            enabled = !isAiBusy,
                            onClick = {
                                isAiBusy = true
                                scope.launch {
                                    val res = aiBrain.scanPrintedTableOfContents(Uri.parse(book.uriString), book.pageCount)
                                    if (res.chapters.isNotEmpty()) {
                                        allChapters = res.chapters
                                        printedOffset = res.detectedOffset
                                        usePrintedPages = res.detectedOffset != 0
                                        store.saveCachedOutline(book.id, res.chapters)
                                        store.saveBook(book.copy(printedPageOffset = res.detectedOffset))
                                    }
                                    isAiBusy = false
                                    snackbarHostState.showSnackbar(res.summary)
                                }
                            },
                            label = { Text("AI Scan TOC") },
                            leadingIcon = { Icon(Icons.Default.DocumentScanner, null, Modifier.size(16.dp)) }
                        )
                        AssistChip(
                            enabled = !isAiBusy && filteredChapters.isNotEmpty(),
                            onClick = {
                                isAiBusy = true
                                scope.launch {
                                    val targets = checkedChapters.ifEmpty { filteredChapters.take(25) }
                                    val verified = aiBrain.verifyChaptersBeforeSplit(Uri.parse(book.uriString), targets)
                                    verified.forEach { (k, v) -> verifications[k] = v }
                                    val okCount = verified.values.count { it.status == VerificationStatus.VERIFIED }
                                    val fixCount = verified.values.count { it.status == VerificationStatus.SUGGESTED_FIX }
                                    isAiBusy = false
                                    snackbarHostState.showSnackbar("AI Check: $okCount verified, $fixCount quick fix(es) suggested.")
                                }
                            },
                            label = { Text("AI Verify Pages") },
                            leadingIcon = { Icon(Icons.Default.Verified, null, Modifier.size(16.dp)) }
                        )
                        AssistChip(
                            enabled = !isAiBusy && allChapters.isNotEmpty(),
                            onClick = {
                                val cleaned = allChapters.map { it.copy(title = SmallAiBrainEngine.cleanChapterTitle(it.title)) }
                                allChapters = cleaned
                                store.saveCachedOutline(book.id, cleaned)
                                scope.launch { snackbarHostState.showSnackbar("Cleaned ${cleaned.size} chapter filenames!") }
                            },
                            label = { Text("AI Clean Names") },
                            leadingIcon = { Icon(Icons.Default.CleaningServices, null, Modifier.size(16.dp)) }
                        )
                    }

                    if (isAiBusy) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    }

                    Spacer(Modifier.height(6.dp))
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
                    Spacer(Modifier.height(8.dp))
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
                                val verify = verifications[chapter.id]
                                ChapterRowCard(
                                    chapter = chapter,
                                    checked = checked,
                                    verification = verify,
                                    onToggle = { selectedIds[chapter.id] = !checked },
                                    onPeek = { peekChapter = chapter },
                                    onApplyAiFix = { newStart ->
                                        val updated = allChapters.map {
                                            if (it.id == chapter.id) it.copy(startPage = newStart, endPage = maxOf(newStart, it.endPage))
                                            else it
                                        }
                                        allChapters = updated
                                        store.saveCachedOutline(book.id, updated)
                                        verifications[chapter.id] = ChapterVerificationResult(
                                            chapter.id,
                                            VerificationStatus.VERIFIED,
                                            note = "Fixed to p.$newStart"
                                        )
                                    }
                                )
                            }
                        }
                    }
                }

                SplitMode.CUSTOM_RANGES -> {
                    Text("Enter comma-separated page ranges (1 – ${book.pageCount}):", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customRangesText,
                        onValueChange = { customRangesText = it },
                        label = { Text("Example: 1-15, 42-60, 120-135") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(12.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(customRangeNodes, key = { it.id }) { node ->
                            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(FilenameFormatter.buildFileName(node, namingConfig), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                            }
                        }
                    }
                }

                SplitMode.EVERY_X_PAGES -> {
                    Text("Split this ${book.pageCount}-page book into equal chunks:", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = everyXPagesText,
                        onValueChange = { everyXPagesText = it.filter { c -> c.isDigit() } },
                        label = { Text("Pages per output PDF") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Result: ${everyXNodes.size} clean PDF files (e.g. ${everyXNodes.firstOrNull()?.let { "p${it.startPage}-${it.endPage}" } ?: ""}).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                SplitMode.MAX_MB -> {
                    Text("Keep every output file under your size limit (great for WhatsApp / Email):", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(15, 25, 64, 100).forEach { mb ->
                            FilterChip(selected = maxMbTarget == mb, onClick = { maxMbTarget = mb }, label = { Text("$mb MB") })
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Book size: ${formatFileSize(book.fileSizeBytes)} (${book.pageCount} pages)\nEstimated split: ${maxMbNodes.size} files, each safely under ~$maxMbTarget MB.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                SplitMode.VISUAL_SCISSORS -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Tap Scissors to cut after a page:", style = MaterialTheme.typography.labelLarge)
                        Row {
                            TextButton(enabled = scissorsStartPage > 1, onClick = { scissorsStartPage = (scissorsStartPage - 20).coerceAtLeast(1) }) { Text("Prev 20") }
                            TextButton(enabled = scissorsStartPage + 20 <= book.pageCount, onClick = { scissorsStartPage = (scissorsStartPage + 20).coerceAtMost(book.pageCount) }) { Text("Next 20") }
                        }
                    }
                    val pageRange = scissorsStartPage..(scissorsStartPage + 19).coerceAtMost(book.pageCount)
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(pageRange.toList(), key = { it }) { page1 ->
                            val isCut = cutAfterPages.contains(page1)
                            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Page $page1", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    FilterChip(
                                        selected = isCut,
                                        onClick = { if (isCut) cutAfterPages.remove(page1) else cutAfterPages.add(page1) },
                                        label = { Text(if (isCut) "Cut Here" else "Cut After p.$page1") },
                                        leadingIcon = { Icon(Icons.Default.ContentCut, null, Modifier.size(16.dp)) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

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
    verification: ChapterVerificationResult?,
    onToggle: () -> Unit,
    onPeek: () -> Unit,
    onApplyAiFix: (Int) -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth().clickable { onToggle() }
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = checked, onCheckedChange = { onToggle() })
                Spacer(Modifier.width(6.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(chapter.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(2.dp))
                    Text("p${chapter.startPage}-${chapter.endPage}  (${chapter.pageSpan} pages)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FilledTonalIconButton(onClick = onPeek) {
                    Icon(Icons.Default.Visibility, contentDescription = "Peek First & Last Page")
                }
            }

            if (verification != null && verification.status != VerificationStatus.UNCHECKED) {
                Spacer(Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp)
                ) {
                    val badgeColor = when (verification.status) {
                        VerificationStatus.VERIFIED -> Color(0xFF4CAF50)
                        VerificationStatus.SUGGESTED_FIX -> Color(0xFFFFB300)
                        VerificationStatus.WARNING -> Color(0xFFFF7043)
                        VerificationStatus.UNCHECKED -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        text = verification.note,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (verification.status == VerificationStatus.SUGGESTED_FIX && verification.suggestedStartPage != null) {
                        TextButton(onClick = { onApplyAiFix(verification.suggestedStartPage) }) {
                            Text("1-Tap Fix → p.${verification.suggestedStartPage}")
                        }
                    }
                }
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
        title = { Text(chapter.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    Text("Start • p${chapter.startPage}", style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(6.dp))
                    startBmp?.let {
                        Image(bitmap = it.asImageBitmap(), contentDescription = "First page", contentScale = ContentScale.Fit, modifier = Modifier.height(190.dp))
                    } ?: CircularProgressIndicator(Modifier.size(28.dp))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    Text("End • p${chapter.endPage}", style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(6.dp))
                    endBmp?.let {
                        Image(bitmap = it.asImageBitmap(), contentDescription = "Last page", contentScale = ContentScale.Fit, modifier = Modifier.height(190.dp))
                    } ?: CircularProgressIndicator(Modifier.size(28.dp))
                }
            }
        },
        confirmButton = { Button(onClick = onJumpToReader) { Text("Open in Reader") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

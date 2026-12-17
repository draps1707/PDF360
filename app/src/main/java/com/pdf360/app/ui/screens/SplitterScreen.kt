package com.pdf360.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.core.content.ContextCompat
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.*
import com.pdf360.app.model.*
import com.pdf360.app.worker.BackgroundSplitWorker
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitterScreen(
    book: BookItem,
    store: BookIndexStore,
    onBack: () -> Unit,
    onOpenReaderAtPage: (Int) -> Unit,
    onOpenExports: () -> Unit,
    onRequestRelink: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val splitterEngine = remember { StreamingSplitterEngine(context) }
    val previewViewer = remember(book.uriString) { StreamingViewerEngine(context) }
    val aiBrain = remember { SmallAiBrainEngine(context) }

    // Observe live background split progress directly inside the screen
    val workInfos by remember(context) {
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(BackgroundSplitWorker.UNIQUE_WORK_NAME)
    }.collectAsState(initial = emptyList())
    val activeWork = workInfos.firstOrNull()

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Split runs regardless of notification permission */ }

    var activeSplitMode by remember { mutableStateOf(SplitMode.BOOKMARKS) }

    // Chapters state
    var allChapters by remember { mutableStateOf<List<ChapterNode>>(emptyList()) }
    var isScanning by remember { mutableStateOf(true) }
    var isToolBusy by remember { mutableStateOf(false) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedDepth by remember { mutableStateOf(SplitDepthLevel.CHAPTERS) }
    val selectedIds = remember { mutableStateMapOf<String, Boolean>() }
    val verifications = remember { mutableStateMapOf<String, ChapterVerificationResult>() }

    // N Parts, Ranges, Every X, Max MB, Scissors state
    var nPartsText by remember { mutableStateOf("4") }
    var customRangesText by remember { mutableStateOf("1-25, 26-50") }
    var everyXPagesText by remember { mutableStateOf("50") }
    var maxMbTarget by remember { mutableIntStateOf(25) }
    var customMaxMbText by remember { mutableStateOf("25") }
    var scissorsByChapters by remember { mutableStateOf(true) }
    var scissorsStartPage by remember { mutableIntStateOf(1) }
    var scissorsJumpText by remember { mutableStateOf("") }
    val cutAfterPages = remember { mutableStateListOf<Int>() }

    // Naming configuration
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
        scanError = null
        val uri = Uri.parse(book.uriString)
        if (!StorageManager.canReadUri(context, uri)) {
            scanError = "File access expired. Tap Re-link File to restore access."
            isScanning = false
            return@LaunchedEffect
        }
        runCatching { previewViewer.open(uri) }
        val cached = store.loadCachedOutline(book.id)
        allChapters = if (!cached.isNullOrEmpty()) {
            cached
        } else {
            val fresh = runCatching {
                splitterEngine.readOutline(uri, book.pageCount)
            }.getOrElse {
                scanError = it.message ?: "Could not read chapters."
                emptyList()
            }
            if (fresh.isNotEmpty()) store.saveCachedOutline(book.id, fresh)
            fresh
        }
        isScanning = false
    }

    DisposableEffect(book.uriString) {
        onDispose { previewViewer.close() }
    }

    val filteredChapters = remember(allChapters, selectedDepth, searchQuery) {
        val byDepth = allChapters.filter { it.depth == selectedDepth.depthIndex }.ifEmpty { allChapters }
        SmallAiBrainEngine.semanticFilterChapters(byDepth, searchQuery)
    }

    val checkedChapters by remember(allChapters) {
        derivedStateOf { allChapters.filter { selectedIds[it.id] == true } }
    }

    val nPartsNodes = remember(nPartsText, allChapters, book.pageCount) {
        val n = (nPartsText.toIntOrNull() ?: 4).coerceIn(2, 50)
        val chapterLevel = allChapters.filter { it.depth == SplitDepthLevel.CHAPTERS.depthIndex }.ifEmpty { allChapters }
        StreamingSplitterEngine.buildNBalancedParts(n, chapterLevel, book.pageCount)
    }

    val customRangeNodes = remember(customRangesText, book.pageCount) {
        StreamingSplitterEngine.parsePageRanges(customRangesText, book.pageCount)
            .mapIndexed { idx, (s, e) ->
                ChapterNode(title = "Section ${idx + 1}", startPage = s, endPage = e, depth = 0, orderIndex = idx + 1)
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
                    out.add(ChapterNode(title = "Part ${i + 1}", startPage = start, endPage = cutAt, depth = 0, orderIndex = i + 1))
                    start = cutAt + 1
                }
                if (start <= book.pageCount) {
                    out.add(ChapterNode(title = "Part ${out.size + 1}", startPage = start, endPage = book.pageCount, depth = 0, orderIndex = out.size + 1))
                }
                out
            }
        }
    }

    fun enqueueBackgroundSplit(targets: List<ChapterNode>, mergeSingle: Boolean) {
        if (targets.isEmpty()) return

        // Verify URI is readable before enqueueing
        if (!StorageManager.canReadUri(context, Uri.parse(book.uriString))) {
            onRequestRelink()
            return
        }

        // Request POST_NOTIFICATIONS cleanly on Android 13+ (optional; in-app progress always works)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        // Write chapter list to a local job file to bypass WorkManager's 10 KB Data limit
        val jobsDir = File(context.filesDir, "pdf360_jobs").apply { mkdirs() }
        val jobFile = File(jobsDir, "split_${UUID.randomUUID()}.json")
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
        jobFile.writeText(arr.toString())

        val req = OneTimeWorkRequestBuilder<BackgroundSplitWorker>()
            .setInputData(
                workDataOf(
                    BackgroundSplitWorker.KEY_URI to book.uriString,
                    BackgroundSplitWorker.KEY_JOB_FILE_PATH to jobFile.absolutePath,
                    BackgroundSplitWorker.KEY_SHORT_BOOK_NAME to shortBookName,
                    BackgroundSplitWorker.KEY_USE_PRINTED_PAGES to usePrintedPages,
                    BackgroundSplitWorker.KEY_PRINTED_OFFSET to printedOffset,
                    BackgroundSplitWorker.KEY_INCLUDE_ORDER_PREFIX to includeOrderPrefix,
                    BackgroundSplitWorker.KEY_MERGE_SINGLE to mergeSingle
                )
            )
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            BackgroundSplitWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            req
        )
    }

    val previewSampleChapter = when (activeSplitMode) {
        SplitMode.BOOKMARKS -> checkedChapters.firstOrNull() ?: filteredChapters.firstOrNull()
        SplitMode.N_PARTS -> nPartsNodes.firstOrNull()
        SplitMode.CUSTOM_RANGES -> customRangeNodes.firstOrNull()
        SplitMode.EVERY_X_PAGES -> everyXNodes.firstOrNull()
        SplitMode.MAX_MB -> maxMbNodes.firstOrNull()
        SplitMode.VISUAL_SCISSORS -> visualScissorsNodes.firstOrNull()
    }

    val isSplitRunning = activeWork?.state == WorkInfo.State.RUNNING || activeWork?.state == WorkInfo.State.ENQUEUED

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Split", fontWeight = FontWeight.SemiBold) },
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
                                    enabled = !isSplitRunning,
                                    onClick = { enqueueBackgroundSplit(checkedChapters, mergeSingle = true) },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Combine (${checkedChapters.size})", maxLines = 1, softWrap = false) }
                            } else {
                                OutlinedButton(
                                    enabled = !isSplitRunning && filteredChapters.isNotEmpty(),
                                    onClick = { enqueueBackgroundSplit(filteredChapters, mergeSingle = false) },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Split All (${filteredChapters.size})", maxLines = 1, softWrap = false) }
                            }
                            Button(
                                enabled = !isSplitRunning && checkedChapters.isNotEmpty(),
                                onClick = { enqueueBackgroundSplit(checkedChapters, mergeSingle = false) },
                                modifier = Modifier.weight(1.2f)
                            ) {
                                Text(
                                    text = if (checkedChapters.isEmpty()) "Select Chapters"
                                    else "Split ${checkedChapters.size}",
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        SplitMode.N_PARTS -> {
                            Button(
                                enabled = !isSplitRunning && nPartsNodes.isNotEmpty(),
                                onClick = { enqueueBackgroundSplit(nPartsNodes, mergeSingle = false) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Split Into ${nPartsNodes.size} PDFs", maxLines = 1, softWrap = false) }
                        }

                        SplitMode.CUSTOM_RANGES -> {
                            Button(
                                enabled = !isSplitRunning && customRangeNodes.isNotEmpty(),
                                onClick = { enqueueBackgroundSplit(customRangeNodes, mergeSingle = false) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Split ${customRangeNodes.size} Range(s)", maxLines = 1, softWrap = false) }
                        }

                        SplitMode.EVERY_X_PAGES -> {
                            Button(
                                enabled = !isSplitRunning && everyXNodes.isNotEmpty(),
                                onClick = { enqueueBackgroundSplit(everyXNodes, mergeSingle = false) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Split Into ${everyXNodes.size} Files", maxLines = 1, softWrap = false) }
                        }

                        SplitMode.MAX_MB -> {
                            Button(
                                enabled = !isSplitRunning && maxMbNodes.isNotEmpty(),
                                onClick = { enqueueBackgroundSplit(maxMbNodes, mergeSingle = false) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Split Under $maxMbTarget MB (${maxMbNodes.size} Files)", maxLines = 1, softWrap = false) }
                        }

                        SplitMode.VISUAL_SCISSORS -> {
                            Button(
                                enabled = !isSplitRunning && visualScissorsNodes.isNotEmpty(),
                                onClick = { enqueueBackgroundSplit(visualScissorsNodes, mergeSingle = false) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = if (visualScissorsNodes.isEmpty()) "Tap Scissors to Add Cuts"
                                    else "Split Into ${visualScissorsNodes.size} Parts",
                                    maxLines = 1,
                                    softWrap = false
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
            // Live Progress / Result Banner
            if (activeWork != null) {
                SplitStatusBanner(
                    workInfo = activeWork,
                    onCancel = {
                        WorkManager.getInstance(context).cancelUniqueWork(BackgroundSplitWorker.UNIQUE_WORK_NAME)
                    },
                    onOpenExports = onOpenExports
                )
                Spacer(Modifier.height(8.dp))
            }

            if (scanError != null) {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = scanError ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRequestRelink) {
                            Text("Re-link")
                        }
                    }
                }
            }

            // Mode Selector Strip (single-line chips)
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
                        label = { Text(mode.label, maxLines = 1, softWrap = false) }
                    )
                }
            }

            // Live filename preview pill
            if (previewSampleChapter != null) {
                val previewFileName = FilenameFormatter.buildFileName(previewSampleChapter, namingConfig)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.secondary, RoundedCornerShape(14.dp))
                        .clickable { showNamingSheet = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Description, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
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
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search chapters...") },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))

                    // Clean chapter tools strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AssistChip(
                            enabled = !isToolBusy,
                            onClick = {
                                isToolBusy = true
                                scope.launch {
                                    val res = aiBrain.scanPrintedTableOfContents(Uri.parse(book.uriString), book.pageCount)
                                    if (res.chapters.isNotEmpty()) {
                                        allChapters = res.chapters
                                        printedOffset = res.detectedOffset
                                        usePrintedPages = res.detectedOffset != 0
                                        store.saveCachedOutline(book.id, res.chapters)
                                        store.saveBook(book.copy(printedPageOffset = res.detectedOffset))
                                    }
                                    isToolBusy = false
                                    snackbarHostState.showSnackbar(res.summary)
                                }
                            },
                            label = { Text("Scan TOC", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.Default.DocumentScanner, null, Modifier.size(16.dp)) }
                        )
                        AssistChip(
                            enabled = !isToolBusy && filteredChapters.isNotEmpty(),
                            onClick = {
                                isToolBusy = true
                                scope.launch {
                                    val targets = checkedChapters.ifEmpty { filteredChapters.take(25) }
                                    val verified = aiBrain.verifyChaptersBeforeSplit(Uri.parse(book.uriString), targets)
                                    verified.forEach { (k, v) -> verifications[k] = v }
                                    val okCount = verified.values.count { it.status == VerificationStatus.VERIFIED }
                                    val fixCount = verified.values.count { it.status == VerificationStatus.SUGGESTED_FIX }
                                    isToolBusy = false
                                    snackbarHostState.showSnackbar("Verified: $okCount ok, $fixCount fix(es) suggested.")
                                }
                            },
                            label = { Text("Verify Pages", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.Default.Verified, null, Modifier.size(16.dp)) }
                        )
                        AssistChip(
                            enabled = !isToolBusy && allChapters.isNotEmpty(),
                            onClick = {
                                val cleaned = allChapters.map { it.copy(title = SmallAiBrainEngine.cleanChapterTitle(it.title)) }
                                allChapters = cleaned
                                store.saveCachedOutline(book.id, cleaned)
                                scope.launch { snackbarHostState.showSnackbar("Cleaned ${cleaned.size} names.") }
                            },
                            label = { Text("Clean Names", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.Default.CleaningServices, null, Modifier.size(16.dp)) }
                        )
                    }

                    if (isToolBusy) {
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
                                label = { Text(level.label, maxLines = 1, softWrap = false) },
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
                                Text("Reading chapters...")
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
                                    onApplyFix = { newStart ->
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

                SplitMode.N_PARTS -> {
                    Text(
                        text = "Split into balanced PDFs (cuts cleanly between chapters):",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(2, 3, 4, 5, 6).forEach { count ->
                            FilterChip(
                                selected = nPartsText == count.toString(),
                                onClick = { nPartsText = count.toString() },
                                label = { Text("$count Parts", maxLines = 1, softWrap = false) }
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = nPartsText,
                        onValueChange = { raw -> nPartsText = raw.filter { it.isDigit() }.take(2) },
                        label = { Text("Custom number of PDFs (2–50)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 16.dp)
                    ) {
                        items(nPartsNodes, key = { it.id }) { part ->
                            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(part.title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "p${part.startPage}-${part.endPage} (${part.pageSpan} pages)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                SplitMode.CUSTOM_RANGES -> {
                    Text("Enter page ranges (1 – ${book.pageCount}):", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customRangesText,
                        onValueChange = { customRangesText = it },
                        label = { Text("Example: 1-200, 201-450, 451-817") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(12.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(customRangeNodes, key = { it.id }) { node ->
                            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    FilenameFormatter.buildFileName(node, namingConfig),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }
                }

                SplitMode.EVERY_X_PAGES -> {
                    Text("Pages per output PDF (${book.pageCount} total):", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = everyXPagesText,
                        onValueChange = { everyXPagesText = it.filter { c -> c.isDigit() } },
                        label = { Text("Pages per file") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Result: ${everyXNodes.size} PDF files (${everyXNodes.firstOrNull()?.let { "p${it.startPage}-${it.endPage}" } ?: ""}).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                SplitMode.MAX_MB -> {
                    Text("Max size per file:", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(15, 25, 64, 100, 200).forEach { mb ->
                            FilterChip(
                                selected = maxMbTarget == mb,
                                onClick = {
                                    maxMbTarget = mb
                                    customMaxMbText = mb.toString()
                                },
                                label = { Text("$mb MB", maxLines = 1, softWrap = false) }
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = customMaxMbText,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(4)
                            customMaxMbText = digits
                            digits.toIntOrNull()?.let { v ->
                                if (v >= 2) maxMbTarget = v
                            }
                        },
                        label = { Text("Custom max size (MB)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Book size: ${formatFileSize(book.fileSizeBytes)} (${book.pageCount} pages)\nEstimated output: ${maxMbNodes.size} files, each under ~$maxMbTarget MB.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                SplitMode.VISUAL_SCISSORS -> {
                    // Clean two-row header: toggle + clear on top, Prev/Jump/Next below (zero squished text!)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = scissorsByChapters,
                            onClick = { scissorsByChapters = true },
                            label = { Text("By Chapter", maxLines = 1, softWrap = false) }
                        )
                        FilterChip(
                            selected = !scissorsByChapters,
                            onClick = { scissorsByChapters = false },
                            label = { Text("By Page", maxLines = 1, softWrap = false) }
                        )
                        Spacer(Modifier.weight(1f))
                        if (cutAfterPages.isNotEmpty()) {
                            TextButton(onClick = { cutAfterPages.clear() }) {
                                Text("Clear (${cutAfterPages.size})", maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    if (!scissorsByChapters) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                enabled = scissorsStartPage > 1,
                                onClick = { scissorsStartPage = (scissorsStartPage - 20).coerceAtLeast(1) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) { Text("Prev 20", maxLines = 1, softWrap = false) }

                            OutlinedTextField(
                                value = scissorsJumpText,
                                onValueChange = { raw ->
                                    val d = raw.filter { it.isDigit() }.take(5)
                                    scissorsJumpText = d
                                    d.toIntOrNull()?.let { target ->
                                        if (target in 1..book.pageCount) scissorsStartPage = target
                                    }
                                },
                                placeholder = { Text("Jump p.#") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )

                            OutlinedButton(
                                enabled = scissorsStartPage + 20 <= book.pageCount,
                                onClick = { scissorsStartPage = (scissorsStartPage + 20).coerceAtMost(book.pageCount) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) { Text("Next 20", maxLines = 1, softWrap = false) }
                        }

                        val pageRange = scissorsStartPage..(scissorsStartPage + 19).coerceAtMost(book.pageCount)
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 16.dp)
                        ) {
                            items(pageRange.toList(), key = { it }) { page1 ->
                                val isCut = cutAfterPages.contains(page1)
                                Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text("Page $page1", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                        FilterChip(
                                            selected = isCut,
                                            onClick = { if (isCut) cutAfterPages.remove(page1) else cutAfterPages.add(page1) },
                                            label = { Text(if (isCut) "Cut Here" else "Cut After p.$page1", maxLines = 1, softWrap = false) },
                                            leadingIcon = { Icon(Icons.Default.ContentCut, null, Modifier.size(16.dp)) }
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        val cutChapters = filteredChapters.ifEmpty { allChapters }
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 16.dp, top = 4.dp)
                        ) {
                            items(cutChapters, key = { it.id }) { ch ->
                                val cutPage = ch.endPage.coerceIn(1, (book.pageCount - 1).coerceAtLeast(1))
                                val isCut = cutAfterPages.contains(cutPage)
                                Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                ch.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                "p${ch.startPage}-${ch.endPage}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        FilterChip(
                                            selected = isCut,
                                            onClick = { if (isCut) cutAfterPages.remove(cutPage) else cutAfterPages.add(cutPage) },
                                            label = { Text(if (isCut) "Cut After" else "Cut", maxLines = 1, softWrap = false) },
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
                            label = { Text("Page Offset (PDF - Printed)") },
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
fun SplitStatusBanner(
    workInfo: WorkInfo,
    onCancel: () -> Unit,
    onOpenExports: () -> Unit
) {
    when (workInfo.state) {
        WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING -> {
            val done = workInfo.progress.getInt(BackgroundSplitWorker.PROGRESS_DONE, 0)
            val total = workInfo.progress.getInt(BackgroundSplitWorker.PROGRESS_TOTAL, 0)
            val label = workInfo.progress.getString(BackgroundSplitWorker.PROGRESS_LABEL) ?: "Preparing..."
            val pct = if (total > 0) (done * 100 / total).coerceIn(0, 100) else 0

            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (total > 0) "Splitting $done / $total ($pct%)" else "Starting split...",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                            Text("Cancel", maxLines = 1, softWrap = false)
                        }
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(6.dp))
                    if (total > 0) {
                        LinearProgressIndicator(
                            progress = { (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        WorkInfo.State.SUCCEEDED -> {
            val msg = workInfo.outputData.getString(BackgroundSplitWorker.PROGRESS_LABEL)
                ?: "Saved to Downloads/PDF360"
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onOpenExports, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text("Exports", maxLines = 1, softWrap = false)
                    }
                }
            }
        }

        WorkInfo.State.FAILED -> {
            val err = workInfo.outputData.getString(BackgroundSplitWorker.PROGRESS_LABEL) ?: "Split failed."
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        else -> {}
    }
}

@Composable
private fun ChapterRowCard(
    chapter: ChapterNode,
    checked: Boolean,
    verification: ChapterVerificationResult?,
    onToggle: () -> Unit,
    onPeek: () -> Unit,
    onApplyFix: (Int) -> Unit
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
                    Icon(Icons.Default.Visibility, contentDescription = "Peek Pages")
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
                        TextButton(onClick = { onApplyFix(verification.suggestedStartPage) }) {
                            Text("Fix → p.${verification.suggestedStartPage}")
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

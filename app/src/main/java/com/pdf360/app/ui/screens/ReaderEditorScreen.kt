package com.pdf360.app.ui.screens

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.StreamingSplitterEngine
import com.pdf360.app.engine.StreamingViewerEngine
import com.pdf360.app.engine.TextAndSearchEngine
import com.pdf360.app.model.*
import kotlinx.coroutines.launch

/**
 * Smart AMOLED ColorMatrix:
 * Darkens white paper to deep black while rotating hue 180 degrees so photos,
 * clinical images, and colored charts keep natural hues instead of looking inverted.
 */
private fun smartAmoledColorFilter(): ColorFilter {
    val invert = ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f
        )
    )
    val hue180 = ColorMatrix(
        floatArrayOf(
            -0.333f, 0.667f, 0.667f, 0f, 0f,
            0.667f, -0.333f, 0.667f, 0f, 0f,
            0.667f, 0.667f, -0.333f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
    )
    invert.timesAssign(hue180)
    return ColorFilter.colorMatrix(invert)
}

private fun warmPaperColorFilter(): ColorFilter {
    return ColorFilter.colorMatrix(
        ColorMatrix(
            floatArrayOf(
                0.97f, 0f, 0f, 0f, 0f,
                0f, 0.94f, 0f, 0f, 0f,
                0f, 0f, 0.87f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )
}

/**
 * Crops the rendered page bitmap to either the Left Column or Right Column
 * for comfortable 2-column textbook reading on a phone without horizontal pinching.
 */
private fun applyColumnSnap(source: Bitmap, mode: ColumnSnapMode): Bitmap {
    if (mode == ColumnSnapMode.FULL_PAGE) return source
    val w = source.width
    val h = source.height
    val halfW = (w * 0.54f).toInt().coerceAtMost(w) // slight center overlap so no letters clip
    return when (mode) {
        ColumnSnapMode.LEFT_COLUMN -> Bitmap.createBitmap(source, 0, 0, halfW, h)
        ColumnSnapMode.RIGHT_COLUMN -> Bitmap.createBitmap(source, (w - halfW).coerceAtLeast(0), 0, halfW, h)
        ColumnSnapMode.FULL_PAGE -> source
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderEditorScreen(
    book: BookItem,
    openTabs: List<BookItem>,
    store: BookIndexStore,
    onSwitchTab: (BookItem) -> Unit,
    onCloseTab: (BookItem) -> Unit,
    onBack: () -> Unit,
    onOpenSplitter: () -> Unit,
    onOpenExports: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val viewerEngine = remember(book.uriString) { StreamingViewerEngine(context) }
    val editorEngine = remember { StreamingSplitterEngine(context) }
    val textSearchEngine = remember { TextAndSearchEngine(context) }

    var totalPages by remember(book.uriString) { mutableIntStateOf(book.pageCount) }
    var isOpening by remember(book.uriString) { mutableStateOf(true) }
    var cropMargins by remember { mutableStateOf(true) }
    var colorMode by remember { mutableStateOf(ReaderColorMode.ORIGINAL) }
    var columnSnap by remember { mutableStateOf(ColumnSnapMode.FULL_PAGE) }
    var activeTool by remember { mutableStateOf(EditorTool.NONE) }

    // Phase 2 Pro Reader controls
    var fullScreenMode by remember { mutableStateOf(false) }
    var keepScreenOn by remember { mutableStateOf(true) }
    var reflowMode by remember { mutableStateOf(false) }
    var reflowFontSizeSp by remember { mutableFloatStateOf(17f) }
    var reflowText by remember { mutableStateOf("") }
    var isLoadingReflow by remember { mutableStateOf(false) }

    // Phase 2 Chapter-Grouped Search sheet
    var showSearchDialog by remember { mutableStateOf(false) }

    // Jump-back breadcrumb memory
    var jumpBackPage by remember(book.uriString) { mutableStateOf<Int?>(null) }
    var showJumpDialog by remember { mutableStateOf(false) }

    // In-session annotations
    val highlights = remember(book.id) { mutableStateListOf<HighlightRect>() }
    val inkStrokes = remember(book.id) { mutableStateListOf<InkStroke>() }
    val stickyNotes = remember(book.id) { mutableStateListOf<StickyNoteItem>() }
    var pendingNotePos by remember { mutableStateOf<Triple<Int, Float, Float>?>(null) }

    val listState = rememberLazyListState(initialFirstVisibleItemIndex = book.lastReadPage.coerceAtLeast(0))
    val currentPageIndex by remember { derivedStateOf { listState.firstVisibleItemIndex } }

    // Keep Screen On flag
    DisposableEffect(keepScreenOn) {
        val window = (context as? Activity)?.window
        if (keepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(book.uriString) {
        isOpening = true
        totalPages = runCatching { viewerEngine.open(Uri.parse(book.uriString)) }
            .getOrDefault(book.pageCount)
        isOpening = false
    }

    LaunchedEffect(reflowMode, currentPageIndex, book.uriString) {
        if (reflowMode) {
            isLoadingReflow = true
            reflowText = textSearchEngine.extractPageReflowText(Uri.parse(book.uriString), currentPageIndex)
                .ifBlank { "No selectable text found on page ${currentPageIndex + 1} (this may be a scanned page)." }
            isLoadingReflow = false
        }
    }

    DisposableEffect(book.uriString) {
        onDispose {
            store.updateReadingProgress(book.id, listState.firstVisibleItemIndex)
            viewerEngine.close()
        }
    }

    val screenWidthPx = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.dp.toPx().toInt().coerceAtLeast(720)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AnimatedVisibility(visible = !fullScreenMode) {
                Column {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                        },
                        title = {
                            Column {
                                Text(
                                    book.shortBookName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Page ${currentPageIndex + 1} of $totalPages",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        actions = {
                            IconButton(onClick = { showSearchDialog = true }) {
                                Icon(Icons.Default.Search, contentDescription = "Chapter Search")
                            }
                            IconButton(onClick = { showJumpDialog = true }) {
                                Icon(Icons.Default.Pin, contentDescription = "Jump to Page")
                            }
                            IconButton(onClick = onOpenSplitter) {
                                Icon(Icons.Default.ContentCut, contentDescription = "Split Chapters")
                            }
                        }
                    )

                    // Phase 2: Multi-Tab Books Bar (shown when 2+ books are open)
                    if (openTabs.size > 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            openTabs.forEach { tab ->
                                val isCurrent = tab.id == book.id
                                InputChip(
                                    selected = isCurrent,
                                    onClick = { if (!isCurrent) onSwitchTab(tab) },
                                    label = {
                                        Text(
                                            tab.shortBookName.take(18),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    trailingIcon = {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Close Tab",
                                            modifier = Modifier
                                                .size(16.dp)
                                                .clickable { onCloseTab(tab) }
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }
        },
        bottomBar = {
            AnimatedVisibility(visible = !fullScreenMode) {
                Surface(tonalElevation = 4.dp) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        // Row 1: Pro Reader modes (scrollable so every button has breathing room)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = cropMargins,
                                onClick = { cropMargins = !cropMargins },
                                label = { Text("Crop") },
                                leadingIcon = { Icon(Icons.Default.Crop, null, Modifier.size(16.dp)) }
                            )
                            FilterChip(
                                selected = colorMode != ReaderColorMode.ORIGINAL,
                                onClick = {
                                    colorMode = when (colorMode) {
                                        ReaderColorMode.ORIGINAL -> ReaderColorMode.WARM_PAPER
                                        ReaderColorMode.WARM_PAPER -> ReaderColorMode.SMART_AMOLED
                                        ReaderColorMode.SMART_AMOLED -> ReaderColorMode.ORIGINAL
                                    }
                                },
                                label = { Text(colorMode.label) }
                            )
                            FilterChip(
                                selected = columnSnap != ColumnSnapMode.FULL_PAGE,
                                onClick = {
                                    columnSnap = when (columnSnap) {
                                        ColumnSnapMode.FULL_PAGE -> ColumnSnapMode.LEFT_COLUMN
                                        ColumnSnapMode.LEFT_COLUMN -> ColumnSnapMode.RIGHT_COLUMN
                                        ColumnSnapMode.RIGHT_COLUMN -> ColumnSnapMode.FULL_PAGE
                                    }
                                },
                                label = { Text(columnSnap.label) },
                                leadingIcon = { Icon(Icons.Default.ViewColumn, null, Modifier.size(16.dp)) }
                            )
                            FilterChip(
                                selected = reflowMode,
                                onClick = { reflowMode = !reflowMode },
                                label = { Text("Reflow") },
                                leadingIcon = { Icon(Icons.Default.Article, null, Modifier.size(16.dp)) }
                            )
                            FilterChip(
                                selected = keepScreenOn,
                                onClick = { keepScreenOn = !keepScreenOn },
                                label = { Text("Awake") },
                                leadingIcon = { Icon(Icons.Default.WbSunny, null, Modifier.size(16.dp)) }
                            )
                        }

                        // Row 2: Editor quick tools
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = {
                                activeTool = if (activeTool == EditorTool.HIGHLIGHT) EditorTool.NONE else EditorTool.HIGHLIGHT
                            }) {
                                Icon(
                                    Icons.Default.BorderColor,
                                    contentDescription = "Highlight",
                                    tint = if (activeTool == EditorTool.HIGHLIGHT) MaterialTheme.colorScheme.primary else LocalContentColor.current
                                )
                            }
                            IconButton(onClick = {
                                activeTool = if (activeTool == EditorTool.INK) EditorTool.NONE else EditorTool.INK
                            }) {
                                Icon(
                                    Icons.Default.Draw,
                                    contentDescription = "Draw",
                                    tint = if (activeTool == EditorTool.INK) MaterialTheme.colorScheme.primary else LocalContentColor.current
                                )
                            }
                            IconButton(onClick = {
                                activeTool = if (activeTool == EditorTool.NOTE) EditorTool.NONE else EditorTool.NOTE
                            }) {
                                Icon(
                                    Icons.Default.StickyNote2,
                                    contentDescription = "Note",
                                    tint = if (activeTool == EditorTool.NOTE) MaterialTheme.colorScheme.primary else LocalContentColor.current
                                )
                            }
                            IconButton(onClick = {
                                scope.launch {
                                    val exported = editorEngine.rotateOrDeletePage(
                                        sourceUri = Uri.parse(book.uriString),
                                        outputBookName = book.shortBookName,
                                        pageIndexZeroBased = currentPageIndex,
                                        rotateDegrees = 90
                                    )
                                    store.recordExport(exported)
                                    snackbarHostState.showSnackbar("Saved rotated copy: ${exported.fileName}")
                                }
                            }) {
                                Icon(Icons.Default.RotateRight, contentDescription = "Rotate Page")
                            }
                            IconButton(onClick = { fullScreenMode = true }) {
                                Icon(Icons.Default.Fullscreen, contentDescription = "Full Screen")
                            }
                        }

                        // 10,000-page smooth scrubber
                        if (totalPages > 1) {
                            Slider(
                                value = currentPageIndex.toFloat(),
                                onValueChange = { target ->
                                    scope.launch {
                                        if (jumpBackPage == null) jumpBackPage = currentPageIndex
                                        listState.scrollToItem(target.toInt().coerceIn(0, totalPages - 1))
                                    }
                                },
                                valueRange = 0f..(totalPages - 1).toFloat()
                            )
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(
                    when (colorMode) {
                        ReaderColorMode.SMART_AMOLED -> Color.Black
                        ReaderColorMode.WARM_PAPER -> Color(0xFFF3EBDC)
                        ReaderColorMode.ORIGINAL -> MaterialTheme.colorScheme.surfaceVariant
                    }
                )
        ) {
            if (isOpening) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else if (reflowMode) {
                // Phase 2: E-Book / Text Reflow View
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(18.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Reflow Mode • Page ${currentPageIndex + 1}",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (colorMode == ReaderColorMode.SMART_AMOLED) Color(0xFF8BE2EC) else MaterialTheme.colorScheme.primary
                        )
                        Row {
                            IconButton(onClick = { reflowFontSizeSp = (reflowFontSizeSp - 2f).coerceAtLeast(13f) }) {
                                Icon(Icons.Default.TextDecrease, contentDescription = "Smaller text")
                            }
                            IconButton(onClick = { reflowFontSizeSp = (reflowFontSizeSp + 2f).coerceAtMost(28f) }) {
                                Icon(Icons.Default.TextIncrease, contentDescription = "Larger text")
                            }
                        }
                    }
                    if (isLoadingReflow) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                                .clickable { fullScreenMode = !fullScreenMode }
                        ) {
                            Text(
                                text = reflowText,
                                fontSize = reflowFontSizeSp.sp,
                                lineHeight = (reflowFontSizeSp * 1.55f).sp,
                                color = when (colorMode) {
                                    ReaderColorMode.SMART_AMOLED -> Color(0xFFECEFF4)
                                    ReaderColorMode.WARM_PAPER -> Color(0xFF1D1B18)
                                    ReaderColorMode.ORIGINAL -> MaterialTheme.colorScheme.onBackground
                                }
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        OutlinedButton(
                            enabled = currentPageIndex > 0,
                            onClick = { scope.launch { listState.scrollToItem((currentPageIndex - 1).coerceAtLeast(0)) } }
                        ) { Text("Previous Page") }
                        Button(
                            enabled = currentPageIndex < totalPages - 1,
                            onClick = { scope.launch { listState.scrollToItem((currentPageIndex + 1).coerceAtMost(totalPages - 1)) } }
                        ) { Text("Next Page") }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 8.dp, horizontal = 6.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(count = totalPages, key = { it }) { pageIdx ->
                        PdfPageView(
                            pageIndex = pageIdx,
                            engine = viewerEngine,
                            targetWidthPx = screenWidthPx,
                            cropMargins = cropMargins,
                            columnSnap = columnSnap,
                            colorMode = colorMode,
                            activeTool = activeTool,
                            pageHighlights = highlights.filter { it.pageIndex == pageIdx },
                            pageStrokes = inkStrokes.filter { it.pageIndex == pageIdx },
                            pageNotes = stickyNotes.filter { it.pageIndex == pageIdx },
                            onTapToggleFullScreen = {
                                if (activeTool == EditorTool.NONE) fullScreenMode = !fullScreenMode
                            },
                            onAddHighlight = { highlights.add(it) },
                            onAddStroke = { inkStrokes.add(it) },
                            onTapNote = { x, y -> pendingNotePos = Triple(pageIdx, x, y) }
                        )
                    }
                }
            }

            // Floating Left/Right Column quick-toggle when in 2-Column Snap mode
            if (!reflowMode && columnSnap != ColumnSnapMode.FULL_PAGE) {
                FloatingActionButton(
                    onClick = {
                        columnSnap = if (columnSnap == ColumnSnapMode.LEFT_COLUMN) {
                            ColumnSnapMode.RIGHT_COLUMN
                        } else {
                            ColumnSnapMode.LEFT_COLUMN
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                ) {
                    Text(if (columnSnap == ColumnSnapMode.LEFT_COLUMN) "R →" else "← L", fontWeight = FontWeight.Bold)
                }
            }

            // Floating Full-Screen exit button
            if (fullScreenMode) {
                FilledTonalIconButton(
                    onClick = { fullScreenMode = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp)
                ) {
                    Icon(Icons.Default.FullscreenExit, contentDescription = "Exit Full Screen")
                }
            }

            // Jump-Back floating pill ("← Back to p.1420")
            jumpBackPage?.let { prevPage ->
                if (prevPage != currentPageIndex && !fullScreenMode) {
                    ExtendedFloatingActionButton(
                        onClick = {
                            scope.launch {
                                val target = prevPage
                                jumpBackPage = null
                                listState.scrollToItem(target)
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp),
                        icon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) },
                        text = { Text("Back to p.${prevPage + 1}") }
                    )
                }
            }
        }
    }

    // Phase 2: Chapter-Grouped Search Dialog
    if (showSearchDialog) {
        ChapterGroupedSearchDialog(
            book = book,
            currentPage1Based = currentPageIndex + 1,
            store = store,
            searchEngine = textSearchEngine,
            onDismiss = { showSearchDialog = false },
            onJumpToHit = { hitPageZeroBased ->
                jumpBackPage = currentPageIndex
                showSearchDialog = false
                scope.launch { listState.scrollToItem(hitPageZeroBased.coerceIn(0, (totalPages - 1).coerceAtLeast(0))) }
            }
        )
    }

    if (showJumpDialog) {
        var pageInput by remember { mutableStateOf("${currentPageIndex + 1}") }
        AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            title = { Text("Jump to Page (1 – $totalPages)") },
            text = {
                OutlinedTextField(
                    value = pageInput,
                    onValueChange = { pageInput = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Page Number") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    val target = (pageInput.toIntOrNull() ?: 1).coerceIn(1, totalPages.coerceAtLeast(1)) - 1
                    jumpBackPage = currentPageIndex
                    showJumpDialog = false
                    scope.launch { listState.scrollToItem(target) }
                }) { Text("Go") }
            },
            dismissButton = {
                TextButton(onClick = { showJumpDialog = false }) { Text("Cancel") }
            }
        )
    }

    pendingNotePos?.let { (pIdx, xFrac, yFrac) ->
        var noteText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pendingNotePos = null },
            title = { Text("Add Sticky Note (Page ${pIdx + 1})") },
            text = {
                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    label = { Text("Note") },
                    minLines = 3
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (noteText.isNotBlank()) {
                        stickyNotes.add(StickyNoteItem(pageIndex = pIdx, xFrac = xFrac, yFrac = yFrac, text = noteText.trim()))
                    }
                    pendingNotePos = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { pendingNotePos = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ChapterGroupedSearchDialog(
    book: BookItem,
    currentPage1Based: Int,
    store: BookIndexStore,
    searchEngine: TextAndSearchEngine,
    onDismiss: () -> Unit,
    onJumpToHit: (Int) -> Unit
) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var searchFromCurrent by remember { mutableStateOf(false) }
    var isSearching by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }
    var groups by remember { mutableStateOf<List<ChapterSearchGroup>>(emptyList()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chapter-Grouped Search") },
        text = {
            Column(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search keyword (e.g. Heart Failure)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = searchFromCurrent, onCheckedChange = { searchFromCurrent = it })
                    Text("Start from current page (p.$currentPage1Based)", style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    enabled = !isSearching && query.trim().length >= 2,
                    onClick = {
                        isSearching = true
                        progressText = "Scanning pages..."
                        scope.launch {
                            val chapters = store.loadCachedOutline(book.id).orEmpty()
                            groups = searchEngine.searchGroupedByChapter(
                                uri = Uri.parse(book.uriString),
                                query = query,
                                chapters = chapters,
                                startPage1Based = if (searchFromCurrent) currentPage1Based else 1,
                                maxPagesToScan = 500
                            ) { done, total ->
                                progressText = "Scanned $done / $total pages..."
                            }
                            isSearching = false
                            progressText = if (groups.isEmpty()) "No matches found in scanned range." else ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isSearching) progressText else "Search")
                }

                Spacer(Modifier.height(8.dp))

                if (progressText.isNotBlank() && !isSearching) {
                    Text(progressText, style = MaterialTheme.typography.bodySmall)
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        groups.forEach { group ->
                            item(key = "hdr_${group.chapterTitle}") {
                                Text(
                                    text = "${group.chapterTitle} (${group.hits.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            items(group.hits, key = { "${group.chapterTitle}_${it.pageIndexZeroBased}" }) { hit ->
                                Card(
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onJumpToHit(hit.pageIndexZeroBased) }
                                ) {
                                    Column(Modifier.padding(10.dp)) {
                                        Text(
                                            "Page ${hit.pageIndexZeroBased + 1}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            hit.snippet,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun PdfPageView(
    pageIndex: Int,
    engine: StreamingViewerEngine,
    targetWidthPx: Int,
    cropMargins: Boolean,
    columnSnap: ColumnSnapMode,
    colorMode: ReaderColorMode,
    activeTool: EditorTool,
    pageHighlights: List<HighlightRect>,
    pageStrokes: List<InkStroke>,
    pageNotes: List<StickyNoteItem>,
    onTapToggleFullScreen: () -> Unit,
    onAddHighlight: (HighlightRect) -> Unit,
    onAddStroke: (InkStroke) -> Unit,
    onTapNote: (Float, Float) -> Unit
) {
    var rawBitmap by remember(pageIndex, cropMargins) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(pageIndex, cropMargins) {
        rawBitmap = engine.renderPage(pageIndex, targetWidthPx, cropMargins)
    }

    val displayBitmap = remember(rawBitmap, columnSnap) {
        rawBitmap?.let { applyColumnSnap(it, columnSnap) }
    }

    val colorFilter = remember(colorMode) {
        when (colorMode) {
            ReaderColorMode.ORIGINAL -> null
            ReaderColorMode.WARM_PAPER -> warmPaperColorFilter()
            ReaderColorMode.SMART_AMOLED -> smartAmoledColorFilter()
        }
    }

    var currentStroke by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragEnd by remember { mutableStateOf<Offset?>(null) }

    Card(
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            val bmp = displayBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Page ${pageIndex + 1}",
                    contentScale = ContentScale.FillWidth,
                    colorFilter = colorFilter,
                    modifier = Modifier.fillMaxWidth()
                )

                val overlayModifier = Modifier
                    .matchParentSize()
                    .let { mod ->
                        when (activeTool) {
                            EditorTool.HIGHLIGHT -> mod.pointerInput(pageIndex, activeTool) {
                                detectDragGestures(
                                    onDragStart = { start ->
                                        dragStart = start
                                        dragEnd = start
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        dragEnd = change.position
                                    },
                                    onDragEnd = {
                                        val s = dragStart
                                        val e = dragEnd
                                        if (s != null && e != null && size.width > 0 && size.height > 0) {
                                            onAddHighlight(
                                                HighlightRect(
                                                    pageIndex = pageIndex,
                                                    leftFrac = minOf(s.x, e.x) / size.width,
                                                    topFrac = minOf(s.y, e.y) / size.height,
                                                    rightFrac = maxOf(s.x, e.x) / size.width,
                                                    bottomFrac = maxOf(s.y, e.y) / size.height
                                                )
                                            )
                                        }
                                        dragStart = null
                                        dragEnd = null
                                    }
                                )
                            }

                            EditorTool.INK -> mod.pointerInput(pageIndex, activeTool) {
                                detectDragGestures(
                                    onDragStart = { start ->
                                        if (size.width > 0 && size.height > 0) {
                                            currentStroke = listOf(start.x / size.width to start.y / size.height)
                                        }
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        if (size.width > 0 && size.height > 0) {
                                            currentStroke = currentStroke + (change.position.x / size.width to change.position.y / size.height)
                                        }
                                    },
                                    onDragEnd = {
                                        if (currentStroke.size > 1) {
                                            onAddStroke(InkStroke(pageIndex, currentStroke))
                                        }
                                        currentStroke = emptyList()
                                    }
                                )
                            }

                            EditorTool.NOTE -> mod.pointerInput(pageIndex, activeTool) {
                                detectTapGestures { pos ->
                                    if (size.width > 0 && size.height > 0) {
                                        onTapNote(pos.x / size.width, pos.y / size.height)
                                    }
                                }
                            }

                            EditorTool.NONE -> mod.pointerInput(pageIndex, activeTool) {
                                detectTapGestures(onTap = { onTapToggleFullScreen() })
                            }
                        }
                    }

                Canvas(modifier = overlayModifier) {
                    pageHighlights.forEach { h ->
                        drawRect(
                            color = Color(h.colorArgb),
                            topLeft = Offset(h.leftFrac * size.width, h.topFrac * size.height),
                            size = Size((h.rightFrac - h.leftFrac) * size.width, (h.bottomFrac - h.topFrac) * size.height)
                        )
                    }
                    val s = dragStart
                    val e = dragEnd
                    if (s != null && e != null) {
                        drawRect(
                            color = Color(0x55FFEB3B),
                            topLeft = Offset(minOf(s.x, e.x), minOf(s.y, e.y)),
                            size = Size(kotlin.math.abs(e.x - s.x), kotlin.math.abs(e.y - s.y))
                        )
                    }
                    (pageStrokes.map { it.pointsFrac } + listOfNotNull(currentStroke.takeIf { it.size > 1 })).forEach { pts ->
                        val path = Path().apply {
                            moveTo(pts.first().first * size.width, pts.first().second * size.height)
                            pts.drop(1).forEach { (xf, yf) -> lineTo(xf * size.width, yf * size.height) }
                        }
                        drawPath(path, color = Color(0xFFD93829), style = Stroke(width = 5f))
                    }
                    pageNotes.forEach { n ->
                        drawCircle(
                            color = Color(0xFFFFB300),
                            radius = 16f,
                            center = Offset(n.xFrac * size.width, n.yFrac * size.height)
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(420.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Loading page ${pageIndex + 1}...", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

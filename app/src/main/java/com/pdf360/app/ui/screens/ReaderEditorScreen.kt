package com.pdf360.app.ui.screens

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.Undo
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.pdf360.app.data.AnnotationStore
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.*
import com.pdf360.app.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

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

private fun applyColumnSnap(source: Bitmap, mode: ColumnSnapMode): Bitmap {
    if (mode == ColumnSnapMode.FULL_PAGE) return source
    val w = source.width
    val h = source.height
    val halfW = (w * 0.54f).toInt().coerceAtMost(w)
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
    onOpenOrganizer: (Int) -> Unit,
    onOpenExports: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val viewerEngine = remember(book.uriString) { StreamingViewerEngine(context) }
    val textSearchEngine = remember { TextAndSearchEngine(context) }
    val annotationStore = remember { AnnotationStore(context) }
    val studyExportEngine = remember { StudyExportEngine(context) }
    val utilityEngine = remember { PdfUtilityEngine(context) }
    val splitterEngine = remember { StreamingSplitterEngine(context) }

    var totalPages by remember(book.uriString) { mutableIntStateOf(book.pageCount.coerceAtLeast(1)) }
    var isOpening by remember(book.uriString) { mutableStateOf(true) }
    var cropMargins by remember { mutableStateOf(true) }
    var colorMode by remember { mutableStateOf(ReaderColorMode.ORIGINAL) }
    var columnSnap by remember { mutableStateOf(ColumnSnapMode.FULL_PAGE) }
    var horizontalBookMode by remember { mutableStateOf(false) }
    var activeTool by remember { mutableStateOf(EditorTool.NONE) }
    var activeHighlightColor by remember { mutableStateOf(HighlightColorOption.YELLOW) }

    // Zoom state (1.0x .. 4.0x)
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    var fullScreenMode by remember { mutableStateOf(false) }
    var keepScreenOn by remember { mutableStateOf(true) }
    var reflowMode by remember { mutableStateOf(false) }
    var reflowFontSizeSp by remember { mutableFloatStateOf(17f) }
    var reflowText by remember { mutableStateOf("") }
    var isLoadingReflow by remember { mutableStateOf(false) }

    // Dialogs & Sheets
    var showSearchDialog by remember { mutableStateOf(false) }
    var showTocDialog by remember { mutableStateOf(false) }
    var showSelectCopyDialog by remember { mutableStateOf(false) }
    var selectCopyText by remember { mutableStateOf("") }
    var isLoadingSelectCopy by remember { mutableStateOf(false) }
    var showRevisionSheet by remember { mutableStateOf(false) }
    var showSignaturePad by remember { mutableStateOf(false) }
    var jumpBackPage by remember(book.uriString) { mutableStateOf<Int?>(null) }
    var showJumpDialog by remember { mutableStateOf(false) }

    // Permanent Sidecar Annotations & Bookmarks
    val highlights = remember(book.id) { mutableStateListOf<HighlightRect>() }
    val inkStrokes = remember(book.id) { mutableStateListOf<InkStroke>() }
    val stickyNotes = remember(book.id) { mutableStateListOf<StickyNoteItem>() }
    val textBoxes = remember(book.id) { mutableStateListOf<TextBoxAnnotation>() }
    val signatures = remember(book.id) { mutableStateListOf<SignatureStamp>() }
    val bookmarkedPages = remember(book.id) { mutableStateListOf<Int>() }
    val undoStack = remember(book.id) { mutableStateListOf<Pair<String, String>>() } // (type, id)

    var savedSignatureStrokes by remember { mutableStateOf(annotationStore.loadReusableSignature()) }
    var pendingNotePos by remember { mutableStateOf<Triple<Int, Float, Float>?>(null) }
    var editingNote by remember { mutableStateOf<StickyNoteItem?>(null) }
    var pendingTextBoxPos by remember { mutableStateOf<Triple<Int, Float, Float>?>(null) }

    fun persistAnnotations() {
        val snapshot = BookAnnotations(
            highlights = highlights.toList(),
            strokes = inkStrokes.toList(),
            notes = stickyNotes.toList(),
            textBoxes = textBoxes.toList(),
            signatures = signatures.toList(),
            bookmarkedPages = bookmarkedPages.toList()
        )
        scope.launch(Dispatchers.IO) { annotationStore.save(book.id, snapshot) }
    }

    LaunchedEffect(book.id) {
        val loaded = withContext(Dispatchers.IO) { annotationStore.load(book.id) }
        highlights.clear(); highlights.addAll(loaded.highlights)
        inkStrokes.clear(); inkStrokes.addAll(loaded.strokes)
        stickyNotes.clear(); stickyNotes.addAll(loaded.notes)
        textBoxes.clear(); textBoxes.addAll(loaded.textBoxes)
        signatures.clear(); signatures.addAll(loaded.signatures)
        bookmarkedPages.clear(); bookmarkedPages.addAll(loaded.bookmarkedPages)
    }

    val listState = rememberLazyListState(initialFirstVisibleItemIndex = book.lastReadPage.coerceAtLeast(0))
    val pagerState = rememberPagerState(
        initialPage = book.lastReadPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0)),
        pageCount = { totalPages.coerceAtLeast(1) }
    )

    val currentPageIndex by remember(horizontalBookMode) {
        derivedStateOf {
            if (horizontalBookMode) pagerState.currentPage else listState.firstVisibleItemIndex
        }
    }

    fun jumpToPage(targetZeroBased: Int, recordJumpBack: Boolean = true) {
        val clamped = targetZeroBased.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        if (recordJumpBack && clamped != currentPageIndex) jumpBackPage = currentPageIndex
        zoomScale = 1f
        panOffset = Offset.Zero
        scope.launch {
            if (horizontalBookMode) pagerState.scrollToPage(clamped)
            else listState.scrollToItem(clamped)
        }
    }

    // Keep vertical & horizontal positions synced when switching mode
    LaunchedEffect(horizontalBookMode) {
        if (horizontalBookMode) {
            pagerState.scrollToPage(listState.firstVisibleItemIndex.coerceIn(0, (totalPages - 1).coerceAtLeast(0)))
        } else {
            listState.scrollToItem(pagerState.currentPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0)))
        }
    }

    val screenWidthPx = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.dp.toPx().toInt().coerceAtLeast(720)
    }

    LaunchedEffect(currentPageIndex, isOpening, cropMargins) {
        if (!isOpening && !reflowMode) {
            viewerEngine.prefetchAround(currentPageIndex, screenWidthPx, cropMargins)
        }
    }

    DisposableEffect(keepScreenOn) {
        val window = (context as? Activity)?.window
        if (keepScreenOn) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    LaunchedEffect(book.uriString) {
        isOpening = true
        totalPages = runCatching { viewerEngine.open(Uri.parse(book.uriString)) }
            .getOrDefault(book.pageCount).coerceAtLeast(1)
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
            store.updateReadingProgress(book.id, currentPageIndex)
            viewerEngine.close()
        }
    }

    fun openSelectAndCopyForCurrentPage() {
        showSelectCopyDialog = true
        isLoadingSelectCopy = true
        scope.launch {
            selectCopyText = textSearchEngine.extractPageReflowText(Uri.parse(book.uriString), currentPageIndex)
                .ifBlank { "No selectable text found on page ${currentPageIndex + 1} (this may be a scanned image page)." }
            isLoadingSelectCopy = false
        }
    }

    fun shareCroppedTableBitmap(bmp: Bitmap, pageIdx: Int) {
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                val outDir = File(context.cacheDir, "snaps").apply { mkdirs() }
                val f = File(outDir, "PDF360_Table_p${pageIdx + 1}.png")
                FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                f
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share Crisp Table / Diagram"))
        }
    }

    fun performUndo() {
        val last = undoStack.removeLastOrNull() ?: return
        when (last.first) {
            "H" -> highlights.removeAll { it.id == last.second }
            "S" -> inkStrokes.removeAll { it.id == last.second }
            "N" -> stickyNotes.removeAll { it.id == last.second }
            "T" -> textBoxes.removeAll { it.id == last.second }
            "G" -> signatures.removeAll { it.id == last.second }
        }
        persistAnnotations()
    }

    fun clearCurrentPageMarkup() {
        highlights.removeAll { it.pageIndex == currentPageIndex }
        inkStrokes.removeAll { it.pageIndex == currentPageIndex }
        stickyNotes.removeAll { it.pageIndex == currentPageIndex }
        textBoxes.removeAll { it.pageIndex == currentPageIndex }
        signatures.removeAll { it.pageIndex == currentPageIndex }
        persistAnnotations()
        scope.launch { snackbarHostState.showSnackbar("Cleared markup on page ${currentPageIndex + 1}") }
    }

    val isCurrentPageBookmarked = bookmarkedPages.contains(currentPageIndex)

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
                                    "Page ${currentPageIndex + 1} / $totalPages" + if (zoomScale > 1.05f) " • ${String.format("%.1fx", zoomScale)}" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        actions = {
                            IconButton(onClick = { showTocDialog = true }) {
                                Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = "Chapters TOC")
                            }
                            IconButton(onClick = {
                                if (isCurrentPageBookmarked) bookmarkedPages.remove(currentPageIndex)
                                else bookmarkedPages.add(currentPageIndex)
                                persistAnnotations()
                            }) {
                                Icon(
                                    imageVector = if (isCurrentPageBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                    contentDescription = "Bookmark Page",
                                    tint = if (isCurrentPageBookmarked) MaterialTheme.colorScheme.secondary else LocalContentColor.current
                                )
                            }
                            IconButton(onClick = { showSearchDialog = true }) {
                                Icon(Icons.Default.Search, contentDescription = "Chapter Search")
                            }
                            IconButton(onClick = onOpenSplitter) {
                                Icon(Icons.Default.ContentCut, contentDescription = "Split Chapters")
                            }
                        }
                    )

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
                                    label = { Text(tab.shortBookName.take(18), maxLines = 1) },
                                    trailingIcon = {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Close Tab",
                                            modifier = Modifier.size(16.dp).clickable { onCloseTab(tab) }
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
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                        // Row 1: Reader view & utility chips
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AssistChip(
                                onClick = { openSelectAndCopyForCurrentPage() },
                                label = { Text("Select Text", maxLines = 1, softWrap = false) },
                                leadingIcon = { Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp)) }
                            )
                            AssistChip(
                                onClick = {
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/pdf"
                                        putExtra(Intent.EXTRA_STREAM, Uri.parse(book.uriString))
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    runCatching {
                                        context.startActivity(Intent.createChooser(shareIntent, "Share ${book.shortBookName}"))
                                    }
                                },
                                label = { Text("Share", maxLines = 1, softWrap = false) },
                                leadingIcon = { Icon(Icons.Default.Share, null, Modifier.size(16.dp)) }
                            )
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
                                selected = horizontalBookMode,
                                onClick = { horizontalBookMode = !horizontalBookMode },
                                label = { Text(if (horizontalBookMode) "Book Flip" else "Scroll") },
                                leadingIcon = { Icon(Icons.Default.AutoStories, null, Modifier.size(16.dp)) }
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
                            AssistChip(
                                onClick = { showJumpDialog = true },
                                label = { Text("Go p.#") }
                            )
                            AssistChip(
                                onClick = { utilityEngine.printPdf(Uri.parse(book.uriString), book.shortBookName) },
                                label = { Text("Print") },
                                leadingIcon = { Icon(Icons.Default.Print, null, Modifier.size(16.dp)) }
                            )
                        }

                        // Row 2: Complete Editor Toolkit (with Text Box, Undo, Eraser, Notes, Organizer, Zoom)
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ToolToggleIcon(Icons.Default.BorderColor, "Highlight", activeTool == EditorTool.HIGHLIGHT) {
                                activeTool = if (activeTool == EditorTool.HIGHLIGHT) EditorTool.NONE else EditorTool.HIGHLIGHT
                            }
                            ToolToggleIcon(Icons.Default.FormatUnderlined, "Underline", activeTool == EditorTool.UNDERLINE) {
                                activeTool = if (activeTool == EditorTool.UNDERLINE) EditorTool.NONE else EditorTool.UNDERLINE
                            }
                            ToolToggleIcon(Icons.Default.Draw, "Draw", activeTool == EditorTool.INK) {
                                activeTool = if (activeTool == EditorTool.INK) EditorTool.NONE else EditorTool.INK
                            }
                            ToolToggleIcon(Icons.Default.StickyNote2, "Sticky Note", activeTool == EditorTool.NOTE) {
                                activeTool = if (activeTool == EditorTool.NOTE) EditorTool.NONE else EditorTool.NOTE
                            }
                            ToolToggleIcon(Icons.Default.Title, "Typed Text Box", activeTool == EditorTool.TEXT_BOX) {
                                activeTool = if (activeTool == EditorTool.TEXT_BOX) EditorTool.NONE else EditorTool.TEXT_BOX
                                if (activeTool == EditorTool.TEXT_BOX) {
                                    scope.launch { snackbarHostState.showSnackbar("Tap anywhere on the page to place typed text") }
                                }
                            }
                            ToolToggleIcon(Icons.Default.CropFree, "Snap Table", activeTool == EditorTool.CROP_SHARE) {
                                activeTool = if (activeTool == EditorTool.CROP_SHARE) EditorTool.NONE else EditorTool.CROP_SHARE
                                if (activeTool == EditorTool.CROP_SHARE) {
                                    scope.launch { snackbarHostState.showSnackbar("Drag a box over any table or diagram to share crisp PNG") }
                                }
                            }
                            ToolToggleIcon(Icons.Default.EditNote, "Sign", activeTool == EditorTool.SIGNATURE) {
                                if (savedSignatureStrokes.isEmpty()) showSignaturePad = true
                                else activeTool = if (activeTool == EditorTool.SIGNATURE) EditorTool.NONE else EditorTool.SIGNATURE
                            }
                            IconButton(onClick = { performUndo() }, enabled = undoStack.isNotEmpty()) {
                                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
                            }
                            IconButton(onClick = { clearCurrentPageMarkup() }) {
                                Icon(Icons.Default.DeleteSweep, contentDescription = "Clear Page Markup")
                            }
                            IconButton(onClick = { showRevisionSheet = true }) {
                                Icon(Icons.Default.Bookmarks, contentDescription = "Notes & Bookmarks")
                            }
                            IconButton(onClick = { onOpenOrganizer(currentPageIndex) }) {
                                Icon(Icons.Default.GridView, contentDescription = "Page Organizer")
                            }
                            IconButton(onClick = { zoomScale = (zoomScale + 0.5f).coerceAtMost(4f) }) {
                                Icon(Icons.Default.ZoomIn, contentDescription = "Zoom In")
                            }
                            if (zoomScale > 1.05f) {
                                IconButton(onClick = { zoomScale = 1f; panOffset = Offset.Zero }) {
                                    Icon(Icons.Default.ZoomOutMap, contentDescription = "Reset Zoom")
                                }
                            }
                            IconButton(onClick = { fullScreenMode = true }) {
                                Icon(Icons.Default.Fullscreen, contentDescription = "Full Screen")
                            }
                        }

                        if (activeTool == EditorTool.HIGHLIGHT || activeTool == EditorTool.UNDERLINE) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Color:", style = MaterialTheme.typography.labelSmall)
                                HighlightColorOption.entries.forEach { opt ->
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .background(Color(opt.argb or 0xFF000000), CircleShape)
                                            .border(
                                                width = if (activeHighlightColor == opt) 2.5.dp else 1.dp,
                                                color = if (activeHighlightColor == opt) MaterialTheme.colorScheme.onBackground else Color.Gray,
                                                shape = CircleShape
                                            )
                                            .clickable { activeHighlightColor = opt }
                                    )
                                }
                            }
                        }

                        if (totalPages > 1) {
                            Slider(
                                value = currentPageIndex.toFloat(),
                                onValueChange = { target -> jumpToPage(target.toInt(), recordJumpBack = jumpBackPage == null) },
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
                // Selectable E-Book / Reflow Mode (long-press any word to copy!)
                Column(modifier = Modifier.fillMaxSize().padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Reflow Mode (Selectable) • p.${currentPageIndex + 1}",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (colorMode == ReaderColorMode.SMART_AMOLED) Color(0xFF8BE2EC) else MaterialTheme.colorScheme.primary
                        )
                        Row {
                            IconButton(onClick = { reflowFontSizeSp = (reflowFontSizeSp - 2f).coerceAtLeast(13f) }) {
                                Icon(Icons.Default.TextDecrease, contentDescription = "Smaller")
                            }
                            IconButton(onClick = { reflowFontSizeSp = (reflowFontSizeSp + 2f).coerceAtMost(28f) }) {
                                Icon(Icons.Default.TextIncrease, contentDescription = "Larger")
                            }
                        }
                    }
                    if (isLoadingReflow) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        SelectionContainer(modifier = Modifier.weight(1f)) {
                            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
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
                    }
                    Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        OutlinedButton(enabled = currentPageIndex > 0, onClick = { jumpToPage(currentPageIndex - 1, false) }) { Text("Previous") }
                        Button(enabled = currentPageIndex < totalPages - 1, onClick = { jumpToPage(currentPageIndex + 1, false) }) { Text("Next") }
                    }
                }
            } else if (horizontalBookMode) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    userScrollEnabled = zoomScale <= 1.05f && activeTool == EditorTool.NONE
                ) { pageIdx ->
                    Box(modifier = Modifier.fillMaxSize().padding(6.dp), contentAlignment = Alignment.Center) {
                        PdfPageView(
                            pageIndex = pageIdx,
                            engine = viewerEngine,
                            targetWidthPx = screenWidthPx,
                            cropMargins = cropMargins,
                            columnSnap = columnSnap,
                            colorMode = colorMode,
                            zoomScale = zoomScale,
                            panOffset = panOffset,
                            onZoomChange = { s, p -> zoomScale = s; panOffset = p },
                            activeTool = activeTool,
                            activeHighlightColor = activeHighlightColor,
                            pageHighlights = highlights.filter { it.pageIndex == pageIdx },
                            pageStrokes = inkStrokes.filter { it.pageIndex == pageIdx },
                            pageNotes = stickyNotes.filter { it.pageIndex == pageIdx },
                            pageTextBoxes = textBoxes.filter { it.pageIndex == pageIdx },
                            pageSignatures = signatures.filter { it.pageIndex == pageIdx },
                            onTapToggleFullScreen = { if (activeTool == EditorTool.NONE) fullScreenMode = !fullScreenMode },
                            onLongPressSelectText = { openSelectAndCopyForCurrentPage() },
                            onTapExistingNote = { editingNote = it },
                            onAddHighlight = { highlights.add(it); undoStack.add("H" to it.id); persistAnnotations() },
                            onAddStroke = { inkStrokes.add(it); undoStack.add("S" to it.id); persistAnnotations() },
                            onTapNote = { x, y -> pendingNotePos = Triple(pageIdx, x, y) },
                            onTapTextBox = { x, y -> pendingTextBoxPos = Triple(pageIdx, x, y) },
                            onTapPlaceSignature = { x, y ->
                                if (savedSignatureStrokes.isNotEmpty()) {
                                    val sig = SignatureStamp(pageIndex = pageIdx, xFrac = x, yFrac = y, strokesFrac = savedSignatureStrokes)
                                    signatures.add(sig); undoStack.add("G" to sig.id); persistAnnotations(); activeTool = EditorTool.NONE
                                }
                            },
                            onCropShareRegion = { l, t, r, b ->
                                activeTool = EditorTool.NONE
                                scope.launch {
                                    val crisp = viewerEngine.renderCrispRegionCrop(pageIdx, l, t, r, b)
                                    if (crisp != null) shareCroppedTableBitmap(crisp, pageIdx)
                                }
                            }
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    userScrollEnabled = zoomScale <= 1.05f && activeTool == EditorTool.NONE,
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
                            zoomScale = zoomScale,
                            panOffset = panOffset,
                            onZoomChange = { s, p -> zoomScale = s; panOffset = p },
                            activeTool = activeTool,
                            activeHighlightColor = activeHighlightColor,
                            pageHighlights = highlights.filter { it.pageIndex == pageIdx },
                            pageStrokes = inkStrokes.filter { it.pageIndex == pageIdx },
                            pageNotes = stickyNotes.filter { it.pageIndex == pageIdx },
                            pageTextBoxes = textBoxes.filter { it.pageIndex == pageIdx },
                            pageSignatures = signatures.filter { it.pageIndex == pageIdx },
                            onTapToggleFullScreen = { if (activeTool == EditorTool.NONE) fullScreenMode = !fullScreenMode },
                            onLongPressSelectText = { openSelectAndCopyForCurrentPage() },
                            onTapExistingNote = { editingNote = it },
                            onAddHighlight = { highlights.add(it); undoStack.add("H" to it.id); persistAnnotations() },
                            onAddStroke = { inkStrokes.add(it); undoStack.add("S" to it.id); persistAnnotations() },
                            onTapNote = { x, y -> pendingNotePos = Triple(pageIdx, x, y) },
                            onTapTextBox = { x, y -> pendingTextBoxPos = Triple(pageIdx, x, y) },
                            onTapPlaceSignature = { x, y ->
                                if (savedSignatureStrokes.isNotEmpty()) {
                                    val sig = SignatureStamp(pageIndex = pageIdx, xFrac = x, yFrac = y, strokesFrac = savedSignatureStrokes)
                                    signatures.add(sig); undoStack.add("G" to sig.id); persistAnnotations(); activeTool = EditorTool.NONE
                                }
                            },
                            onCropShareRegion = { l, t, r, b ->
                                activeTool = EditorTool.NONE
                                scope.launch {
                                    val crisp = viewerEngine.renderCrispRegionCrop(pageIdx, l, t, r, b)
                                    if (crisp != null) shareCroppedTableBitmap(crisp, pageIdx)
                                }
                            }
                        )
                    }
                }
            }

            if (!reflowMode && columnSnap != ColumnSnapMode.FULL_PAGE) {
                FloatingActionButton(
                    onClick = {
                        columnSnap = if (columnSnap == ColumnSnapMode.LEFT_COLUMN) ColumnSnapMode.RIGHT_COLUMN
                        else ColumnSnapMode.LEFT_COLUMN
                    },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
                ) {
                    Text(if (columnSnap == ColumnSnapMode.LEFT_COLUMN) "R →" else "← L", fontWeight = FontWeight.Bold)
                }
            }

            if (fullScreenMode) {
                FilledTonalIconButton(
                    onClick = { fullScreenMode = false },
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
                ) {
                    Icon(Icons.Default.FullscreenExit, contentDescription = "Exit Full Screen")
                }
            }

            jumpBackPage?.let { prevPage ->
                if (prevPage != currentPageIndex && !fullScreenMode) {
                    ExtendedFloatingActionButton(
                        onClick = {
                            val target = prevPage
                            jumpBackPage = null
                            jumpToPage(target, recordJumpBack = false)
                        },
                        modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                        icon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) },
                        text = { Text("Back to p.${prevPage + 1}") }
                    )
                }
            }
        }
    }

    // Select & Copy Text Dialog (triggered by "Select Text" button OR long-pressing any page!)
    if (showSelectCopyDialog) {
        AlertDialog(
            onDismissRequest = { showSelectCopyDialog = false },
            title = { Text("Select & Copy Text • Page ${currentPageIndex + 1}") },
            text = {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    Text(
                        "Long-press any word below to select & copy, or tap Copy All.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    if (isLoadingSelectCopy) {
                        Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        SelectionContainer {
                            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                                Text(selectCopyText, style = MaterialTheme.typography.bodyMedium, lineHeight = 22.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isLoadingSelectCopy && selectCopyText.isNotBlank(),
                    onClick = {
                        clipboard.setText(AnnotatedString(selectCopyText))
                        showSelectCopyDialog = false
                        scope.launch { snackbarHostState.showSnackbar("Copied page ${currentPageIndex + 1} text!") }
                    }
                ) { Text("Copy All") }
            },
            dismissButton = {
                TextButton(onClick = { showSelectCopyDialog = false }) { Text("Close") }
            }
        )
    }

    // In-Reader Table of Contents (Chapters) Dialog
    if (showTocDialog) {
        var tocSearch by remember { mutableStateOf("") }
        var tocChapters by remember { mutableStateOf<List<ChapterNode>>(emptyList()) }
        var loadingToc by remember { mutableStateOf(true) }

        LaunchedEffect(book.id) {
            loadingToc = true
            val cached = store.loadCachedOutline(book.id)
            tocChapters = if (!cached.isNullOrEmpty()) cached
            else {
                val fresh = runCatching { splitterEngine.readOutline(Uri.parse(book.uriString), totalPages) }.getOrDefault(emptyList())
                if (fresh.isNotEmpty()) store.saveCachedOutline(book.id, fresh)
                fresh
            }
            loadingToc = false
        }

        val shownToc = remember(tocChapters, tocSearch) {
            SmallAiBrainEngine.semanticFilterChapters(tocChapters, tocSearch)
        }

        AlertDialog(
            onDismissRequest = { showTocDialog = false },
            title = { Text("Table of Contents") },
            text = {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    OutlinedTextField(
                        value = tocSearch,
                        onValueChange = { tocSearch = it },
                        placeholder = { Text("Smart chapter search...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    if (loadingToc) {
                        Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(shownToc, key = { it.id }) { ch ->
                                Card(
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        showTocDialog = false
                                        jumpToPage(ch.startPage - 1)
                                    }
                                ) {
                                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(ch.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), maxLines = 2)
                                        Spacer(Modifier.width(6.dp))
                                        Text("p.${ch.startPage}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showTocDialog = false }) { Text("Close") } }
        )
    }

    // Study Notes, Highlights & Bookmarked Pages Drawer
    if (showRevisionSheet) {
        AlertDialog(
            onDismissRequest = { showRevisionSheet = false },
            title = { Text("Bookmarks, Notes & Highlights") },
            text = {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    Text(
                        "${bookmarkedPages.size} bookmarks  •  ${stickyNotes.size} notes  •  ${highlights.size} highlights",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (bookmarkedPages.isNotEmpty()) {
                            item { Text("Bookmarked Pages", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold) }
                            items(bookmarkedPages.sorted(), key = { "bm_$it" }) { pIdx ->
                                Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().clickable {
                                    showRevisionSheet = false; jumpToPage(pIdx)
                                }) {
                                    Text("Bookmark • Page ${pIdx + 1}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                                }
                            }
                        }
                        if (stickyNotes.isNotEmpty()) {
                            item { Text("Sticky Notes", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold) }
                            items(stickyNotes.sortedBy { it.pageIndex }, key = { it.id }) { note ->
                                Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().clickable {
                                    showRevisionSheet = false; jumpToPage(note.pageIndex)
                                }) {
                                    Column(Modifier.padding(10.dp)) {
                                        Text("Page ${note.pageIndex + 1}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                        Text(note.text, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        if (highlights.isNotEmpty()) {
                            item { Text("Highlighted Pages", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold) }
                            items(highlights.sortedBy { it.pageIndex }.distinctBy { it.pageIndex }, key = { "hl_${it.pageIndex}" }) { hl ->
                                Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().clickable {
                                    showRevisionSheet = false; jumpToPage(hl.pageIndex)
                                }) {
                                    Text("Highlighted Page ${hl.pageIndex + 1} — tap to jump", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = stickyNotes.isNotEmpty() || highlights.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            runCatching {
                                val exported = studyExportEngine.exportRevisionSummaryPdf(
                                    book = book,
                                    annotations = BookAnnotations(highlights.toList(), inkStrokes.toList(), stickyNotes.toList(), textBoxes.toList(), signatures.toList(), bookmarkedPages.toList())
                                )
                                store.recordExport(exported)
                                exported
                            }.onSuccess { exported ->
                                showRevisionSheet = false
                                snackbarHostState.showSnackbar("Saved: ${exported.fileName}")
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar(err.message ?: "Export failed")
                            }
                        }
                    }
                ) { Text("Export Summary PDF") }
            },
            dismissButton = { TextButton(onClick = { showRevisionSheet = false }) { Text("Close") } }
        )
    }

    // View / Edit / Delete Existing Sticky Note when tapped directly on the page!
    editingNote?.let { existing ->
        var editText by remember(existing.id) { mutableStateOf(existing.text) }
        AlertDialog(
            onDismissRequest = { editingNote = null },
            title = { Text("Sticky Note • Page ${existing.pageIndex + 1}") },
            text = {
                OutlinedTextField(value = editText, onValueChange = { editText = it }, minLines = 3)
            },
            confirmButton = {
                Button(onClick = {
                    val idx = stickyNotes.indexOfFirst { it.id == existing.id }
                    if (idx >= 0) stickyNotes[idx] = existing.copy(text = editText.trim())
                    persistAnnotations()
                    editingNote = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = {
                    stickyNotes.removeAll { it.id == existing.id }
                    persistAnnotations()
                    editingNote = null
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        )
    }

    // Add New Typed Text Box Dialog
    pendingTextBoxPos?.let { (pIdx, xFrac, yFrac) ->
        var boxText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pendingTextBoxPos = null },
            title = { Text("Add Typed Text (Page ${pIdx + 1})") },
            text = {
                OutlinedTextField(value = boxText, onValueChange = { boxText = it }, label = { Text("Text label") }, singleLine = true)
            },
            confirmButton = {
                Button(onClick = {
                    if (boxText.isNotBlank()) {
                        val tb = TextBoxAnnotation(pageIndex = pIdx, xFrac = xFrac, yFrac = yFrac, text = boxText.trim())
                        textBoxes.add(tb)
                        undoStack.add("T" to tb.id)
                        persistAnnotations()
                    }
                    pendingTextBoxPos = null
                    activeTool = EditorTool.NONE
                }) { Text("Place Text") }
            },
            dismissButton = { TextButton(onClick = { pendingTextBoxPos = null }) { Text("Cancel") } }
        )
    }

    if (showSignaturePad) {
        val padStrokes = remember { mutableStateListOf<List<Pair<Float, Float>>>() }
        var liveStroke by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
        AlertDialog(
            onDismissRequest = { showSignaturePad = false },
            title = { Text("Draw Your Signature") },
            text = {
                Column {
                    Text("Sign once—PDF360 saves it so you can stamp it on any page in 1 tap.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp)
                            .background(Color.White, RoundedCornerShape(10.dp))
                            .border(1.dp, Color.Gray, RoundedCornerShape(10.dp))
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragStart = { start -> if (size.width > 0 && size.height > 0) liveStroke = listOf(start.x / size.width to start.y / size.height) },
                                    onDrag = { change, _ -> change.consume(); if (size.width > 0 && size.height > 0) liveStroke = liveStroke + (change.position.x / size.width to change.position.y / size.height) },
                                    onDragEnd = { if (liveStroke.size > 1) padStrokes.add(liveStroke); liveStroke = emptyList() }
                                )
                            }
                    ) {
                        (padStrokes + listOfNotNull(liveStroke.takeIf { it.size > 1 })).forEach { pts ->
                            val path = Path().apply {
                                moveTo(pts.first().first * size.width, pts.first().second * size.height)
                                pts.drop(1).forEach { (xf, yf) -> lineTo(xf * size.width, yf * size.height) }
                            }
                            drawPath(path, color = Color(0xFF142D5F), style = Stroke(width = 5f))
                        }
                    }
                }
            },
            confirmButton = {
                Button(enabled = padStrokes.isNotEmpty(), onClick = {
                    savedSignatureStrokes = padStrokes.toList()
                    annotationStore.saveReusableSignature(savedSignatureStrokes)
                    showSignaturePad = false
                    activeTool = EditorTool.SIGNATURE
                }) { Text("Save Signature") }
            },
            dismissButton = { TextButton(onClick = { padStrokes.clear(); showSignaturePad = false }) { Text("Cancel") } }
        )
    }

    if (showSearchDialog) {
        ChapterGroupedSearchDialog(
            book = book,
            currentPage1Based = currentPageIndex + 1,
            store = store,
            searchEngine = textSearchEngine,
            onDismiss = { showSearchDialog = false },
            onJumpToHit = { hitPage -> showSearchDialog = false; jumpToPage(hitPage) }
        )
    }

    if (showJumpDialog) {
        var pageInput by remember { mutableStateOf("${currentPageIndex + 1}") }
        AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            title = { Text("Jump to Page (1 – $totalPages)") },
            text = {
                OutlinedTextField(value = pageInput, onValueChange = { pageInput = it.filter { ch -> ch.isDigit() } }, label = { Text("Page Number") }, singleLine = true)
            },
            confirmButton = {
                Button(onClick = {
                    val target = (pageInput.toIntOrNull() ?: 1).coerceIn(1, totalPages) - 1
                    showJumpDialog = false
                    jumpToPage(target)
                }) { Text("Go") }
            },
            dismissButton = { TextButton(onClick = { showJumpDialog = false }) { Text("Cancel") } }
        )
    }

    pendingNotePos?.let { (pIdx, xFrac, yFrac) ->
        var noteText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pendingNotePos = null },
            title = { Text("Add Sticky Note (Page ${pIdx + 1})") },
            text = { OutlinedTextField(value = noteText, onValueChange = { noteText = it }, label = { Text("Note") }, minLines = 3) },
            confirmButton = {
                Button(onClick = {
                    if (noteText.isNotBlank()) {
                        val n = StickyNoteItem(pageIndex = pIdx, xFrac = xFrac, yFrac = yFrac, text = noteText.trim())
                        stickyNotes.add(n)
                        undoStack.add("N" to n.id)
                        persistAnnotations()
                    }
                    pendingNotePos = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { pendingNotePos = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ToolToggleIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    active: Boolean,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick) {
        Icon(imageVector = icon, contentDescription = description, tint = if (active) MaterialTheme.colorScheme.primary else LocalContentColor.current)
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
                OutlinedTextField(value = query, onValueChange = { query = it }, placeholder = { Text("Search keyword (e.g. Heart Failure)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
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
                            ) { done, total -> progressText = "Scanned $done / $total pages..." }
                            isSearching = false
                            progressText = if (groups.isEmpty()) "No matches found in scanned range." else ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (isSearching) progressText else "Search") }
                Spacer(Modifier.height(8.dp))
                if (progressText.isNotBlank() && !isSearching) {
                    Text(progressText, style = MaterialTheme.typography.bodySmall)
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        groups.forEach { group ->
                            item(key = "hdr_${group.chapterTitle}") {
                                Text("${group.chapterTitle} (${group.hits.size})", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            }
                            items(group.hits, key = { "${group.chapterTitle}_${it.pageIndexZeroBased}" }) { hit ->
                                Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().clickable { onJumpToHit(hit.pageIndexZeroBased) }) {
                                    Column(Modifier.padding(10.dp)) {
                                        Text("Page ${hit.pageIndexZeroBased + 1}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                        Text(hit.snippet, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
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
    zoomScale: Float,
    panOffset: Offset,
    onZoomChange: (Float, Offset) -> Unit,
    activeTool: EditorTool,
    activeHighlightColor: HighlightColorOption,
    pageHighlights: List<HighlightRect>,
    pageStrokes: List<InkStroke>,
    pageNotes: List<StickyNoteItem>,
    pageTextBoxes: List<TextBoxAnnotation>,
    pageSignatures: List<SignatureStamp>,
    onTapToggleFullScreen: () -> Unit,
    onLongPressSelectText: () -> Unit,
    onTapExistingNote: (StickyNoteItem) -> Unit,
    onAddHighlight: (HighlightRect) -> Unit,
    onAddStroke: (InkStroke) -> Unit,
    onTapNote: (Float, Float) -> Unit,
    onTapTextBox: (Float, Float) -> Unit,
    onTapPlaceSignature: (Float, Float) -> Unit,
    onCropShareRegion: (Float, Float, Float, Float) -> Unit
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

    Card(shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer(
                    scaleX = zoomScale,
                    scaleY = zoomScale,
                    translationX = panOffset.x,
                    translationY = panOffset.y
                )
        ) {
            val bmp = displayBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Page ${pageIndex + 1}",
                    contentScale = ContentScale.FillWidth,
                    colorFilter = colorFilter,
                    modifier = Modifier.fillMaxWidth()
                )

                // Typed Text Box overlays rendered crisply
                pageTextBoxes.forEach { tb ->
                    BoxWithConstraints(modifier = Modifier.matchParentSize()) {
                        Surface(
                            color = Color(0xEEFFF8E1),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.offset(
                                x = (maxWidth * tb.xFrac).coerceIn(4.dp, maxWidth - 80.dp),
                                y = (maxHeight * tb.yFrac).coerceIn(4.dp, maxHeight - 28.dp)
                            )
                        ) {
                            Text(
                                text = tb.text,
                                color = Color(0xFF142D5F),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                val overlayModifier = Modifier
                    .matchParentSize()
                    .let { mod ->
                        when (activeTool) {
                            EditorTool.HIGHLIGHT, EditorTool.UNDERLINE, EditorTool.CROP_SHARE ->
                                mod.pointerInput(pageIndex, activeTool, activeHighlightColor) {
                                    detectDragGestures(
                                        onDragStart = { start -> dragStart = start; dragEnd = start },
                                        onDrag = { change, _ -> change.consume(); dragEnd = change.position },
                                        onDragEnd = {
                                            val s = dragStart
                                            val e = dragEnd
                                            if (s != null && e != null && size.width > 0 && size.height > 0) {
                                                val lf = minOf(s.x, e.x) / size.width
                                                val tf = minOf(s.y, e.y) / size.height
                                                val rf = maxOf(s.x, e.x) / size.width
                                                val bf = maxOf(s.y, e.y) / size.height
                                                if (activeTool == EditorTool.CROP_SHARE) {
                                                    onCropShareRegion(lf, tf, rf, bf)
                                                } else {
                                                    onAddHighlight(
                                                        HighlightRect(
                                                            pageIndex = pageIndex,
                                                            leftFrac = lf,
                                                            topFrac = tf,
                                                            rightFrac = rf,
                                                            bottomFrac = bf,
                                                            colorArgb = activeHighlightColor.argb,
                                                            isUnderline = activeTool == EditorTool.UNDERLINE
                                                        )
                                                    )
                                                }
                                            }
                                            dragStart = null; dragEnd = null
                                        }
                                    )
                                }

                            EditorTool.INK -> mod.pointerInput(pageIndex, activeTool) {
                                detectDragGestures(
                                    onDragStart = { start -> if (size.width > 0 && size.height > 0) currentStroke = listOf(start.x / size.width to start.y / size.height) },
                                    onDrag = { change, _ -> change.consume(); if (size.width > 0 && size.height > 0) currentStroke = currentStroke + (change.position.x / size.width to change.position.y / size.height) },
                                    onDragEnd = { if (currentStroke.size > 1) onAddStroke(InkStroke(pageIndex = pageIndex, pointsFrac = currentStroke)); currentStroke = emptyList() }
                                )
                            }

                            EditorTool.NOTE -> mod.pointerInput(pageIndex, activeTool) {
                                detectTapGestures { pos -> if (size.width > 0 && size.height > 0) onTapNote(pos.x / size.width, pos.y / size.height) }
                            }

                            EditorTool.TEXT_BOX -> mod.pointerInput(pageIndex, activeTool) {
                                detectTapGestures { pos -> if (size.width > 0 && size.height > 0) onTapTextBox(pos.x / size.width, pos.y / size.height) }
                            }

                            EditorTool.SIGNATURE -> mod.pointerInput(pageIndex, activeTool) {
                                detectTapGestures { pos -> if (size.width > 0 && size.height > 0) onTapPlaceSignature(pos.x / size.width, pos.y / size.height) }
                            }

                            EditorTool.NONE -> mod
                                .pointerInput(pageIndex, pageNotes, zoomScale) {
                                    detectTapGestures(
                                        onTap = { pos ->
                                            val hitNote = if (size.width > 0 && size.height > 0) {
                                                pageNotes.firstOrNull { n ->
                                                    val dx = (n.xFrac * size.width) - pos.x
                                                    val dy = (n.yFrac * size.height) - pos.y
                                                    dx * dx + dy * dy <= 42f * 42f
                                                }
                                            } else null
                                            if (hitNote != null) onTapExistingNote(hitNote)
                                            else onTapToggleFullScreen()
                                        },
                                        onDoubleTap = {
                                            if (zoomScale > 1.05f) onZoomChange(1f, Offset.Zero)
                                            else onZoomChange(2.2f, Offset.Zero)
                                        },
                                        onLongPress = { onLongPressSelectText() }
                                    )
                                }
                                .pointerInput(pageIndex, zoomScale, panOffset) {
                                    awaitEachGesture {
                                        awaitFirstDown(requireUnconsumed = false)
                                        var currentScale = zoomScale
                                        var currentPan = panOffset
                                        do {
                                            val event = awaitPointerEvent()
                                            val pressedCount = event.changes.count { it.pressed }
                                            if (pressedCount >= 2) {
                                                val zoomFactor = event.calculateZoom()
                                                val panDelta = event.calculatePan()
                                                val newScale = (currentScale * zoomFactor).coerceIn(1f, 4f)
                                                val maxX = size.width * (newScale - 1f) / 2f
                                                val maxY = size.height * (newScale - 1f) / 2f
                                                val newPan = if (newScale <= 1.02f) Offset.Zero else Offset(
                                                    (currentPan.x + panDelta.x).coerceIn(-maxX, maxX),
                                                    (currentPan.y + panDelta.y).coerceIn(-maxY, maxY)
                                                )
                                                currentScale = newScale
                                                currentPan = newPan
                                                onZoomChange(newScale, newPan)
                                                event.changes.forEach { it.consume() }
                                            }
                                        } while (event.changes.any { it.pressed })
                                    }
                                }
                                .let { m ->
                                    if (zoomScale > 1.05f) {
                                        m.pointerInput(pageIndex, zoomScale, panOffset) {
                                            detectDragGestures { change, dragAmount ->
                                                change.consume()
                                                val maxX = size.width * (zoomScale - 1f) / 2f
                                                val maxY = size.height * (zoomScale - 1f) / 2f
                                                val nx = (panOffset.x + dragAmount.x).coerceIn(-maxX, maxX)
                                                val ny = (panOffset.y + dragAmount.y).coerceIn(-maxY, maxY)
                                                onZoomChange(zoomScale, Offset(nx, ny))
                                            }
                                        }
                                    } else m
                                }
                        }
                    }

                Canvas(modifier = overlayModifier) {
                    pageHighlights.forEach { h ->
                        val top = if (h.isUnderline) h.bottomFrac * size.height - 5f else h.topFrac * size.height
                        val height = if (h.isUnderline) 5f else (h.bottomFrac - h.topFrac) * size.height
                        drawRect(
                            color = Color(if (h.isUnderline) (h.colorArgb or 0xDD000000) else h.colorArgb),
                            topLeft = Offset(h.leftFrac * size.width, top),
                            size = Size((h.rightFrac - h.leftFrac) * size.width, height)
                        )
                    }
                    val s = dragStart
                    val e = dragEnd
                    if (s != null && e != null) {
                        val previewColor = if (activeTool == EditorTool.CROP_SHARE) Color(0x4400BCD4) else Color(activeHighlightColor.argb)
                        drawRect(
                            color = previewColor,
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
                        drawCircle(color = Color(0xFFFFB300), radius = 18f, center = Offset(n.xFrac * size.width, n.yFrac * size.height))
                    }
                    pageSignatures.forEach { sig ->
                        val sw = size.width * 0.24f
                        val sh = size.height * 0.08f
                        val bx = sig.xFrac * size.width - sw / 2f
                        val by = sig.yFrac * size.height - sh / 2f
                        sig.strokesFrac.forEach { pts ->
                            if (pts.size > 1) {
                                val path = Path().apply {
                                    moveTo(bx + pts.first().first * sw, by + pts.first().second * sh)
                                    pts.drop(1).forEach { (xf, yf) -> lineTo(bx + xf * sw, by + yf * sh) }
                                }
                                drawPath(path, color = Color(0xFF142D5F), style = Stroke(width = 4f))
                            }
                        }
                    }
                }
            } else {
                Box(modifier = Modifier.fillMaxWidth().height(420.dp), contentAlignment = Alignment.Center) {
                    Text("Page ${pageIndex + 1}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

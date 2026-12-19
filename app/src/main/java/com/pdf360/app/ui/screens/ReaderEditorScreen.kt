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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.pdf360.app.data.AnnotationStore
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.*
import com.pdf360.app.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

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

private fun visibleWindowForPage(bounds: PageCropBounds, columnSnap: ColumnSnapMode): PageCropBounds {
    val colLeft = when (columnSnap) {
        ColumnSnapMode.FULL_PAGE -> 0f
        ColumnSnapMode.LEFT_COLUMN -> 0f
        ColumnSnapMode.RIGHT_COLUMN -> 0.46f
    }
    val colWidth = when (columnSnap) {
        ColumnSnapMode.FULL_PAGE -> 1f
        ColumnSnapMode.LEFT_COLUMN -> 0.54f
        ColumnSnapMode.RIGHT_COLUMN -> 0.54f
    }
    return PageCropBounds(
        leftFrac = bounds.leftFrac + colLeft * bounds.widthFrac,
        topFrac = bounds.topFrac,
        widthFrac = (bounds.widthFrac * colWidth).coerceAtLeast(0.05f),
        heightFrac = bounds.heightFrac.coerceAtLeast(0.05f)
    )
}

private data class PageTextSelection(
    val pageIndex: Int,
    val words: List<WordBox>,
    val startWordIdx: Int,
    val endWordIdx: Int
) {
    val minIdx: Int get() = minOf(startWordIdx, endWordIdx).coerceIn(0, (words.size - 1).coerceAtLeast(0))
    val maxIdx: Int get() = maxOf(startWordIdx, endWordIdx).coerceIn(0, (words.size - 1).coerceAtLeast(0))
    val selectedBoxes: List<WordBox>
        get() = if (words.isEmpty()) emptyList() else words.subList(minIdx, maxIdx + 1)
    val selectedText: String
        get() = selectedBoxes.joinToString(" ") { it.text }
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
    val textSearchEngine = remember(book.uriString) { TextAndSearchEngine(context) }
    val annotationStore = remember { AnnotationStore(context) }
    val studyExportEngine = remember { StudyExportEngine(context) }
    val utilityEngine = remember { PdfUtilityEngine(context) }

    var totalPages by remember(book.uriString) { mutableIntStateOf(book.pageCount.coerceAtLeast(1)) }
    var isOpening by remember(book.uriString) { mutableStateOf(true) }
    var cropMargins by remember { mutableStateOf(true) }
    var colorMode by remember { mutableStateOf(ReaderColorMode.ORIGINAL) }
    var columnSnap by remember { mutableStateOf(ColumnSnapMode.FULL_PAGE) }
    var horizontalBookMode by remember { mutableStateOf(false) }
    var activeTool by remember { mutableStateOf(EditorTool.NONE) }
    var activeHighlightColor by remember { mutableStateOf(HighlightColorOption.YELLOW) }
    var sPenAutoDraw by remember { mutableStateOf(true) }

    // Zoom state (1.0x .. 5.0x)
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    // Clean Chrome & Panels
    var fullScreenMode by remember { mutableStateOf(false) }
    var showAnnotateBar by remember { mutableStateOf(false) }
    var showViewSheet by remember { mutableStateOf(false) }
    var showMoreSheet by remember { mutableStateOf(false) }
    var keepScreenOn by remember { mutableStateOf(true) }
    var reflowMode by remember { mutableStateOf(false) }
    var reflowFontSizeSp by remember { mutableFloatStateOf(17f) }
    var reflowText by remember { mutableStateOf("") }
    var isLoadingReflow by remember { mutableStateOf(false) }

    // Direct On-Page Text Selection
    var activeSelection by remember(book.uriString) { mutableStateOf<PageTextSelection?>(null) }

    // In-Reader Floating Search Bar State
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var activeSearchQuery by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }
    var searchProgressText by remember { mutableStateOf("") }
    val searchHits = remember(book.uriString) { mutableStateListOf<SearchHit>() }
    var activeHitIndex by remember { mutableIntStateOf(-1) }
    var showSearchListDialog by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    // Cached Chapters (for instant TOC & live scrubber chapter bubble)
    var cachedChapters by remember(book.id) { mutableStateOf<List<ChapterNode>>(emptyList()) }
    var isLoadingToc by remember(book.id) { mutableStateOf(false) }

    // Dialogs & Sheets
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
    val undoStack = remember(book.id) { mutableStateListOf<Pair<String, String>>() }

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

    val currentChapterTitle by remember(currentPageIndex, cachedChapters) {
        derivedStateOf {
            val p1 = currentPageIndex + 1
            cachedChapters.lastOrNull { p1 in it.startPage..it.endPage }?.title.orEmpty()
        }
    }

    fun jumpToPage(targetZeroBased: Int, recordJumpBack: Boolean = true) {
        val clamped = targetZeroBased.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        if (recordJumpBack && clamped != currentPageIndex) jumpBackPage = currentPageIndex
        zoomScale = 1f
        panOffset = Offset.Zero
        activeSelection = null
        viewerEngine.clearHiResCache()
        scope.launch {
            if (horizontalBookMode) pagerState.scrollToPage(clamped)
            else listState.scrollToItem(clamped)
        }
    }

    // Auto-dismiss "Back to p.X" pill after 8 seconds so it never blocks text
    LaunchedEffect(jumpBackPage) {
        if (jumpBackPage != null) {
            delay(8000L)
            jumpBackPage = null
        }
    }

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

    // Open viewer immediately, then warm persistent text/search/TOC session quietly in background
    LaunchedEffect(book.uriString) {
        isOpening = true
        val uri = Uri.parse(book.uriString)
        totalPages = runCatching { viewerEngine.open(uri) }
            .getOrDefault(book.pageCount).coerceAtLeast(1)
        isOpening = false

        launch(Dispatchers.IO) {
            val cached = store.loadCachedOutline(book.id)
            if (!cached.isNullOrEmpty()) {
                cachedChapters = cached
            }
            val ready = textSearchEngine.ensureSession(uri)
            if (ready && cached.isNullOrEmpty()) {
                isLoadingToc = true
                val fresh = runCatching { textSearchEngine.readOutlineFromSession(uri, totalPages) }.getOrDefault(emptyList())
                if (fresh.isNotEmpty()) {
                    store.saveCachedOutline(book.id, fresh)
                    cachedChapters = fresh
                }
                isLoadingToc = false
            }
        }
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
            searchJob?.cancel()
            store.updateReadingProgress(book.id, currentPageIndex)
            viewerEngine.close()
            textSearchEngine.closeSession()
        }
    }

    fun startInReaderSearch(queryToRun: String) {
        val trimmed = queryToRun.trim()
        if (trimmed.length < 2) return
        searchJob?.cancel()
        activeSearchQuery = trimmed
        searchHits.clear()
        activeHitIndex = -1
        isSearching = true
        searchProgressText = "0/$totalPages"

        searchJob = scope.launch {
            val uri = Uri.parse(book.uriString)
            val chapters = cachedChapters.ifEmpty { store.loadCachedOutline(book.id).orEmpty() }
            textSearchEngine.searchFullBook(
                uri = uri,
                query = trimmed,
                chapters = chapters,
                currentPage1Based = currentPageIndex + 1,
                maxHits = 250,
                onHitFound = { hit ->
                    scope.launch {
                        searchHits.add(hit)
                        if (activeHitIndex < 0) {
                            activeHitIndex = 0
                            if (hit.pageIndexZeroBased != currentPageIndex) {
                                jumpToPage(hit.pageIndexZeroBased, recordJumpBack = true)
                            }
                        }
                    }
                },
                onScanProgress = { done, total ->
                    scope.launch { searchProgressText = "$done/$total" }
                }
            )
            isSearching = false
            if (searchHits.isEmpty()) {
                snackbarHostState.showSnackbar("No matches found for \"$trimmed\"")
            }
        }
    }

    fun stepSearchHit(delta: Int) {
        if (searchHits.isEmpty()) return
        val next = (activeHitIndex + delta + searchHits.size) % searchHits.size
        activeHitIndex = next
        jumpToPage(searchHits[next].pageIndexZeroBased, recordJumpBack = false)
    }

    fun closeSearchBar() {
        searchJob?.cancel()
        showSearchBar = false
        isSearching = false
        activeSearchQuery = ""
        searchHits.clear()
        activeHitIndex = -1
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

    fun handleLongPressWord(pageIdx: Int, fullPageX: Float, fullPageY: Float) {
        scope.launch {
            val words = textSearchEngine.extractPageWords(Uri.parse(book.uriString), pageIdx)
            if (words.isEmpty()) {
                snackbarHostState.showSnackbar("Scanned page — no selectable text layer")
                return@launch
            }
            val nearestIdx = findNearestWordIndex(words, fullPageX, fullPageY)
            if (nearestIdx >= 0) {
                activeSelection = PageTextSelection(pageIdx, words, nearestIdx, nearestIdx)
                fullScreenMode = false
            }
        }
    }

    fun handleTapWhileSelecting(pageIdx: Int, fullPageX: Float, fullPageY: Float) {
        val sel = activeSelection ?: return
        if (sel.pageIndex != pageIdx) {
            activeSelection = null
            return
        }
        val nearestIdx = findNearestWordIndex(sel.words, fullPageX, fullPageY, maxDist = 0.08f)
        if (nearestIdx >= 0) {
            activeSelection = sel.copy(endWordIdx = nearestIdx)
        } else {
            activeSelection = null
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
                            Column(modifier = Modifier.clickable { showJumpDialog = true }) {
                                Text(
                                    book.shortBookName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                val subtitle = buildString {
                                    append("p.${currentPageIndex + 1} / $totalPages")
                                    if (zoomScale > 1.05f) append(" • ${String.format("%.1fx", zoomScale)}")
                                    else if (currentChapterTitle.isNotBlank()) append(" • $currentChapterTitle")
                                }
                                Text(
                                    subtitle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        actions = {
                            IconButton(onClick = {
                                if (showSearchBar) closeSearchBar() else showSearchBar = true
                            }) {
                                Icon(
                                    Icons.Default.Search,
                                    contentDescription = "Search",
                                    tint = if (showSearchBar) MaterialTheme.colorScheme.primary else LocalContentColor.current
                                )
                            }
                            IconButton(onClick = { showTocDialog = true }) {
                                Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = "Contents")
                            }
                            IconButton(onClick = {
                                if (isCurrentPageBookmarked) bookmarkedPages.remove(currentPageIndex)
                                else bookmarkedPages.add(currentPageIndex)
                                persistAnnotations()
                            }) {
                                Icon(
                                    imageVector = if (isCurrentPageBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                    contentDescription = "Bookmark",
                                    tint = if (isCurrentPageBookmarked) MaterialTheme.colorScheme.secondary else LocalContentColor.current
                                )
                            }
                            IconButton(onClick = onOpenSplitter) {
                                Icon(Icons.Default.ContentCut, contentDescription = "Split")
                            }
                        }
                    )

                    // Slim In-Reader Floating Search Bar (No blocking popup!)
                    AnimatedVisibility(visible = showSearchBar) {
                        Surface(tonalElevation = 6.dp, modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    placeholder = { Text("Find in book...", style = MaterialTheme.typography.bodySmall) },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodySmall,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(onSearch = { startInReaderSearch(searchQuery) }),
                                    modifier = Modifier.weight(1f)
                                )
                                if (isSearching) {
                                    Text(
                                        searchProgressText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 2.dp)
                                    )
                                } else if (searchHits.isNotEmpty()) {
                                    Text(
                                        "${activeHitIndex + 1}/${searchHits.size}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 2.dp)
                                    )
                                } else {
                                    IconButton(
                                        enabled = searchQuery.trim().length >= 2,
                                        onClick = { startInReaderSearch(searchQuery) }
                                    ) {
                                        Icon(Icons.Default.Search, contentDescription = "Run Search")
                                    }
                                }
                                if (searchHits.isNotEmpty()) {
                                    IconButton(onClick = { stepSearchHit(-1) }, modifier = Modifier.size(34.dp)) {
                                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous match")
                                    }
                                    IconButton(onClick = { stepSearchHit(1) }, modifier = Modifier.size(34.dp)) {
                                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next match")
                                    }
                                    IconButton(onClick = { showSearchListDialog = true }, modifier = Modifier.size(34.dp)) {
                                        Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = "All matches")
                                    }
                                }
                                IconButton(onClick = { closeSearchBar() }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Default.Close, contentDescription = "Close Search")
                                }
                            }
                        }
                    }

                    if (openTabs.size > 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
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
                                            modifier = Modifier.size(14.dp).clickable { onCloseTab(tab) }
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
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // Compact Floating Annotate Bar (ONLY visible when user taps Annotate!)
                        AnimatedVisibility(visible = showAnnotateBar) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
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
                                    ToolToggleIcon(Icons.Default.Title, "Text Box", activeTool == EditorTool.TEXT_BOX) {
                                        activeTool = if (activeTool == EditorTool.TEXT_BOX) EditorTool.NONE else EditorTool.TEXT_BOX
                                    }
                                    ToolToggleIcon(Icons.Default.CropFree, "Snap Table", activeTool == EditorTool.CROP_SHARE) {
                                        activeTool = if (activeTool == EditorTool.CROP_SHARE) EditorTool.NONE else EditorTool.CROP_SHARE
                                    }
                                    ToolToggleIcon(Icons.Default.EditNote, "Sign", activeTool == EditorTool.SIGNATURE) {
                                        if (savedSignatureStrokes.isEmpty()) showSignaturePad = true
                                        else activeTool = if (activeTool == EditorTool.SIGNATURE) EditorTool.NONE else EditorTool.SIGNATURE
                                    }
                                    IconButton(onClick = { performUndo() }, enabled = undoStack.isNotEmpty(), modifier = Modifier.size(38.dp)) {
                                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
                                    }
                                    IconButton(onClick = { clearCurrentPageMarkup() }, modifier = Modifier.size(38.dp)) {
                                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear Page")
                                    }
                                    IconButton(onClick = { activeTool = EditorTool.NONE; showAnnotateBar = false }, modifier = Modifier.size(38.dp)) {
                                        Icon(Icons.Default.Close, contentDescription = "Done Annotating")
                                    }
                                }
                                if (activeTool == EditorTool.HIGHLIGHT || activeTool == EditorTool.UNDERLINE) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Color:", style = MaterialTheme.typography.labelSmall)
                                        HighlightColorOption.entries.forEach { opt ->
                                            Box(
                                                modifier = Modifier
                                                    .size(20.dp)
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
                            }
                        }

                        // ONE sleek minimal bottom bar (~52 dp): compact page scrubber + 3 clean buttons
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                "${currentPageIndex + 1}/$totalPages",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { showJumpDialog = true }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )

                            if (totalPages > 1) {
                                Slider(
                                    value = currentPageIndex.toFloat(),
                                    onValueChange = { target -> jumpToPage(target.toInt(), recordJumpBack = jumpBackPage == null) },
                                    valueRange = 0f..(totalPages - 1).toFloat(),
                                    modifier = Modifier.weight(1f).height(28.dp)
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }

                            if (zoomScale > 1.05f) {
                                IconButton(
                                    onClick = { zoomScale = 1f; panOffset = Offset.Zero; viewerEngine.clearHiResCache() },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(Icons.Default.ZoomOutMap, contentDescription = "Reset Zoom", modifier = Modifier.size(20.dp))
                                }
                            }

                            IconButton(
                                onClick = {
                                    showAnnotateBar = !showAnnotateBar
                                    if (!showAnnotateBar) activeTool = EditorTool.NONE
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = "Annotate",
                                    tint = if (showAnnotateBar || activeTool != EditorTool.NONE) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            IconButton(
                                onClick = { showViewSheet = true },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Default.Tune, contentDescription = "View Options", modifier = Modifier.size(20.dp))
                            }

                            IconButton(
                                onClick = { showMoreSheet = true },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More", modifier = Modifier.size(20.dp))
                            }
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
                Column(modifier = Modifier.fillMaxSize().padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Reflow Mode • p.${currentPageIndex + 1}",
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
                    Box(modifier = Modifier.fillMaxSize().padding(4.dp), contentAlignment = Alignment.Center) {
                        PdfPageView(
                            pageIndex = pageIdx,
                            bookUri = Uri.parse(book.uriString),
                            engine = viewerEngine,
                            textSearchEngine = textSearchEngine,
                            targetWidthPx = screenWidthPx,
                            cropMargins = cropMargins,
                            columnSnap = columnSnap,
                            colorMode = colorMode,
                            zoomScale = zoomScale,
                            panOffset = panOffset,
                            onZoomChange = { s, p -> zoomScale = s; panOffset = p },
                            activeTool = activeTool,
                            activeHighlightColor = activeHighlightColor,
                            sPenAutoDraw = sPenAutoDraw,
                            activeSearchQuery = activeSearchQuery,
                            selectedWordBoxes = if (activeSelection?.pageIndex == pageIdx) activeSelection!!.selectedBoxes else emptyList(),
                            isSelectingText = activeSelection?.pageIndex == pageIdx,
                            pageHighlights = highlights.filter { it.pageIndex == pageIdx },
                            pageStrokes = inkStrokes.filter { it.pageIndex == pageIdx },
                            pageNotes = stickyNotes.filter { it.pageIndex == pageIdx },
                            pageTextBoxes = textBoxes.filter { it.pageIndex == pageIdx },
                            pageSignatures = signatures.filter { it.pageIndex == pageIdx },
                            onTapToggleFullScreen = { if (activeTool == EditorTool.NONE) fullScreenMode = !fullScreenMode },
                            onLongPressWordAt = { px, py -> handleLongPressWord(pageIdx, px, py) },
                            onTapWhileSelecting = { px, py -> handleTapWhileSelecting(pageIdx, px, py) },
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
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 6.dp, horizontal = 4.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(count = totalPages, key = { it }) { pageIdx ->
                        PdfPageView(
                            pageIndex = pageIdx,
                            bookUri = Uri.parse(book.uriString),
                            engine = viewerEngine,
                            textSearchEngine = textSearchEngine,
                            targetWidthPx = screenWidthPx,
                            cropMargins = cropMargins,
                            columnSnap = columnSnap,
                            colorMode = colorMode,
                            zoomScale = zoomScale,
                            panOffset = panOffset,
                            onZoomChange = { s, p -> zoomScale = s; panOffset = p },
                            activeTool = activeTool,
                            activeHighlightColor = activeHighlightColor,
                            sPenAutoDraw = sPenAutoDraw,
                            activeSearchQuery = activeSearchQuery,
                            selectedWordBoxes = if (activeSelection?.pageIndex == pageIdx) activeSelection!!.selectedBoxes else emptyList(),
                            isSelectingText = activeSelection?.pageIndex == pageIdx,
                            pageHighlights = highlights.filter { it.pageIndex == pageIdx },
                            pageStrokes = inkStrokes.filter { it.pageIndex == pageIdx },
                            pageNotes = stickyNotes.filter { it.pageIndex == pageIdx },
                            pageTextBoxes = textBoxes.filter { it.pageIndex == pageIdx },
                            pageSignatures = signatures.filter { it.pageIndex == pageIdx },
                            onTapToggleFullScreen = { if (activeTool == EditorTool.NONE) fullScreenMode = !fullScreenMode },
                            onLongPressWordAt = { px, py -> handleLongPressWord(pageIdx, px, py) },
                            onTapWhileSelecting = { px, py -> handleTapWhileSelecting(pageIdx, px, py) },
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

            // Floating Direct Text-Selection Action Pill (Copy | Highlight | Underline | Search | All | X)
            activeSelection?.let { sel ->
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    tonalElevation = 8.dp,
                    shadowElevation = 6.dp,
                    color = MaterialTheme.colorScheme.inverseSurface,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp, start = 12.dp, end = 12.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            TextButton(onClick = {
                                val txt = sel.selectedText
                                clipboard.setText(AnnotatedString(txt))
                                activeSelection = null
                                scope.launch { snackbarHostState.showSnackbar("Copied: ${txt.take(40)}") }
                            }) {
                                Text("Copy", color = MaterialTheme.colorScheme.inverseOnSurface, fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(onClick = {
                                val vis = visibleWindowForPage(viewerEngine.getCropBounds(sel.pageIndex, cropMargins), columnSnap)
                                sel.selectedBoxes.forEach { wb ->
                                    val rect = HighlightRect(
                                        pageIndex = sel.pageIndex,
                                        leftFrac = ((wb.leftFrac - vis.leftFrac) / vis.widthFrac).coerceIn(0f, 1f),
                                        topFrac = ((wb.topFrac - vis.topFrac) / vis.heightFrac).coerceIn(0f, 1f),
                                        rightFrac = ((wb.rightFrac - vis.leftFrac) / vis.widthFrac).coerceIn(0f, 1f),
                                        bottomFrac = ((wb.bottomFrac - vis.topFrac) / vis.heightFrac).coerceIn(0f, 1f),
                                        colorArgb = activeHighlightColor.argb,
                                        isUnderline = false
                                    )
                                    highlights.add(rect)
                                    undoStack.add("H" to rect.id)
                                }
                                persistAnnotations()
                                activeSelection = null
                            }) {
                                Text("Highlight", color = MaterialTheme.colorScheme.inverseOnSurface)
                            }
                            TextButton(onClick = {
                                val vis = visibleWindowForPage(viewerEngine.getCropBounds(sel.pageIndex, cropMargins), columnSnap)
                                sel.selectedBoxes.forEach { wb ->
                                    val rect = HighlightRect(
                                        pageIndex = sel.pageIndex,
                                        leftFrac = ((wb.leftFrac - vis.leftFrac) / vis.widthFrac).coerceIn(0f, 1f),
                                        topFrac = ((wb.topFrac - vis.topFrac) / vis.heightFrac).coerceIn(0f, 1f),
                                        rightFrac = ((wb.rightFrac - vis.leftFrac) / vis.widthFrac).coerceIn(0f, 1f),
                                        bottomFrac = ((wb.bottomFrac - vis.topFrac) / vis.heightFrac).coerceIn(0f, 1f),
                                        colorArgb = activeHighlightColor.argb,
                                        isUnderline = true
                                    )
                                    highlights.add(rect)
                                    undoStack.add("H" to rect.id)
                                }
                                persistAnnotations()
                                activeSelection = null
                            }) {
                                Text("Underline", color = MaterialTheme.colorScheme.inverseOnSurface)
                            }
                            TextButton(onClick = {
                                val q = sel.selectedText.take(40)
                                activeSelection = null
                                showSearchBar = true
                                searchQuery = q
                                startInReaderSearch(q)
                            }) {
                                Text("Search", color = MaterialTheme.colorScheme.inverseOnSurface)
                            }
                            IconButton(onClick = { activeSelection = null }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Clear Selection", tint = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.size(18.dp))
                            }
                        }
                        Text(
                            "Tap another word to extend selection",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.72f)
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

            // Dismissible "Back to p.X" pill (with X button + 8s auto-fade so it never blocks text)
            jumpBackPage?.let { prevPage ->
                if (prevPage != currentPageIndex && !fullScreenMode && activeSelection == null) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        tonalElevation = 6.dp,
                        shadowElevation = 4.dp,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable {
                                    val target = prevPage
                                    jumpBackPage = null
                                    jumpToPage(target, recordJumpBack = false)
                                }
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("p.${prevPage + 1}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            }
                            IconButton(onClick = { jumpBackPage = null }, modifier = Modifier.size(26.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    // Clean View Options Bottom Sheet
    if (showViewSheet) {
        ModalBottomSheet(onDismissRequest = { showViewSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Reading View", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                // Theme chips
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReaderColorMode.entries.forEach { mode ->
                        FilterChip(
                            selected = colorMode == mode,
                            onClick = { colorMode = mode },
                            label = { Text(mode.label) }
                        )
                    }
                }

                // Layout chips
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    FilterChip(
                        selected = !horizontalBookMode,
                        onClick = { horizontalBookMode = false },
                        label = { Text("Vertical Scroll") }
                    )
                    FilterChip(
                        selected = horizontalBookMode,
                        onClick = { horizontalBookMode = true },
                        label = { Text("Book Flip") }
                    )
                    FilterChip(
                        selected = cropMargins,
                        onClick = { cropMargins = !cropMargins },
                        label = { Text("Crop Margins") }
                    )
                    FilterChip(
                        selected = reflowMode,
                        onClick = { reflowMode = !reflowMode; showViewSheet = false },
                        label = { Text("Text Reflow") }
                    )
                }

                // Column Snap chips
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ColumnSnapMode.entries.forEach { mode ->
                        FilterChip(
                            selected = columnSnap == mode,
                            onClick = { columnSnap = mode },
                            label = { Text(mode.label) }
                        )
                    }
                }

                // Toggles: Keep Awake & S Pen Auto-Draw
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Keep Screen Awake", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = keepScreenOn, onCheckedChange = { keepScreenOn = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("S Pen Auto-Draw", style = MaterialTheme.typography.bodyMedium)
                        Text("Write with stylus while fingers scroll & zoom", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = sPenAutoDraw, onCheckedChange = { sPenAutoDraw = it })
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    // Clean More Actions Bottom Sheet
    if (showMoreSheet) {
        ModalBottomSheet(onDismissRequest = { showMoreSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Tools & Actions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                SheetActionRow(Icons.Default.ContentCopy, "Copy Full Page Text") {
                    showMoreSheet = false
                    openSelectAndCopyForCurrentPage()
                }
                SheetActionRow(Icons.Default.Bookmarks, "Bookmarks, Notes & Highlights") {
                    showMoreSheet = false
                    showRevisionSheet = true
                }
                SheetActionRow(Icons.Default.GridView, "Page Organizer") {
                    showMoreSheet = false
                    onOpenOrganizer(currentPageIndex)
                }
                SheetActionRow(Icons.Default.Share, "Share PDF") {
                    showMoreSheet = false
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, Uri.parse(book.uriString))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(Intent.createChooser(shareIntent, "Share ${book.shortBookName}")) }
                }
                SheetActionRow(Icons.Default.Print, "Print PDF") {
                    showMoreSheet = false
                    utilityEngine.printPdf(Uri.parse(book.uriString), book.shortBookName)
                }
                SheetActionRow(Icons.Default.Fullscreen, "Full Screen") {
                    showMoreSheet = false
                    fullScreenMode = true
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }

    // Full-Book Search Matches Grouped by Chapter (when user taps List icon on search bar)
    if (showSearchListDialog) {
        val groups = remember(searchHits.size) { textSearchEngine.groupHitsByChapter(searchHits.toList()) }
        AlertDialog(
            onDismissRequest = { showSearchListDialog = false },
            title = { Text("Matches for \"$activeSearchQuery\" (${searchHits.size})") },
            text = {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    groups.forEach { group ->
                        item(key = "hdr_${group.chapterTitle}") {
                            Text(
                                "${group.chapterTitle} (${group.hits.size})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        items(group.hits, key = { "${group.chapterTitle}_${it.pageIndexZeroBased}" }) { hit ->
                            Card(
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth().clickable {
                                    val idx = searchHits.indexOfFirst { it.pageIndexZeroBased == hit.pageIndexZeroBased }
                                    if (idx >= 0) activeHitIndex = idx
                                    showSearchListDialog = false
                                    jumpToPage(hit.pageIndexZeroBased)
                                }
                            ) {
                                Column(Modifier.padding(10.dp)) {
                                    Text("Page ${hit.pageIndexZeroBased + 1}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                    Text(hit.snippet, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSearchListDialog = false }) { Text("Close") } }
        )
    }

    // Full-Page Copy Fallback Dialog
    if (showSelectCopyDialog) {
        AlertDialog(
            onDismissRequest = { showSelectCopyDialog = false },
            title = { Text("Page ${currentPageIndex + 1} Text") },
            text = {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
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
                        scope.launch { snackbarHostState.showSnackbar("Copied page ${currentPageIndex + 1} text") }
                    }
                ) { Text("Copy All") }
            },
            dismissButton = {
                TextButton(onClick = { showSelectCopyDialog = false }) { Text("Close") }
            }
        )
    }

    // In-Reader Table of Contents (uses warm session — instant!)
    if (showTocDialog) {
        var tocSearch by remember { mutableStateOf("") }
        LaunchedEffect(book.id, showTocDialog) {
            if (cachedChapters.isEmpty() && !isLoadingToc) {
                isLoadingToc = true
                val fresh = runCatching { textSearchEngine.readOutlineFromSession(Uri.parse(book.uriString), totalPages) }.getOrDefault(emptyList())
                if (fresh.isNotEmpty()) {
                    store.saveCachedOutline(book.id, fresh)
                    cachedChapters = fresh
                }
                isLoadingToc = false
            }
        }

        val shownToc = remember(cachedChapters, tocSearch) {
            SmallAiBrainEngine.semanticFilterChapters(cachedChapters, tocSearch)
        }

        AlertDialog(
            onDismissRequest = { showTocDialog = false },
            title = { Text("Table of Contents") },
            text = {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    OutlinedTextField(
                        value = tocSearch,
                        onValueChange = { tocSearch = it },
                        placeholder = { Text("Filter chapters...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    if (isLoadingToc) {
                        Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else if (shownToc.isEmpty()) {
                        Text("No embedded chapters found in this PDF.", style = MaterialTheme.typography.bodySmall)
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

    // Study Notes, Highlights & Bookmarked Pages Dialog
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
                                    Text("Highlighted Page ${hl.pageIndex + 1}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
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

    editingNote?.let { existing ->
        var editText by remember(existing.id) { mutableStateOf(existing.text) }
        AlertDialog(
            onDismissRequest = { editingNote = null },
            title = { Text("Sticky Note • Page ${existing.pageIndex + 1}") },
            text = { OutlinedTextField(value = editText, onValueChange = { editText = it }, minLines = 3) },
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

    pendingTextBoxPos?.let { (pIdx, xFrac, yFrac) ->
        var boxText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pendingTextBoxPos = null },
            title = { Text("Add Typed Text (Page ${pIdx + 1})") },
            text = { OutlinedTextField(value = boxText, onValueChange = { boxText = it }, label = { Text("Text label") }, singleLine = true) },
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

private fun findNearestWordIndex(
    words: List<WordBox>,
    px: Float,
    py: Float,
    maxDist: Float = 0.12f
): Int {
    if (words.isEmpty()) return -1
    var bestIdx = -1
    var bestDistSq = maxDist * maxDist
    for (i in words.indices) {
        val w = words[i]
        val dx = when {
            px < w.leftFrac -> w.leftFrac - px
            px > w.rightFrac -> px - w.rightFrac
            else -> 0f
        }
        val dy = when {
            py < w.topFrac -> w.topFrac - py
            py > w.bottomFrac -> py - w.bottomFrac
            else -> 0f
        }
        val d2 = dx * dx + dy * dy
        if (d2 == 0f) return i
        if (d2 < bestDistSq) {
            bestDistSq = d2
            bestIdx = i
        }
    }
    return bestIdx
}

@Composable
private fun SheetActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ToolToggleIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    active: Boolean,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, modifier = Modifier.size(38.dp)) {
        Icon(imageVector = icon, contentDescription = description, tint = if (active) MaterialTheme.colorScheme.primary else LocalContentColor.current)
    }
}

@Composable
private fun PdfPageView(
    pageIndex: Int,
    bookUri: Uri,
    engine: StreamingViewerEngine,
    textSearchEngine: TextAndSearchEngine,
    targetWidthPx: Int,
    cropMargins: Boolean,
    columnSnap: ColumnSnapMode,
    colorMode: ReaderColorMode,
    zoomScale: Float,
    panOffset: Offset,
    onZoomChange: (Float, Offset) -> Unit,
    activeTool: EditorTool,
    activeHighlightColor: HighlightColorOption,
    sPenAutoDraw: Boolean,
    activeSearchQuery: String,
    selectedWordBoxes: List<WordBox>,
    isSelectingText: Boolean,
    pageHighlights: List<HighlightRect>,
    pageStrokes: List<InkStroke>,
    pageNotes: List<StickyNoteItem>,
    pageTextBoxes: List<TextBoxAnnotation>,
    pageSignatures: List<SignatureStamp>,
    onTapToggleFullScreen: () -> Unit,
    onLongPressWordAt: (Float, Float) -> Unit,
    onTapWhileSelecting: (Float, Float) -> Unit,
    onTapExistingNote: (StickyNoteItem) -> Unit,
    onAddHighlight: (HighlightRect) -> Unit,
    onAddStroke: (InkStroke) -> Unit,
    onTapNote: (Float, Float) -> Unit,
    onTapTextBox: (Float, Float) -> Unit,
    onTapPlaceSignature: (Float, Float) -> Unit,
    onCropShareRegion: (Float, Float, Float, Float) -> Unit
) {
    var rawBitmap by remember(pageIndex, cropMargins) { mutableStateOf<Bitmap?>(null) }
    var searchHighlightBoxes by remember(pageIndex, activeSearchQuery) { mutableStateOf<List<WordBox>>(emptyList()) }

    LaunchedEffect(pageIndex, cropMargins) {
        rawBitmap = engine.renderPage(pageIndex, targetWidthPx, cropMargins)
    }

    // Auto-sharpen visible page to high-DPI when zoomed > 1.5x (debounced 220ms)
    val isZoomedDeep = zoomScale > 1.5f
    LaunchedEffect(pageIndex, cropMargins, isZoomedDeep) {
        if (isZoomedDeep) {
            delay(220L)
            val hiResWidth = (targetWidthPx * 2).coerceIn(1900, 2500)
            engine.renderPage(pageIndex, hiResWidth, cropMargins)?.let { rawBitmap = it }
        }
    }

    // Load exact yellow search highlight boxes for this page when a search is active
    LaunchedEffect(pageIndex, activeSearchQuery) {
        searchHighlightBoxes = if (activeSearchQuery.length >= 2) {
            textSearchEngine.findQueryBoxesOnPage(bookUri, pageIndex, activeSearchQuery)
        } else {
            emptyList()
        }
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

    val currentZoom by rememberUpdatedState(zoomScale)
    val currentPan by rememberUpdatedState(panOffset)
    val currentNotes by rememberUpdatedState(pageNotes)
    val currentSPenAutoDraw by rememberUpdatedState(sPenAutoDraw)
    val currentIsSelecting by rememberUpdatedState(isSelectingText)
    val currentCropMargins by rememberUpdatedState(cropMargins)
    val currentColumnSnap by rememberUpdatedState(columnSnap)

    var currentStroke by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragEnd by remember { mutableStateOf<Offset?>(null) }

    Card(shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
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
                                // Stable pointerInput (NOT keyed on zoomScale/panOffset!) so pinch NEVER restarts mid-gesture
                                .pointerInput(pageIndex, activeTool) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)

                                        // S Pen Auto-Draw: stylus writes immediately without blocking finger scroll/pinch
                                        if (down.type == PointerType.Stylus && currentSPenAutoDraw && size.width > 0 && size.height > 0) {
                                            down.consume()
                                            currentStroke = listOf(down.position.x / size.width to down.position.y / size.height)
                                            do {
                                                val ev = awaitPointerEvent()
                                                val stylusChange = ev.changes.firstOrNull { it.id == down.id }
                                                if (stylusChange != null && stylusChange.pressed) {
                                                    stylusChange.consume()
                                                    currentStroke = currentStroke + (stylusChange.position.x / size.width to stylusChange.position.y / size.height)
                                                }
                                            } while (ev.changes.any { it.pressed })
                                            if (currentStroke.size > 1) {
                                                onAddStroke(InkStroke(pageIndex = pageIndex, pointsFrac = currentStroke))
                                            }
                                            currentStroke = emptyList()
                                            return@awaitEachGesture
                                        }

                                        var scale = currentZoom
                                        var pan = currentPan
                                        do {
                                            val event = awaitPointerEvent()
                                            val pressedCount = event.changes.count { it.pressed }
                                            if (pressedCount >= 2) {
                                                val zoomFactor = event.calculateZoom()
                                                val panDelta = event.calculatePan()
                                                if (abs(zoomFactor - 1f) > 0.002f || panDelta != Offset.Zero) {
                                                    val newScale = (scale * zoomFactor).coerceIn(1f, 5f)
                                                    val maxX = size.width * (newScale - 1f) / 2f
                                                    val maxY = size.height * (newScale - 1f) / 2f
                                                    val newPan = if (newScale <= 1.02f) Offset.Zero else Offset(
                                                        (pan.x + panDelta.x).coerceIn(-maxX, maxX),
                                                        (pan.y + panDelta.y).coerceIn(-maxY, maxY)
                                                    )
                                                    scale = newScale
                                                    pan = newPan
                                                    onZoomChange(newScale, newPan)
                                                    event.changes.forEach { it.consume() }
                                                }
                                            } else if (pressedCount == 1 && scale > 1.05f) {
                                                val panDelta = event.calculatePan()
                                                if (panDelta != Offset.Zero) {
                                                    val maxX = size.width * (scale - 1f) / 2f
                                                    val maxY = size.height * (scale - 1f) / 2f
                                                    val newPan = Offset(
                                                        (pan.x + panDelta.x).coerceIn(-maxX, maxX),
                                                        (pan.y + panDelta.y).coerceIn(-maxY, maxY)
                                                    )
                                                    pan = newPan
                                                    onZoomChange(scale, newPan)
                                                    event.changes.forEach { it.consume() }
                                                }
                                            }
                                        } while (event.changes.any { it.pressed })
                                    }
                                }
                                .pointerInput(pageIndex, activeTool) {
                                    detectTapGestures(
                                        onTap = { pos ->
                                            if (size.width > 0 && size.height > 0) {
                                                if (currentIsSelecting) {
                                                    val vis = visibleWindowForPage(engine.getCropBounds(pageIndex, currentCropMargins), currentColumnSnap)
                                                    val fullX = vis.leftFrac + (pos.x / size.width) * vis.widthFrac
                                                    val fullY = vis.topFrac + (pos.y / size.height) * vis.heightFrac
                                                    onTapWhileSelecting(fullX, fullY)
                                                    return@detectTapGestures
                                                }
                                                val hitNote = currentNotes.firstOrNull { n ->
                                                    val dx = (n.xFrac * size.width) - pos.x
                                                    val dy = (n.yFrac * size.height) - pos.y
                                                    dx * dx + dy * dy <= 42f * 42f
                                                }
                                                if (hitNote != null) onTapExistingNote(hitNote)
                                                else onTapToggleFullScreen()
                                            }
                                        },
                                        onDoubleTap = { pos ->
                                            if (currentZoom > 1.05f) {
                                                onZoomChange(1f, Offset.Zero)
                                            } else {
                                                val targetScale = 2.2f
                                                val maxX = size.width * (targetScale - 1f) / 2f
                                                val maxY = size.height * (targetScale - 1f) / 2f
                                                val focusX = ((size.width / 2f - pos.x) * targetScale).coerceIn(-maxX, maxX)
                                                val focusY = ((size.height / 2f - pos.y) * targetScale).coerceIn(-maxY, maxY)
                                                onZoomChange(targetScale, Offset(focusX, focusY))
                                            }
                                        },
                                        onLongPress = { pos ->
                                            if (size.width > 0 && size.height > 0) {
                                                val vis = visibleWindowForPage(engine.getCropBounds(pageIndex, currentCropMargins), currentColumnSnap)
                                                val fullX = vis.leftFrac + (pos.x / size.width) * vis.widthFrac
                                                val fullY = vis.topFrac + (pos.y / size.height) * vis.heightFrac
                                                onLongPressWordAt(fullX, fullY)
                                            }
                                        }
                                    )
                                }
                        }
                    }

                Canvas(modifier = overlayModifier) {
                    val vis = visibleWindowForPage(engine.getCropBounds(pageIndex, cropMargins), columnSnap)

                    // 1. Saved Highlights & Underlines
                    pageHighlights.forEach { h ->
                        val top = if (h.isUnderline) h.bottomFrac * size.height - 5f else h.topFrac * size.height
                        val height = if (h.isUnderline) 5f else (h.bottomFrac - h.topFrac) * size.height
                        drawRect(
                            color = Color(if (h.isUnderline) (h.colorArgb or 0xDD000000) else h.colorArgb),
                            topLeft = Offset(h.leftFrac * size.width, top),
                            size = Size((h.rightFrac - h.leftFrac) * size.width, height)
                        )
                    }

                    // 2. Live Yellow On-Page Search Highlights
                    searchHighlightBoxes.forEach { wb ->
                        val l = ((wb.leftFrac - vis.leftFrac) / vis.widthFrac) * size.width
                        val t = ((wb.topFrac - vis.topFrac) / vis.heightFrac) * size.height
                        val r = ((wb.rightFrac - vis.leftFrac) / vis.widthFrac) * size.width
                        val b = ((wb.bottomFrac - vis.topFrac) / vis.heightFrac) * size.height
                        if (r > 0f && l < size.width && b > 0f && t < size.height) {
                            drawRoundRect(
                                color = Color(0x77FFEB3B),
                                topLeft = Offset(l - 2f, t - 2f),
                                size = Size((r - l + 4f).coerceAtLeast(6f), (b - t + 4f).coerceAtLeast(6f)),
                                cornerRadius = CornerRadius(4f, 4f)
                            )
                            drawRoundRect(
                                color = Color(0xFFFF8F00),
                                topLeft = Offset(l - 2f, t - 2f),
                                size = Size((r - l + 4f).coerceAtLeast(6f), (b - t + 4f).coerceAtLeast(6f)),
                                cornerRadius = CornerRadius(4f, 4f),
                                style = Stroke(width = 2f)
                            )
                        }
                    }

                    // 3. Direct On-Page Blue Text Selection Boxes
                    selectedWordBoxes.forEach { wb ->
                        val l = ((wb.leftFrac - vis.leftFrac) / vis.widthFrac) * size.width
                        val t = ((wb.topFrac - vis.topFrac) / vis.heightFrac) * size.height
                        val r = ((wb.rightFrac - vis.leftFrac) / vis.widthFrac) * size.width
                        val b = ((wb.bottomFrac - vis.topFrac) / vis.heightFrac) * size.height
                        if (r > 0f && l < size.width && b > 0f && t < size.height) {
                            drawRoundRect(
                                color = Color(0x552196F3),
                                topLeft = Offset(l - 2f, t - 2f),
                                size = Size((r - l + 4f).coerceAtLeast(6f), (b - t + 4f).coerceAtLeast(6f)),
                                cornerRadius = CornerRadius(3f, 3f)
                            )
                        }
                    }

                    // 4. Active Drag Preview
                    val s = dragStart
                    val e = dragEnd
                    if (s != null && e != null) {
                        val previewColor = if (activeTool == EditorTool.CROP_SHARE) Color(0x4400BCD4) else Color(activeHighlightColor.argb)
                        drawRect(
                            color = previewColor,
                            topLeft = Offset(minOf(s.x, e.x), minOf(s.y, e.y)),
                            size = Size(abs(e.x - s.x), abs(e.y - s.y))
                        )
                    }

                    // 5. Ink Strokes (including live S Pen stroke)
                    (pageStrokes.map { it.pointsFrac } + listOfNotNull(currentStroke.takeIf { it.size > 1 })).forEach { pts ->
                        val path = Path().apply {
                            moveTo(pts.first().first * size.width, pts.first().second * size.height)
                            pts.drop(1).forEach { (xf, yf) -> lineTo(xf * size.width, yf * size.height) }
                        }
                        drawPath(path, color = Color(0xFFD93829), style = Stroke(width = 5f))
                    }

                    // 6. Sticky Notes
                    pageNotes.forEach { n ->
                        drawCircle(color = Color(0xFFFFB300), radius = 18f, center = Offset(n.xFrac * size.width, n.yFrac * size.height))
                    }

                    // 7. Signatures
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

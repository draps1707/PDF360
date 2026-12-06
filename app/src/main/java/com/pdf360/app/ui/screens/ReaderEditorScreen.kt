package com.pdf360.app.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.StreamingSplitterEngine
import com.pdf360.app.engine.StreamingViewerEngine
import com.pdf360.app.model.*
import kotlinx.coroutines.launch

/**
 * Smart AMOLED ColorMatrix:
 * Inverts brightness (white paper -> deep black, black text -> crisp white)
 * while rotating hue by 180 degrees so photos, clinical images, and colored charts
 * retain their natural hues instead of turning into inverted negatives.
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
    // Hue 180-degree rotation approximation in RGB space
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderEditorScreen(
    book: BookItem,
    store: BookIndexStore,
    onBack: () -> Unit,
    onOpenSplitter: () -> Unit,
    onOpenExports: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val viewerEngine = remember(book.uriString) { StreamingViewerEngine(context) }
    val editorEngine = remember { StreamingSplitterEngine(context) }

    var totalPages by remember { mutableIntStateOf(book.pageCount) }
    var isOpening by remember { mutableStateOf(true) }
    var cropMargins by remember { mutableStateOf(true) }
    var colorMode by remember { mutableStateOf(ReaderColorMode.ORIGINAL) }
    var activeTool by remember { mutableStateOf(EditorTool.NONE) }

    // Jump-back breadcrumb memory
    var jumpBackPage by remember { mutableStateOf<Int?>(null) }
    var showJumpDialog by remember { mutableStateOf(false) }

    // In-session annotations (Highlights, Ink strokes, Sticky notes)
    val highlights = remember { mutableStateListOf<HighlightRect>() }
    val inkStrokes = remember { mutableStateListOf<InkStroke>() }
    val stickyNotes = remember { mutableStateListOf<StickyNoteItem>() }
    var pendingNotePos by remember { mutableStateOf<Triple<Int, Float, Float>?>(null) }

    val listState = rememberLazyListState(initialFirstVisibleItemIndex = book.lastReadPage.coerceAtLeast(0))
    val currentPageIndex by remember { derivedStateOf { listState.firstVisibleItemIndex } }

    LaunchedEffect(book.uriString) {
        isOpening = true
        totalPages = runCatching { viewerEngine.open(Uri.parse(book.uriString)) }
            .getOrDefault(book.pageCount)
        isOpening = false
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
                    IconButton(onClick = { showJumpDialog = true }) {
                        Icon(Icons.Default.Pin, contentDescription = "Jump to Page")
                    }
                    IconButton(onClick = onOpenSplitter) {
                        Icon(Icons.Default.ContentCut, contentDescription = "Split Chapters")
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 4.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    // Quick reading & editing controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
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
                            colorMode = colorMode,
                            activeTool = activeTool,
                            pageHighlights = highlights.filter { it.pageIndex == pageIdx },
                            pageStrokes = inkStrokes.filter { it.pageIndex == pageIdx },
                            pageNotes = stickyNotes.filter { it.pageIndex == pageIdx },
                            onAddHighlight = { highlights.add(it) },
                            onAddStroke = { inkStrokes.add(it) },
                            onTapNote = { x, y -> pendingNotePos = Triple(pageIdx, x, y) }
                        )
                    }
                }
            }

            // Jump-Back floating pill ("← Back to p.1420")
            jumpBackPage?.let { prevPage ->
                if (prevPage != currentPageIndex) {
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
private fun PdfPageView(
    pageIndex: Int,
    engine: StreamingViewerEngine,
    targetWidthPx: Int,
    cropMargins: Boolean,
    colorMode: ReaderColorMode,
    activeTool: EditorTool,
    pageHighlights: List<HighlightRect>,
    pageStrokes: List<InkStroke>,
    pageNotes: List<StickyNoteItem>,
    onAddHighlight: (HighlightRect) -> Unit,
    onAddStroke: (InkStroke) -> Unit,
    onTapNote: (Float, Float) -> Unit
) {
    var bitmap by remember(pageIndex, cropMargins) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(pageIndex, cropMargins) {
        bitmap = engine.renderPage(pageIndex, targetWidthPx, cropMargins)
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
            val bmp = bitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Page ${pageIndex + 1}",
                    contentScale = ContentScale.FillWidth,
                    colorFilter = colorFilter,
                    modifier = Modifier.fillMaxWidth()
                )

                // Annotation & Editor Overlay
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

                            EditorTool.NONE -> mod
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

package com.pdf360.app.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pdf360.app.data.BookIndexStore
import com.pdf360.app.engine.OrganizerPageSpec
import com.pdf360.app.engine.StreamingViewerEngine
import com.pdf360.app.engine.StudyExportEngine
import com.pdf360.app.model.BookItem
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageOrganizerScreen(
    book: BookItem,
    startAroundPageZeroBased: Int,
    store: BookIndexStore,
    onBack: () -> Unit,
    onExported: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val viewer = remember(book.uriString) { StreamingViewerEngine(context) }
    val exportEngine = remember { StudyExportEngine(context) }

    var windowStart by remember(book.id, startAroundPageZeroBased) {
        mutableIntStateOf((startAroundPageZeroBased - 5).coerceAtLeast(0))
    }
    val windowEnd = (windowStart + 39).coerceAtMost((book.pageCount - 1).coerceAtLeast(0))

    val pageSpecs = remember(book.id, windowStart, windowEnd) {
        mutableStateListOf<OrganizerPageSpec>().apply {
            for (p in windowStart..windowEnd) {
                add(OrganizerPageSpec(id = "src_$p", sourcePageIndex = p))
            }
        }
    }
    var isSaving by remember { mutableStateOf(false) }

    LaunchedEffect(book.uriString) {
        runCatching { viewer.open(Uri.parse(book.uriString)) }
    }
    DisposableEffect(book.uriString) {
        onDispose { viewer.close() }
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
                        Text("Page Organizer", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Pages ${windowStart + 1}–${windowEnd + 1} of ${book.pageCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = {
                        pageSpecs.add(
                            OrganizerPageSpec(
                                id = "blank_${UUID.randomUUID()}",
                                sourcePageIndex = -1,
                                isBlankNotePage = true
                            )
                        )
                    }) {
                        Icon(Icons.Default.NoteAdd, contentDescription = "Insert Blank Note Page")
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 6.dp) {
                Button(
                    enabled = !isSaving && pageSpecs.isNotEmpty(),
                    onClick = {
                        isSaving = true
                        scope.launch {
                            runCatching {
                                val item = exportEngine.exportOrganizedPages(
                                    sourceUri = Uri.parse(book.uriString),
                                    shortBookName = book.shortBookName,
                                    pageSpecs = pageSpecs.toList()
                                )
                                store.recordExport(item)
                                item
                            }.onSuccess {
                                isSaving = false
                                onExported()
                            }.onFailure { err ->
                                isSaving = false
                                snackbarHostState.showSnackbar(err.message ?: "Could not save organized PDF.")
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Text(
                        if (isSaving) "Saving..." else "Save Organized PDF (${pageSpecs.size} pages)",
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (book.pageCount > 40) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        enabled = windowStart > 0,
                        onClick = { windowStart = (windowStart - 40).coerceAtLeast(0) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) { Text("Prev 40", maxLines = 1, softWrap = false) }
                    Text(
                        "p.${windowStart + 1}–${windowEnd + 1}",
                        style = MaterialTheme.typography.labelMedium
                    )
                    OutlinedButton(
                        enabled = windowStart + 40 < book.pageCount,
                        onClick = { windowStart = (windowStart + 40).coerceAtMost((book.pageCount - 1).coerceAtLeast(0)) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) { Text("Next 40", maxLines = 1, softWrap = false) }
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(pageSpecs, key = { _, item -> item.id }) { index, spec ->
                    OrganizerTile(
                        spec = spec,
                        positionInGrid = index,
                        totalInGrid = pageSpecs.size,
                        viewer = viewer,
                        onMoveLeft = {
                            if (index > 0) {
                                val removed = pageSpecs.removeAt(index)
                                pageSpecs.add(index - 1, removed)
                            }
                        },
                        onMoveRight = {
                            if (index < pageSpecs.lastIndex) {
                                val removed = pageSpecs.removeAt(index)
                                pageSpecs.add(index + 1, removed)
                            }
                        },
                        onRotate = {
                            pageSpecs[index] = spec.copy(extraRotationDeg = (spec.extraRotationDeg + 90) % 360)
                        },
                        onDelete = {
                            if (pageSpecs.size > 1) pageSpecs.removeAt(index)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun OrganizerTile(
    spec: OrganizerPageSpec,
    positionInGrid: Int,
    totalInGrid: Int,
    viewer: StreamingViewerEngine,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onRotate: () -> Unit,
    onDelete: () -> Unit
) {
    var thumb by remember(spec.sourcePageIndex) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(spec.sourcePageIndex) {
        if (!spec.isBlankNotePage && spec.sourcePageIndex >= 0) {
            thumb = viewer.renderThumbnail(spec.sourcePageIndex, widthPx = 280)
        }
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .background(Color.White, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (spec.isBlankNotePage) {
                    Text("Blank Note Page", color = Color.DarkGray, style = MaterialTheme.typography.labelMedium)
                } else {
                    thumb?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Page ${spec.sourcePageIndex + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .rotate(spec.extraRotationDeg.toFloat())
                        )
                    } ?: CircularProgressIndicator(Modifier.size(24.dp))
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (spec.isBlankNotePage) "Blank Note" else "Page ${spec.sourcePageIndex + 1}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                IconButton(onClick = onMoveLeft, enabled = positionInGrid > 0, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.ChevronLeft, contentDescription = "Move earlier", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onRotate, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.RotateRight, contentDescription = "Rotate", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onMoveRight, enabled = positionInGrid < totalInGrid - 1, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.ChevronRight, contentDescription = "Move later", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

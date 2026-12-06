package com.pdf360.app.engine

import android.net.Uri
import com.pdf360.app.model.ChapterNode
import com.pdf360.app.model.ExportedFileItem
import com.pdf360.app.model.SplitNamingConfig

/**
 * Clean abstraction for PDF outline reading, splitting, merging, and page editing.
 * Phase 1 uses disk-backed PdfBox streaming (zero NDK build setup).
 * Phase 2 can swap in a native C++ QPDF/MuPDF implementation for sub-5-second 10 GB splits
 * without touching any UI or WorkManager code.
 */
interface PdfCoreEngine {
    suspend fun readOutline(uri: Uri, totalPages: Int): List<ChapterNode>

    suspend fun extractChapters(
        sourceUri: Uri,
        chapters: List<ChapterNode>,
        config: SplitNamingConfig,
        mergeIntoSingleFile: Boolean = false,
        onProgress: (completed: Int, total: Int, currentTitle: String) -> Unit = { _, _, _ -> }
    ): List<ExportedFileItem>

    suspend fun rotateOrDeletePage(
        sourceUri: Uri,
        outputBookName: String,
        pageIndexZeroBased: Int,
        rotateDegrees: Int = 0,
        deletePage: Boolean = false
    ): ExportedFileItem
}

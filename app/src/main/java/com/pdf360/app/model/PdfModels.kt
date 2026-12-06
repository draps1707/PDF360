package com.pdf360.app.model

import java.util.UUID

enum class AppThemeMode(val label: String) {
    DEEP_AMOLED("Deep AMOLED"),
    WARM_PAPER("Warm Paper"),
    AUTO("Auto Day/Night")
}

enum class ReaderColorMode(val label: String) {
    ORIGINAL("Original"),
    WARM_PAPER("Warm Paper"),
    SMART_AMOLED("Smart AMOLED")
}

enum class ColumnSnapMode(val label: String) {
    FULL_PAGE("Full"),
    LEFT_COLUMN("Left Col"),
    RIGHT_COLUMN("Right Col")
}

enum class SplitDepthLevel(val label: String, val depthIndex: Int) {
    PARTS("Parts", 0),
    CHAPTERS("Chapters", 1),
    SUBTOPICS("Subtopics", 2)
}

enum class EditorTool(val label: String) {
    NONE("Read"),
    HIGHLIGHT("Highlight"),
    INK("Draw"),
    NOTE("Sticky Note")
}

data class BookItem(
    val id: String = UUID.randomUUID().toString(),
    val uriString: String,
    val displayName: String,
    val shortBookName: String,
    val fileSizeBytes: Long,
    val pageCount: Int,
    val lastReadPage: Int = 0, // 0-indexed
    val printedPageOffset: Int = 0, // printedPage = pdfPage1Based - offset
    val lastOpenedEpochMs: Long = System.currentTimeMillis()
)

data class ChapterNode(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val startPage: Int, // 1-based PDF page
    val endPage: Int,   // 1-based PDF page (inclusive)
    val depth: Int,     // 0 = Part, 1 = Chapter, 2+ = Subtopic
    val orderIndex: Int = 1
) {
    val pageSpan: Int get() = (endPage - startPage + 1).coerceAtLeast(1)
}

data class SearchHit(
    val pageIndexZeroBased: Int,
    val chapterTitle: String,
    val snippet: String
)

data class ChapterSearchGroup(
    val chapterTitle: String,
    val hits: List<SearchHit>
)

data class SplitNamingConfig(
    val shortBookName: String,
    val usePrintedPageNumbers: Boolean = false,
    val printedPageOffset: Int = 0,
    val includeOrderPrefix: Boolean = false
)

data class ExportedFileItem(
    val id: String = UUID.randomUUID().toString(),
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long,
    val pageRangeLabel: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class HighlightRect(
    val pageIndex: Int,
    val leftFrac: Float,
    val topFrac: Float,
    val rightFrac: Float,
    val bottomFrac: Float,
    val colorArgb: Long = 0x55FFEB3B
)

data class InkStroke(
    val pageIndex: Int,
    val pointsFrac: List<Pair<Float, Float>>,
    val colorArgb: Long = 0xFFD93829
)

data class StickyNoteItem(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val xFrac: Float,
    val yFrac: Float,
    val text: String
)

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "Unknown size"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format("%.2f GB", bytes / gb)
        bytes >= mb -> String.format("%.1f MB", bytes / mb)
        bytes >= kb -> String.format("%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

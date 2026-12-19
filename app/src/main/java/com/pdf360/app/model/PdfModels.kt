package com.pdf360.app.model

import java.util.UUID

enum class AppThemeMode(val label: String) {
    DEEP_AMOLED("AMOLED"),
    WARM_PAPER("Warm Paper"),
    AUTO("Auto")
}

enum class ReaderColorMode(val label: String) {
    ORIGINAL("Original"),
    WARM_PAPER("Warm Paper"),
    SMART_AMOLED("AMOLED")
}

enum class ColumnSnapMode(val label: String) {
    FULL_PAGE("Full"),
    LEFT_COLUMN("Left Col"),
    RIGHT_COLUMN("Right Col")
}

enum class SplitMode(val label: String) {
    BOOKMARKS("Chapters"),
    N_PARTS("N Parts"),
    CUSTOM_RANGES("Ranges"),
    EVERY_X_PAGES("Every X"),
    MAX_MB("Max MB"),
    VISUAL_SCISSORS("Scissors")
}

data class MultiBookMergeItem(
    val id: String = UUID.randomUUID().toString(),
    val book: BookItem,
    val pageRangeText: String = ""
)

enum class SplitDepthLevel(val label: String, val depthIndex: Int) {
    PARTS("Parts", 0),
    CHAPTERS("Chapters", 1),
    SUBTOPICS("Subtopics", 2)
}

enum class EditorTool(val label: String) {
    NONE("Read"),
    HIGHLIGHT("Highlight"),
    UNDERLINE("Underline"),
    INK("Draw"),
    NOTE("Sticky Note"),
    TEXT_BOX("Text Box"),
    CROP_SHARE("Snap Table"),
    SIGNATURE("Sign")
}

enum class HighlightColorOption(val label: String, val argb: Long) {
    YELLOW("Yellow", 0x55FFEB3B),
    GREEN("Green", 0x5569F0AE),
    CYAN("Cyan", 0x5540C4FF),
    PINK("Pink", 0x55FF80AB)
}

data class WordBox(
    val text: String,
    val leftFrac: Float,
    val topFrac: Float,
    val rightFrac: Float,
    val bottomFrac: Float
)

data class BookItem(
    val id: String = UUID.randomUUID().toString(),
    val uriString: String,
    val displayName: String,
    val shortBookName: String,
    val fileSizeBytes: Long,
    val pageCount: Int,
    val lastReadPage: Int = 0,
    val printedPageOffset: Int = 0,
    val lastOpenedEpochMs: Long = System.currentTimeMillis()
)

data class ChapterNode(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val startPage: Int,
    val endPage: Int,
    val depth: Int,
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
    val filePath: String = "",
    val contentUri: String = "",
    val displayFolder: String = "Downloads/PDF360",
    val sizeBytes: Long,
    val pageRangeLabel: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class HighlightRect(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val leftFrac: Float,
    val topFrac: Float,
    val rightFrac: Float,
    val bottomFrac: Float,
    val colorArgb: Long = HighlightColorOption.YELLOW.argb,
    val isUnderline: Boolean = false,
    val label: String = ""
)

data class InkStroke(
    val id: String = UUID.randomUUID().toString(),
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

data class TextBoxAnnotation(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val xFrac: Float,
    val yFrac: Float,
    val text: String
)

data class SignatureStamp(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val xFrac: Float,
    val yFrac: Float,
    val strokesFrac: List<List<Pair<Float, Float>>>
)

data class BookAnnotations(
    val highlights: List<HighlightRect> = emptyList(),
    val strokes: List<InkStroke> = emptyList(),
    val notes: List<StickyNoteItem> = emptyList(),
    val textBoxes: List<TextBoxAnnotation> = emptyList(),
    val signatures: List<SignatureStamp> = emptyList(),
    val bookmarkedPages: List<Int> = emptyList()
)

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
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

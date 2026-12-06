package com.pdf360.app.engine

import com.pdf360.app.model.ChapterNode
import com.pdf360.app.model.SplitNamingConfig

object FilenameFormatter {

    private val ILLEGAL_CHARS = Regex("[\\\\/:*?\"<>|\r\n\t]+")
    private val MULTI_SPACE = Regex("\\s{2,}")

    /**
     * Produces the exact requested format:
     *   Chapter Name - Book Name - pStart-End.pdf
     * Example:
     *   Heart Failure - Harrisons 21e - p1763-1790.pdf
     */
    fun buildFileName(chapter: ChapterNode, config: SplitNamingConfig): String {
        val cleanChapter = sanitize(chapter.title).take(90).ifBlank { "Chapter ${chapter.orderIndex}" }
        val cleanBook = sanitize(config.shortBookName).take(45).ifBlank { "Book" }

        val displayStart = if (config.usePrintedPageNumbers) {
            (chapter.startPage - config.printedPageOffset).coerceAtLeast(1)
        } else {
            chapter.startPage
        }
        val displayEnd = if (config.usePrintedPageNumbers) {
            (chapter.endPage - config.printedPageOffset).coerceAtLeast(displayStart)
        } else {
            chapter.endPage
        }

        val pageRange = if (displayStart == displayEnd) {
            "p$displayStart"
        } else {
            "p$displayStart-$displayEnd"
        }

        val prefix = if (config.includeOrderPrefix) {
            String.format("%03d - ", chapter.orderIndex)
        } else {
            ""
        }

        return "$prefix$cleanChapter - $cleanBook - $pageRange.pdf"
    }

    fun suggestShortBookName(rawFileName: String): String {
        val base = rawFileName.substringBeforeLast('.')
        return sanitize(base)
            .replace("_", " ")
            .replace("-", " ")
            .replace(MULTI_SPACE, " ")
            .trim()
            .take(36)
            .ifBlank { "Textbook" }
    }

    fun sanitize(raw: String): String {
        return raw
            .replace(ILLEGAL_CHARS, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
            .trim('.')
    }
}

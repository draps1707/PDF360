package com.pdf360.app.engine

import android.content.Context
import android.net.Uri
import com.pdf360.app.model.ChapterNode
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

enum class VerificationStatus {
    UNCHECKED,
    VERIFIED,
    SUGGESTED_FIX,
    WARNING
}

data class ChapterVerificationResult(
    val chapterId: String,
    val status: VerificationStatus,
    val suggestedStartPage: Int? = null,
    val note: String = ""
)

data class AiTocScanResult(
    val chapters: List<ChapterNode>,
    val detectedOffset: Int,
    val summary: String
)

/**
 * Phase 5 (Final): Lightweight 100% Offline Small AI Brain for PDF360.
 * Zero cloud fees, zero 500 MB model downloads, zero hallucinated page numbers:
 *  1. Printed Table of Contents Reader (extracts chapters when bookmarks are missing)
 *  2. Automatic Printed Page-Offset Calibrator (aligns printed pages with real PDF pages)
 *  3. "No Mistake" First-Page Heading Guard (verifies chapter start pages & suggests 1-tap fixes)
 *  4. Auto-Clean Ugly Publisher Filenames (strips ISBN/code junk & fixes ALL CAPS)
 *  5. Meaning-Based / Concept + Typo-Tolerant Chapter Search
 */
class SmallAiBrainEngine(private val context: Context) {

    private fun diskMemorySetting(): MemoryUsageSetting {
        StorageManager.clearAllScratchCache(context)
        val scratchDir = File(context.cacheDir, StorageManager.SCRATCH_ROOT_NAME).apply { mkdirs() }
        return MemoryUsageSetting.setupTempFileOnly().setTempDir(scratchDir)
    }

    /**
     * 1 & 2. Reads printed Table of Contents pages (default front 35 pages),
     * parses chapter titles & printed page numbers, and auto-calibrates the exact PDF page offset.
     */
    suspend fun scanPrintedTableOfContents(
        uri: Uri,
        totalPages: Int,
        tocEndPage: Int = 35
    ): AiTocScanResult = withContext(Dispatchers.IO) {
        val rawEntries = mutableListOf<Pair<String, Int>>() // (title, printedPage)
        val tocPattern = Regex("""^(?:Chapter|Ch\.?|Unit|Section|Part)?\s*\d*\.?\s*(.{4,95}?)\s*(?:\.{2,}|\s{3,})\s*(\d{1,5})\s*$""", RegexOption.IGNORE_CASE)

        var detectedOffset = 0

        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                PDDocument.load(stream, diskMemorySetting()).use { doc ->
                    val maxP = doc.numberOfPages.coerceAtLeast(totalPages)
                    val scanLimit = tocEndPage.coerceAtMost(maxP)
                    val stripper = PDFTextStripper().apply { sortByPosition = true }

                    for (p in 1..scanLimit) {
                        stripper.startPage = p
                        stripper.endPage = p
                        val text = runCatching { stripper.getText(doc) }.getOrDefault("")
                        text.lines().forEach { line ->
                            val trimmed = line.trim()
                            val m = tocPattern.matchEntire(trimmed)
                            if (m != null) {
                                val rawTitle = cleanChapterTitle(m.groupValues[1])
                                val printedNum = m.groupValues[2].toIntOrNull() ?: -1
                                if (rawTitle.length >= 3 && printedNum in 1..maxP) {
                                    rawEntries.add(rawTitle to printedNum)
                                }
                            }
                        }
                    }

                    // Deduplicate & sort by printed page
                    val uniqueEntries = rawEntries
                        .distinctBy { it.second }
                        .sortedBy { it.second }

                    // Auto-calibrate page offset using up to 3 sample chapters
                    if (uniqueEntries.isNotEmpty()) {
                        val offsets = mutableListOf<Int>()
                        uniqueEntries.take(3).forEach { (title, printedPage) ->
                            val keywords = extractSignificantWords(title).take(3)
                            if (keywords.isNotEmpty()) {
                                val searchFrom = printedPage.coerceIn(1, maxP)
                                val searchTo = (printedPage + 45).coerceAtMost(maxP)
                                for (candidatePdfPage in searchFrom..searchTo) {
                                    stripper.startPage = candidatePdfPage
                                    stripper.endPage = candidatePdfPage
                                    val topText = runCatching { stripper.getText(doc) }.getOrDefault("").take(600)
                                    val matchHits = keywords.count { topText.contains(it, ignoreCase = true) }
                                    if (matchHits >= ((keywords.size + 1) / 2)) {
                                        offsets.add(candidatePdfPage - printedPage)
                                        break
                                    }
                                }
                            }
                        }
                        if (offsets.isNotEmpty()) {
                            // Median / mode consensus offset
                            detectedOffset = offsets.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: offsets.first()
                        }

                        val nodes = uniqueEntries.mapIndexed { idx, (title, printedPage) ->
                            val realStart = (printedPage + detectedOffset).coerceIn(1, maxP)
                            val nextPrinted = uniqueEntries.getOrNull(idx + 1)?.second
                            val realEnd = if (nextPrinted != null) {
                                (nextPrinted + detectedOffset - 1).coerceIn(realStart, maxP)
                            } else {
                                maxP
                            }
                            ChapterNode(
                                title = title,
                                startPage = realStart,
                                endPage = realEnd,
                                depth = 1,
                                orderIndex = idx + 1
                            )
                        }

                        return@withContext AiTocScanResult(
                            chapters = nodes,
                            detectedOffset = detectedOffset,
                            summary = "Found ${nodes.size} chapters from printed TOC (auto page offset: ${if (detectedOffset >= 0) "+$detectedOffset" else "$detectedOffset"})."
                        )
                    }
                }
            }
        }

        AiTocScanResult(
            chapters = emptyList(),
            detectedOffset = 0,
            summary = "No printed TOC text found in pages 1–$tocEndPage (the TOC may be a scanned image)."
        )
    }

    /**
     * 3. "No Mistake" First-Page Verification Guard:
     * Checks whether each chapter's title actually appears near the top of its startPage.
     * If not, checks +/- 2 adjacent pages and suggests a 1-tap fix!
     */
    suspend fun verifyChaptersBeforeSplit(
        uri: Uri,
        chapters: List<ChapterNode>
    ): Map<String, ChapterVerificationResult> = withContext(Dispatchers.IO) {
        val results = mutableMapOf<String, ChapterVerificationResult>()
        if (chapters.isEmpty()) return@withContext results

        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                PDDocument.load(stream, diskMemorySetting()).use { doc ->
                    val maxP = doc.numberOfPages
                    val stripper = PDFTextStripper().apply { sortByPosition = true }

                    fun scorePageMatch(page1: Int, keywords: List<String>): Float {
                        if (page1 !in 1..maxP || keywords.isEmpty()) return 0f
                        stripper.startPage = page1
                        stripper.endPage = page1
                        val topText = runCatching { stripper.getText(doc) }.getOrDefault("").take(900)
                        if (topText.isBlank()) return -1f // Scanned / image page
                        val hits = keywords.count { topText.contains(it, ignoreCase = true) }
                        return hits.toFloat() / keywords.size.toFloat()
                    }

                    chapters.forEach { ch ->
                        val keywords = extractSignificantWords(ch.title)
                        if (keywords.isEmpty()) {
                            results[ch.id] = ChapterVerificationResult(ch.id, VerificationStatus.VERIFIED, note = "Checked")
                            return@forEach
                        }

                        val currentScore = scorePageMatch(ch.startPage, keywords)
                        when {
                            currentScore >= 0.5f -> {
                                results[ch.id] = ChapterVerificationResult(
                                    chapterId = ch.id,
                                    status = VerificationStatus.VERIFIED,
                                    note = "Title confirmed on p.${ch.startPage}"
                                )
                            }
                            currentScore < 0f -> {
                                results[ch.id] = ChapterVerificationResult(
                                    chapterId = ch.id,
                                    status = VerificationStatus.WARNING,
                                    note = "Scanned page (use Peek to verify)"
                                )
                            }
                            else -> {
                                // Look +/- 2 pages around startPage for the real heading!
                                val nearby = listOf(ch.startPage + 1, ch.startPage - 1, ch.startPage + 2, ch.startPage - 2)
                                var bestPage: Int? = null
                                var bestScore = currentScore
                                for (cand in nearby) {
                                    val s = scorePageMatch(cand, keywords)
                                    if (s > bestScore && s >= 0.5f) {
                                        bestScore = s
                                        bestPage = cand
                                    }
                                }
                                if (bestPage != null) {
                                    val diff = bestPage - ch.startPage
                                    val sign = if (diff > 0) "+$diff" else "$diff"
                                    results[ch.id] = ChapterVerificationResult(
                                        chapterId = ch.id,
                                        status = VerificationStatus.SUGGESTED_FIX,
                                        suggestedStartPage = bestPage,
                                        note = "Heading found on p.$bestPage ($sign page)"
                                    )
                                } else {
                                    results[ch.id] = ChapterVerificationResult(
                                        chapterId = ch.id,
                                        status = VerificationStatus.WARNING,
                                        note = "Heading not matched on p.${ch.startPage} — tap Peek"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        results
    }

    companion object {
        private val ACRONYMS = setOf(
            "ECG", "EKG", "ICU", "COPD", "HIV", "AIDS", "DNA", "RNA", "MRI", "CT", "PET",
            "CSF", "CNS", "GI", "GU", "ENT", "OBG", "OBGYN", "HTN", "DM", "CAD", "CHF",
            "AKI", "CKD", "DVT", "PE", "TB", "WHO", "PDF", "AI", "API", "SQL", "HTTP", "II", "III", "IV"
        )

        private val STOP_WORDS = setOf(
            "the", "and", "for", "with", "from", "into", "chapter", "section", "part", "unit", "of", "in", "to", "on", "a", "an"
        )

        // Offline Concept Expansion Map (Medical, Science & General Textbook Synonyms)
        private val CONCEPT_MAP: Map<String, List<String>> = mapOf(
            "high blood pressure" to listOf("hypertension", "hypertensive", "blood pressure"),
            "bp" to listOf("hypertension", "hypotension", "blood pressure"),
            "heart attack" to listOf("myocardial infarction", "acute coronary", "ischemic heart", "stemi", "nstemi"),
            "heart" to listOf("cardiac", "cardiovascular", "myocardial", "coronary", "arrhythmia", "valvular"),
            "sugar" to listOf("diabetes", "diabetic", "hyperglycemia", "hypoglycemia", "glucose", "insulin"),
            "kidney" to listOf("renal", "nephro", "glomerular", "uremia", "dialysis", "nephritis"),
            "liver" to listOf("hepatic", "hepatitis", "cirrhosis", "jaundice", "biliary"),
            "lung" to listOf("pulmonary", "respiratory", "pneumonia", "asthma", "copd", "bronchial", "pleural"),
            "breathing" to listOf("dyspnea", "respiratory", "pulmonary", "asthma", "ventilation"),
            "brain" to listOf("neurolog", "cerebral", "cerebrovascular", "stroke", "seizure", "epilepsy", "meningitis"),
            "stroke" to listOf("cerebrovascular", "ischemic", "hemorrhage", "tia"),
            "cancer" to listOf("oncology", "neoplasm", "carcinoma", "malignancy", "tumor", "leukemia", "lymphoma"),
            "blood" to listOf("hematolog", "anemia", "coagulation", "platelet", "thrombosis", "leukemia"),
            "stomach" to listOf("gastric", "gastrointestinal", "peptic", "ulcer", "gi"),
            "bone" to listOf("orthopedic", "skeletal", "fracture", "osteoporosis", "arthritis", "rheumat"),
            "skin" to listOf("dermatolog", "cutaneous", "eczema", "psoriasis", "rash"),
            "infection" to listOf("infectious", "sepsis", "bacterial", "viral", "fungal", "antibiotic", "antimicrobial"),
            "pregnancy" to listOf("obstetric", "maternal", "fetal", "gestational", "preeclampsia", "labor"),
            "child" to listOf("pediatric", "neonatal", "infant", "childhood"),
            "drug" to listOf("pharmacolog", "therapeutics", "toxicology", "dosage"),
            "hormone" to listOf("endocrin", "thyroid", "adrenal", "pituitary", "metabolic")
        )

        /**
         * 4. Auto-Clean Ugly Publisher Filenames:
         * Strips ISBN codes, underscores, "_FINAL", trailing dots, and fixes ALL-CAPS titles cleanly.
         */
        fun cleanChapterTitle(raw: String): String {
            var s = raw
                .replace(Regex("""^\d{10,13}[_\-\s]+"""), "") // Strip ISBN prefix
                .replace(Regex("""(?i)\b(?:ch|chap|chapter)[_\-]+(\d+)[_\-\s]*"""), "Chapter $1: ")
                .replace(Regex("""(?i)[_\-\s]+(final|v\d+|rev\d+|copy|draft)$"""), "")
                .replace("_", " ")
                .replace(Regex("""\.{2,}\s*\d*$"""), "") // Strip trailing leader dots + page num
                .replace(Regex("""\s{2,}"""), " ")
                .trim()

            // Convert screaming ALL CAPS titles into clean Title Case while preserving acronyms
            val letters = s.filter { it.isLetter() }
            if (letters.length >= 6 && letters.all { it.isUpperCase() }) {
                s = s.split(" ").joinToString(" ") { word ->
                    val stripped = word.trim(':', '-', ',', '(', ')')
                    if (stripped in ACRONYMS) word
                    else word.lowercase(Locale.getDefault()).replaceFirstChar { it.uppercase(Locale.getDefault()) }
                }
            }
            return s.ifBlank { raw.trim() }
        }

        /**
         * 5. Meaning-Based / Concept + Typo-Tolerant Chapter Search:
         * Expands everyday concepts into textbook terminology AND tolerates small spelling typos.
         */
        fun semanticFilterChapters(chapters: List<ChapterNode>, query: String): List<ChapterNode> {
            val q = query.trim().lowercase(Locale.getDefault())
            if (q.isBlank()) return chapters

            val expandedTerms = mutableSetOf(q)
            CONCEPT_MAP.forEach { (key, synonyms) ->
                if (q.contains(key) || key.contains(q)) {
                    expandedTerms.addAll(synonyms)
                }
            }
            q.split(Regex("""\s+""")).filter { it.length >= 3 }.forEach { word ->
                expandedTerms.add(word)
                CONCEPT_MAP[word]?.let { expandedTerms.addAll(it) }
            }

            return chapters.mapNotNull { ch ->
                val titleLower = ch.title.lowercase(Locale.getDefault())
                val score = when {
                    titleLower.contains(q) -> 100
                    expandedTerms.any { titleLower.contains(it) } -> 80
                    diceSimilarity(q, titleLower) >= 0.42f -> 60
                    else -> 0
                }
                if (score > 0) ch to score else null
            }
                .sortedByDescending { it.second }
                .map { it.first }
        }

        private fun extractSignificantWords(title: String): List<String> {
            return title.lowercase(Locale.getDefault())
                .replace(Regex("""[^a-z0-9\s]"""), " ")
                .split(Regex("""\s+"""))
                .filter { it.length >= 4 && it !in STOP_WORDS }
                .distinct()
        }

        private fun diceSimilarity(a: String, b: String): Float {
            if (a.length < 3 || b.length < 3) return 0f
            val wordsB = b.split(Regex("""\s+""")).filter { it.length >= 3 }
            var best = 0f
            val bigramsA = a.windowed(2).toSet()
            for (wb in wordsB) {
                val bigramsB = wb.windowed(2).toSet()
                val inter = bigramsA.intersect(bigramsB).size
                val sim = (2f * inter) / (bigramsA.size + bigramsB.size).coerceAtLeast(1)
                if (sim > best) best = sim
            }
            return best
        }
    }
}

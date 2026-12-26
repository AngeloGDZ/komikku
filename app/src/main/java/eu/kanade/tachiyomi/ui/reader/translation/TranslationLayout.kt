package eu.kanade.tachiyomi.ui.reader.translation

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Integer rectangle in capture pixels, kept free of Android types so that this logic can be unit tested. */
data class TextBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top

    fun union(other: TextBox) = TextBox(
        min(left, other.left),
        min(top, other.top),
        max(right, other.right),
        max(bottom, other.bottom),
    )

    fun overlapX(other: TextBox) = min(right, other.right) - max(left, other.left)

    fun overlapY(other: TextBox) = min(bottom, other.bottom) - max(top, other.top)

    fun overlapArea(other: TextBox): Long =
        max(0, overlapX(other)).toLong() * max(0, overlapY(other)).toLong()
}

data class TextLine(val text: String, val box: TextBox)

/** Lines that belong to the same speech bubble. */
data class TextRegion(val lines: List<TextLine>, val vertical: Boolean) {
    val box: TextBox = lines.map { it.box }.reduce(TextBox::union)

    /** Median line height, or median column width when the text is written vertically. */
    val thickness: Int = lines.map { if (vertical) it.box.width else it.box.height }.sorted()[lines.size / 2]
}

/** Text of a region, ready for a translator. */
data class PageText(val text: String, val source: TextBox)

data class TranslatedRegion(val original: String, val translated: String, val source: TextBox)

object TranslationLayout {

    private const val MERGE_GAP = 0.6f
    private const val MERGE_OVERLAP = 0.5f
    private const val MAX_THICKNESS_RATIO = 1.6f
    private const val UPPERCASE_RATIO = 0.5f
    private val unspacedLanguages = setOf("ja", "zh")
    private val digitsInWord = Regex("(?<=\\p{L})[01568](?=\\p{L})|(?<=\\p{L}{2})0\\b")
    private val lookalikes = mapOf("0" to "O", "1" to "I", "5" to "S", "6" to "G", "8" to "B")

    fun regionOf(lines: List<TextLine>, language: String): TextRegion? {
        val valid = lines.filter { it.text.isNotBlank() && it.box.width > 0 && it.box.height > 0 }
        if (valid.isEmpty()) return null
        val vertical = language in unspacedLanguages &&
            valid.count { it.text.length > 1 && it.box.height > it.box.width * 1.5f } * 2 > valid.size
        return TextRegion(valid, vertical)
    }

    /** The recognizer often splits one bubble in several blocks: joins the ones that are clearly together. */
    fun merge(regions: List<TextRegion>): List<TextRegion> {
        val result = regions.toMutableList()
        var i = 0
        while (i < result.size) {
            val j = (i + 1 until result.size).firstOrNull { belongTogether(result[i], result[it]) }
            if (j == null) {
                i++
            } else {
                val other = result.removeAt(j)
                result[i] = TextRegion(result[i].lines + other.lines, result[i].vertical)
                // The region has grown, so earlier ones may touch it now
                i = 0
            }
        }
        return result
    }

    private fun belongTogether(a: TextRegion, b: TextRegion): Boolean {
        if (a.vertical != b.vertical) return false
        val thin = min(a.thickness, b.thickness)
        if (max(a.thickness, b.thickness) > thin * MAX_THICKNESS_RATIO) return false
        // Along the reading direction of the lines they must be aligned, across it they must be close
        val aligned = if (a.vertical) a.box.overlapY(b.box) else a.box.overlapX(b.box)
        val gap = -(if (a.vertical) a.box.overlapX(b.box) else a.box.overlapY(b.box))
        val shortest = if (a.vertical) min(a.box.height, b.box.height) else min(a.box.width, b.box.width)
        return aligned >= shortest * MERGE_OVERLAP && gap <= thin * MERGE_GAP
    }

    /** Digits between letters are misread letters, as in `PR0BLEM`. */
    fun fixLookalikes(text: String) = text.replace(digitsInWord) { lookalikes.getValue(it.value) }

    fun textsOf(regions: List<TextRegion>, language: String): List<PageText> =
        regions.sortedBy { it.box.top }
            .mapNotNull { region -> textOf(region, language)?.let { PageText(it, region.box) } }

    /** Names and sound effects come back unchanged, a label would only cover the art. */
    fun labelsOf(texts: List<PageText>, translations: List<String>): List<TranslatedRegion> =
        useful(texts.zip(translations) { text, translation -> TranslatedRegion(text.text, translation.trim(), text.source) })

    fun useful(regions: List<TranslatedRegion>): List<TranslatedRegion> =
        regions.filterNot { it.translated.isEmpty() || it.translated.equals(it.original, ignoreCase = true) }

    /** Text of the region in reading order, ready for the translator, or null if it isn't worth translating. */
    fun textOf(region: TextRegion, language: String): String? {
        val lines = if (region.vertical) {
            region.lines.sortedByDescending { it.box.right }
        } else {
            region.lines.sortedBy { it.box.top }
        }.map { it.text.trim() }

        val text = if (language in unspacedLanguages) {
            lines.joinToString("")
        } else {
            lines.reduce { joined, line ->
                // Undo the hyphenation used to fit words in the bubble
                if (joined.length > 1 && joined.endsWith("-") && joined[joined.length - 2].isLetter() &&
                    line.firstOrNull()?.isLetter() == true
                ) {
                    joined.dropLast(1) + line
                } else {
                    "$joined $line"
                }
            }
        }
        val letters = text.count { it.isLetter() }
        val minimum = if (language in unspacedLanguages || language == "ko") 1 else 2
        return if (letters < minimum) null else toSentenceCase(fixLookalikes(text), language)
    }

    /** Comics are usually lettered in capitals, which translation models handle badly. */
    fun toSentenceCase(text: String, language: String): String {
        val cased = text.filter { it.isUpperCase() || it.isLowerCase() }
        if (cased.length < 2 || cased.count { it.isUpperCase() } < cased.length * UPPERCASE_RATIO) return text

        val locale = Locale.forLanguageTag(language)
        val result = StringBuilder()
        var startOfSentence = true
        text.lowercase(locale).forEach { char ->
            if (startOfSentence && char.isLetter()) {
                result.append(char.toString().uppercase(locale))
                startOfSentence = false
            } else {
                result.append(char)
                if (char in ".!?…") startOfSentence = true
            }
        }
        return if (language == "en") result.replace(Regex("\\bi\\b"), "I") else result.toString()
    }

    /**
     * Places a label of each of the [sizes] (width to height) next to its source: beside it if there is room,
     * otherwise below or above. When nothing is free, takes the position that covers the least.
     */
    fun place(
        sources: List<TextBox>,
        sizes: List<Pair<Int, Int>>,
        width: Int,
        height: Int,
        gap: Int,
    ): List<TextBox> {
        val placed = mutableListOf<TextBox>()
        sources.forEachIndexed { index, source ->
            val (w, h) = sizes[index]
            val centerX = (source.left + source.right - w) / 2
            val centerY = (source.top + source.bottom - h) / 2
            placed += listOf(
                source.right + gap to centerY,
                source.left - gap - w to centerY,
                centerX to source.bottom + gap,
                centerX to source.top - gap - h,
            )
                .map { (x, y) ->
                    val left = x.coerceIn(0, max(0, width - w))
                    val top = y.coerceIn(0, max(0, height - h))
                    TextBox(left, top, left + w, top + h)
                }
                // minBy keeps the first of equals, so the order above is the order of preference
                .minBy { label -> (sources + placed).sumOf { it.overlapArea(label) } }
        }
        return placed
    }
}

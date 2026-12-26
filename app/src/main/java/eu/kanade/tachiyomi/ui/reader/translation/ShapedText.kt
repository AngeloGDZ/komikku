package eu.kanade.tachiyomi.ui.reader.translation

import kotlin.math.max
import kotlin.math.min

data class ShapedLine(val text: String, val centerX: Float, val top: Float)

/** A text split in [lines] that follow the shape of its bubble. */
data class ShapedText(val size: Float, val lineHeight: Float, val lines: List<ShapedLine>) {

    companion object {
        /**
         * Finds the biggest of the [sizes] with which the [text] fits in the [space], centered where the [source] was,
         * or null if none does.
         *
         * @param spaceWidth the width of a space with a text of size 1
         * @param widthOf the width of a word with a text of size 1
         */
        fun fit(
            text: String,
            space: BubbleSpace,
            source: TextBox,
            sizes: IntRange,
            spaceWidth: Float,
            widthOf: (String) -> Float,
        ): ShapedText? {
            val words = text.split(' ', '\n').filter { it.isNotEmpty() }
            if (words.isEmpty() || space.lefts.isEmpty()) return null
            val widths = words.map(widthOf)
            val biggest = sizes.reversed().firstNotNullOfOrNull { split(it, words, widths, spaceWidth, space, source) }
                ?: return null
            if (biggest.shortLines(widthOf) == 0) return biggest
            // A line with a lonely short word looks worse than a slightly smaller text
            return (biggest.size.toInt() downTo max(sizes.first, (biggest.size * MAX_SHRINK).toInt()))
                .mapNotNull { split(it, words, widths, spaceWidth, space, source) }
                .minBy { it.shortLines(widthOf) }
        }

        private fun ShapedText.shortLines(widthOf: (String) -> Float): Int {
            val widths = lines.map { widthOf(it.text) }
            val widest = widths.max()
            return widths.withIndex().count { (index, width) ->
                width < widest * if (index == widths.lastIndex) SHORT_LAST_LINE else SHORT_LINE
            }
        }

        private fun split(
            size: Int,
            words: List<String>,
            widths: List<Float>,
            spaceWidth: Float,
            space: BubbleSpace,
            source: TextBox,
        ): ShapedText? {
            val lineHeight = size * LINE_HEIGHT
            val centerX = (source.left + source.right) / 2f
            val centerY = (source.top + source.bottom) / 2f
            val rowHeight = (space.bottom - space.top).toFloat() / space.lefts.size
            for (count in 1..words.size) {
                val top = centerY - count * lineHeight / 2
                if (top < space.top || top + count * lineHeight > space.bottom) return null
                val lines = mutableListOf<ShapedLine>()
                var next = 0
                while (lines.size < count && next < words.size) {
                    val lineTop = top + lines.size * lineHeight
                    val rows = rowsOf((lineTop - space.top) / rowHeight, (lineTop + lineHeight - space.top) / rowHeight, space)
                    // As wide to both sides, to keep it centered
                    val room = 2 * rows.minOf { min(centerX - space.lefts[it], space.rights[it] - centerX) }
                    val start = next
                    var width = 0f
                    while (next < words.size) {
                        val wider = width + (widths[next] + if (next > start) spaceWidth else 0f) * size
                        if (wider > room) break
                        width = wider
                        next++
                    }
                    if (next == start) break
                    lines += ShapedLine(words.subList(start, next).joinToString(" "), centerX, lineTop)
                }
                if (next == words.size && lines.size == count) return ShapedText(size.toFloat(), lineHeight, lines)
            }
            return null
        }

        private fun rowsOf(from: Float, to: Float, space: BubbleSpace): IntRange {
            val last = space.lefts.lastIndex
            // Without the tiny part of a row that is due to rounding
            val first = (from + ROUNDING).toInt().coerceIn(0, last)
            return first..(to - ROUNDING).toInt().coerceIn(first, last)
        }

        private const val LINE_HEIGHT = 1.15f
        private const val MAX_SHRINK = 0.88f
        private const val SHORT_LINE = 0.4f
        private const val SHORT_LAST_LINE = 0.2f
        private const val ROUNDING = 0.001f
    }
}

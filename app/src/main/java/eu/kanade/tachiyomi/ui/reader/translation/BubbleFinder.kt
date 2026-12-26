package eu.kanade.tachiyomi.ui.reader.translation

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What there is around a text: the [color] behind it and, if that is plain, the area where another text can be written.
 * It's cut from [top] to [bottom] in rows of the same height, each free between its [lefts] and [rights].
 *
 * @param lineHeight the one of the original text, or 0 when it isn't known
 */
data class BubbleSpace(
    val color: Int,
    val lineHeight: Int,
    val top: Int,
    val bottom: Int,
    val lefts: List<Int>,
    val rights: List<Int>,
)

/** A [BubbleSpace] in fractions of its page. */
@Serializable
data class PageSpace(
    val color: Int,
    val lineHeight: Float,
    val top: Float,
    val bottom: Float,
    val lefts: List<Float>,
    val rights: List<Float>,
) {
    fun on(page: TextBox): BubbleSpace {
        fun x(value: Float) = page.left + (value * page.width).roundToInt()
        fun y(value: Float) = page.top + (value * page.height).roundToInt()
        return BubbleSpace(color, (lineHeight * page.height).roundToInt(), y(top), y(bottom), lefts.map(::x), rights.map(::x))
    }

    companion object {
        fun of(space: BubbleSpace, page: TextBox): PageSpace {
            fun x(value: Int) = (value - page.left).toFloat() / page.width
            fun y(value: Int) = (value - page.top).toFloat() / page.height
            return PageSpace(
                color = space.color,
                lineHeight = space.lineHeight.toFloat() / page.height,
                top = y(space.top),
                bottom = y(space.bottom),
                lefts = space.lefts.map(::x),
                rights = space.rights.map(::x),
            )
        }
    }
}

/** Finds how much of the bubble around a text is free, from the color that surrounds the text. */
object BubbleFinder {

    /**
     * @param others the rest of the texts, that keep the part of the bubble that is closer to them
     * @param read gives the ARGB pixels of an area of the [image], row by row
     */
    fun find(
        text: TextBox,
        others: List<TextBox>,
        image: TextBox,
        lineHeight: Int,
        read: (TextBox) -> IntArray,
    ): BubbleSpace {
        val scale = max(image.width, 1) / REFERENCE_WIDTH
        val marginX = max(max(text.width * MARGIN_X, text.height * MARGIN_X_TALL), MIN_MARGIN * scale).toInt()
        val marginY = max(text.height * MARGIN_Y, MIN_MARGIN * scale).toInt()
        val area = text.grown(marginX, marginY).within(image)
        if (area.width <= 0 || area.height <= 0) return none(FALLBACK_COLOR, lineHeight)
        val pixels = read(area)

        // The recognizer may leave out the edge of the letters
        val letters = text.grown((LETTERS_MARGIN * scale).roundToInt().coerceAtLeast(1)).within(image)
        val ring = letters.grown((RING * scale).roundToInt().coerceAtLeast(2)).within(area)
        val around = buildList {
            for (y in ring.top until ring.bottom) {
                for (x in ring.left until ring.right) {
                    if (!letters.has(x, y)) add(pixels[(y - area.top) * area.width + x - area.left])
                }
            }
        }
        if (around.isEmpty()) return none(FALLBACK_COLOR, lineHeight)
        val color = median(around)
        if (around.count { difference(it, color) <= PLAIN_DIFFERENCE } < around.size * MIN_PLAIN) return none(color, lineHeight)

        // One that is outside may still be the closest to a part of the area
        val nearby = area.grown(marginX, marginY)
        val rivals = others.filter { it != text && it.overlapArea(nearby) > 0 }
        val blocked = BooleanArray(pixels.size) { index ->
            val x = area.left + index % area.width
            val y = area.top + index / area.width
            !letters.has(x, y) &&
                (
                    difference(pixels[index], color) > FREE_DIFFERENCE ||
                        rivals.any { it.distanceTo(x, y) <= text.distanceTo(x, y) }
                    )
        }
        val free = Free(blocked, area, image, reach = (EDGE * scale).roundToInt().coerceAtLeast(2))
        return rows(free, text, area)?.let { (top, bottom, spans) ->
            BubbleSpace(color, lineHeight, top, bottom, spans.map { it.first }, spans.map { it.second })
        } ?: none(color, lineHeight)
    }

    private fun none(color: Int, lineHeight: Int) = BubbleSpace(color, lineHeight, 0, 0, emptyList(), emptyList())

    /** Goes up and down from the middle of the text while it's free. */
    private fun rows(free: Free, text: TextBox, area: TextBox): Triple<Int, Int, List<Pair<Int, Int>>>? {
        val x = (text.left + text.right) / 2
        val middle = (text.top + text.bottom) / 2
        if (!free.at(x, middle)) return null
        var top = middle
        while (top > area.top && free.at(x, top - 1)) top--
        var bottom = middle + 1
        while (bottom < area.bottom && free.at(x, bottom)) bottom++
        if (bottom - top < ROWS) return null

        val spans = List(ROWS) { row ->
            var left = area.left
            var right = area.right
            for (y in top + (bottom - top) * row / ROWS until top + (bottom - top) * (row + 1) / ROWS) {
                var start = x
                while (start > left && free.at(start - 1, y)) start--
                var end = x + 1
                while (end < right && free.at(end, y)) end++
                left = max(left, start)
                right = min(right, end)
            }
            left to right
        }
        return Triple(top, bottom, spans)
    }

    /** What has nothing blocked closer than [reach], to not touch the outline. Outside of the area nothing is known. */
    private class Free(blocked: BooleanArray, private val area: TextBox, image: TextBox, reach: Int) {
        private val near: BooleanArray

        init {
            val columns = area.width
            val rows = area.height
            val besides = BooleanArray(blocked.size)
            for (y in 0 until rows) {
                spread(columns, reach, area.left == image.left, area.right == image.right, { blocked[y * columns + it] }) {
                    besides[y * columns + it] = true
                }
            }
            near = BooleanArray(blocked.size)
            for (x in 0 until columns) {
                spread(rows, reach, area.top == image.top, area.bottom == image.bottom, { besides[it * columns + x] }) {
                    near[it * columns + x] = true
                }
            }
        }

        fun at(x: Int, y: Int) = !near[(y - area.top) * area.width + x - area.left]

        private inline fun spread(
            count: Int,
            reach: Int,
            isStartBlocked: Boolean,
            isEndBlocked: Boolean,
            isBlocked: (Int) -> Boolean,
            block: (Int) -> Unit,
        ) {
            var next = if (isStartBlocked) reach else 0
            for (i in 0 until count) {
                if (isBlocked(i)) {
                    for (j in max(i - reach, 0) until i) block(j)
                    next = i + reach + 1
                }
                if (i < next || (isEndBlocked && i >= count - reach)) block(i)
            }
        }
    }

    private fun TextBox.grown(x: Int, y: Int = x) = TextBox(left - x, top - y, right + x, bottom + y)

    private fun TextBox.within(other: TextBox) = TextBox(
        max(left, other.left),
        max(top, other.top),
        min(right, other.right),
        min(bottom, other.bottom),
    )

    private fun TextBox.has(x: Int, y: Int) = x in left until right && y in top until bottom

    /** Squared, as it's only for comparing. */
    private fun TextBox.distanceTo(x: Int, y: Int): Long {
        val dx = max(0, max(left - x, x - right)).toLong()
        val dy = max(0, max(top - y, y - bottom)).toLong()
        return dx * dx + dy * dy
    }

    private fun difference(a: Int, b: Int) = max(
        abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)),
        max(abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)), abs((a and 0xFF) - (b and 0xFF))),
    )

    private fun median(colors: List<Int>): Int {
        fun channel(shift: Int) = colors.map { it shr shift and 0xFF }.sorted()[colors.size / 2] shl shift
        return FALLBACK_BLACK or channel(16) or channel(8) or channel(0)
    }

    private const val FALLBACK_COLOR = -1
    private const val FALLBACK_BLACK = 0xFF shl 24

    /** The distances below are for a page this wide. */
    private const val REFERENCE_WIDTH = 1080f
    private const val MARGIN_X = 0.45f
    private const val MARGIN_X_TALL = 0.25f
    private const val MARGIN_Y = 0.4f
    private const val MIN_MARGIN = 30f
    private const val LETTERS_MARGIN = 3f
    private const val RING = 5f
    private const val EDGE = 4f

    private const val PLAIN_DIFFERENCE = 14
    private const val FREE_DIFFERENCE = 28
    private const val MIN_PLAIN = 0.75f
    private const val ROWS = 24
}

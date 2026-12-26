package eu.kanade.tachiyomi.ui.reader.translation

import kotlin.math.ceil

/** What is left to do of a chapter and in which order. */
object ChapterOrder {
    /** The next page to translate: the [current] one, those after it and then those before it, or null at the end. */
    fun next(count: Int, current: Int, isTaken: (Int) -> Boolean): Int? {
        if (count <= 0) return null
        val start = current.coerceIn(0, count - 1)
        return (start until count).firstOrNull { !isTaken(it) } ?: (0 until start).firstOrNull { !isTaken(it) }
    }

    /** Cuts long strips in overlapping parts that can be read well, from top to bottom. */
    fun parts(width: Int, height: Int): List<TextBox> {
        if (width <= 0 || height <= 0) return emptyList()
        if (height <= width * MAX_RATIO) return listOf(TextBox(0, 0, width, height))
        val part = width * PART_RATIO
        val step = part * (1 - OVERLAP)
        val count = ceil((height - part) / step).toInt() + 1
        return List(count) { index ->
            val top = if (index == count - 1) height - part.toInt() else (index * step).toInt()
            TextBox(0, top, width, top + part.toInt())
        }
    }

    private const val MAX_RATIO = 2f
    private const val PART_RATIO = 1.6f
    private const val OVERLAP = 0.3f
}

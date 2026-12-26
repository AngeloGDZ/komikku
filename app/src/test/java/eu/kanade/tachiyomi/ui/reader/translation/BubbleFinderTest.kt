package eu.kanade.tachiyomi.ui.reader.translation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.hypot

class BubbleFinderTest {

    private val image = TextBox(0, 0, 1000, 1000)

    /** The page is drawn by [color], and the area that is read of it is handed over as Android does. */
    private fun find(text: TextBox, others: List<TextBox> = emptyList(), color: (Int, Int) -> Int) =
        BubbleFinder.find(text, others, image, lineHeight = 20) { area ->
            IntArray(area.width * area.height) { color(area.left + it % area.width, area.top + it / area.width) }
        }

    private fun gray(level: Int) = (0xFF shl 24) or (level shl 16) or (level shl 8) or level

    /** A round bubble of radius 200 over a page of another gray. */
    private fun bubble(x: Int, y: Int, inside: Int, outside: Int) =
        gray(if (hypot(x - 500.0, y - 500.0) < 200) inside else outside)

    @Test
    fun `finds the shape of a bubble`() {
        val text = TextBox(400, 450, 600, 550)
        val space = find(text) { x, y -> bubble(x, y, 255, 0) }
        assertEquals(gray(255), space.color)
        val middle = space.lefts.size / 2
        // The middle is as wide as the window lets, and the ends follow the curve
        assertTrue(space.rights[middle] - space.lefts[middle] > 340)
        space.lefts.indices.forEach { row ->
            val y = space.top + (space.bottom - space.top) * (row + 0.5) / space.lefts.size
            assertTrue(hypot(space.lefts[row] - 500.0, y - 500) < 200)
            assertTrue(hypot(space.rights[row] - 500.0, y - 500) < 200)
        }
    }

    @Test
    fun `the color is the one around the text, not the one of the letters`() {
        val text = TextBox(400, 450, 600, 550)
        val space = find(text) { x, y ->
            val isLetter = x in 402..598 && y in 452..548 && x % 10 < 6
            if (isLetter) gray(255) else bubble(x, y, 20, 255)
        }
        assertEquals(gray(20), space.color)
        assertTrue(space.lefts.isNotEmpty())
    }

    @Test
    fun `a text over a drawing has a color but no space`() {
        val space = find(TextBox(400, 450, 600, 550)) { x, y -> gray(abs(x * 31 + y * 17) % 256) }
        assertTrue(space.lefts.isEmpty())
    }

    @Test
    fun `bubbles that are joined share the space between their texts`() {
        val upper = TextBox(400, 300, 600, 400)
        val lower = TextBox(400, 460, 600, 560)
        val first = find(upper, listOf(lower)) { _, _ -> gray(255) }
        val second = find(lower, listOf(upper)) { _, _ -> gray(255) }
        assertTrue(first.bottom in 400..430)
        assertTrue(second.top in 430..460)
    }

    @Test
    fun `stays in the page`() {
        val space = find(TextBox(5, 5, 105, 65)) { _, _ -> gray(255) }
        assertTrue(space.top >= 0 && space.lefts.all { it >= 0 })
    }

    @Test
    fun `the space follows the page`() {
        val page = TextBox(0, 0, 1000, 2000)
        val space = BubbleSpace(gray(255), 20, 100, 300, listOf(200, 100), listOf(400, 500))
        assertEquals(space, PageSpace.of(space, page).on(page))
        val moved = PageSpace.of(space, page).on(TextBox(50, 10, 550, 1010))
        assertEquals(BubbleSpace(gray(255), 10, 60, 160, listOf(150, 100), listOf(250, 300)), moved)
    }
}

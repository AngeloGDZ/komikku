package eu.kanade.tachiyomi.ui.reader.translation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShapedTextTest {

    private val white = -1

    /** Each letter is half as wide as the text is high. */
    private fun fit(text: String, space: BubbleSpace, source: TextBox, sizes: IntRange) = ShapedText.fit(
        text = text,
        space = space,
        source = source,
        sizes = sizes,
        spaceWidth = 0.5f,
        widthOf = { it.length * 0.5f },
    )

    private fun square(side: Int) = BubbleSpace(white, 0, 0, side, List(24) { 0 }, List(24) { side })

    @Test
    fun `uses the biggest text that fits`() {
        val space = square(200)
        val shaped = fit("aaaa bbbb cccc", space, TextBox(50, 50, 150, 150), 10..60)!!
        assertEquals(listOf("aaaa", "bbbb", "cccc"), shaped.lines.map { it.text })
        assertTrue(shaped.size > 40)
        assertTrue(shaped.lines.first().top >= 0 && shaped.lines.last().top + shaped.lineHeight <= 200)
    }

    @Test
    fun `lines are centered on the text and stay in the shape`() {
        // A rhombus
        val half = List(24) { if (it < 12) 20 + it * 15 else 20 + (23 - it) * 15 }
        val space = BubbleSpace(white, 0, 0, 400, half.map { 200 - it }, half.map { 200 + it })
        val shaped = fit("uno dos tres cuatro cinco seis siete ocho", space, TextBox(100, 150, 300, 250), 10..60)!!
        assertEquals("uno dos tres cuatro cinco seis siete ocho", shaped.lines.joinToString(" ") { it.text })
        shaped.lines.forEach { line ->
            assertEquals(200f, line.centerX)
            val width = line.text.length * 0.5f * shaped.size
            for (row in 0 until 24) {
                val top = 400f / 24 * row
                if (top + 400f / 24 > line.top && top < line.top + shaped.lineHeight) assertTrue(width <= half[row] * 2)
            }
        }
    }

    @Test
    fun `gives up when not even the smallest text fits`() {
        assertNull(fit("internacionalmente", square(50), TextBox(10, 10, 40, 40), 10..60))
        assertNull(fit("a", BubbleSpace(white, 0, 0, 0, emptyList(), emptyList()), TextBox(10, 10, 40, 40), 10..60))
    }

    @Test
    fun `prefers fuller lines to a slightly bigger text`() {
        // At 40 there would be a line with just "y", at 38 there is room for it beside the others
        val space = BubbleSpace(white, 0, 0, 200, List(24) { 0 }, List(24) { 197 })
        val shaped = fit("carga y aaaaaaaa y", space, TextBox(50, 50, 147, 150), 30..40)!!
        assertEquals(listOf("carga y", "aaaaaaaa y"), shaped.lines.map { it.text })
    }
}

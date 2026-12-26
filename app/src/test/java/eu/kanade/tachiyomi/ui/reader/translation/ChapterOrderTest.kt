package eu.kanade.tachiyomi.ui.reader.translation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChapterOrderTest {

    @Test
    fun `goes from the current page to the end and then back to the start`() {
        val done = mutableSetOf<Int>()
        val order = generateSequence {
            ChapterOrder.next(8, 3, 3, done::contains).takeIf { it.isNotEmpty() }?.also(done::addAll)
        }.toList()
        assertEquals(listOf(listOf(3), listOf(4, 5, 6), listOf(7), listOf(0, 1, 2)), order)
    }

    @Test
    fun `a page that is opened goes first`() {
        assertEquals(listOf(6), ChapterOrder.next(8, 6, 3, setOf(0, 1)::contains))
        assertEquals(emptyList<Int>(), ChapterOrder.next(0, 0, 3) { false })
    }

    @Test
    fun `a page is read whole and a strip in parts that overlap`() {
        assertEquals(listOf(TextBox(0, 0, 1000, 1500)), ChapterOrder.parts(1000, 1500))
        val parts = ChapterOrder.parts(800, 12345)
        assertEquals(0, parts.first().top)
        assertEquals(12345, parts.last().bottom)
        parts.zipWithNext { a, b -> assertTrue(a.bottom - b.top >= 380 && b.top > a.top) }
    }
}

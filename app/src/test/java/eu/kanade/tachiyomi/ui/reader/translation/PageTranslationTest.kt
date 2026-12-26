package eu.kanade.tachiyomi.ui.reader.translation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PageTranslationTest {

    private val screen = TextBox(0, 0, 1000, 2000)
    private val page = TextBox(0, 250, 1000, 1750)

    private fun region(text: String, left: Int, top: Int, right: Int, bottom: Int) =
        TranslatedRegion(text, "$text!", TextBox(left, top, right, bottom))

    private fun zoomed(box: TextBox, x: Int, y: Int, scale: Int) =
        TextBox(x, y, x + box.width * scale, y + box.height * scale)

    @Test
    fun `labels follow the page when it is moved and zoomed`() {
        val label = PageTranslation().plus(listOf(region("a", 100, 400, 300, 500)), page, screen, false).labels.single()
        assertEquals(TextBox(100, 400, 300, 500), label.source.on(page))
        assertEquals(TextBox(-900, 400, -700, 500), label.source.on(TextBox(-1000, 250, 0, 1750)))
        assertEquals(TextBox(200, 300, 600, 500), label.source.on(zoomed(page, 0, 0, 2)))
    }

    @Test
    fun `a whole page is translated once`() {
        assertTrue(PageTranslation().isMissing(page, screen))
        val done = PageTranslation().plus(emptyList(), page, screen, false)
        assertFalse(done.isMissing(page, screen))
        assertFalse(done.isMissing(zoomed(page, -700, -400, 2), screen))
    }

    @Test
    fun `a page that shows just an edge waits`() {
        assertFalse(PageTranslation().isMissing(TextBox(980, 250, 1980, 1750), screen))
    }

    @Test
    fun `long strips are translated as they appear`() {
        val strip = TextBox(0, 0, 1000, 6000)
        val cut = region("cut", 100, 1900, 300, 1999)
        val first = PageTranslation().plus(listOf(region("a", 100, 400, 300, 500), cut), strip, screen, false)
        assertEquals(listOf("a"), first.labels.map { it.original })
        assertFalse(first.isMissing(TextBox(0, -100, 1000, 5900), screen))

        val moved = TextBox(0, -1000, 1000, 5000)
        assertTrue(first.isMissing(moved, screen))
        val second = first.plus(listOf(region("cut", 100, 900, 300, 1050)), moved, screen, false)
        assertEquals(listOf("a", "cut"), second.labels.map { it.original })
        assertFalse(second.isMissing(moved, screen))
    }

    @Test
    fun `the middle of a strip isn't translated twice at the same place`() {
        val strip = TextBox(0, -2000, 1000, 6000)
        val cut = region("see you", 100, 1890, 300, 1930)
        val done = PageTranslation().plus(listOf(cut), strip, screen, false)
        assertTrue(done.labels.isEmpty())
        assertFalse(done.isMissing(strip, screen))
        assertTrue(done.isMissing(TextBox(0, -2300, 1000, 5700), screen))
    }

    @Test
    fun `known bubbles and those of other pages are left out`() {
        val first = PageTranslation().plus(listOf(region("a", 100, 400, 300, 500)), page, screen, false)
        val again = first.plus(
            listOf(region("a2", 105, 395, 310, 505), region("other page", 100, 1800, 300, 1900)),
            page,
            screen,
            false,
        )
        assertEquals(listOf("a"), again.labels.map { it.original })
    }

    @Test
    fun `labels keep the space of their bubble`() {
        val space = BubbleSpace(-1, 30, 400, 550, listOf(100, 110), listOf(300, 290))
        val found = region("a", 120, 450, 280, 500).copy(space = space)
        val label = PageTranslation().plus(listOf(found), page, screen, false).labels.single()
        assertEquals(space, label.space?.on(page))
    }
}

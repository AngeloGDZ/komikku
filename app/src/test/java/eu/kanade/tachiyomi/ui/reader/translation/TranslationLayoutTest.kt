package eu.kanade.tachiyomi.ui.reader.translation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TranslationLayoutTest {

    private fun line(text: String, left: Int, top: Int, right: Int, bottom: Int) =
        TextLine(text, TextBox(left, top, right, bottom))

    private fun region(language: String, vararg lines: TextLine) =
        TranslationLayout.regionOf(lines.toList(), language)!!

    @Test
    fun `joins blocks of one bubble and keeps other bubbles apart`() {
        val merged = TranslationLayout.merge(
            listOf(
                region("en", line("I DON'T", 100, 100, 300, 130)),
                region("en", line("SOMEWHERE ELSE", 100, 400, 300, 430)),
                region("en", line("KNOW!", 120, 140, 280, 170)),
            ),
        )
        assertEquals(2, merged.size)
        assertEquals("I don't know!", TranslationLayout.textOf(merged[0], "en"))
    }

    @Test
    fun `undoes hyphenation and capitals`() {
        val region = region("en", line("WHAT HAP-", 0, 0, 100, 20), line("PENED? AM I LATE?", 0, 22, 100, 42))
        assertEquals("What happened? Am I late?", TranslationLayout.textOf(region, "en"))
    }

    @Test
    fun `fixes digits read inside words`() {
        val region = region("en", line("NOT A PR0BLEM", 0, 0, 100, 20), line("THAT ONLy", 0, 22, 100, 42))
        assertEquals("Not a problem that only", TranslationLayout.textOf(region, "en"))
        assertEquals("In 2015", TranslationLayout.fixLookalikes("In 2015"))
    }

    @Test
    fun `second reading replaces the first unless it lost text`() {
        val first = region("en", line("PR0BLFM HERE", 100, 100, 300, 130))
        val better = line("PROBLEM HERE", 101, 101, 299, 129)
        val neighbour = line("OTHER", 100, 140, 300, 160)
        assertEquals(listOf(better), TranslationLayout.reread(first, listOf(better, neighbour)).lines)
        assertEquals(first, TranslationLayout.reread(first, listOf(line("PRO", 101, 101, 150, 129))))
    }

    @Test
    fun `leaves mixed case alone`() {
        assertEquals("Hello Tokyo", TranslationLayout.toSentenceCase("Hello Tokyo", "en"))
    }

    @Test
    fun `reads vertical japanese from right to left`() {
        val merged = TranslationLayout.merge(
            listOf(
                region("ja", line("ですか", 100, 100, 130, 200)),
                region("ja", line("元気", 140, 100, 170, 180)),
            ),
        )
        assertEquals("元気ですか", TranslationLayout.textOf(merged.single(), "ja"))
    }

    @Test
    fun `ignores noise`() {
        assertNull(TranslationLayout.textOf(region("en", line("...!", 0, 0, 50, 20)), "en"))
        assertNull(TranslationLayout.regionOf(listOf(line(" ", 0, 0, 50, 20)), "en"))
    }

    @Test
    fun `prefers the right side, then the left`() {
        val size = listOf(200 to 80)
        val atLeft = TextBox(50, 500, 250, 600)
        val atRight = TextBox(800, 500, 1000, 600)
        assertEquals(TextBox(260, 510, 460, 590), TranslationLayout.place(listOf(atLeft), size, 1080, 2000, 10)[0])
        assertEquals(TextBox(590, 510, 790, 590), TranslationLayout.place(listOf(atRight), size, 1080, 2000, 10)[0])
    }

    @Test
    fun `labels stay on screen and off the text`() {
        val sources = listOf(
            TextBox(0, 0, 1080, 200),
            TextBox(100, 600, 400, 700),
            TextBox(450, 600, 800, 700),
        )
        val labels = TranslationLayout.place(sources, List(3) { 400 to 120 }, 1080, 2000, 10)
        labels.forEachIndexed { index, label ->
            assertTrue(label.left >= 0 && label.top >= 0 && label.right <= 1080 && label.bottom <= 2000)
            (sources + labels.filterIndexed { i, _ -> i != index }).forEach {
                assertEquals(0L, it.overlapArea(label))
            }
        }
    }
}

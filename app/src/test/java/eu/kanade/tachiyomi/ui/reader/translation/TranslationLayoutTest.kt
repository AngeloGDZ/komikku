package eu.kanade.tachiyomi.ui.reader.translation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
        assertEquals("In 2015 toO late", TranslationLayout.fixLookalikes("In 2015 to0 late"))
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
}

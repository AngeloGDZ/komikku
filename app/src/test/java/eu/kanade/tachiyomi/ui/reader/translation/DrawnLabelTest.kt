package eu.kanade.tachiyomi.ui.reader.translation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DrawnLabelTest {

    private fun label(name: String, source: TextBox, box: TextBox, isShown: Boolean) =
        DrawnLabel(box, source, "page", PageLabel(name, name, PageBox(0f, 0f, 1f, 1f)), isShown)

    private fun List<DrawnLabel>.nameAt(x: Int, y: Int) = touchedAt(x, y, margin = 10)?.label?.original

    @Test
    fun `a hidden label is touched on the original text only`() {
        val labels = listOf(label("a", TextBox(100, 100, 200, 150), TextBox(100, 300, 200, 350), isShown = false))
        assertEquals("a", labels.nameAt(150, 120))
        assertEquals("a", labels.nameAt(95, 120))
        assertNull(labels.nameAt(80, 120))
        assertNull(labels.nameAt(150, 320))
    }

    @Test
    fun `a shown label is touched on it and on the original text`() {
        val labels = listOf(label("a", TextBox(100, 100, 200, 150), TextBox(100, 300, 200, 350), isShown = true))
        assertEquals("a", labels.nameAt(150, 320))
        assertEquals("a", labels.nameAt(150, 120))
        assertNull(labels.nameAt(150, 220))
    }

    @Test
    fun `a shown label goes before a hidden one under it`() {
        val hidden = label("hidden", TextBox(100, 100, 200, 150), TextBox(100, 100, 200, 150), isShown = false)
        val shown = label("shown", TextBox(100, 300, 200, 350), TextBox(90, 90, 210, 160), isShown = true)
        assertEquals("shown", listOf(shown, hidden).nameAt(150, 120))
    }

    @Test
    fun `between two texts the closest is touched`() {
        val upper = label("upper", TextBox(100, 100, 200, 150), TextBox(100, 100, 200, 150), isShown = false)
        val lower = label("lower", TextBox(100, 160, 200, 200), TextBox(100, 160, 200, 200), isShown = false)
        assertEquals("upper", listOf(upper, lower).nameAt(150, 153))
        assertEquals("lower", listOf(upper, lower).nameAt(150, 157))
    }
}

package eu.kanade.tachiyomi.ui.reader.translation

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Rectangle in fractions of a page, so it's valid wherever the page is moved and at any zoom. */
@Serializable
data class PageBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {

    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom

    fun on(page: TextBox) = TextBox(
        page.left + (left * page.width).roundToInt(),
        page.top + (top * page.height).roundToInt(),
        page.left + (right * page.width).roundToInt(),
        page.top + (bottom * page.height).roundToInt(),
    )

    companion object {
        fun of(box: TextBox, page: TextBox) = PageBox(
            (box.left - page.left).toFloat() / page.width,
            (box.top - page.top).toFloat() / page.height,
            (box.right - page.left).toFloat() / page.width,
            (box.bottom - page.top).toFloat() / page.height,
        )
    }
}

/** Where the page that [key] identifies is on the screen now. It may be partly outside. */
data class PageFrame(val key: Any, val box: TextBox, val hasCroppedBorders: Boolean = false)

/**
 * @param movedTo the center that the user gave to it, in fractions of the page as well
 * @param space where the translation can be written, or null if it wasn't looked for
 */
@Serializable
data class PageLabel(
    val original: String,
    val translated: String,
    val source: PageBox,
    val movedTo: Pair<Float, Float>? = null,
    val space: PageSpace? = null,
)

/**
 * What has been translated of a page.
 *
 * @param covered the parts that have been looked at, since only what is on the screen can be translated
 * @param provisional whether another engine than the chosen one had to do it
 */
@Serializable
data class PageTranslation(
    val labels: List<PageLabel> = emptyList(),
    val covered: List<PageBox> = emptyList(),
    val provisional: Boolean = false,
) {
    /** Whether a good part of what the [screen] shows of the page hasn't been translated yet. */
    fun isMissing(page: TextBox, screen: TextBox): Boolean {
        val visible = visible(page, screen) ?: return false
        if (visible.width.toLong() * visible.height < screen.width.toLong() * screen.height * MIN_VISIBLE) return false
        val area = PageBox.of(withoutCutEdges(visible, page, screen), page)
        var missing = 0
        repeat(SAMPLES) { row ->
            repeat(SAMPLES) { column ->
                val x = area.left + (area.right - area.left) * (column + 0.5f) / SAMPLES
                val y = area.top + (area.bottom - area.top) * (row + 0.5f) / SAMPLES
                if (covered.none { it.contains(x, y) }) missing++
            }
        }
        return missing > SAMPLES * SAMPLES * MAX_MISSING
    }

    /** For when all of the page has been looked at. */
    fun completed() = copy(covered = listOf(PageBox(0f, 0f, 1f, 1f)))

    fun withMoved(label: PageLabel, movedTo: Pair<Float, Float>) =
        copy(labels = labels.map { if (it == label) it.copy(movedTo = movedTo) else it })

    /** Adds the [regions] found while the page was at [page]. Those that were known already stay as they are. */
    fun plus(regions: List<TranslatedRegion>, page: TextBox, screen: TextBox, provisional: Boolean): PageTranslation {
        val visible = visible(page, screen) ?: return this
        val whole = withoutCutEdges(visible, page, screen)
        val known = labels.map { it.source.on(page) }
        val added = regions.filter { region ->
            val box = region.source
            val x = (box.left + box.right) / 2
            val y = (box.top + box.bottom) / 2
            val inPage = x in page.left..page.right && y in page.top..page.bottom
            val isCut = (page.left < screen.left && box.left < whole.left) ||
                (page.top < screen.top && box.top < whole.top) ||
                (page.right > screen.right && box.right > whole.right) ||
                (page.bottom > screen.bottom && box.bottom > whole.bottom)
            inPage && !isCut && known.none { it.isSameAs(box) }
        }
        return PageTranslation(
            labels = labels + added.map { region ->
                PageLabel(
                    original = region.original,
                    translated = region.translated,
                    source = PageBox.of(region.source, page),
                    space = region.space?.let { PageSpace.of(it, page) },
                )
            },
            covered = covered + PageBox.of(whole, page),
            provisional = this.provisional || provisional,
        )
    }

    private fun TextBox.isSameAs(other: TextBox): Boolean {
        val smallest = min(width.toLong() * height, other.width.toLong() * other.height)
        return overlapArea(other) > smallest * SAME_OVERLAP
    }

    companion object {
        private const val SAMPLES = 10
        private const val MAX_MISSING = 0.1f
        private const val MIN_VISIBLE = 0.04f
        private const val CUT_EDGE = 0.06f
        private const val SAME_OVERLAP = 0.3f

        /** Bubbles may be cut where the page goes on outside the [screen], so those edges are left for later. */
        private fun withoutCutEdges(visible: TextBox, page: TextBox, screen: TextBox): TextBox {
            val x = (min(visible.width, screen.width) * CUT_EDGE).toInt()
            val y = (min(visible.height, screen.height) * CUT_EDGE).toInt()
            return TextBox(
                visible.left + if (page.left < screen.left) x else 0,
                visible.top + if (page.top < screen.top) y else 0,
                visible.right - if (page.right > screen.right) x else 0,
                visible.bottom - if (page.bottom > screen.bottom) y else 0,
            )
        }

        private fun visible(page: TextBox, screen: TextBox): TextBox? {
            val box = TextBox(
                max(page.left, screen.left),
                max(page.top, screen.top),
                min(page.right, screen.right),
                min(page.bottom, screen.bottom),
            )
            return box.takeIf { it.width > 0 && it.height > 0 }
        }
    }
}

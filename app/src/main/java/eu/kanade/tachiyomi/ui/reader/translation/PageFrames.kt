package eu.kanade.tachiyomi.ui.reader.translation

import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import androidx.core.view.isVisible
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import kotlin.math.roundToInt

/** Identifies the image of a page, which may be half of a wide one or two joined. */
data class PageKey(val chapterId: Long?, val index: Int, val isInserted: Boolean, val joinedIndex: Int?) {
    companion object {
        fun of(page: ReaderPage, joined: ReaderPage? = null) =
            PageKey(page.chapter.chapter.id, page.index, page is InsertPage, joined?.index)
    }
}

/** The pages that are on the screen inside of this view, in its coordinates. */
fun ViewGroup.pageFrames(): List<PageFrame> {
    val origin = IntArray(2).also(::getLocationInWindow)
    val frames = mutableListOf<PageFrame>()

    fun visit(view: View, parentScale: Float) {
        if (!view.isVisible) return
        val scale = parentScale * view.scaleX
        if (view is ReaderPageImageView) {
            val key = view.translationKey?.invoke() ?: return
            val image = view.imageBounds() ?: return
            val (x, y) = IntArray(2).also(view::getLocationInWindow)
            val box = TextBox(
                x - origin[0] + (image.left * scale).roundToInt(),
                y - origin[1] + (image.top * scale).roundToInt(),
                x - origin[0] + (image.right * scale).roundToInt(),
                y - origin[1] + (image.bottom * scale).roundToInt(),
            )
            if (box.width > 0 && box.height > 0 && box.overlapArea(TextBox(0, 0, width, height)) > 0) {
                frames += PageFrame(key, box, view.hasCroppedBorders)
            }
        } else if (view is ViewGroup) {
            view.children.forEach { visit(it, scale) }
        }
    }
    children.forEach { visit(it, 1f) }
    return frames
}

package eu.kanade.tachiyomi.ui.reader.translation

import android.graphics.Bitmap
import android.graphics.Rect
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import tachiyomi.decoder.ImageDecoder
import java.io.Closeable
import java.io.IOException
import kotlin.math.ceil
import kotlin.time.Duration.Companion.seconds

/** What is left to do of a chapter and in which order. */
object ChapterOrder {
    /**
     * The next pages to translate: first the [current] one alone, to show it soon, then up to [group] at once until the
     * end, and then those before it.
     */
    fun next(count: Int, current: Int, group: Int, isDone: (Int) -> Boolean): List<Int> {
        if (count <= 0) return emptyList()
        val start = current.coerceIn(0, count - 1)
        if (!isDone(start)) return listOf(start)
        val after = (start + 1 until count).filterNot(isDone).take(group)
        return after.ifEmpty { (0 until start).filterNot(isDone).take(group) }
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

/** The image of a page exactly as the reader shows it, unless that one splits, rotates or joins pages. */
class PageImage(private val decoder: ImageDecoder) : Closeable {
    val width: Int = decoder.width
    val height: Int = decoder.height
    val aspect: Float = width.toFloat() / height

    /** How much smaller the bitmaps are than the image. */
    private val sample: Int = (width / MAX_WIDTH).coerceAtLeast(1)

    /** Decodes a [part], with where the page would be if the bitmap was the screen. */
    suspend fun read(part: TextBox): Pair<Bitmap, TextBox> = withContext(Dispatchers.Default) {
        val region = Rect(part.left, part.top, part.right, part.bottom)
        val bitmap = decoder.decode(region = region, sampleSize = sample) ?: throw IOException("Failed to decode page")
        val scale = bitmap.width.toFloat() / part.width
        val page = TextBox(
            (-part.left * scale).toInt(),
            (-part.top * scale).toInt(),
            ((width - part.left) * scale).toInt(),
            // The last part must reach the end in spite of rounding
            if (part.bottom >= height) bitmap.height else ((height - part.top) * scale).toInt(),
        )
        bitmap to page
    }

    override fun close() = decoder.recycle()

    companion object {
        private const val MAX_WIDTH = 1000
        private val LOAD_TIMEOUT = 60.seconds

        /** Downloads the page if it's needed. */
        suspend fun load(page: ReaderPage, cropBorders: Boolean): PageImage {
            if (page.status != Page.State.Ready) {
                withTimeout(LOAD_TIMEOUT) {
                    coroutineScope {
                        // Some loaders never return
                        val loading = launch { page.chapter.pageLoader?.loadPage(page) }
                        page.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
                        loading.cancel()
                    }
                }
            }
            return withContext(Dispatchers.IO) {
                val stream = page.stream?.invoke() ?: throw IOException("Page isn't available")
                val decoder = stream.use { ImageDecoder.newInstance(it, cropBorders) }
                if (decoder == null || decoder.width <= 0 || decoder.height <= 0) throw IOException("Failed to read page")
                PageImage(decoder)
            }
        }
    }
}

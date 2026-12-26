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
import kotlin.time.Duration.Companion.seconds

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

package eu.kanade.tachiyomi.ui.reader.translation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.max
import kotlin.math.min

/** Compares ways of preparing a page for the recognizer, on invented dialogue in several comic typefaces. */
@RunWith(AndroidJUnit4::class)
class RecognitionBenchmark {
    private val translator = PageTranslator()
    private val fonts =
        listOf("comic-neue", "bangers", "patrick-hand-sc", "permanent-marker", "walter-turncoat", "short-stack")
    private val sizes = listOf(17f, 21f, 27f)
    private val speech = listOf(
        listOf("I ONLY WANTED", "TO HELP YOU", "WITH THE", "PROBLEM..."),
        listOf("AT THIS RATE", "WE'LL NEVER", "FIND THE OLD", "LIBRARY!"),
        listOf("DON'T TELL ME", "YOU FORGOT", "YOUR KEYS", "AGAIN?!"),
        listOf("BUT, GOING", "HOME ALONE", "IS A LITTLE", "SCARY."),
        listOf("SO MUCH NOISE", "FOR ONE", "INDIVIDUAL", "CUSTOMER..."),
        listOf("I'LL ASK KENJI", "ABOUT IT", "TOMORROW", "MORNING."),
    )

    private class Cell(val font: String, val size: Float, val text: List<String>, val box: Rect)

    private fun page(shift: Int): Pair<Bitmap, List<Cell>> {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        // Drawn large and reduced, as the reader does with a real page
        val big = Bitmap.createBitmap(1080 * 2, 2400 * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(big)
        canvas.scale(2f, 2f)
        canvas.drawColor(Color.WHITE)
        val cells = fonts.flatMapIndexed { row, font ->
            val face = Typeface.createFromAsset(assets, "$font.ttf")
            sizes.mapIndexed { column, size ->
                val box = Rect(column * 360, row * 400, column * 360 + 360, row * 400 + 400)
                val text = speech[(row + column * 2 + shift) % speech.size]
                val oval = RectF(box).apply { inset(24f, 60f) }
                canvas.drawOval(
                    oval,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = 3f
                    },
                )
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = face
                    textSize = size
                    textAlign = Paint.Align.CENTER
                }
                text.forEachIndexed { i, line ->
                    canvas.drawText(line, box.exactCenterX(), box.exactCenterY() + (i - 1) * size * 1.15f, paint)
                }
                Cell(font, size, text, box)
            }
        }
        return Bitmap.createScaledBitmap(big, 1080, 2400, true) to cells
    }

    private fun scaled(source: Bitmap, box: TextBox, margin: Int, scale: Float): Bitmap {
        val width = ((box.width + margin * 2) * scale).toInt()
        val height = ((box.height + margin * 2) * scale).toInt()
        val result = Bitmap.createBitmap(max(32, width), max(32, height), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(Color.WHITE)
        val matrix = Matrix().apply {
            postTranslate((margin - box.left).toFloat(), (margin - box.top).toFloat())
            postScale(scale, scale)
        }
        canvas.drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        return result
    }

    private fun move(regions: List<TextRegion>, dx: Int, dy: Int, scale: Float) = regions.flatMap { it.lines }.map {
        TextLine(
            it.text,
            TextBox(
                (it.box.left / scale).toInt() + dx,
                (it.box.top / scale).toInt() + dy,
                (it.box.right / scale).toInt() + dx,
                (it.box.bottom / scale).toInt() + dy,
            ),
        )
    }

    private suspend fun whole(page: Bitmap, scale: Float): List<TextLine> {
        val all = TextBox(0, 0, page.width, page.height)
        val image = if (scale == 1f) page else scaled(page, all, 0, scale)
        return move(translator.recognize(image, "en"), 0, 0, scale)
    }

    private suspend fun crops(page: Bitmap, first: Float, target: Float): List<TextLine> {
        val lines = whole(page, first)
        val regions = TranslationLayout.merge(lines.mapNotNull { TranslationLayout.regionOf(listOf(it), "en") })
        return regions.flatMap { region ->
            val margin = region.thickness
            val scale = (target / region.thickness).coerceIn(1f, 5f)
            move(
                translator.recognize(scaled(page, region.box, margin, scale), "en"),
                region.box.left - margin,
                region.box.top - margin,
                scale,
            )
        }
    }

    private fun clean(text: String) = text.uppercase().filter { it.isLetterOrDigit() }

    private fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                current[j] = min(
                    min(current[j - 1], previous[j]) + 1,
                    previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1,
                )
            }
            previous = current
        }
        return previous[b.length]
    }

    @Test
    fun compare() = runBlocking {
        val pages = List(3) { page(it) }
        val variants = linkedMapOf<String, suspend (Bitmap) -> List<TextLine>>(
            "1x" to { whole(it, 1f) },
            "1.5x" to { whole(it, 1.5f) },
            "2x" to { whole(it, 2f) },
            "3x" to { whole(it, 3f) },
            "1x+crop32" to { crops(it, 1f, 32f) },
            "1x+crop48" to { crops(it, 1f, 48f) },
            "1x+crop64" to { crops(it, 1f, 64f) },
            "2x+crop32" to { crops(it, 2f, 32f) },
            "2x+crop48" to { crops(it, 2f, 48f) },
        )
        variants.forEach { (name, read) ->
            val errors = mutableMapOf<String, Int>()
            val totals = mutableMapOf<String, Int>()
            val start = SystemClock.elapsedRealtime()
            val results = pages.map { (bitmap, _) -> read(bitmap) }
            val time = SystemClock.elapsedRealtime() - start
            pages.forEachIndexed { index, (_, cells) ->
                cells.forEach { cell ->
                    val read = results[index]
                        .filter {
                            cell.box.contains((it.box.left + it.box.right) / 2, (it.box.top + it.box.bottom) / 2)
                        }
                        .sortedBy { it.box.top }
                        .joinToString("") { clean(it.text) }
                    val expected = clean(cell.text.joinToString(""))
                    val wrong = distance(expected, read)
                    listOf("all", cell.font, cell.size.toString()).forEach {
                        errors[it] = (errors[it] ?: 0) + wrong
                        totals[it] = (totals[it] ?: 0) + expected.length
                    }
                    if (wrong > 0) Log.i(TAG, "MISS $name ${cell.font} ${cell.size}: $expected -> $read")
                }
            }
            val rates = totals.keys.joinToString(" ") { "$it=%.1f".format(100f * errors.getValue(it) / totals.getValue(it)) }
            Log.i(TAG, "BENCH $name ms/page=${time / pages.size} $rates")
        }
    }

    private companion object {
        const val TAG = "TRDIAG"
    }
}

package eu.kanade.tachiyomi.ui.reader.translation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslationOnDeviceTest {

    private val translator = PageTranslator()

    private fun page(vararg lines: String): Bitmap {
        val bitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 48f
        }
        lines.forEachIndexed { i, line -> canvas.drawText(line, 200f, 400f + i * 58, paint) }
        return bitmap
    }

    private fun <T> stage(name: String, block: suspend () -> T): T = runBlocking {
        try {
            block().also { Log.i(TAG, "$name OK: $it") }
        } catch (e: Throwable) {
            Log.e(TAG, "$name FAILED", e)
            throw e
        }
    }

    @Test
    fun recognizesEnglish() {
        val regions = stage("recognize en") { translator.recognize(page("I DON'T KNOW", "WHERE HE WENT!"), "en") }
        assertTrue(regions.isNotEmpty())
    }

    @Test
    fun recognizesJapanese() {
        val regions = stage("recognize ja") { translator.recognize(page("今日は天気がいいです"), "ja") }
        assertTrue(regions.isNotEmpty())
    }

    @Test
    fun translatesEnglish() {
        val regions = stage("recognize") { translator.recognize(page("I DON'T KNOW", "WHERE HE WENT!"), "en") }
        stage("models") { translator.areModelsDownloaded("en", "es") }
        val result = stage("translate") { translator.translate(TranslationLayout.textsOf(regions, "en").map { it.text }, "en", "es") }
        assertTrue(result.isNotEmpty())
    }

    private companion object {
        const val TAG = "TRDIAG"
    }
}

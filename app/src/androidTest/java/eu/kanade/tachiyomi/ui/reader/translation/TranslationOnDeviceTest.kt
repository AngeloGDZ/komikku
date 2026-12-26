package eu.kanade.tachiyomi.ui.reader.translation

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.lifecycle.lifecycleScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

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

    @Test
    fun translatesTheScreen() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        Thread.sleep(8000)
        val preferences = Injekt.get<ReaderPreferences>()
        preferences.translateTo.set("es")
        // Gemini rejects it, so this also covers the way back to the device
        preferences.geminiKey.set("not-a-key")
        lateinit var controller: ReaderTranslationController
        fun waitFor(): ReaderTranslationState? {
            repeat(120) {
                Thread.sleep(1000)
                val state = controller.state
                if (state is ReaderTranslationState.Message || state is ReaderTranslationState.Translated ||
                    state is ReaderTranslationState.ModelsNeeded
                ) {
                    return state
                }
            }
            return controller.state
        }
        instrumentation.runOnMainSync {
            controller = ReaderTranslationController(activity.lifecycleScope, activity.window, preferences) { "en" }
            controller.start(activity.window.decorView)
        }
        var state = waitFor()
        Log.i(TAG, "screen first: $state")
        if (state is ReaderTranslationState.ModelsNeeded) {
            instrumentation.runOnMainSync { controller.retry(allowDownload = true) }
            Thread.sleep(500)
            state = waitFor()
        }
        Log.i(TAG, "screen final: $state")
        assertTrue(state is ReaderTranslationState.Translated)
        assertEquals(KMR.strings.reader_translate_key_rejected, (state as ReaderTranslationState.Translated).notice?.text)
    }

    private companion object {
        const val TAG = "TRDIAG"
    }
}

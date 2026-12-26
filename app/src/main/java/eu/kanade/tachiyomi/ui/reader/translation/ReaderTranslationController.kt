package eu.kanade.tachiyomi.ui.reader.translation

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.graphics.createBitmap
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import exh.log.xLogE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import tachiyomi.i18n.kmk.KMR
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds

sealed interface ReaderTranslationState {
    /** The screen is about to be captured, so nothing may be drawn over the page. */
    data object Capturing : ReaderTranslationState
    data object Working : ReaderTranslationState
    data object Translating : ReaderTranslationState
    data object Downloading : ReaderTranslationState

    /** Needs the models of the device, maybe because of the [notice] about another engine. */
    data class ModelsNeeded(val notice: TranslationNotice? = null) : ReaderTranslationState
    data class Message(val text: StringResource, val detail: String? = null) : ReaderTranslationState
    data class Translated(
        val regions: List<TranslatedRegion>,
        val width: Int,
        val height: Int,
        val engine: TranslationEngine,
        val notice: TranslationNotice? = null,
    ) : ReaderTranslationState
}

/**
 * Translates what the reader is showing. It works on a capture of the screen instead of the page file, so the result
 * lines up with the page in every reading mode, zoom level and crop. Must be used from the main thread.
 */
class ReaderTranslationController(
    private val scope: CoroutineScope,
    private val window: Window,
    private val preferences: ReaderPreferences,
    private val mangaLanguage: () -> String?,
) {
    private val translator = PageTranslator()
    private val deepL = DeepLTranslator()
    private val gemini = GeminiTranslator()
    private var job: Job? = null
    private var capture: Bitmap? = null

    var state by mutableStateOf<ReaderTranslationState?>(null)
        private set

    /** Language the manga is in, or null when the source doesn't tell and the user hasn't chosen one. */
    val sourceLanguage: String?
        get() = preferences.translateFrom.get().ifEmpty { mangaLanguage().orEmpty() }
            .let { PageTranslator.normalize(it, PageTranslator.sourceLanguages) }

    val targetLanguage: String
        get() = preferences.translateTo.get().ifEmpty { Locale.getDefault().language }
            .let { PageTranslator.normalize(it, PageTranslator.targetLanguages) }
            ?: "en"

    fun start(view: View) {
        launchJob {
            state = ReaderTranslationState.Capturing
            // Wait until the reader bars and the system bars are gone
            delay(CAPTURE_DELAY)
            val bitmap = capture(view)
            capture = bitmap
            if (bitmap == null) {
                state = ReaderTranslationState.Message(KMR.strings.reader_translate_error_capture)
            } else {
                process(bitmap, allowDownload = false)
            }
        }
    }

    /** Translates the same capture again, after changing a language or accepting the download. */
    fun retry(allowDownload: Boolean = false) {
        val bitmap = capture ?: return
        launchJob { process(bitmap, allowDownload) }
    }

    fun dismiss() {
        job?.cancel()
        job = null
        capture = null
        state = null
    }

    private fun launchJob(block: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                xLogE("Failed to translate page", e)
                state = ReaderTranslationState.Message(
                    if (state == ReaderTranslationState.Downloading) {
                        KMR.strings.reader_translate_error_download
                    } else {
                        KMR.strings.reader_translate_error
                    },
                    detail = "${e.javaClass.simpleName}: ${e.message}",
                )
            }
        }
    }

    private suspend fun process(bitmap: Bitmap, allowDownload: Boolean) {
        val source = sourceLanguage
        val target = targetLanguage
        if (source == null || source == target) {
            state = ReaderTranslationState.Message(KMR.strings.reader_translate_choose_language)
            return
        }

        state = ReaderTranslationState.Working
        val texts = TranslationLayout.textsOf(translator.recognize(bitmap, source), source)
        val engine = preferences.translationEngine.get()
        // Gemini looks at the page itself, so it may still find something
        if (texts.isEmpty() && engine != TranslationEngine.GEMINI) {
            state = ReaderTranslationState.Message(KMR.strings.reader_translate_no_text)
            return
        }

        val notice = if (engine == TranslationEngine.DEVICE) {
            null
        } else {
            translateOnline(engine, bitmap, texts, source, target) ?: return
        }
        if (texts.isEmpty()) {
            state = ReaderTranslationState.Message(KMR.strings.reader_translate_no_text)
            return
        }

        if (!translator.areModelsDownloaded(source, target)) {
            if (!allowDownload) {
                state = ReaderTranslationState.ModelsNeeded(notice)
                return
            }
            state = ReaderTranslationState.Downloading
        }
        val translations = translator.translate(texts.map { it.text }, source, target)
        show(bitmap, TranslationLayout.labelsOf(texts, translations), TranslationEngine.DEVICE, notice)
    }

    /** Shows the translation of the [engine] and returns null, or returns why it couldn't. */
    private suspend fun translateOnline(
        engine: TranslationEngine,
        bitmap: Bitmap,
        texts: List<PageText>,
        source: String,
        target: String,
    ): TranslationNotice? {
        val isGemini = engine == TranslationEngine.GEMINI
        val key = (if (isGemini) preferences.geminiKey else preferences.deepLKey).get().trim()
        if (key.isEmpty()) return TranslationNotice.missingKey(engine)

        state = ReaderTranslationState.Translating
        return try {
            val labels = if (isGemini) {
                val image = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream()
                        .also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
                        .toByteArray()
                }
                gemini.translate(image, bitmap.width, bitmap.height, texts, source, target, key)
            } else {
                TranslationLayout.labelsOf(texts, deepL.translate(texts.map { it.text }, source, target, key))
            }
            show(bitmap, labels, engine)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            xLogE("$engine failed, translating on the device", e)
            TranslationNotice.of(engine, e)
        }
    }

    private fun show(
        bitmap: Bitmap,
        labels: List<TranslatedRegion>,
        engine: TranslationEngine,
        notice: TranslationNotice? = null,
    ) {
        state = if (labels.isEmpty()) {
            ReaderTranslationState.Message(KMR.strings.reader_translate_no_text)
        } else {
            ReaderTranslationState.Translated(labels, bitmap.width, bitmap.height, engine, notice)
        }
    }

    private suspend fun capture(view: View): Bitmap? {
        if (view.width <= 0 || view.height <= 0) return null
        val (x, y) = IntArray(2).also(view::getLocationInWindow)
        val area = Rect(x, y, x + view.width, y + view.height)
        val bitmap = createBitmap(view.width, view.height)
        val copied = suspendCancellableCoroutine { continuation ->
            PixelCopy.request(
                window,
                area,
                bitmap,
                { result -> continuation.resume(result == PixelCopy.SUCCESS) },
                Handler(Looper.getMainLooper()),
            )
        }
        return bitmap.takeIf { copied }
    }

    companion object {
        private val CAPTURE_DELAY = 450.milliseconds
        private const val JPEG_QUALITY = 90
    }
}

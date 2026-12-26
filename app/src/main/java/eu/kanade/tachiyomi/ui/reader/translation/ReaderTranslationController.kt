package eu.kanade.tachiyomi.ui.reader.translation

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewConfiguration
import android.view.Window
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

sealed interface ReaderTranslationState {
    data object Idle : ReaderTranslationState

    /** The screen is being captured, so nothing may be drawn over the page. */
    data object Capturing : ReaderTranslationState
    data object Working : ReaderTranslationState
    data object Translating : ReaderTranslationState
    data object Downloading : ReaderTranslationState
    data object ModelsNeeded : ReaderTranslationState
    data class Message(val text: StringResource, val detail: String? = null) : ReaderTranslationState
}

/**
 * Translates what the reader shows, and goes on with the next pages until it's dismissed. The text is read from a
 * capture of the screen and kept in coordinates of its page, so each page is only translated once and its labels follow
 * it when it's scrolled or zoomed. Must be used from the main thread.
 *
 * @param view the one with the pages, which the overlay covers exactly
 * @param findPages where the pages are now in the [view]
 * @param canCapture false while something else covers the pages
 */
class ReaderTranslationController(
    private val scope: CoroutineScope,
    private val window: Window,
    private val view: View,
    private val preferences: ReaderPreferences,
    private val mangaLanguage: () -> String?,
    private val findPages: () -> List<PageFrame>,
    private val canCapture: () -> Boolean,
) {
    private val translator by lazy { PageTranslator() }
    private val deepL by lazy { DeepLTranslator() }
    private val gemini by lazy { GeminiTranslator() }

    private var settleJob: Job? = null
    private var workJob: Job? = null
    private var movedWhileWorking = false
    private var downloadAllowed = false

    /** Whether the user is waiting for this one, instead of just reading on. */
    private var isRequested = false

    /** The languages and engine that [pages] were translated with. */
    private var setup: Any? = null

    /** Null while pages aren't being translated. */
    var state by mutableStateOf<ReaderTranslationState?>(null)
        private set

    /** Where the pages are now, and where they were when they last stopped. */
    var frames by mutableStateOf(emptyList<PageFrame>())
        private set
    var settledFrames by mutableStateOf(emptyList<PageFrame>())
        private set

    private val pages = mutableStateMapOf<Any, PageTranslation>()

    /** Why the chosen engine isn't being used. */
    var notice by mutableStateOf<TranslationNotice?>(null)
        private set
    var engine by mutableStateOf<TranslationEngine?>(null)
        private set
    var selected by mutableStateOf<PageLabel?>(null)
        private set

    /** What the overlay has drawn, to know what is touched. */
    var drawnLabels: List<Pair<TextBox, PageLabel>> = emptyList()
    var panel: TextBox? = null
    private var touchDown: MotionEvent? = null

    /** Language the manga is in, or null when the source doesn't tell and the user hasn't chosen one. */
    val sourceLanguage: String?
        get() = preferences.translateFrom.get().ifEmpty { mangaLanguage().orEmpty() }
            .let { PageTranslator.normalize(it, PageTranslator.sourceLanguages) }

    val targetLanguage: String
        get() = preferences.translateTo.get().ifEmpty { Locale.getDefault().language }
            .let { PageTranslator.normalize(it, PageTranslator.targetLanguages) }
            ?: "en"

    fun labelsOf(key: Any): List<PageLabel> = pages[key]?.labels.orEmpty()

    fun start() {
        val current = Triple(sourceLanguage, targetLanguage, preferences.translationEngine.get())
        if (setup != current) pages.clear()
        setup = current
        // The chosen engine may work now
        pages.filterValues { it.provisional }.keys.forEach(pages::remove)

        notice = null
        isRequested = true
        state = ReaderTranslationState.Idle
        frames = findPages()
        settledFrames = frames
        // Wait until the reader bars and the system bars are gone
        settle(BARS_DELAY)
    }

    /** Translates the visible pages again, after changing a language or accepting the download. */
    fun retry(allowDownload: Boolean = false) {
        if (state == null) return
        workJob?.cancel()
        if (allowDownload) downloadAllowed = true
        frames.forEach { pages.remove(it.key) }
        start()
    }

    fun dismiss() {
        settleJob?.cancel()
        workJob?.cancel()
        selected = null
        notice = null
        state = null
    }

    fun closePanel() {
        selected = null
        // The message has been read, and the next page will tell if it's still so
        if (state is ReaderTranslationState.Message || state == ReaderTranslationState.ModelsNeeded) {
            state = ReaderTranslationState.Idle
        }
    }

    /** To call whenever the pages may have moved. */
    fun onFrame() {
        if (state == null) return
        val current = findPages()
        if (current != frames) {
            frames = current
            settle()
        }
    }

    /** To call when [canCapture] may have changed. */
    fun onUncovered() {
        if (state != null) settle()
    }

    /** Takes the taps on labels and leaves everything else to the reader. Returns whether the tap was taken. */
    fun onTouch(event: MotionEvent): Boolean {
        if (state == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDown?.recycle()
                touchDown = MotionEvent.obtain(event)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                touchDown?.recycle()
                touchDown = null
            }
            MotionEvent.ACTION_UP -> {
                val down = touchDown ?: return false
                touchDown = null
                val slop = ViewConfiguration.get(view.context).scaledTouchSlop
                val isTap = event.eventTime - down.eventTime < ViewConfiguration.getLongPressTimeout() &&
                    abs(event.x - down.x) < slop && abs(event.y - down.y) < slop
                down.recycle()
                if (!isTap) return false

                val (left, top) = IntArray(2).also(view::getLocationInWindow)
                val x = event.x.toInt() - left
                val y = event.y.toInt() - top
                fun TextBox.isTouched() = x in this.left..right && y in this.top..bottom
                if (!canCapture() || panel?.isTouched() == true) return false

                val label = drawnLabels.lastOrNull { it.first.isTouched() }?.second
                val taken = label != null || selected != null
                selected = label
                return taken
            }
        }
        return false
    }

    private fun settle(wait: Duration = PLACE_DELAY) {
        settleJob?.cancel()
        settleJob = scope.launch {
            delay(wait)
            settledFrames = frames
            delay(TRANSLATE_DELAY)
            if (workJob?.isActive == true) {
                movedWhileWorking = true
            } else {
                translateMissing()
            }
        }
    }

    private fun screen() = TextBox(0, 0, view.width, view.height)

    private fun missingPages(frames: List<PageFrame>) =
        frames.filter { (pages[it.key] ?: PageTranslation()).isMissing(it.box, screen()) }

    private fun translateMissing() {
        if (state == null || !canCapture() || missingPages(frames).isEmpty()) return
        movedWhileWorking = false
        workJob = scope.launch {
            try {
                process()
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
            isRequested = false
            if (movedWhileWorking) settle()
        }
    }

    private suspend fun process() {
        val source = sourceLanguage
        val target = targetLanguage
        if (source == null || source == target) {
            state = ReaderTranslationState.Message(KMR.strings.reader_translate_choose_language)
            return
        }

        state = ReaderTranslationState.Capturing
        // Until the labels of other pages are gone from the screen
        delay(OVERLAY_DELAY)
        val shown = findPages()
        val screen = screen()
        val bitmap = capture()
        if (bitmap == null) {
            state = ReaderTranslationState.Message(KMR.strings.reader_translate_error_capture)
            return
        }
        if (findPages() != shown) {
            // It moved meanwhile, so the capture can't be matched with the pages
            state = ReaderTranslationState.Idle
            movedWhileWorking = true
            return
        }

        state = ReaderTranslationState.Working
        val texts = TranslationLayout.textsOf(translator.recognize(bitmap, source), source)
        val regions = translate(bitmap, texts, source, target) ?: return

        missingPages(shown).forEach { frame ->
            pages[frame.key] = (pages[frame.key] ?: PageTranslation())
                .plus(regions, frame.box, screen, provisional = notice != null)
        }
        state = if (regions.isEmpty() && isRequested) {
            ReaderTranslationState.Message(KMR.strings.reader_translate_no_text)
        } else {
            ReaderTranslationState.Idle
        }
    }

    /** Translates with the chosen engine or else on the device. Returns null if that needs a download first. */
    private suspend fun translate(
        bitmap: Bitmap,
        texts: List<PageText>,
        source: String,
        target: String,
    ): List<TranslatedRegion>? {
        val chosen = preferences.translationEngine.get()
        // Gemini looks at the page itself, so it may still find something
        if (texts.isEmpty() && chosen != TranslationEngine.GEMINI) return emptyList()

        if (chosen != TranslationEngine.DEVICE) {
            val key = (if (chosen == TranslationEngine.GEMINI) preferences.geminiKey else preferences.deepLKey).get().trim()
            if (key.isEmpty()) {
                notice = TranslationNotice.missingKey(chosen)
            } else {
                state = ReaderTranslationState.Translating
                try {
                    return translateOnline(chosen, bitmap, texts, source, target, key).also {
                        notice = null
                        engine = chosen
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    xLogE("$chosen failed, translating on the device", e)
                    notice = TranslationNotice.of(chosen, e)
                }
            }
        }
        if (texts.isEmpty()) return emptyList()

        if (!translator.areModelsDownloaded(source, target)) {
            if (!downloadAllowed) {
                state = ReaderTranslationState.ModelsNeeded
                return null
            }
            state = ReaderTranslationState.Downloading
        }
        val translations = translator.translate(texts.map { it.text }, source, target)
        engine = TranslationEngine.DEVICE
        return TranslationLayout.labelsOf(texts, translations)
    }

    private suspend fun translateOnline(
        engine: TranslationEngine,
        bitmap: Bitmap,
        texts: List<PageText>,
        source: String,
        target: String,
        key: String,
    ): List<TranslatedRegion> {
        if (engine == TranslationEngine.DEEPL) {
            return TranslationLayout.labelsOf(texts, deepL.translate(texts.map { it.text }, source, target, key))
        }
        val image = withContext(Dispatchers.Default) {
            ByteArrayOutputStream()
                .also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
                .toByteArray()
        }
        return gemini.translate(image, bitmap.width, bitmap.height, texts, source, target, key)
    }

    private suspend fun capture(): Bitmap? {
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
        private val BARS_DELAY = 300.milliseconds
        private val PLACE_DELAY = 200.milliseconds
        private val TRANSLATE_DELAY = 300.milliseconds
        private val OVERLAY_DELAY = 100.milliseconds
        private const val JPEG_QUALITY = 80
    }
}

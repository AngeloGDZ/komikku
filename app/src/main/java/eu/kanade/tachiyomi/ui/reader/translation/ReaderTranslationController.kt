package eu.kanade.tachiyomi.ui.reader.translation

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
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
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import exh.log.xLogE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import tachiyomi.i18n.kmk.KMR
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

sealed interface ReaderTranslationState {
    data object Idle : ReaderTranslationState

    /** The screen is being captured, so nothing may be drawn over the page. */
    data object Capturing : ReaderTranslationState
    data object Working : ReaderTranslationState
    data object Translating : ReaderTranslationState

    /** There were too many requests in the last minute. */
    data object Waiting : ReaderTranslationState
    data object Downloading : ReaderTranslationState
    data object ModelsNeeded : ReaderTranslationState
    data class Message(val text: StringResource, val detail: String? = null) : ReaderTranslationState
}

/** A label that is being moved, by [x] and [y] pixels. */
data class DraggedLabel(val pageKey: Any, val label: PageLabel, val x: Int, val y: Int)

/** For what is only known from the screen, because the reader shows the page in another way than its image. */
private data class ScreenKey(val pageKey: Any)

/** A part of a page, or the screen, with the text found in it. The [page] is where the page is in the [bitmap]. */
private class PagePart(val pageKey: Any, val bitmap: Bitmap, val page: TextBox, val texts: List<PageText>) {
    val area = TextBox(0, 0, bitmap.width, bitmap.height)
}

/** @param isProvisional whether another engine than the chosen one had to do it */
private class Translated(val parts: List<List<TranslatedRegion>>, val isProvisional: Boolean)

/** How long pages take in average, without the download. */
data class PageTiming(val pages: Int, val reading: Duration, val translating: Duration) {
    operator fun plus(other: PageTiming): PageTiming {
        val sum = pages + other.pages
        fun average(a: Duration, b: Duration) = (a * pages + b * other.pages) / sum
        return PageTiming(sum, average(reading, other.reading), average(translating, other.translating))
    }
}

/**
 * Translates the whole chapter, starting with the page that is shown, and goes on with the next chapters until it's
 * dismissed. The labels are kept in coordinates of their page, so they follow it when it's scrolled or zoomed. Pages that
 * the reader joins, splits or rotates are read from a capture of the screen instead of their image. Must be used from
 * the main thread.
 *
 * @param view the one with the pages, which the overlay covers exactly
 * @param findPages where the pages are now in the [view]
 * @param chapterPages all of the pages of the chapter that is being read
 * @param canCapture false while something else covers the pages
 * @param cancelReaderTouch passes the event to the reader, to end a touch that is now for a label
 */
class ReaderTranslationController(
    private val scope: CoroutineScope,
    private val window: Window,
    private val view: View,
    private val preferences: ReaderPreferences,
    private val mangaLanguage: () -> String?,
    private val findPages: () -> List<PageFrame>,
    private val chapterPages: () -> List<ReaderPage>,
    private val canCapture: () -> Boolean,
    private val cancelReaderTouch: (MotionEvent) -> Unit,
    private val store: TranslationStore,
) {
    private val translator by lazy { PageTranslator() }
    private val deepL by lazy { DeepLTranslator() }
    private val gemini by lazy { GeminiTranslator() }

    private var settleJob: Job? = null
    private var workJob: Job? = null

    /** Tells the work that a page has ended or that the shown ones have stopped somewhere else. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** The recognizer already uses several threads, so more pages at once would only delay the first one. */
    private val reading = Semaphore(PAGES_READ_AT_ONCE)

    /** Whether nothing else can be done until the user chooses something. */
    private var isStopped = false
    private var downloadAllowed = false

    /** Whether the chosen engine can't work until something is changed, so that it isn't tried for each page. */
    private var isEngineOff = false

    /** The languages and engine that [pages] were translated with. */
    private var setup: TranslationSetup? = null

    /** The pages that wait for another try with the chosen engine, and those that have had it. */
    private val postponed = mutableSetOf<Any>()
    private val retried = mutableSetOf<Any>()

    /** How the names were translated, to write them always in the same way. */
    private val names = mutableMapOf<String, String>()

    /** The chapters whose saved translations have been looked for. */
    private val loadedChapters = mutableSetOf<Long>()

    /** The page to go on from while none is shown, as between chapters. */
    private var lastShown: PageKey? = null

    /** Null while pages aren't being translated. */
    var state by mutableStateOf<ReaderTranslationState?>(null)
        private set

    /** Where the pages are now, and where they were when they last stopped. */
    var frames by mutableStateOf(emptyList<PageFrame>())
        private set
    var settledFrames by mutableStateOf(emptyList<PageFrame>())
        private set

    private val pages = mutableStateMapOf<Any, PageTranslation>()

    /** The shape of the images that have been opened, or null if that failed. */
    private val aspects = mutableStateMapOf<Any, Float?>()
    private val finished = mutableSetOf<Any>()

    /** How many pages of the chapter are done, and how many it has. */
    var progress by mutableStateOf(0 to 0)
        private set

    var timing by mutableStateOf<PageTiming?>(null)
        private set

    /** Why the chosen engine isn't being used. */
    var notice by mutableStateOf<TranslationNotice?>(null)
        private set
    var engine by mutableStateOf<TranslationEngine?>(null)
        private set

    /** The labels that the user has asked to see, by their page and where their text is, as the rest may change. */
    private var shown by mutableStateOf(emptySet<Pair<Any, PageBox>>())

    /** What the overlay has drawn, to know what is touched. */
    var drawnLabels: List<DrawnLabel> = emptyList()
    var panel: TextBox? = null
    var dragged by mutableStateOf<DraggedLabel?>(null)
        private set
    private var touchDown: MotionEvent? = null
    private var holdJob: Job? = null

    /** Language the manga is in, or null when the source doesn't tell and the user hasn't chosen one. */
    val sourceLanguage: String?
        get() = preferences.translateFrom.get().ifEmpty { mangaLanguage().orEmpty() }
            .let { PageTranslator.normalize(it, PageTranslator.sourceLanguages) }

    val targetLanguage: String
        get() = preferences.translateTo.get().ifEmpty { Locale.getDefault().language }
            .let { PageTranslator.normalize(it, PageTranslator.targetLanguages) }
            ?: "en"

    fun labelsOf(frame: PageFrame): List<PageLabel> = pages[keyOf(frame)]?.labels.orEmpty()

    /** Labels are hidden until the original text is touched. */
    fun isShown(pageKey: Any, label: PageLabel) = (pageKey to label.source) in shown

    /** Whether the page isn't shown as its image is, so that only the screen tells what is in it. */
    private fun isOnlyOnScreen(frame: PageFrame): Boolean {
        val key = frame.key as? PageKey ?: return true
        if (key.isInserted || key.joinedIndex != null) return true
        if (key !in aspects) return false
        val aspect = aspects[key] ?: return true
        return abs(aspect * frame.box.height / frame.box.width - 1) > MAX_ASPECT_DIFFERENCE
    }

    private fun keyOf(frame: PageFrame): Any = if (isOnlyOnScreen(frame)) ScreenKey(frame.key) else frame.key

    private fun keyOfEngine(): String? = when (preferences.translationEngine.get()) {
        TranslationEngine.GEMINI -> preferences.geminiKey.get().trim()
        TranslationEngine.DEEPL -> preferences.deepLKey.get().trim()
        TranslationEngine.DEVICE -> null
    }

    /** @param isAutomatic when the user didn't ask for it, so there is no need to tell that a key is missing */
    fun start(isAutomatic: Boolean = false) {
        notice = null
        isEngineOff = isAutomatic && keyOfEngine()?.isEmpty() == true
        state = ReaderTranslationState.Idle
        frames = findPages()
        settledFrames = frames
        forget { it in aspects && aspects[it] == null }
        postponed.clear()
        retried.clear()
        pages.keys.toList().forEach(::redoIfProvisional)
        // Wait until the reader bars and the system bars are gone
        settle(BARS_DELAY)
    }

    /** The chosen engine may work now. The labels stay until there are better ones. */
    private fun redoIfProvisional(key: Any) {
        val page = pages[key]?.takeIf { it.provisional && !keyOfEngine().isNullOrEmpty() } ?: return
        pages[key] = page.copy(covered = emptyList())
        finished -= key
    }

    /** Translates the visible pages again, after changing a language or accepting the download. */
    fun retry(allowDownload: Boolean = false) {
        if (state == null) return
        workJob?.cancel()
        if (allowDownload) downloadAllowed = true
        val visible = frames.map(::keyOf)
        forget { it in visible }
        start()
    }

    /** Drops everything that was made for another setup, and gets what was saved of the chapter. */
    private suspend fun prepare(chapterId: Long?, current: TranslationSetup) {
        if (setup != current) {
            forget { true }
            loadedChapters.clear()
            postponed.clear()
            retried.clear()
            names.clear()
            setup = current
        }
        if (chapterId == null || !loadedChapters.add(chapterId)) return
        val saved = store.load(chapterId)?.takeIf { it.setup == current } ?: return
        addNames(saved.names)
        saved.pages.forEach { page ->
            val pageKey = PageKey(chapterId, page.index, page.isInserted, page.joinedIndex)
            val key = if (page.aspect == null) ScreenKey(pageKey) else pageKey
            if (page.aspect != null) aspects[key] = page.aspect
            if (page.isFinished) finished += key
            page.translation?.let { pages[key] = it }
            redoIfProvisional(key)
        }
    }

    private fun addNames(found: Map<String, String>) {
        found.forEach { (original, translation) ->
            if (names.size < MAX_NAMES) names.putIfAbsent(original, translation)
        }
    }

    private fun save(chapter: ReaderChapter) {
        val id = chapter.chapter.id ?: return
        val current = setup ?: return
        val saved = (pages.keys + finished).mapNotNull { key ->
            val page = (key as? PageKey) ?: (key as? ScreenKey)?.pageKey as? PageKey
            if (page?.chapterId != id) return@mapNotNull null
            // The ones that couldn't be opened will be tried again
            val aspect = if (key is PageKey) aspects[key] ?: return@mapNotNull null else null
            SavedPage(page.index, page.isInserted, page.joinedIndex, aspect, key in finished, pages[key])
        }
        store.save(id, SavedChapter(current, saved, names.toMap())) { chapter.chapter.read }
    }

    private fun forget(condition: (Any) -> Boolean) {
        val keys = (pages.keys + aspects.keys + finished).filter(condition)
        keys.forEach {
            pages.remove(it)
            aspects.remove(it)
            finished.remove(it)
        }
    }

    fun dismiss() {
        settleJob?.cancel()
        workJob?.cancel()
        endTouch()
        dragged = null
        shown = emptySet()
        notice = null
        state = null
    }

    fun closePanel() {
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

    /**
     * Shows or hides a label with a tap on it or on the original text, moves the shown ones that are held, and leaves
     * everything else to the reader. Returns whether the event was taken.
     */
    fun onTouch(event: MotionEvent): Boolean {
        if (state == null) return false
        val dragging = dragged
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                endTouch()
                touchDown = MotionEvent.obtain(event)
                val label = labelAt(event)?.takeIf { it.isShown }
                if (label != null) {
                    holdJob = scope.launch {
                        delay(HOLD_TIME)
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        touchDown?.let(::takeFromReader)
                        dragged = DraggedLabel(label.pageKey, label.label, 0, 0)
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val down = touchDown ?: return dragging != null
                if (dragging != null) {
                    dragged = dragging.copy(x = (event.x - down.x).toInt(), y = (event.y - down.y).toInt())
                    return true
                }
                if (!isStill(down, event)) holdJob?.cancel()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (dragging != null) return true
                endTouch()
            }
            MotionEvent.ACTION_CANCEL -> {
                endTouch()
                dragged = null
                return dragging != null
            }
            MotionEvent.ACTION_UP -> {
                val down = touchDown
                val isTap = down != null && isStill(down, event) &&
                    event.eventTime - down.eventTime < ViewConfiguration.getLongPressTimeout()
                endTouch()
                if (dragging != null) {
                    drop(dragging)
                    return true
                }
                if (!isTap) return false

                val label = labelAt(event) ?: return false
                takeFromReader(event)
                val id = label.pageKey to label.label.source
                shown = if (label.isShown) shown - id else shown + id
                return true
            }
        }
        return dragging != null
    }

    private fun endTouch() {
        holdJob?.cancel()
        holdJob = null
        touchDown?.recycle()
        touchDown = null
    }

    private fun takeFromReader(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        cancelReaderTouch(cancel)
        cancel.recycle()
    }

    private fun isStill(down: MotionEvent, event: MotionEvent): Boolean {
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        return abs(event.x - down.x) < slop && abs(event.y - down.y) < slop
    }

    private fun TextBox.isTouched(event: MotionEvent): Boolean {
        val (x, y) = IntArray(2).also(view::getLocationInWindow)
        return event.x.toInt() - x in left..right && event.y.toInt() - y in top..bottom
    }

    private fun isOnPanel(event: MotionEvent) = panel?.isTouched(event) == true

    private fun labelAt(event: MotionEvent): DrawnLabel? {
        if (!canCapture() || isOnPanel(event)) return null
        val (x, y) = IntArray(2).also(view::getLocationInWindow)
        val margin = (TOUCH_MARGIN * view.resources.displayMetrics.density).toInt()
        return drawnLabels.touchedAt(event.x.toInt() - x, event.y.toInt() - y, margin)
    }

    private fun drop(moved: DraggedLabel) {
        val box = drawnLabels.firstOrNull { it.pageKey == moved.pageKey && it.label == moved.label }?.box
        val page = frames.firstOrNull { it.key == moved.pageKey }
        dragged = null
        if (box == null || page == null) return
        // The box was drawn before the last move, or not at all since then
        val x = (box.left + box.right) / 2f + moved.x - lastDrawnDrag.first
        val y = (box.top + box.bottom) / 2f + moved.y - lastDrawnDrag.second
        val center = (x - page.box.left) / page.box.width to (y - page.box.top) / page.box.height
        val key = keyOf(page)
        pages[key]?.let { pages[key] = it.withMoved(moved.label, center) }
        chapterPages().firstOrNull()?.let { save(it.chapter) }
    }

    /** How far the dragged label was when [drawnLabels] was set. */
    var lastDrawnDrag: Pair<Int, Int> = 0 to 0

    private fun settle(wait: Duration = PLACE_DELAY) {
        settleJob?.cancel()
        settleJob = scope.launch {
            delay(wait)
            settledFrames = frames
            delay(TRANSLATE_DELAY)
            if (workJob?.isActive == true) wake.trySend(Unit) else work()
        }
    }

    private fun screen() = TextBox(0, 0, view.width, view.height)

    private fun work() {
        workJob = scope.launch {
            wake.tryReceive()
            isStopped = false
            try {
                coroutineScope { translateAll() }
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
            // It came when there was nothing else to do
            if (wake.tryReceive().isSuccess) settle()
        }
    }

    /** For the pages, which can't change what is shown while the screen is captured or a message is waiting. */
    private fun report(current: ReaderTranslationState) {
        if (state != null && state != ReaderTranslationState.Capturing && !isStopped) state = current
    }

    /** Whether several pages can be translated at once. */
    private fun isOnline() = !isEngineOff && !keyOfEngine().isNullOrEmpty()

    /** Starts pages while there are any, always with the closest ones to the one that is shown. */
    private suspend fun CoroutineScope.translateAll() {
        val running = mutableMapOf<PageKey, Job>()
        while (state != null && !isStopped) {
            val source = sourceLanguage
            val target = targetLanguage
            if (source == null || source == target) {
                state = ReaderTranslationState.Message(KMR.strings.reader_translate_choose_language)
                isStopped = true
                return
            }

            frames.firstNotNullOfOrNull { it.key as? PageKey }?.let { lastShown = it }
            val chapter = chapterPages().filter { it !is InsertPage }
            // It starts when the first page appears, to know which one it is
            if (lastShown == null || chapter.isEmpty()) return
            val cropBorders = frames.firstOrNull()?.hasCroppedBorders ?: setup?.hasCroppedBorders ?: false
            val current = TranslationSetup(source, target, preferences.translationEngine.get(), cropBorders)
            if (setup != current) running.values.toList().forEach { it.cancelAndJoin() }
            prepare(chapter.first().chapter.chapter.id, current)

            // It can only be captured when it's still
            if (canCapture() && frames == settledFrames && missingOnScreen(frames).isNotEmpty()) {
                translateScreen(source, target)
                continue
            }

            val keys = chapter.map { PageKey.of(it) }
            fun isDone(key: Any) = key in finished || (isEngineOff && pages[key]?.provisional == true)
            progress = keys.count(::isDone) to keys.size
            val shown = frames.mapNotNull { it.key as? PageKey }.filter { it in keys }
            val closest = shown.firstOrNull { !isDone(it) && it !in running } ?: shown.firstOrNull()
                ?: lastShown?.takeIf { it.chapterId == keys.first().chapterId }
            val next = ChapterOrder.next(
                count = keys.size,
                current = chapter.indexOfFirst { it.index == closest?.index }.coerceAtLeast(0),
                isTaken = { isDone(keys[it]) || keys[it] in running || keys[it] in postponed },
            )
            if (next != null && running.size < if (isOnline()) PAGES_AT_ONCE else 1) {
                val key = keys[next]
                running[key] = launch {
                    try {
                        translatePage(chapter[next], source, target, cropBorders)
                    } finally {
                        running -= key
                        wake.trySend(Unit)
                    }
                }
                continue
            }
            if (running.isEmpty()) {
                if (postponeAgain(keys)) continue
                if (state !is ReaderTranslationState.Message) state = ReaderTranslationState.Idle
                return
            }
            wake.receive()
        }
    }

    /** Gives another chance to the pages for which the chosen engine failed. Returns whether there are any. */
    private fun postponeAgain(keys: List<PageKey>): Boolean {
        if (!isOnline()) return false
        val again = keys.filter { (it in postponed || pages[it]?.provisional == true) && it !in retried }
        retried.addAll(again)
        postponed.removeAll(again.toSet())
        again.forEach(::redoIfProvisional)
        return again.isNotEmpty()
    }

    private suspend fun translatePage(page: ReaderPage, source: String, target: String, cropBorders: Boolean) {
        report(ReaderTranslationState.Working)
        val key = PageKey.of(page)
        // Not all of a long strip fits in memory
        val parts = mutableListOf<PagePart>()
        var readingTime = Duration.ZERO
        var translatingTime = Duration.ZERO
        suspend fun translateParts(): Boolean {
            if (parts.isEmpty()) return true
            val start = TimeSource.Monotonic.markNow()
            val translated = translate(parts, source, target, key) ?: return false
            translatingTime += start.elapsedNow()
            parts.zip(translated.parts) { part, regions ->
                add(key, regions, part.page, part.area, translated.isProvisional)
            }
            parts.clear()
            return true
        }

        try {
            PageImage.load(page, cropBorders).use { image ->
                aspects[key] = image.aspect
                ChapterOrder.parts(image.width, image.height).forEach { part ->
                    reading.withPermit {
                        val start = TimeSource.Monotonic.markNow()
                        val (bitmap, place) = image.read(part)
                        parts += PagePart(key, bitmap, place, read(bitmap, source))
                        readingTime += start.elapsedNow()
                    }
                    if (parts.size == PARTS_AT_ONCE && !translateParts()) return
                }
            }
        } catch (e: TimeoutCancellationException) {
            xLogE("Page ${page.index} took too long", e)
            aspects[key] = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The others can go on, and this one is read from the screen if it's shown
            xLogE("Failed to open page ${page.index}", e)
            aspects[key] = null
        }

        if (!translateParts()) return
        pages[key]?.let { pages[key] = it.completed() }
        finished += key
        if (aspects[key] != null) {
            val own = PageTiming(1, readingTime, translatingTime)
            timing = timing?.plus(own) ?: own
        }
        save(page.chapter)
    }

    private fun add(key: Any, regions: List<TranslatedRegion>, page: TextBox, area: TextBox, isProvisional: Boolean) {
        // Nothing is covered when it's being done again
        val known = pages[key]?.takeUnless { it.provisional && !isProvisional && it.covered.isEmpty() } ?: PageTranslation()
        pages[key] = known.plus(regions, page, area, provisional = isProvisional)
    }

    private suspend fun read(bitmap: Bitmap, source: String) =
        TranslationLayout.textsOf(translator.recognize(bitmap, source), source)

    /** Looks for the bubbles of the [regions], to write in all of their space. */
    private suspend fun withSpaces(part: PagePart, regions: List<TranslatedRegion>) = withContext(Dispatchers.Default) {
        val sources = (part.texts.map { it.source } + regions.map { it.source }).distinct()
        regions.map { region ->
            val own = part.texts.filter { it.source.isMostlyIn(region.source) }
            val others = sources.filterNot { it.isMostlyIn(region.source) || region.source.isMostlyIn(it) }
            val space = BubbleFinder.find(
                text = region.source,
                others = others,
                image = part.area,
                lineHeight = own.minOfOrNull { it.lineHeight } ?: 0,
            ) { area ->
                IntArray(area.width * area.height).also {
                    part.bitmap.getPixels(it, 0, area.width, area.left, area.top, area.width, area.height)
                }
            }
            region.copy(space = space)
        }
    }

    private fun TextBox.isMostlyIn(other: TextBox) = overlapArea(other) * 2 > width.toLong() * height

    private fun missingOnScreen(frames: List<PageFrame>) = frames.filter { frame ->
        isOnlyOnScreen(frame) && (pages[ScreenKey(frame.key)] ?: PageTranslation()).isMissing(frame.box, screen())
    }

    private suspend fun translateScreen(source: String, target: String) {
        state = ReaderTranslationState.Capturing
        // Until the labels of other pages are gone from the screen
        delay(OVERLAY_DELAY)
        val shown = findPages()
        val screen = screen()
        val bitmap = capture()
        if (bitmap == null) {
            state = ReaderTranslationState.Message(KMR.strings.reader_translate_error_capture)
            isStopped = true
            return
        }
        state = ReaderTranslationState.Working
        if (findPages() != shown) {
            // It moved meanwhile, so the capture can't be matched with the pages
            onFrame()
            return
        }

        val part = PagePart(Unit, bitmap, screen, read(bitmap, source))
        val translated = translate(listOf(part), source, target, key = null) ?: return
        missingOnScreen(shown).forEach {
            add(ScreenKey(it.key), translated.parts.single(), it.box, screen, translated.isProvisional)
        }
        chapterPages().firstOrNull()?.let { save(it.chapter) }
    }

    /**
     * Translates with the chosen engine or else on the device. Returns null if that can't be done now, because it needs
     * a download first or because the page with the [key] will be tried again at the end.
     */
    private suspend fun translate(parts: List<PagePart>, source: String, target: String, key: PageKey?): Translated? {
        val chosen = preferences.translationEngine.get()
        val hasTexts = parts.any { it.texts.isNotEmpty() }
        // Gemini looks at the page itself, so it may still find something
        if (!hasTexts && chosen != TranslationEngine.GEMINI) return Translated(parts.map { emptyList() }, false)

        if (chosen != TranslationEngine.DEVICE && !isEngineOff) {
            val apiKey = keyOfEngine().orEmpty()
            if (apiKey.isEmpty()) {
                notice = TranslationNotice.missingKey(chosen)
                isEngineOff = true
            } else {
                report(ReaderTranslationState.Translating)
                try {
                    val regions = translateOnline(chosen, parts, source, target, apiKey)
                    notice = null
                    engine = chosen
                    return Translated(parts.zip(regions) { part, found -> withSpaces(part, found) }, false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    xLogE("$chosen failed, translating on the device", e)
                    val failure = TranslationNotice.of(chosen, e)
                    notice = failure
                    isEngineOff = isEngineOff || failure.isLasting
                }
            }
        }
        val isProvisional = chosen != TranslationEngine.DEVICE
        if (!hasTexts) return Translated(parts.map { emptyList() }, isProvisional)

        if (!translator.areModelsDownloaded(source, target)) {
            if (!downloadAllowed) {
                if (isOnline() && key != null && key !in retried) {
                    postponed += key
                } else {
                    state = ReaderTranslationState.ModelsNeeded
                    isStopped = true
                }
                return null
            }
            report(ReaderTranslationState.Downloading)
        }
        if (!isOnline()) engine = TranslationEngine.DEVICE
        val regions = parts.map { part ->
            val translations = translator.translate(part.texts.map { it.text }, source, target)
            withSpaces(part, TranslationLayout.labelsOf(part.texts, translations))
        }
        return Translated(regions, isProvisional)
    }

    private suspend fun translateOnline(
        engine: TranslationEngine,
        parts: List<PagePart>,
        source: String,
        target: String,
        key: String,
    ): List<List<TranslatedRegion>> {
        if (engine == TranslationEngine.DEEPL) {
            return parts.map { part ->
                TranslationLayout.labelsOf(part.texts, deepL.translate(part.texts.map { it.text }, source, target, key))
            }
        }
        val images = withContext(Dispatchers.Default) {
            parts.map { part ->
                val jpeg = ByteArrayOutputStream()
                    .also { part.bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
                    .toByteArray()
                GeminiImage(jpeg, part.bitmap.width, part.bitmap.height, part.texts)
            }
        }
        suspend fun ask(): List<List<TranslatedRegion>> {
            val result = gemini.translate(images, source, target, key, names.toMap())
            addNames(result.names)
            return result.pages
        }
        repeat(MAX_WAITS) {
            try {
                return ask()
            } catch (e: GeminiException) {
                val wait = e.retryAfter?.takeIf { it <= MAX_WAIT } ?: throw e
                report(ReaderTranslationState.Waiting)
                delay(wait + 1.seconds)
                report(ReaderTranslationState.Translating)
            }
        }
        return ask()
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

        /** Shorter than the one of the reader, which would open the menu of the page. */
        private val HOLD_TIME = 300.milliseconds
        private const val PAGES_AT_ONCE = 4

        /** In dp, around the original texts. */
        private const val TOUCH_MARGIN = 6
        private const val PAGES_READ_AT_ONCE = 2
        private const val MAX_NAMES = 40
        private const val PARTS_AT_ONCE = 4
        private const val MAX_WAITS = 3
        private val MAX_WAIT = 70.seconds
        private const val MAX_ASPECT_DIFFERENCE = 0.02f
    }
}

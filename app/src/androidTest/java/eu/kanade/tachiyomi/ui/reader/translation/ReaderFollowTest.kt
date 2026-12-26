package eu.kanade.tachiyomi.ui.reader.translation

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.MotionEvent
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.storage.service.StoragePreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.File

/** Reads an invented comic in the real reader with the translation on. */
@RunWith(AndroidJUnit4::class)
class ReaderFollowTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val lines = listOf(
        listOf("I DON'T KNOW", "WHERE HE WENT!") to listOf("WE HAVE TO", "FIND THE KEY"),
        listOf("THE DOOR", "IS CLOSED") to listOf("COME WITH ME", "RIGHT NOW"),
        listOf("IT IS TOO", "LATE TODAY") to listOf("SEE YOU", "TOMORROW"),
    )

    private fun open(name: String, height: Int, mode: ReadingMode): ReaderActivity {
        val library = File(context.filesDir, "library")
        val folder = File(library, "local/$name/chapter").apply { mkdirs() }
        lines.forEachIndexed { index, (first, second) ->
            val bitmap = Bitmap.createBitmap(1000, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 5f
            }
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 40f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawRect(20f, 20f, 980f, height - 20f, stroke)
            listOf(Triple(first, 260f, height * 0.25f), Triple(second, 700f, height * 0.7f)).forEach { (words, x, y) ->
                canvas.drawOval(x - 210, y - 120, x + 210, y + 120, stroke)
                words.forEachIndexed { i, word -> canvas.drawText(word, x, y - 10 + i * 48, text) }
            }
            File(folder, "$index.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        Injekt.get<StoragePreferences>().baseStorageDirectory.set(library.toUri().toString())
        Injekt.get<ReaderPreferences>().apply {
            translateFrom.set("en")
            translateTo.set("es")
            translationEngine.set(TranslationEngine.DEVICE)
            defaultReadingMode.set(mode.flagValue)
            translationBlackBackground.set(false)
            showNavigationOverlayNewUser.set(false)
        }
        Thread.sleep(1500)
        val (manga, chapter) = runBlocking {
            val manga = Injekt.get<NetworkToLocalManga>()(Manga.create().copy(url = name, ogTitle = name, source = 0L))
            val chapter = Chapter.create()
                .copy(mangaId = manga.id, url = "$name/chapter", name = "chapter", chapterNumber = 1.0)
            manga to Injekt.get<ChapterRepository>().addAll(listOf(chapter)).single()
        }
        ids = manga.id to chapter.id
        return reopen()
    }

    private var ids = 0L to 0L

    private fun reopen(): ReaderActivity {
        val intent = ReaderActivity.newIntent(context, ids.first, ids.second).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return instrumentation.startActivitySync(intent) as ReaderActivity
    }

    private fun saved() = runBlocking { Injekt.get<TranslationStore>().load(ids.second) }

    private val ReaderActivity.controller: ReaderTranslationController
        get() = ReaderActivity::class.java.declaredMethods
            .first { it.name.startsWith("getTranslationController") }
            .apply { isAccessible = true }
            .invoke(this) as ReaderTranslationController

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun waitFor(what: String, seconds: Int = 60, condition: () -> Boolean) {
        val start = SystemClock.elapsedRealtime()
        while (!onMain(condition)) {
            if (SystemClock.elapsedRealtime() - start > seconds * 1000) {
                shot("timeout")
                throw AssertionError("Timeout: $what")
            }
            Thread.sleep(50)
        }
        Log.i(TAG, "FOLLOW $what after ${SystemClock.elapsedRealtime() - start} ms")
    }

    private fun shot(name: String) {
        val full = instrumentation.uiAutomation.takeScreenshot() ?: return
        val small = Bitmap.createScaledBitmap(full, full.width / 2, full.height / 2, true)
        val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 45, it) }.toByteArray()
        Base64.encodeToString(bytes, Base64.NO_WRAP).chunked(3000)
            .forEachIndexed { i, part -> Log.i(TAG, "SHOT $name $i $part") }
        Thread.sleep(200)
    }

    private var hold = 0L

    private fun touch(x1: Float, y1: Float, x2: Float = x1, y2: Float = y1, steps: Int = 0) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.uiAutomation.injectInputEvent(event, true)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, x1, y1)
        Thread.sleep(hold)
        for (i in 1..steps) {
            Thread.sleep(12)
            send(MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * i / steps, y1 + (y2 - y1) * i / steps)
        }
        send(MotionEvent.ACTION_UP, x2, y2)
    }

    private fun ReaderTranslationController.shownLabels() = frames.flatMap { labelsOf(it) }.map { it.original }

    private fun ReaderActivity.startTranslating() {
        waitFor("page is shown") { controller.let { findViewByFrames() } }
        // It must start by itself
        waitFor("first answer") {
            controller.state == ReaderTranslationState.ModelsNeeded || controller.shownLabels().isNotEmpty()
        }
        if (onMain { controller.state } == ReaderTranslationState.ModelsNeeded) {
            onMain { controller.retry(allowDownload = true) }
        }
    }

    private fun ReaderActivity.findViewByFrames() = binding.readerContainer.pageFrames().isNotEmpty()

    @Test
    fun followsPages() {
        val activity = open("paged", 1500, ReadingMode.LEFT_TO_RIGHT)
        val controller = onMain { activity.controller }
        activity.startTranslating()
        waitFor("first page", 600) { controller.shownLabels().size == 2 }
        Log.i(TAG, "FOLLOW progress at first page ${onMain { controller.progress }}")
        Thread.sleep(500)
        shot("page1")
        onMain {
            val page = controller.frames.single()
            controller.drawnLabels.forEach {
                val source = it.label.source.on(page.box)
                Log.i(TAG, "FOLLOW label ${it.box} over $source")
                assertEquals(source.width.toLong() * source.height, it.box.overlapArea(source))
            }
        }
        val first = onMain { controller.frames.single().key }
        waitFor("whole chapter without moving", 120) {
            controller.progress == 3 to 3 && controller.state == ReaderTranslationState.Idle
        }

        touch(900f, 1200f, 150f, 1200f, 15)
        waitFor("second page was ready", 5) {
            controller.frames.size == 1 && controller.frames[0].key != first && controller.shownLabels().size == 2
        }
        Thread.sleep(700)
        shot("page2")
        assertTrue(onMain { controller.shownLabels() }.any { "door" in it.lowercase() })
        touch(150f, 1200f, 900f, 1200f, 15)
        Thread.sleep(1500)
        assertEquals(first, onMain { controller.frames.single().key })
        assertEquals(2, onMain { controller.drawnLabels.size })

        val label = onMain { controller.drawnLabels[0].box }
        touch((label.left + label.right) / 2f, (label.top + label.bottom) / 2f)
        Thread.sleep(800)
        assertNotNull(onMain { controller.selected })
        assertEquals(first, onMain { controller.frames.single().key })
        onMain { Injekt.get<ReaderPreferences>().translationBlackBackground.set(true) }
        Thread.sleep(500)
        shot("black")
        onMain { controller.closePanel() }
        Thread.sleep(300)

        val other = onMain { controller.drawnLabels[1].box }
        hold = 600
        touch(label.left + 20f, label.top + 20f, label.left + 220f, label.top + 420f, 20)
        hold = 0
        Thread.sleep(800)
        val moved = onMain { controller.drawnLabels[0].box }
        Log.i(TAG, "FOLLOW moved $label -> $moved")
        assertTrue(kotlin.math.abs(moved.left - label.left - 200) < 12 && kotlin.math.abs(moved.top - label.top - 400) < 12)
        assertEquals(other, onMain { controller.drawnLabels[1].box })
        assertEquals(first, onMain { controller.frames.single().key })
        shot("moved")

        val before = onMain { controller.frames.single().box }
        touch(540f, 1750f)
        Thread.sleep(90)
        touch(540f, 1750f)
        Thread.sleep(1500)
        val after = onMain { controller.frames.single().box }
        Log.i(TAG, "FOLLOW zoom $before -> $after")
        assertTrue(after.width > before.width)
        assertEquals(ReaderTranslationState.Idle, onMain { controller.state })
        shot("zoomed")
        onMain { activity.finish() }
        Thread.sleep(2000)
        assertEquals(3, saved()!!.pages.count { it.isFinished })

        val again = reopen()
        val second = onMain { again.controller }
        val states = mutableSetOf<Any?>()
        waitFor("saved labels", 10) {
            states += second.state
            second.shownLabels().size == 2 && second.progress == 3 to 3
        }
        repeat(40) {
            Thread.sleep(50)
            states += onMain { second.state }
        }
        assertTrue("translated again: $states", states.all { it == null || it == ReaderTranslationState.Idle })
        assertTrue(onMain { second.drawnLabels.any { it.label.movedTo != null } })
        shot("reopened")

        repeat(2) {
            touch(900f, 1200f, 150f, 1200f, 15)
            Thread.sleep(1500)
        }
        assertEquals(2, onMain { (second.frames.single().key as PageKey).index })
        assertEquals(2, onMain { second.shownLabels().size })
        assertEquals("kept after reading", null, saved())
        shot("last")
        onMain { again.finish() }
        Thread.sleep(1500)
        assertEquals("saved after reading", null, saved())
    }

    @Test
    fun followsWebtoon() {
        val activity = open("strip", 5200, ReadingMode.WEBTOON)
        val controller = onMain { activity.controller }
        activity.startTranslating()
        waitFor("strip", 600) { controller.progress == 3 to 3 && controller.state == ReaderTranslationState.Idle }
        val seen = mutableSetOf<String>()
        repeat(17) { step ->
            Thread.sleep(700)
            waitFor("strip step $step", 3) { controller.state == ReaderTranslationState.Idle }
            seen += onMain { controller.shownLabels() }
            if (step in 0..3) shot("strip$step")
            touch(540f, 1700f, 540f, 800f, 25)
        }
        Log.i(TAG, "FOLLOW strip labels $seen")
        assertEquals(6, seen.size)
        assertTrue(seen.any { it.startsWith("See you tomorrow") })
        onMain { activity.finish() }
    }

    private companion object {
        const val TAG = "TRDIAG"
    }
}

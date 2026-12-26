package eu.kanade.tachiyomi.ui.reader.translation

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class TranslationStoreTest {

    @TempDir
    lateinit var folder: File

    private val chapter = SavedChapter(
        TranslationSetup("en", "es", TranslationEngine.GEMINI, false),
        listOf(
            SavedPage(
                index = 3,
                aspect = 0.7f,
                isFinished = true,
                translation = PageTranslation(
                    labels = listOf(PageLabel("Hi", "Hola", PageBox(0.1f, 0.2f, 0.3f, 0.4f), movedTo = 0.5f to 0.6f)),
                ).completed(),
            ),
        ),
    )

    @Test
    fun `returns what was saved, also after closing the app`() = runTest {
        TranslationStore(File(folder, "a")).save(1, chapter) { false }.join()
        assertEquals(chapter, TranslationStore(File(folder, "a")).load(1))
        assertNull(TranslationStore(File(folder, "a")).load(2))
    }

    @Test
    fun `read chapters are deleted and not saved again`() = runTest {
        val store = TranslationStore(folder)
        store.save(1, chapter) { false }.join()
        store.delete(listOf(1)).join()
        store.save(1, chapter) { true }.join()
        assertNull(store.load(1))
    }

    @Test
    fun `cleans the ones that were read elsewhere`() = runTest {
        val store = TranslationStore(folder)
        store.save(1, chapter) { false }.join()
        store.save(2, chapter) { false }.join()
        store.clean { it == 2L }.join()
        assertNull(store.load(1))
        assertEquals(chapter, store.load(2))
    }

    @Test
    fun `a broken file is ignored`() = runTest {
        File(folder, "1.json").writeText("{")
        assertNull(TranslationStore(folder).load(1))
    }
}

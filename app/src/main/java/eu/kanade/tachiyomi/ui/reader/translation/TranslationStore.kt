package eu.kanade.tachiyomi.ui.reader.translation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** What the translations of a chapter depend on, so that others aren't mistaken for them. */
@Serializable
data class TranslationSetup(
    val source: String,
    val target: String,
    val engine: TranslationEngine,
    val hasCroppedBorders: Boolean,
)

/** @param aspect the shape of the image, or null when the page was read from the screen */
@Serializable
data class SavedPage(
    val index: Int,
    val isInserted: Boolean = false,
    val joinedIndex: Int? = null,
    val aspect: Float? = null,
    val isFinished: Boolean = false,
    val translation: PageTranslation? = null,
)

/** @param names how the names in it were translated */
@Serializable
data class SavedChapter(
    val setup: TranslationSetup,
    val pages: List<SavedPage>,
    val names: Map<String, String> = emptyMap(),
)

/** Keeps the translations of the chapters that haven't been read yet, one file for each. */
class TranslationStore(private val folder: File) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private fun file(chapterId: Long) = File(folder, "$chapterId.json")

    suspend fun load(chapterId: Long): SavedChapter? = locked {
        // A file that can't be read is the same as none, as it will be translated again
        runCatching { json.decodeFromString<SavedChapter>(file(chapterId).readText()) }.getOrNull()
    }

    /** Goes on when the reader is closed. Nothing is saved if the chapter [isRead] when its turn comes. */
    fun save(chapterId: Long, chapter: SavedChapter, isRead: () -> Boolean): Job = scope.launch {
        locked {
            if (isRead()) return@locked
            folder.mkdirs()
            val temporary = File(folder, "$chapterId.tmp")
            temporary.writeText(json.encodeToString(chapter))
            temporary.renameTo(file(chapterId))
        }
    }

    fun delete(chapterIds: Collection<Long>): Job = scope.launch {
        locked { chapterIds.forEach { file(it).delete() } }
    }

    /** Deletes the files of the chapters that aren't [isWanted], for those that were read in other ways. */
    fun clean(isWanted: suspend (Long) -> Boolean): Job = scope.launch {
        locked {
            folder.listFiles().orEmpty().forEach { file ->
                val id = file.nameWithoutExtension.toLongOrNull()
                if (id == null || !isWanted(id)) file.delete()
            }
        }
    }

    private suspend fun <T> locked(block: suspend () -> T): T =
        withContext(Dispatchers.IO) { mutex.withLock { block() } }
}

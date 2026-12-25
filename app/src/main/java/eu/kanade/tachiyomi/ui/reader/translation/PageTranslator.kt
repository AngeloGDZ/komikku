package eu.kanade.tachiyomi.ui.reader.translation

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Finds and translates the text of an image. Both steps run on the device, only the language models are downloaded. */
class PageTranslator {

    suspend fun recognize(bitmap: Bitmap, language: String): List<TextRegion> {
        val result = recognizerFor(language).use { it.process(InputImage.fromBitmap(bitmap, 0)).await() }
        return withContext(Dispatchers.Default) {
            result.textBlocks
                .mapNotNull { block ->
                    val lines = block.lines.mapNotNull { line ->
                        line.boundingBox?.let { TextLine(line.text, TextBox(it.left, it.top, it.right, it.bottom)) }
                    }
                    TranslationLayout.regionOf(lines, language)
                }
                .let(TranslationLayout::merge)
        }
    }

    suspend fun areModelsDownloaded(source: String, target: String): Boolean {
        val manager = RemoteModelManager.getInstance()
        return listOf(source, target)
            // English is built in
            .filter { it != TranslateLanguage.ENGLISH }
            .all { manager.isModelDownloaded(TranslateRemoteModel.Builder(it).build()).await() }
    }

    /** Downloads the models that are missing and translates the [regions]. */
    suspend fun translate(regions: List<TextRegion>, source: String, target: String): List<TranslatedRegion> {
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(source)
            .setTargetLanguage(target)
            .build()
        return Translation.getClient(options).use { translator ->
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            regions.mapNotNull { region ->
                val original = TranslationLayout.textOf(region, source) ?: return@mapNotNull null
                val translated = translator.translate(original).await().trim()
                // Names and sound effects come back unchanged, a label would only cover the art
                if (translated.isEmpty() || translated.equals(original, ignoreCase = true)) return@mapNotNull null
                TranslatedRegion(original, translated, region.box)
            }
        }
    }

    private fun recognizerFor(language: String): TextRecognizer = when (language) {
        TranslateLanguage.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        TranslateLanguage.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        TranslateLanguage.KOREAN -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { continuation.resume(it) }
        addOnFailureListener { continuation.resumeWithException(it) }
        addOnCanceledListener { continuation.cancel() }
    }

    companion object {
        /** Languages that can be both read from an image and translated. */
        val sourceLanguages = listOf(
            TranslateLanguage.ENGLISH,
            TranslateLanguage.JAPANESE,
            TranslateLanguage.KOREAN,
            TranslateLanguage.CHINESE,
            TranslateLanguage.SPANISH,
            TranslateLanguage.PORTUGUESE,
            TranslateLanguage.FRENCH,
            TranslateLanguage.ITALIAN,
            TranslateLanguage.GERMAN,
            TranslateLanguage.INDONESIAN,
            TranslateLanguage.VIETNAMESE,
            TranslateLanguage.TURKISH,
            TranslateLanguage.POLISH,
        )

        val targetLanguages: List<String> = TranslateLanguage.getAllLanguages()

        /** Turns a source or device language such as `pt-BR` in one of [supported], or null. */
        fun normalize(language: String, supported: List<String>): String? =
            language.lowercase().substringBefore('-').substringBefore('_').takeIf { it in supported }
    }
}

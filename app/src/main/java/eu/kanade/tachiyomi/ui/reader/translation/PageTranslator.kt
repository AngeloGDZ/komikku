package eu.kanade.tachiyomi.ui.reader.translation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import androidx.core.graphics.createBitmap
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
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Finds and translates the text of an image. Both steps run on the device, only the language models are downloaded.
 *
 * @param pageScale how much to enlarge the page to find the text, since small lettering is misread or missed
 * @param lineHeight height in pixels that the lines of a bubble are enlarged to for a second reading, 0 to read once
 */
class PageTranslator(
    private val pageScale: Float = 2f,
    private val lineHeight: Int = 48,
) {

    suspend fun recognize(bitmap: Bitmap, language: String): List<TextRegion> {
        val page = TextBox(0, 0, bitmap.width, bitmap.height)
        val scale = pageScale.coerceAtMost(sqrt(MAX_PIXELS / (page.width.toFloat() * page.height))).coerceAtLeast(1f)
        return recognizerFor(language).use { recognizer ->
            val regions = recognizer.read(bitmap, page, scale)
                .mapNotNull { TranslationLayout.regionOf(it, language) }
                .let(TranslationLayout::merge)
            // Only the Latin recognizer gains from it
            if (lineHeight <= 0 || language in ownScriptLanguages) return@use regions

            regions.map { region ->
                val margin = region.thickness
                val area = TextBox(
                    region.box.left - margin,
                    region.box.top - margin,
                    region.box.right + margin,
                    region.box.bottom + margin,
                )
                val lines = recognizer
                    .read(bitmap, area, (lineHeight.toFloat() / region.thickness).coerceIn(1f, MAX_REGION_SCALE))
                    .flatten()
                TranslationLayout.reread(region, lines)
            }
        }
    }

    /** Lines of each block found in the [area] of the [bitmap], in coordinates of the bitmap. */
    private suspend fun TextRecognizer.read(bitmap: Bitmap, area: TextBox, scale: Float): List<List<TextLine>> {
        val image = withContext(Dispatchers.Default) { enlarge(bitmap, area, scale) }
        return process(InputImage.fromBitmap(image, 0)).await().textBlocks.map { block ->
            block.lines.mapNotNull { line ->
                line.boundingBox?.let {
                    TextLine(
                        line.text,
                        TextBox(
                            area.left + (it.left / scale).toInt(),
                            area.top + (it.top / scale).toInt(),
                            area.left + (it.right / scale).toInt(),
                            area.top + (it.bottom / scale).toInt(),
                        ),
                    )
                }
            }
        }
    }

    private fun enlarge(bitmap: Bitmap, area: TextBox, scale: Float): Bitmap {
        val image = createBitmap(
            max(MIN_IMAGE_SIZE, (area.width * scale).toInt()),
            max(MIN_IMAGE_SIZE, (area.height * scale).toInt()),
        )
        val matrix = Matrix().apply {
            postTranslate(-area.left.toFloat(), -area.top.toFloat())
            postScale(scale, scale)
        }
        Canvas(image).apply {
            drawColor(Color.WHITE)
            drawBitmap(bitmap, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return image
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
        /** The recognizer doesn't accept images smaller than this */
        private const val MIN_IMAGE_SIZE = 32
        private const val MAX_PIXELS = 12_000_000f
        private const val MAX_REGION_SCALE = 5f

        private val ownScriptLanguages =
            setOf(TranslateLanguage.JAPANESE, TranslateLanguage.CHINESE, TranslateLanguage.KOREAN)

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

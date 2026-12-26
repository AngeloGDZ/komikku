package eu.kanade.tachiyomi.ui.reader.translation

import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.network.HttpException
import tachiyomi.i18n.kmk.KMR

enum class TranslationEngine(val titleRes: StringResource) {
    GEMINI(KMR.strings.reader_translate_engine_gemini),
    DEEPL(KMR.strings.reader_translate_engine_deepl),
    DEVICE(KMR.strings.reader_translate_engine_device),
}

/** The color behind the translations. */
enum class TranslationBackground(val titleRes: StringResource) {
    /** The one that the page has there. */
    PAGE(KMR.strings.reader_translate_page_background),
    WHITE(KMR.strings.reader_translate_white),
    BLACK(KMR.strings.reader_translate_black),
}

/** Why the [engine] that the user chose wasn't used. The [text] takes the name of the engine. */
data class TranslationNotice(val engine: TranslationEngine, val text: StringResource, val detail: String? = null) {

    /** Whether it will fail again for the next pages. */
    val isLasting: Boolean
        get() = text == KMR.strings.reader_translate_key_rejected || text == KMR.strings.reader_translate_quota

    companion object {
        fun missingKey(engine: TranslationEngine) = TranslationNotice(engine, KMR.strings.reader_translate_key_missing)

        fun of(engine: TranslationEngine, error: Exception): TranslationNotice {
            val code = (error as? GeminiException)?.code ?: (error as? HttpException)?.code
            val rejectedKey = code == 401 || code == 403 ||
                // Gemini answers this as a bad request
                (error is GeminiException && code == 400 && error.message.orEmpty().contains("API key", true))
            return when {
                rejectedKey -> TranslationNotice(engine, KMR.strings.reader_translate_key_rejected)
                code == 429 || code == DeepLTranslator.QUOTA_EXCEEDED ->
                    TranslationNotice(engine, KMR.strings.reader_translate_quota)
                code == GeminiTranslator.BLOCKED ->
                    TranslationNotice(engine, KMR.strings.reader_translate_blocked, error.message)
                error.isTimeout() -> TranslationNotice(engine, KMR.strings.reader_translate_timeout)
                else -> TranslationNotice(engine, KMR.strings.reader_translate_unavailable, error.message)
            }
        }
    }
}

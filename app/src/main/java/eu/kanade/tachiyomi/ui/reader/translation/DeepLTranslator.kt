package eu.kanade.tachiyomi.ui.reader.translation

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale

/**
 * Translates with the DeepL API and the key of the user. It has its own [client], because the shared one writes the
 * headers, and so the key, to the log when extra logging is on.
 */
class DeepLTranslator(private val client: OkHttpClient = OkHttpClient()) {

    private val json = Json { ignoreUnknownKeys = true }

    /** The allowance of characters is limited, so nothing is sent twice while the reader is open. */
    private val cache = mutableMapOf<Triple<String, String, String>, String>()

    /** Translates [texts], which must be in reading order as the rest of the page is given as context. */
    suspend fun translate(texts: List<String>, source: String, target: String, key: String): List<String> {
        texts.distinct()
            .filter { Triple(source, target, it) !in cache }
            .chunked(MAX_TEXTS)
            .forEach { chunk ->
                val translations = request(chunk, texts.joinToString("\n"), source, target, key)
                check(translations.size == chunk.size) { "DeepL returned ${translations.size} of ${chunk.size} texts" }
                chunk.zip(translations).forEach { (text, translation) ->
                    cache[Triple(source, target, text)] = translation
                }
            }
        return texts.map { cache.getValue(Triple(source, target, it)) }
    }

    private suspend fun request(
        texts: List<String>,
        context: String,
        source: String,
        target: String,
        key: String,
    ): List<String> {
        var failure: HttpException? = null
        // Each key only works on one of the hosts, which its suffix should tell
        val hosts = if (key.endsWith(":fx")) listOf(FREE_HOST, PRO_HOST) else listOf(PRO_HOST, FREE_HOST)
        for (host in hosts) {
            for (code in targetCodes(target)) {
                try {
                    return send(host, Body(texts, languageCode(source), code, context), key)
                } catch (e: HttpException) {
                    failure = e
                    when (e.code) {
                        WRONG_KEY -> break
                        BAD_REQUEST -> continue
                        else -> throw e
                    }
                }
            }
            if (failure?.code != WRONG_KEY) break
        }
        throw failure!!
    }

    private suspend fun send(host: String, body: Body, key: String): List<String> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://$host/v2/translate")
            .header("Authorization", "DeepL-Auth-Key $key")
            .post(json.encodeToString(body).toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(request).awaitSuccess().use { response ->
            json.decodeFromString<Result>(response.body.string()).translations.map { it.text }
        }
    }

    /** The variant of the language for the country of the device, then the plain language if DeepL rejects it. */
    private fun targetCodes(target: String): List<String> {
        val country = Locale.getDefault().country
        val variant = when (target) {
            "es" -> "ES-419".takeIf { country != "ES" }
            "en" -> if (country == "GB") "EN-GB" else "EN-US"
            "pt" -> if (country == "PT") "PT-PT" else "PT-BR"
            else -> null
        }
        return listOfNotNull(variant, languageCode(target))
    }

    private fun languageCode(language: String) = if (language == "no") "NB" else language.uppercase(Locale.ROOT)

    @Serializable
    private class Body(
        val text: List<String>,
        @SerialName("source_lang") val sourceLang: String,
        @SerialName("target_lang") val targetLang: String,
        val context: String,
    )

    @Serializable
    private class Result(val translations: List<Item>)

    @Serializable
    private class Item(val text: String)

    companion object {
        const val WRONG_KEY = 403
        const val QUOTA_EXCEEDED = 456
        private const val BAD_REQUEST = 400
        private const val MAX_TEXTS = 50
        private const val FREE_HOST = "api-free.deepl.com"
        private const val PRO_HOST = "api.deepl.com"
    }
}

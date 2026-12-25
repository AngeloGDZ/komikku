package eu.kanade.tachiyomi.ui.reader.translation

import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class DeepLTranslatorTest {

    private val requests = mutableListOf<Request>()

    /** Answers without network with the code and body that [answer] gives for each request. */
    private fun translator(answer: (Request) -> Pair<Int, String>) = DeepLTranslator(
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests += chain.request()
                val (code, body) = answer(chain.request())
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build(),
    )

    private fun Request.text() = Buffer().also { body!!.writeTo(it) }.readUtf8()

    private val success =
        200 to """{"translations":[{"detected_source_language":"EN","text":"A este paso"},{"text":"Hola"}]}"""

    @Test
    fun `sends the page once and keeps the order`() = runTest {
        val translator = translator { success }
        val texts = listOf("At this rate", "Hello", "At this rate")
        val expected = listOf("A este paso", "Hola", "A este paso")

        assertEquals(expected, translator.translate(texts, "en", "es", "key"))
        assertEquals(expected, translator.translate(texts, "en", "es", "key"))

        val request = requests.single()
        assertEquals("api.deepl.com", request.url.host)
        assertEquals("DeepL-Auth-Key key", request.header("Authorization"))
        assertTrue(request.text().contains(""""text":["At this rate","Hello"]"""))
        assertTrue(request.text().contains(""""source_lang":"EN""""))
    }

    @Test
    fun `tries the other host when the key is rejected`() = runTest {
        val translator = translator { if (it.url.host == "api.deepl.com") success else 403 to "" }
        translator.translate(listOf("At this rate", "Hello"), "en", "es", "key:fx")
        assertEquals(listOf("api-free.deepl.com", "api.deepl.com"), requests.map { it.url.host })
    }

    @Test
    fun `tries the plain language when the variant is rejected`() = runTest {
        val translator = translator { if (it.text().contains("\"PT-BR\"")) 400 to "" else success }
        translator.translate(listOf("At this rate", "Hello"), "en", "pt", "key")
        assertEquals(2, requests.size)
        assertTrue(requests.last().text().contains(""""target_lang":"PT""""))
    }

    @Test
    fun `reports the quota without trying again`() = runTest {
        val translator = translator { 456 to "" }
        val error = assertThrows<HttpException> { translator.translate(listOf("Hello"), "en", "es", "key") }
        assertEquals(DeepLTranslator.QUOTA_EXCEEDED, error.code)
        assertEquals(1, requests.size)
    }
}

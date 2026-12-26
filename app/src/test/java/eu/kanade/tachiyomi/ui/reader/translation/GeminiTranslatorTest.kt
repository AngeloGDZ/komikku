package eu.kanade.tachiyomi.ui.reader.translation

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class GeminiTranslatorTest {

    private val requests = mutableListOf<Request>()
    private val time = TestTimeSource()
    private val texts = listOf(
        PageText("At this rate", TextBox(100, 200, 300, 400)),
        PageText("Pr0blfm", TextBox(500, 200, 700, 400)),
    )

    private fun translator(answer: (Request) -> Pair<Int, String>) = GeminiTranslator(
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
        time,
    )

    private fun bodyOf(request: Request) = Buffer().also { request.body!!.writeTo(it) }.readUtf8()

    private fun answer(page: String) = 200 to buildJsonObject {
        putJsonArray("candidates") {
            add(
                buildJsonObject {
                    put("finishReason", "STOP")
                    putJsonObject("content") {
                        put(
                            "parts",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("text", "thinking")
                                        put("thought", true)
                                    },
                                )
                                add(buildJsonObject { put("text", page) })
                            },
                        )
                    }
                },
            )
        }
    }.toString()

    private suspend fun GeminiTranslator.run() =
        translate(listOf(GeminiImage(byteArrayOf(1, 2, 3), 1000, 2000, texts)), "en", "es", "secret").pages.single()

    private val page = """{"bubbles":[
        {"id":0,"box_2d":[0,0,9,9],"original":"At this rate","translation":"A este paso"},
        {"id":1,"box_2d":[0,0,9,9],"original":"Problem","translation":"Problema"},
        {"id":-1,"box_2d":[500,100,600,300],"original":"Ngh","translation":"Ugh"},
        {"id":-1,"box_2d":[100,100,200,300],"original":"At this rate","translation":"Repetido"},
        {"id":-1,"box_2d":[900,100,950,300],"original":"12","translation":""}
    ]}"""

    @Test
    fun `corrects, places and completes the texts`() = runTest {
        val translator = translator { answer(page) }
        val expected = listOf(
            TranslatedRegion("At this rate", "A este paso", texts[0].source),
            TranslatedRegion("Problem", "Problema", texts[1].source),
            TranslatedRegion("Ngh", "Ugh", TextBox(100, 1000, 300, 1200)),
        )
        assertEquals(expected, translator.run())

        val request = requests.single()
        assertEquals("secret", request.header("x-goog-api-key"))
        val body = Json.parseToJsonElement(bodyOf(request)).jsonObject
        val parts = body.getValue("contents").jsonArray[0].jsonObject.getValue("parts").jsonArray
        assertEquals("AQID", parts[0].jsonObject.getValue("inlineData").jsonObject.getValue("data").jsonPrimitive.content)
        assertEquals(
            """Image above: page 0. Texts found by OCR:
[{"id":0,"box_2d":[100,100,200,300],"text":"At this rate"},{"id":1,"box_2d":[100,500,200,700],"text":"Pr0blfm"}]""",
            parts[1].jsonObject.getValue("text").jsonPrimitive.content,
        )
    }

    @Test
    fun `gives each page its bubbles`() = runTest {
        val translator = translator {
            answer(
                """{"bubbles":[
                    {"page":1,"id":0,"box_2d":[],"original":"B","translation":"Dos"},
                    {"page":0,"id":0,"box_2d":[],"original":"A","translation":"Uno"}
                ]}""",
            )
        }
        val images = List(3) { GeminiImage(byteArrayOf(1), 1000, 2000, texts) }
        val regions = translator.translate(images, "en", "es", "secret").pages
        assertEquals(listOf(listOf("Uno"), listOf("Dos"), emptyList()), regions.map { page -> page.map { it.translated } })
    }

    @Test
    fun `tells how long to wait, unless it's the daily limit`() = runTest {
        fun limit(quota: String) =
            """{"error":{"message":"Quota","details":[{"quotaId":"$quota"},{"retryDelay":"34s"}]}}"""
        val minute = assertThrows<GeminiException> { translator { 429 to limit("RequestsPerMinute") }.run() }
        assertEquals(34.seconds, minute.retryAfter)
        val day = assertThrows<GeminiException> { translator { 429 to limit("RequestsPerDay") }.run() }
        assertNull(day.retryAfter)
    }

    @Test
    fun `uses the other model when one is out of requests`() = runTest {
        val translator = translator { if ("3.5-flash-lite" in it.url.toString()) 429 to "{}" else answer(page) }
        assertEquals(3, translator.run().size)
        assertEquals(2, requests.size)
    }

    @Test
    fun `leaves a slow model for the end`() = runTest {
        val translator = translator {
            if ("3.5-flash-lite" in it.url.toString()) throw SocketTimeoutException("timeout")
            answer(page)
        }
        assertEquals(3, translator.run().size)
        translator.run()
        assertEquals(3, requests.size)
        assertEquals(1, requests.count { "3.5-flash-lite" in it.url.toString() })
    }

    @Test
    fun `tells that every model timed out`() = runTest {
        val error = assertThrows<IOException> { translator { throw SocketTimeoutException("timeout") }.run() }
        assertTrue(error.isTimeout())
        assertEquals(4, requests.size)
    }

    @Test
    fun `the answer only needs what is new`() = runTest {
        val translator = translator {
            answer("""{"bubbles":[{"id":0,"translation":"A este paso, problema","joined":[1]}]}""")
        }
        val expected = TranslatedRegion("At this rate Pr0blfm", "A este paso, problema", TextBox(100, 200, 700, 400))
        assertEquals(listOf(expected), translator.run())
    }

    @Test
    fun `names are kept between pages`() = runTest {
        val translator = translator {
            answer("""{"bubbles":[],"names":[{"original":"Saboko","translation":"Saboko"},{"original":"","translation":"x"}]}""")
        }
        val image = GeminiImage(byteArrayOf(1), 1000, 2000, texts)
        val result = translator.translate(listOf(image), "en", "es", "secret", mapOf("Demon Lord" to "Señora demonio"))
        assertEquals(mapOf("Saboko" to "Saboko"), result.names)
        assertTrue("Demon Lord = Señora demonio" in bodyOf(requests.single()))
    }

    @Test
    fun `Gemma gets the texts without the image`() = runTest {
        val translator = translator { if ("gemma" in it.url.toString()) answer(page) else 503 to "{}" }
        assertEquals("A este paso", translator.run().first().translated)
        assertTrue("inlineData" in bodyOf(requests.first()))
        assertTrue("inlineData" !in bodyOf(requests.last()))
    }

    @Test
    fun `an answer that was cut is asked to another model`() = runTest {
        val translator = translator {
            if ("3.5-flash-lite" in it.url.toString()) answer("""{"bubbles":[{"id":0,"transl""") else answer(page)
        }
        assertEquals(3, translator.run().size)
    }

    @Test
    fun `waits for the limit without asking again`() = runTest {
        val limit = """{"error":{"message":"Quota","details":[{"retryDelay":"34s"}]}}"""
        val translator = translator { 429 to limit }
        assertThrows<GeminiException> { translator.run() }
        val asked = requests.size
        time += 10.seconds
        val error = assertThrows<GeminiException> { translator.run() }
        assertEquals(24.seconds, error.retryAfter)
        assertEquals(asked, requests.size)
        time += 25.seconds
        assertThrows<GeminiException> { translator.run() }
        assertTrue(requests.size > asked)
    }

    @Test
    fun `tells a rejected key and a blocked page apart`() = runTest {
        val badKey = """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key."}}"""
        val rejected = assertThrows<GeminiException> { translator { 400 to badKey }.run() }
        assertEquals(400, rejected.code)
        assertEquals("API key not valid. Please pass a valid API key.", rejected.message)

        val blocked = assertThrows<GeminiException> {
            translator { 200 to """{"promptFeedback":{"blockReason":"PROHIBITED_CONTENT"}}""" }.run()
        }
        assertEquals(GeminiTranslator.BLOCKED, blocked.code)
        assertEquals("PROHIBITED_CONTENT", blocked.message)
    }
}

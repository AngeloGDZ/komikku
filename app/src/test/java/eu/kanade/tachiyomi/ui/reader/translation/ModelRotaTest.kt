package eu.kanade.tachiyomi.ui.reader.translation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class ModelRotaTest {

    private val time = TestTimeSource()
    private val rota = ModelRota(listOf("a", "b"), time)

    @Test
    fun `a model that failed rests for a while`() {
        rota.rest("a", 30.seconds, isLimit = false)
        assertEquals(listOf("b"), rota.ready())
        time += 31.seconds
        assertEquals(listOf("a", "b"), rota.ready())
    }

    @Test
    fun `all are tried when none is ready, first the one that rested most`() {
        rota.rest("a", 30.seconds, isLimit = false)
        rota.rest("b", 10.seconds, isLimit = false)
        assertEquals(listOf("b", "a"), rota.ready())
        assertNull(rota.wait())
    }

    @Test
    fun `tells how long to wait when they are over their limit`() {
        rota.rest("a", 30.seconds, isLimit = true)
        assertNull(rota.wait())
        rota.rest("b", 50.seconds, isLimit = false)
        time += 10.seconds
        assertEquals(20.seconds, rota.wait())
    }
}

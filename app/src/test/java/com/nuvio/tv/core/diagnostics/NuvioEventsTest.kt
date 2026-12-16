package com.nuvio.tv.core.diagnostics

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NuvioEventsTest {

    @Before
    fun setUp() {
        NuvioEvents.resetForTest()
        NuvioEvents.debugBuildProvider = { false }
        NuvioEvents.loggableProvider = { false }
        NuvioEvents.logSink = {}
    }

    @After
    fun tearDown() {
        NuvioEvents.resetForTest()
    }

    @Test
    fun `format produces valid single-line JSON with timestamp and event name`() {
        val line = NuvioEvents.format(
            type = "probe_start",
            fields = listOf(
                "k" to "abc1234567",
                "provider" to "torbox",
                "count" to 8,
                "fromCache" to false,
                "omitted" to null
            ),
            tsMs = 1_700_000_000_000L
        )

        assertFalse(line.contains('\n'))
        assertFalse(line.contains('\r'))
        val obj = Json.parseToJsonElement(line).jsonObject
        assertEquals(1_700_000_000_000L, obj["t"]?.jsonPrimitive?.long)
        assertEquals("probe_start", obj["ev"]?.jsonPrimitive?.content)
        assertEquals("abc1234567", obj["k"]?.jsonPrimitive?.content)
        assertEquals("torbox", obj["provider"]?.jsonPrimitive?.content)
        assertEquals("8", obj["count"]?.jsonPrimitive?.content)
        assertEquals("false", obj["fromCache"]?.jsonPrimitive?.content)
        assertFalse(obj.containsKey("omitted"))
    }

    @Test
    fun `format truncates long strings to 200 chars and flattens newlines`() {
        val longText = "x".repeat(250) + "\nline2\rline3"
        val line = NuvioEvents.format(
            type = "test_ev",
            fields = listOf("msg" to longText),
            tsMs = 42L
        )

        assertFalse(line.contains('\n'))
        assertFalse(line.contains('\r'))
        val obj = Json.parseToJsonElement(line).jsonObject
        val msg = obj["msg"]?.jsonPrimitive?.content ?: ""
        assertEquals(200, msg.length)
    }

    @Test
    fun `emit does nothing when disabled`() {
        NuvioEvents.settingEnabled = false
        NuvioEvents.emit("probe_start", "provider" to "torbox")
        assertTrue(NuvioEvents.snapshot().isEmpty())
    }

    @Test
    fun `ring buffer keeps at most 500 entries`() {
        NuvioEvents.settingEnabled = true
        repeat(550) { index ->
            NuvioEvents.emit("tick", "i" to index)
        }

        val entries = NuvioEvents.snapshot()
        assertEquals(500, entries.size)
        val first = Json.parseToJsonElement(entries.first()).jsonObject
        val last = Json.parseToJsonElement(entries.last()).jsonObject
        assertEquals("50", first["i"]?.jsonPrimitive?.content)
        assertEquals("549", last["i"]?.jsonPrimitive?.content)
    }

    @Test
    fun `violations filters invariant_violation events`() {
        NuvioEvents.settingEnabled = true
        NuvioEvents.emit("probe_start", "k" to "1")
        NuvioEvents.emit("invariant_violation", "id" to "chip_vs_cards", "detail" to "0 vs 2")
        NuvioEvents.emit("batch_end", "probed" to 1)

        val violations = NuvioEvents.violations()
        assertEquals(1, violations.size)
        assertTrue(violations.first().contains("\"id\":\"chip_vs_cards\""))
    }

    @Test
    fun `streamKey returns stable 10-char hex hash without leaking url`() {
        val stream = Stream(
            name = "Torrentio",
            title = "Movie.2024.REMUX.mkv",
            description = null,
            url = "https://secret.example.com/token123/movie.mkv",
            ytId = null,
            infoHash = "abcdef1234567890",
            fileIdx = 0,
            externalUrl = null,
            behaviorHints = StreamBehaviorHints(
                notWebReady = null,
                bingeGroup = null,
                countryWhitelist = null,
                proxyHeaders = null,
                videoSize = 40_000_000_000L
            ),
            addonName = "Torrentio",
            addonLogo = null
        )

        val key = NuvioEvents.streamKey(stream)
        assertEquals(10, key.length)
        assertTrue(key.all { it in '0'..'9' || it in 'a'..'f' })
        assertFalse(key.contains("secret"))
    }
}

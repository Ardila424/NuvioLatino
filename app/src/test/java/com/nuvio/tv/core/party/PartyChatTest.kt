package com.nuvio.tv.core.party

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyChatTest {

    @Test
    fun sanitizeReturnsNullForEmptyAndBlank() {
        assertNull(PartyChat.sanitize(""))
        assertNull(PartyChat.sanitize("   "))
        assertNull(PartyChat.sanitize("\n\t\r  "))
        assertNull(PartyChat.sanitize("\u0000\u0007\u001B"))
    }

    @Test
    fun sanitizeCollapsesWhitespaceAndStripsControlChars() {
        assertEquals("Hola grupo", PartyChat.sanitize("  Hola\t\n  grupo \r "))
        assertEquals("holamundo", PartyChat.sanitize("hola\u0000\u0007mundo"))
        assertEquals("suban volumen", PartyChat.sanitize("suban\u001B volumen"))
    }

    @Test
    fun sanitizeKeeps200CharsAndTruncatesLongerWithEllipsis() {
        val exact = "a".repeat(PartyChat.MAX_TEXT_LENGTH)
        assertEquals(exact, PartyChat.sanitize(exact))

        val tooLong = "a".repeat(PartyChat.MAX_TEXT_LENGTH + 40)
        val truncated = PartyChat.sanitize(tooLong)
        assertNotNull(truncated)
        assertEquals(PartyChat.MAX_TEXT_LENGTH, truncated!!.length)
        assertTrue(truncated.endsWith("…"))
    }

    @Test
    fun rateLimiterEnforcesIntervalWithFakeClock() {
        var now = 10_000L
        val limiter = PartyChatRateLimiter(minIntervalMs = 3_000L, clock = { now })

        assertTrue(limiter.tryAcquire())
        now = 10_500L
        assertFalse(limiter.tryAcquire())
        now = 12_999L
        assertFalse(limiter.tryAcquire())
        now = 13_000L
        assertTrue(limiter.tryAcquire())

        limiter.reset()
        now = 13_100L
        assertTrue(limiter.tryAcquire())
    }

    @Test
    fun rateLimiterDoesNotLockWhenClockMovesBackwards() {
        var now = 50_000L
        val limiter = PartyChatRateLimiter(minIntervalMs = 3_000L, clock = { now })

        assertTrue(limiter.tryAcquire())
        now = 10_000L
        assertTrue(limiter.tryAcquire())
    }

    @Test
    fun logDeduplicatesSortsAndCapsCapacity() {
        val log = PartyChatLog(capacity = 3)
        val m2 = message(id = "m2", sentAtMs = 200L)
        val m1 = message(id = "m1", sentAtMs = 100L)
        val m3 = message(id = "m3", sentAtMs = 300L)
        val m4 = message(id = "m4", sentAtMs = 400L)

        assertTrue(log.add(m2))
        assertFalse(log.add(m2.copy(text = "duplicate")))
        assertTrue(log.add(m1))
        assertTrue(log.add(m3))
        assertEquals(listOf("m1", "m2", "m3"), log.messages().map { it.id })

        assertTrue(log.add(m4))
        assertEquals(listOf("m2", "m3", "m4"), log.messages().map { it.id })
        assertFalse(log.add(m1))

        log.clear()
        assertTrue(log.messages().isEmpty())
        assertTrue(log.add(m1))
    }

    @Test
    fun defaultLogCapacityIs30() {
        val log = PartyChatLog()
        repeat(35) { index ->
            assertTrue(log.add(message(id = "id-$index", sentAtMs = index.toLong())))
        }
        val messages = log.messages()
        assertEquals(30, messages.size)
        assertEquals("id-5", messages.first().id)
        assertEquals("id-34", messages.last().id)
    }

    @Test
    fun chatMessageRoundTripsThroughJson() {
        val original = PartyChatMessage(
            id = "abc123def456",
            memberId = "member-7",
            name = "Ardila",
            text = "Súbele un poco",
            sentAtMs = 1_766_360_000_000L,
        )
        val encoded = PartyApi.json.encodeToString(PartyChatMessage.serializer(), original)
        assertTrue(encoded.contains("\"member_id\":\"member-7\""))
        assertTrue(encoded.contains("\"sent_at_ms\":1766360000000"))
        val decoded = PartyApi.json.decodeFromString(PartyChatMessage.serializer(), encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun newMessageIdIsShortAndUnique() {
        val first = PartyChat.newMessageId()
        val second = PartyChat.newMessageId()
        assertEquals(12, first.length)
        assertEquals(12, second.length)
        assertTrue(first != second)
    }

    private fun message(id: String, sentAtMs: Long) = PartyChatMessage(
        id = id,
        memberId = "m",
        name = "User",
        text = "msg-$id",
        sentAtMs = sentAtMs,
    )
}

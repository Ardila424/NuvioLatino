package com.nuvio.tv.core.party

import java.util.UUID

object PartyChat {
    const val MAX_TEXT_LENGTH = 200
    const val DEFAULT_MIN_INTERVAL_MS = 3_000L
    const val DEFAULT_LOG_CAPACITY = 30
    private const val ELLIPSIS = "…"

    /**
     * Removes control characters, collapses repeated whitespace, trims ends,
     * and truncates to [MAX_TEXT_LENGTH] characters (ending with "…").
     * Returns null when nothing visible remains.
     */
    fun sanitize(raw: String): String? {
        if (raw.isEmpty()) return null
        val cleaned = buildString(raw.length) {
            for (ch in raw) {
                when {
                    ch == '\n' || ch == '\r' || ch == '\t' -> append(' ')
                    ch.isISOControl() -> Unit
                    ch.isWhitespace() -> append(' ')
                    else -> append(ch)
                }
            }
        }
        val collapsed = WHITESPACE_RUN.replace(cleaned, " ").trim()
        if (collapsed.isEmpty()) return null
        if (collapsed.length <= MAX_TEXT_LENGTH) return collapsed
        return collapsed.take(MAX_TEXT_LENGTH - 1).trimEnd() + ELLIPSIS
    }

    fun newMessageId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

    private val WHITESPACE_RUN = Regex("\\s+")
}

class PartyChatRateLimiter(
    private val minIntervalMs: Long = PartyChat.DEFAULT_MIN_INTERVAL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var lastAcquiredAtMs: Long? = null

    @Synchronized
    fun tryAcquire(): Boolean {
        val now = clock()
        val last = lastAcquiredAtMs
        if (last != null && now >= last && now - last < minIntervalMs) {
            return false
        }
        lastAcquiredAtMs = now
        return true
    }

    @Synchronized
    fun reset() {
        lastAcquiredAtMs = null
    }
}

class PartyChatLog(
    private val capacity: Int = PartyChat.DEFAULT_LOG_CAPACITY,
) {
    private val maxSeenIds = maxOf(capacity * 4, 120)
    private val seenIds = LinkedHashSet<String>()
    private val entries = mutableListOf<PartyChatMessage>()

    @Synchronized
    fun add(message: PartyChatMessage): Boolean {
        if (capacity <= 0) return false
        if (message.id in seenIds) return false
        seenIds.add(message.id)
        while (seenIds.size > maxSeenIds) {
            val iterator = seenIds.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            } else {
                break
            }
        }
        entries.add(message)
        entries.sortBy { it.sentAtMs }
        while (entries.size > capacity) {
            entries.removeAt(0)
        }
        return true
    }

    @Synchronized
    fun messages(): List<PartyChatMessage> = entries.toList()

    @Synchronized
    fun clear() {
        entries.clear()
        seenIds.clear()
    }
}

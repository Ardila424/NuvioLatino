package com.nuvio.tv.core.diagnostics

import android.util.Log
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.streams.AudioProbeCachePolicy
import com.nuvio.tv.domain.model.Stream
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.security.MessageDigest

/**
 * Structured single-line JSON event log (`NUVIO_EVT`) plus a bounded in-memory
 * ring buffer for runtime diagnostics, invariant tracking, and TV verification.
 *
 * Never throws to callers and never records raw stream URLs, tokens, or headers.
 */
object NuvioEvents {

    private const val TAG = "NUVIO_EVT"
    private const val MAX_RING_ENTRIES = 500
    private const val MAX_STRING_LEN = 200
    private const val LOG_TAG_CACHE_MS = 5_000L

    @Volatile
    var settingEnabled: Boolean = false

    internal var debugBuildProvider: () -> Boolean = { BuildConfig.IS_DEBUG_BUILD }
    internal var loggableProvider: () -> Boolean = {
        runCatching { Log.isLoggable(TAG, Log.DEBUG) }.getOrDefault(false)
    }
    internal var logSink: (String) -> Unit = { line ->
        runCatching { Log.i(TAG, line) }
    }
    internal var nowMsProvider: () -> Long = { System.currentTimeMillis() }

    private val bufferLock = Any()
    private val ringBuffer = ArrayDeque<String>(MAX_RING_ENTRIES)

    @Volatile
    private var cachedLogTagEnabled: Boolean = false

    @Volatile
    private var cachedLogTagAtMs: Long = 0L

    fun isEnabled(): Boolean = settingEnabled || debugBuildProvider() || logTagEnabled()

    private fun logTagEnabled(): Boolean {
        val now = nowMsProvider()
        val age = now - cachedLogTagAtMs
        if (cachedLogTagAtMs != 0L && age in 0L..LOG_TAG_CACHE_MS) {
            return cachedLogTagEnabled
        }
        val enabled = runCatching { loggableProvider() }.getOrDefault(false)
        cachedLogTagEnabled = enabled
        cachedLogTagAtMs = now
        return enabled
    }

    fun emit(type: String, vararg fields: Pair<String, Any?>) {
        if (!isEnabled()) return
        runCatching {
            val line = format(type, fields.toList(), nowMsProvider())
            synchronized(bufferLock) {
                if (ringBuffer.size >= MAX_RING_ENTRIES) {
                    ringBuffer.removeFirst()
                }
                ringBuffer.addLast(line)
            }
            logSink(line)
        }
    }

    internal fun format(
        type: String,
        fields: List<Pair<String, Any?>>,
        tsMs: Long = System.currentTimeMillis()
    ): String {
        val json = buildJsonObject {
            put("t", JsonPrimitive(tsMs))
            put("ev", JsonPrimitive(sanitizeString(type)))
            for ((key, value) in fields) {
                if (value == null) continue
                val cleanKey = sanitizeString(key)
                when (value) {
                    is Boolean -> put(cleanKey, JsonPrimitive(value))
                    is Int -> put(cleanKey, JsonPrimitive(value))
                    is Long -> put(cleanKey, JsonPrimitive(value))
                    is Double -> {
                        if (value.isFinite()) {
                            put(cleanKey, JsonPrimitive(value))
                        } else {
                            put(cleanKey, JsonPrimitive(sanitizeString(value.toString())))
                        }
                    }
                    is Float -> {
                        if (value.isFinite()) {
                            put(cleanKey, JsonPrimitive(value))
                        } else {
                            put(cleanKey, JsonPrimitive(sanitizeString(value.toString())))
                        }
                    }
                    is Number -> put(cleanKey, JsonPrimitive(sanitizeString(value.toString())))
                    is String -> put(cleanKey, JsonPrimitive(sanitizeString(value)))
                    else -> put(cleanKey, JsonPrimitive(sanitizeString(value.toString())))
                }
            }
        }
        return json.toString()
    }

    fun snapshot(): List<String> = synchronized(bufferLock) {
        ringBuffer.toList()
    }

    fun violations(): List<String> = snapshot().filter { line ->
        line.contains("\"ev\":\"invariant_violation\"")
    }

    fun streamKey(stream: Stream): String = runCatching {
        val cacheKey = AudioProbeCachePolicy.cacheKey(stream)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(cacheKey.toByteArray(Charsets.UTF_8))
        digest.joinToString("") { "%02x".format(it) }.take(10)
    }.getOrDefault("")

    private fun sanitizeString(value: String): String =
        value
            .replace('\r', ' ')
            .replace('\n', ' ')
            .take(MAX_STRING_LEN)

    internal fun resetForTest() {
        synchronized(bufferLock) {
            ringBuffer.clear()
        }
        settingEnabled = false
        cachedLogTagEnabled = false
        cachedLogTagAtMs = 0L
        debugBuildProvider = { BuildConfig.IS_DEBUG_BUILD }
        loggableProvider = { runCatching { Log.isLoggable(TAG, Log.DEBUG) }.getOrDefault(false) }
        logSink = { line -> runCatching { Log.i(TAG, line) } }
        nowMsProvider = { System.currentTimeMillis() }
    }
}

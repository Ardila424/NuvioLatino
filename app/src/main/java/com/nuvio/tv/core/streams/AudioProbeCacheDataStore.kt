package com.nuvio.tv.core.streams

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * DataStore-backed [AudioProbeCache]. One JSON string per probe cache key, with
 * a hard entry cap and LRU eviction by `lastUsedMs`.
 *
 * Writes are coalesced: a burst of probe results (the batch probe finishes up to
 * 8 streams within a couple of seconds) is buffered and flushed as a single
 * DataStore edit. DataStore rewrites the whole preferences file per edit, so
 * batching keeps IO proportional to list loads rather than to probe count.
 */
@Singleton
class AudioProbeCacheDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) : AudioProbeCache {

    /** Pref-key name -> serialized entry, waiting for the next flush. */
    private val pending = LinkedHashMap<String, String>()
    private val pendingLock = Any()
    private val flushMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var flushJob: Job? = null

    private fun store() = factory.get(profileManager.activeProfileId.value, FEATURE)

    override suspend fun get(cacheKey: String): StreamAudioProbeResult? {
        val prefKeyName = prefKeyName(cacheKey)
        val now = System.currentTimeMillis()

        // Buffered writes are newer than the persisted copy.
        val buffered = synchronized(pendingLock) { pending[prefKeyName] }
        if (buffered != null) {
            val entry = parseEntry(buffered) ?: return null
            return entry.takeIf { isUsable(it, now) }?.toResult()
        }

        val key = stringPreferencesKey(prefKeyName)
        val prefs = store().data.first()
        val raw = prefs[key] ?: return null
        val entry = parseEntry(raw)

        if (entry == null || !isUsable(entry, now)) {
            store().edit { mutable -> mutable.remove(key) }
            return null
        }

        // Refresh LRU timestamp through the batched buffer (never a synchronous
        // whole-file rewrite on a cache hit).
        if (now - entry.lastUsedMs > LAST_USED_WRITE_THRESHOLD_MS) {
            synchronized(pendingLock) {
                pending[prefKeyName] = entry.copy(lastUsedMs = now).toJson()
                scheduleFlushLocked()
            }
        }

        return entry.toResult()
    }

    override suspend fun put(cacheKey: String, result: StreamAudioProbeResult) {
        if (result is StreamAudioProbeResult.RateLimited) return

        val now = System.currentTimeMillis()
        val json = result.toEntry(now).toJson()
        val prefKeyName = prefKeyName(cacheKey)

        synchronized(pendingLock) {
            pending[prefKeyName] = json
            scheduleFlushLocked()
        }
    }

    override suspend fun getPack(infoHash: String): StreamAudioProbeResult.Success? {
        val cleanHash = infoHash.trim().lowercase().takeIf { it.isNotEmpty() } ?: return null
        val prefKeyName = packPrefKeyName(cleanHash)
        val now = System.currentTimeMillis()

        val buffered = synchronized(pendingLock) { pending[prefKeyName] }
        if (buffered != null) {
            val entry = parseEntry(buffered) ?: return null
            return entry.takeIf { it.kind == KIND_VERIFIED && isUsable(it, now) }
                ?.toResult() as? StreamAudioProbeResult.Success
        }

        val key = stringPreferencesKey(prefKeyName)
        val prefs = store().data.first()
        val raw = prefs[key] ?: return null
        val entry = parseEntry(raw)
        if (entry == null || entry.kind != KIND_VERIFIED || !isUsable(entry, now)) {
            store().edit { mutable -> mutable.remove(key) }
            return null
        }

        return entry.toResult() as? StreamAudioProbeResult.Success
    }

    override suspend fun putPack(infoHash: String, result: StreamAudioProbeResult.Success) {
        val cleanHash = infoHash.trim().lowercase().takeIf { it.isNotEmpty() } ?: return
        val now = System.currentTimeMillis()
        val json = result.toEntry(now).toJson()
        val prefKeyName = packPrefKeyName(cleanHash)

        synchronized(pendingLock) {
            pending[prefKeyName] = json
            scheduleFlushLocked()
        }
    }

    private fun isUsable(entry: Entry, nowMs: Long): Boolean =
        entry.parserVersion == AudioProbeCachePolicy.PARSER_VERSION &&
            AudioProbeCachePolicy.isFresh(
                savedAtMs = entry.savedAtMs,
                inconclusive = entry.kind == KIND_INCONCLUSIVE,
                nowMs = nowMs
            )

    private fun scheduleFlushLocked() {
        if (flushJob?.isActive == true) return
        flushJob = scope.launch {
            try {
                delay(FLUSH_DEBOUNCE_MS)
                drainPending()
            } finally {
                synchronized(pendingLock) {
                    flushJob = null
                    // A put that landed while we were flushing must not be stranded.
                    if (pending.isNotEmpty()) scheduleFlushLocked()
                }
            }
        }
    }

    private suspend fun drainPending() {
        while (true) {
            val batch = synchronized(pendingLock) {
                if (pending.isEmpty()) return
                val copy = pending.toMap()
                pending.clear()
                copy
            }

            flushMutex.withLock {
                store().edit { prefs ->
                    batch.forEach { (key, json) ->
                        prefs[stringPreferencesKey(key)] = json
                    }
                    evictLocked(prefs)
                }
            }
        }
    }

    private fun evictLocked(prefs: MutablePreferences) {
        val probeEntries = prefs.asMap().entries
            .filter { it.key.name.startsWith(PREF_PREFIX) }
            .map { stored ->
                stringPreferencesKey(stored.key.name) to
                    (parseEntry(stored.value as? String)?.lastUsedMs ?: 0L)
            }
        if (probeEntries.size <= AudioProbeCachePolicy.MAX_ENTRIES) return

        val overflow = probeEntries.size - AudioProbeCachePolicy.MAX_ENTRIES
        probeEntries
            .sortedBy { it.second }
            .take(overflow)
            .forEach { (storedKey, _) -> prefs.remove(storedKey) }
    }

    private fun prefKeyName(cacheKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(cacheKey.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "$PREF_PREFIX$digest"
    }

    private fun packPrefKeyName(infoHash: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(infoHash.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "$PACK_PREFIX$digest"
    }

    private fun StreamAudioProbeResult.toEntry(now: Long): Entry = when (this) {
        is StreamAudioProbeResult.Success -> Entry(
            kind = KIND_VERIFIED,
            tracks = tracks,
            hasLatino = hasLatino,
            hasCastellano = hasCastellano,
            detectedLanguages = detectedLanguages,
            provenance = provenance,
            parserVersion = AudioProbeCachePolicy.PARSER_VERSION,
            savedAtMs = now,
            lastUsedMs = now
        )
        else -> Entry(
            kind = KIND_INCONCLUSIVE,
            tracks = emptyList(),
            hasLatino = false,
            hasCastellano = false,
            detectedLanguages = emptyList(),
            provenance = ProbeProvenance.NAME_HEURISTIC,
            parserVersion = AudioProbeCachePolicy.PARSER_VERSION,
            savedAtMs = now,
            lastUsedMs = now
        )
    }

    internal data class Entry(
        val kind: String,
        val tracks: List<ProbeAudioTrack>,
        val hasLatino: Boolean,
        val hasCastellano: Boolean,
        val detectedLanguages: List<String>,
        val provenance: ProbeProvenance,
        val parserVersion: Int,
        val savedAtMs: Long,
        val lastUsedMs: Long
    ) {
        fun toJson(): String = buildJsonObject {
            put("kind", JsonPrimitive(kind))
            put("hasLatino", JsonPrimitive(hasLatino))
            put("hasCastellano", JsonPrimitive(hasCastellano))
            put("detectedLanguages", buildJsonArray {
                detectedLanguages.forEach { add(JsonPrimitive(it)) }
            })
            put("provenance", JsonPrimitive(provenance.name))
            put("parserVersion", JsonPrimitive(parserVersion))
            put("savedAtMs", JsonPrimitive(savedAtMs))
            put("lastUsedMs", JsonPrimitive(lastUsedMs))
            if (kind == KIND_VERIFIED) {
                put("tracks", buildJsonArray {
                    tracks.forEach { track ->
                        add(buildJsonObject {
                            put("language", JsonPrimitive(track.language))
                            put("languageBcp47", JsonPrimitive(track.languageBcp47))
                            put("name", JsonPrimitive(track.name))
                            put("codec", JsonPrimitive(track.codec))
                            track.channels?.let { put("channels", JsonPrimitive(it)) }
                            put("isDefault", JsonPrimitive(track.isDefault))
                            put("isForced", JsonPrimitive(track.isForced))
                            track.trackNumber?.let { put("trackNumber", JsonPrimitive(it)) }
                        })
                    }
                })
            }
        }.toString()

        fun toResult(): StreamAudioProbeResult {
            if (kind == KIND_INCONCLUSIVE) return StreamAudioProbeResult.Inconclusive
            return StreamAudioProbeResult.Success(
                hasLatino = hasLatino,
                hasCastellano = hasCastellano,
                detectedLanguages = detectedLanguages,
                tracks = tracks,
                provenance = provenance,
                probedAtMs = savedAtMs.takeIf { it > 0L },
                fromCache = true
            )
        }
    }

    internal companion object {
        const val FEATURE = "audio_probe_cache"
        const val PREF_PREFIX = "probe_"
        const val PACK_PREFIX = "pack_"
        const val KIND_VERIFIED = "verified"
        const val KIND_INCONCLUSIVE = "inconclusive"
        const val LAST_USED_WRITE_THRESHOLD_MS = 60_000L
        const val FLUSH_DEBOUNCE_MS = 1_500L

        fun parseEntry(raw: String?): Entry? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val json = Json.parseToJsonElement(raw) as? JsonObject ?: return null

                val tracksArray = json["tracks"] as? JsonArray
                val tracks = buildList {
                    if (tracksArray != null) {
                        for (element in tracksArray) {
                            val track = element as? JsonObject ?: continue
                            add(
                                ProbeAudioTrack(
                                    language = (track["language"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                                    languageBcp47 = (track["languageBcp47"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                                    name = (track["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                                    codec = (track["codec"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                                    channels = (track["channels"] as? JsonPrimitive)?.intOrNull,
                                    isDefault = (track["isDefault"] as? JsonPrimitive)?.booleanOrNull ?: false,
                                    isForced = (track["isForced"] as? JsonPrimitive)?.booleanOrNull ?: false,
                                    trackNumber = (track["trackNumber"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
                                )
                            )
                        }
                    }
                }

                val detectedArray = json["detectedLanguages"] as? JsonArray
                val detected = buildList {
                    if (detectedArray != null) {
                        for (element in detectedArray) {
                            (element as? JsonPrimitive)?.contentOrNull?.let { add(it) }
                        }
                    }
                }

                val provenanceName = (json["provenance"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val provenance = ProbeProvenance.values()
                    .firstOrNull { it.name == provenanceName }
                    ?: ProbeProvenance.NAME_HEURISTIC

                Entry(
                    kind = (json["kind"] as? JsonPrimitive)?.contentOrNull ?: KIND_VERIFIED,
                    tracks = tracks,
                    hasLatino = (json["hasLatino"] as? JsonPrimitive)?.booleanOrNull ?: false,
                    hasCastellano = (json["hasCastellano"] as? JsonPrimitive)?.booleanOrNull ?: false,
                    detectedLanguages = detected,
                    provenance = provenance,
                    parserVersion = (json["parserVersion"] as? JsonPrimitive)?.intOrNull ?: 0,
                    savedAtMs = (json["savedAtMs"] as? JsonPrimitive)?.longOrNull ?: 0L,
                    lastUsedMs = (json["lastUsedMs"] as? JsonPrimitive)?.longOrNull ?: 0L
                )
            }.getOrNull()
        }
    }
}

package com.nuvio.tv.core.streams

import android.util.Log
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.core.debrid.DirectDebridResolveResult
import com.nuvio.tv.core.debrid.DirectDebridResolver
import com.nuvio.tv.core.diagnostics.NuvioEvents
import com.nuvio.tv.core.streams.parser.HlsPlaylistAudioParser
import com.nuvio.tv.core.streams.parser.Mp4MoovAudioParser
import com.nuvio.tv.domain.model.Stream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

private const val TAG = "StreamAudioProbeService"

sealed class StreamAudioProbeResult {
    data class Success(
        val hasLatino: Boolean,
        val hasCastellano: Boolean,
        val detectedLanguages: List<String>,
        val tracks: List<ProbeAudioTrack> = emptyList(),
        val provenance: ProbeProvenance = ProbeProvenance.MKV_EBML,
        val probedAtMs: Long? = null,
        val fromCache: Boolean = false
    ) : StreamAudioProbeResult() {
        val hasSpanish: Boolean get() = hasLatino || hasCastellano
        fun latinoPick(): LatinoTrackPick? = LatinoTrackPicker.pick(tracks)
    }

    data object Inconclusive : StreamAudioProbeResult()

    /**
     * The host asked us to back off (429/403/5xx) or we are still inside the
     * service cooldown. The caller must stop the batch instead of retrying.
     */
    data class RateLimited(
        val httpCode: Int,
        val retryAfterMs: Long?
    ) : StreamAudioProbeResult()
}

data class ProbeAudioTrack(
    val language: String,
    val languageBcp47: String,
    val name: String,
    val codec: String,
    val channels: Int? = null,
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
    val trackNumber: Int? = null
)

/**
 * Probes a remote container header (EBML / future MP4 / HLS) to verify the
 * embedded audio tracks without downloading the video payload.
 *
 * Safety rules:
 * - header-only; no [android.media.MediaExtractor] on remote URLs (it can pull
 *   the whole file on non-faststart MP4s and burn debrid quota);
 * - a single 256 KB range request per probe;
 * - a 429/403/5xx puts the whole service into cooldown so the rest of the batch
 *   stops instead of hammering the host.
 */
@Singleton
class StreamAudioProbeService @Inject constructor(
    private val directDebridResolver: DirectDebridResolver,
    @Named("addonPermissive") private val okHttpClient: OkHttpClient,
    private val audioProbeCache: AudioProbeCache
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val probeCache = ConcurrentHashMap<String, StreamAudioProbeResult>()
    private val packCache = ConcurrentHashMap<String, StreamAudioProbeResult.Success>()
    private val cooldownsUntilMs = ConcurrentHashMap<String, Long>()
    private val providerBudget = ProviderProbeBudget()
    private val inFlightMutex = Mutex()
    private val inFlightProbes = HashMap<String, Deferred<StreamAudioProbeResult>>()
    private val inconclusiveLock = Any()
    private val inconclusiveReasons = object : LinkedHashMap<String, String>(INCONCLUSIVE_LRU_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > INCONCLUSIVE_LRU_CAPACITY
    }

    fun lastInconclusiveReason(stream: Stream): String? {
        val key = AudioProbeCachePolicy.cacheKey(stream)
        return synchronized(inconclusiveLock) { inconclusiveReasons[key] }
    }

    private fun recordInconclusiveReason(cacheKey: String, reason: String?) {
        synchronized(inconclusiveLock) {
            if (reason == null) {
                inconclusiveReasons.remove(cacheKey)
            } else {
                inconclusiveReasons[cacheKey] = reason
            }
        }
    }

    suspend fun probeStreamAudio(
        stream: Stream,
        season: Int? = null,
        episode: Int? = null,
        forceRefresh: Boolean = false,
        origin: String = "unknown"
    ): StreamAudioProbeResult = withContext(Dispatchers.IO) {
        val cacheKey = AudioProbeCachePolicy.cacheKey(stream)
        val eventKey = NuvioEvents.streamKey(stream)
        // "Verify more" asks for a real check: skip cached outcomes (including
        // earlier inconclusive ones) and probe the stream again.
        if (!forceRefresh) {
            probeCache[cacheKey]?.let { cached ->
                val marked = cached.markAsFromCache()
                emitProbeVerdict(eventKey, marked, elapsedMs = 0L, fromCache = true)
                return@withContext marked
            }

            readPersistentCache(cacheKey)?.let { cached ->
                val marked = cached.markAsFromCache()
                probeCache[cacheKey] = marked
                emitProbeVerdict(eventKey, marked, elapsedMs = 0L, fromCache = true)
                return@withContext marked
            }
        }

        // Coalesce concurrent probes for the same stream (e.g. batch + focus)
        // so neither the Debrid API nor the CDN range request runs twice.
        var ownsProbe = false
        val newProbe = scope.async(start = CoroutineStart.LAZY) {
            executeProbe(stream, cacheKey, eventKey, season, episode, forceRefresh, origin)
        }
        val deferred = inFlightMutex.withLock {
            if (!forceRefresh) {
                probeCache[cacheKey]?.let { cached ->
                    return@withLock null to cached
                }
            }
            val existing = inFlightProbes[cacheKey]
            if (existing != null) {
                existing to null
            } else {
                inFlightProbes[cacheKey] = newProbe
                ownsProbe = true
                newProbe to null
            }
        }
        deferred.second?.let { cached ->
            newProbe.cancel()
            val marked = cached.markAsFromCache()
            emitProbeVerdict(eventKey, marked, elapsedMs = 0L, fromCache = true)
            return@withContext marked
        }
        val active = deferred.first ?: run {
            newProbe.cancel()
            return@withContext StreamAudioProbeResult.Inconclusive
        }
        if (!ownsProbe) newProbe.cancel()
        if (ownsProbe) active.start()

        try {
            active.await()
        } finally {
            if (ownsProbe) {
                inFlightMutex.withLock {
                    if (inFlightProbes[cacheKey] === active) {
                        inFlightProbes.remove(cacheKey)
                    }
                }
            }
        }
    }

    private fun StreamAudioProbeResult.markAsFromCache(): StreamAudioProbeResult =
        if (this is StreamAudioProbeResult.Success && !fromCache) copy(fromCache = true) else this

    private suspend fun executeProbe(
        stream: Stream,
        cacheKey: String,
        eventKey: String,
        season: Int?,
        episode: Int?,
        forceRefresh: Boolean,
        origin: String
    ): StreamAudioProbeResult {
        if (!forceRefresh) {
            probeCache[cacheKey]?.let { cached ->
                val marked = cached.markAsFromCache()
                emitProbeVerdict(eventKey, marked, elapsedMs = 0L, fromCache = true)
                return marked
            }
            readPersistentCache(cacheKey)?.let { cached ->
                val marked = cached.markAsFromCache()
                probeCache[cacheKey] = marked
                emitProbeVerdict(eventKey, marked, elapsedMs = 0L, fromCache = true)
                return marked
            }
        }

        val startedAtMs = System.currentTimeMillis()
        if (NuvioEvents.isEnabled()) {
            NuvioEvents.emit(
                "probe_start",
                "k" to eventKey,
                "provider" to probeProviderLabel(stream),
                "origin" to origin
            )
        }
        if (NativeStreamBadgeDetector.hasUncachedDebridMarker(stream)) {
            NuvioEvents.emit(
                "invariant_violation",
                "id" to "probe_uncached",
                "detail" to "k=$eventKey"
            )
        }

        val resolution = resolvePlayableUrl(stream, season, episode)
        if (resolution is UrlResolution.RateLimited) {
            emitProbeVerdict(
                eventKey,
                resolution.result,
                elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L),
                fromCache = false
            )
            return resolution.result
        }
        val playableUrl = (resolution as? UrlResolution.Resolved)?.url
        if (playableUrl.isNullOrBlank()) {
            Log.d(TAG, "Probe inconclusive ($eventKey): reason=no_playable_url")
            recordInconclusiveReason(cacheKey, "no_playable_url")
            emitProbeVerdict(
                eventKey = eventKey,
                result = StreamAudioProbeResult.Inconclusive,
                elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L),
                fromCache = false,
                reason = "no_playable_url"
            )
            return StreamAudioProbeResult.Inconclusive
        }
        val cooldownKey = resolution.cooldownKey

        remainingCooldownMs(cooldownKey)?.let { remaining ->
            val limited = StreamAudioProbeResult.RateLimited(
                httpCode = 429,
                retryAfterMs = remaining
            )
            emitProbeVerdict(
                eventKey,
                limited,
                elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L),
                fromCache = false
            )
            return limited
        }

        if (remainingCooldownMs(cooldownKey) != null) {
            NuvioEvents.emit(
                "invariant_violation",
                "id" to "probe_in_cooldown",
                "detail" to "provider=$cooldownKey"
            )
        }

        val timeoutMs = if (origin == EXPLAIN_ORIGIN) EXPLAIN_PROBE_TIMEOUT_MS else PROBE_TIMEOUT_MS
        val timedOut = ProbeOutcome(
            result = StreamAudioProbeResult.Inconclusive,
            reason = "timeout",
            detail = "ms=$timeoutMs"
        )
        val outcome = withTimeoutOrNull(timeoutMs) {
            probeUrl(playableUrl, cooldownKey, timeoutMs)
        } ?: timedOut

        val result = outcome.result
        if (result is StreamAudioProbeResult.Inconclusive) {
            Log.d(
                TAG,
                "Probe inconclusive ($eventKey): reason=${outcome.reason ?: "unknown"}" +
                    outcome.detail?.let { " ($it)" }.orEmpty()
            )
        } else {
            Log.d(TAG, "Probe result for ${stream.addonName}: ${result::class.simpleName}")
        }

        val finalOutcome = if (result !is StreamAudioProbeResult.RateLimited) {
            // A forced re-check that times out must not erase an earlier real verdict.
            val previous = probeCache[cacheKey] ?: readPersistentCache(cacheKey)
            if (result is StreamAudioProbeResult.Inconclusive && previous is StreamAudioProbeResult.Success) {
                previous
            } else {
                probeCache[cacheKey] = result
                writePersistentCache(stream, cacheKey, result)
                result
            }
        } else {
            result
        }
        val verdictReason = if (finalOutcome is StreamAudioProbeResult.Inconclusive) outcome.reason else null
        val verdictDetail = if (finalOutcome is StreamAudioProbeResult.Inconclusive) outcome.detail else null
        when (finalOutcome) {
            is StreamAudioProbeResult.Inconclusive ->
                recordInconclusiveReason(cacheKey, verdictReason ?: "unknown")
            is StreamAudioProbeResult.Success ->
                recordInconclusiveReason(cacheKey, null)
            is StreamAudioProbeResult.RateLimited -> Unit
        }
        emitProbeVerdict(
            eventKey = eventKey,
            result = finalOutcome,
            elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L),
            fromCache = false,
            reason = verdictReason,
            detail = verdictDetail
        )
        return finalOutcome
    }

    private suspend fun probeProviderLabel(stream: Stream): String {
        val directUrl = stream.getStreamUrl()
        if (!directUrl.isNullOrBlank()) {
            return stream.clientResolve?.service ?: "http"
        }
        val resolvable = stream.asTorboxCacheUnknownResolvable()
        return directDebridResolver.activeProviderIdFor(resolvable)
            ?: stream.clientResolve?.service
            ?: "debrid"
    }

    private fun emitProbeVerdict(
        eventKey: String,
        result: StreamAudioProbeResult,
        elapsedMs: Long,
        fromCache: Boolean,
        reason: String? = null,
        detail: String? = null
    ) {
        val resultName = when (result) {
            is StreamAudioProbeResult.Success -> when {
                result.hasLatino -> "latino"
                result.hasCastellano -> "castellano"
                else -> "no_latino"
            }
            StreamAudioProbeResult.Inconclusive -> "inconclusive"
            is StreamAudioProbeResult.RateLimited -> "rate_limited"
        }
        val success = result as? StreamAudioProbeResult.Success
        NuvioEvents.emit(
            "probe_verdict",
            "k" to eventKey,
            "result" to resultName,
            "provenance" to success?.provenance?.name,
            "tracks" to success?.tracks?.size,
            "latinoTrack" to success?.latinoPick()?.let { it.trackNumber ?: it.ordinal },
            "reason" to reason,
            "detail" to detail,
            "ms" to elapsedMs,
            "fromCache" to fromCache
        )
    }

    /** Stored verdict only: never touches the network or the debrid API. */
    suspend fun cachedProbeResult(stream: Stream): StreamAudioProbeResult? = withContext(Dispatchers.IO) {
        val cacheKey = AudioProbeCachePolicy.cacheKey(stream)
        probeCache[cacheKey] ?: readPersistentCache(cacheKey)?.also { probeCache[cacheKey] = it }
    }

    /** Pack-level inherited verdict for episodes (same infoHash, different fileIdx/size). Never touches network. */
    suspend fun inheritedPackResult(stream: Stream, season: Int?): StreamAudioProbeResult.Success? =
        withContext(Dispatchers.IO) {
            if (season == null) return@withContext null
            val infoHash = stream.getEffectiveInfoHash()?.lowercase()?.takeIf { it.isNotBlank() }
                ?: return@withContext null
            if (cachedProbeResult(stream) != null) return@withContext null
            packCache[infoHash] ?: runCatching {
                audioProbeCache.getPack(infoHash)
            }.getOrNull()?.let { stored ->
                val marked = if (stored.fromCache) stored else stored.copy(fromCache = true)
                packCache[infoHash] = marked
                marked
            }
        }

    private suspend fun readPersistentCache(cacheKey: String): StreamAudioProbeResult? =
        try {
            audioProbeCache.get(cacheKey)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Probe cache read failed: ${error.message}")
            null
        }

    private suspend fun writePersistentCache(
        stream: Stream,
        cacheKey: String,
        result: StreamAudioProbeResult
    ) {
        try {
            audioProbeCache.put(cacheKey, result)
            if (result is StreamAudioProbeResult.Success) {
                stream.getEffectiveInfoHash()?.lowercase()?.takeIf { it.isNotBlank() }?.let { infoHash ->
                    packCache[infoHash] = result.copy(fromCache = true)
                    audioProbeCache.putPack(infoHash, result)
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Probe cache write failed: ${error.message}")
        }
    }

    private fun remainingCooldownMs(providerKey: String): Long? {
        val until = cooldownsUntilMs[providerKey] ?: return null
        val remaining = until - System.currentTimeMillis()
        if (remaining <= 0L) {
            cooldownsUntilMs.remove(providerKey, until)
            return null
        }
        return remaining
    }

    private fun recordCooldown(providerKey: String, durationMs: Long, httpCode: Int = 429) {
        if (durationMs <= 0L) return
        val newUntil = System.currentTimeMillis() + durationMs
        cooldownsUntilMs.merge(providerKey, newUntil) { old, incoming -> maxOf(old, incoming) }
        NuvioEvents.emit(
            "cooldown_start",
            "provider" to providerKey,
            "ms" to durationMs,
            "http" to httpCode
        )
    }

    private data class ProbeOutcome(
        val result: StreamAudioProbeResult,
        val reason: String? = null,
        val detail: String? = null
    )

    private fun probeUrl(url: String, cooldownKey: String, timeoutMs: Long = PROBE_TIMEOUT_MS): ProbeOutcome {
        val head = fetchBytes(
            url = url,
            range = "bytes=0-${HEADER_RANGE_BYTES - 1}",
            cooldownKey = cooldownKey,
            timeoutMs = timeoutMs,
            maxBytes = HEADER_RANGE_BYTES
        )
        head.rateLimited?.let { return ProbeOutcome(it) }
        val headerBytes = head.bytes ?: return ProbeOutcome(
            result = StreamAudioProbeResult.Inconclusive,
            reason = head.failureReason ?: "fetch_error",
            detail = head.failureDetail
        )
        if (headerBytes.isEmpty()) {
            return ProbeOutcome(
                result = StreamAudioProbeResult.Inconclusive,
                reason = "not_media",
                detail = "ct=${head.contentType ?: "unknown"} hex=empty"
            )
        }

        // 1. HLS master playlist (plain text)
        val headText = String(
            headerBytes,
            0,
            minOf(headerBytes.size, 64),
            Charsets.UTF_8
        )
        if (HlsPlaylistAudioParser.isPlaylist(headText)) {
            val tracks = runCatching {
                HlsPlaylistAudioParser.parse(String(headerBytes, Charsets.UTF_8))
            }.getOrElse {
                return ProbeOutcome(StreamAudioProbeResult.Inconclusive, reason = "parse_error")
            }
            if (tracks.isEmpty()) {
                return ProbeOutcome(StreamAudioProbeResult.Inconclusive, reason = "hls_no_audio")
            }
            val evaluated = evaluateAudioTracks(tracks, ProbeProvenance.HLS_PLAYLIST)
            return if (evaluated is StreamAudioProbeResult.Inconclusive) {
                ProbeOutcome(evaluated, reason = "hls_no_audio")
            } else {
                ProbeOutcome(evaluated)
            }
        }

        // 2. Matroska / WebM (EBML)
        if (isEbmlHeader(headerBytes)) {
            var tracks = runCatching { parseMkvAudioTracks(headerBytes) }.getOrElse {
                return ProbeOutcome(StreamAudioProbeResult.Inconclusive, reason = "parse_error")
            }
            if (tracks.isEmpty()) {
                val tracksOffset = runCatching { findSeekHeadTracksOffset(headerBytes) }.getOrElse {
                    return ProbeOutcome(StreamAudioProbeResult.Inconclusive, reason = "parse_error")
                }
                if (tracksOffset != null && tracksOffset in 1L..MAX_SEEKHEAD_OFFSET_BYTES) {
                    val seekFetch = fetchBytes(
                        url = url,
                        range = "bytes=$tracksOffset-${tracksOffset + SEEKHEAD_RANGE_BYTES - 1}",
                        cooldownKey = cooldownKey,
                        timeoutMs = timeoutMs,
                        maxBytes = SEEKHEAD_RANGE_BYTES
                    )
                    seekFetch.rateLimited?.let { return ProbeOutcome(it) }
                    val seekBytes = seekFetch.bytes ?: return ProbeOutcome(
                        result = StreamAudioProbeResult.Inconclusive,
                        reason = seekFetch.failureReason ?: "mkv_no_tracks_in_header",
                        detail = seekFetch.failureDetail
                    )
                    tracks = runCatching { parseMkvAudioTracks(seekBytes) }.getOrElse {
                        return ProbeOutcome(StreamAudioProbeResult.Inconclusive, reason = "parse_error")
                    }
                }
            }
            if (tracks.isNotEmpty()) {
                Log.d(TAG, "Parsed ${tracks.size} audio tracks from MKV header")
                val evaluated = evaluateAudioTracks(tracks, ProbeProvenance.MKV_EBML)
                return if (evaluated is StreamAudioProbeResult.Inconclusive) {
                    ProbeOutcome(evaluated, reason = "mkv_no_tracks_in_header")
                } else {
                    ProbeOutcome(evaluated)
                }
            }
            return ProbeOutcome(StreamAudioProbeResult.Inconclusive, reason = "mkv_no_tracks_in_header")
        }

        // 3. MP4 / MOV: moov is either in the head (faststart) or at the tail.
        if (isMp4Header(headerBytes)) {
            var tracks = runCatching { Mp4MoovAudioParser.parse(headerBytes) }.getOrElse {
                return ProbeOutcome(StreamAudioProbeResult.Inconclusive, reason = "parse_error")
            }
            if (tracks.isEmpty() && headerBytes.size.toLong() >= HEADER_RANGE_BYTES) {
                val tail = fetchBytes(
                    url = url,
                    range = "bytes=-$HEADER_RANGE_BYTES",
                    cooldownKey = cooldownKey,
                    timeoutMs = timeoutMs,
                    maxBytes = HEADER_RANGE_BYTES
                )
                tail.rateLimited?.let { return ProbeOutcome(it) }
                val tailBytes = tail.bytes ?: return ProbeOutcome(
                    result = StreamAudioProbeResult.Inconclusive,
                    reason = tail.failureReason ?: "mp4_no_moov",
                    detail = tail.failureDetail
                )
                tracks = runCatching { Mp4MoovAudioParser.parse(tailBytes) }.getOrElse {
                    return ProbeOutcome(StreamAudioProbeResult.Inconclusive, reason = "parse_error")
                }
            }
            if (tracks.isNotEmpty()) {
                val evaluated = evaluateAudioTracks(tracks, ProbeProvenance.MP4_MOOV)
                return if (evaluated is StreamAudioProbeResult.Inconclusive) {
                    ProbeOutcome(evaluated, reason = "mp4_no_moov")
                } else {
                    ProbeOutcome(evaluated)
                }
            }
            return ProbeOutcome(StreamAudioProbeResult.Inconclusive, reason = "mp4_no_moov")
        }

        return ProbeOutcome(
            result = StreamAudioProbeResult.Inconclusive,
            reason = "not_media",
            detail = "ct=${head.contentType ?: "unknown"} hex=${firstBytesHex(headerBytes, 4)}"
        )
    }

    private fun firstBytesHex(bytes: ByteArray, limit: Int): String =
        bytes.take(limit).joinToString("") { "%02x".format(it) }

    internal fun findSeekHeadTracksOffset(buffer: ByteArray): Long? {
        val segmentDataStart = findSegmentDataStart(buffer) ?: return null
        val seekHeadId = byteArrayOf(0x11, 0x4D, 0x9B.toByte(), 0x74)
        var searchFrom = segmentDataStart.toInt()
        while (searchFrom < buffer.size - 6) {
            val found = indexOf(buffer, seekHeadId, searchFrom)
            if (found < 0) break
            val (headSize, headSizeLen) = readVint(buffer, found + 4) ?: return null
            val contentStart = found + 4 + headSizeLen
            val contentEnd = minOf(buffer.size.toLong(), contentStart.toLong() + headSize).toInt()
            var pos = contentStart
            while (pos < contentEnd) {
                val (elId, idLen) = readElementId(buffer, pos) ?: break
                val (elSize, sizeLen) = readVint(buffer, pos + idLen) ?: break
                val seekStart = pos + idLen + sizeLen
                val seekEnd = minOf(contentEnd.toLong(), seekStart.toLong() + elSize).toInt()
                if (elId == 0x4DBB) {
                    var subPos = seekStart
                    var isTracks = false
                    var seekPosition: Long? = null
                    while (subPos < seekEnd) {
                        val (subId, subIdLen) = readElementId(buffer, subPos) ?: break
                        val (subSize, subSizeLen) = readVint(buffer, subPos + subIdLen) ?: break
                        val subData = subPos + subIdLen + subSizeLen
                        if (subData > seekEnd) break
                        val subLen = minOf(subSize.toInt(), seekEnd - subData)
                        if (subLen < 0) break
                        when (subId) {
                            0x53AB -> {
                                isTracks = subLen == 4 &&
                                    buffer[subData] == 0x16.toByte() &&
                                    buffer[subData + 1] == 0x54.toByte() &&
                                    buffer[subData + 2] == 0xAE.toByte() &&
                                    buffer[subData + 3] == 0x6B.toByte()
                            }
                            0x53AC -> {
                                if (subLen in 1..8) {
                                    var value = 0L
                                    var overflow = false
                                    for (i in 0 until subLen) {
                                        if (i == 0 && subLen == 8 && (buffer[subData].toInt() and 0x80) != 0) {
                                            overflow = true
                                            break
                                        }
                                        value = (value shl 8) or (buffer[subData + i].toInt() and 0xFF).toLong()
                                    }
                                    if (!overflow) seekPosition = value
                                }
                            }
                        }
                        val nextSub = subData.toLong() + subSize
                        if (nextSub <= subPos || nextSub > seekEnd) break
                        subPos = nextSub.toInt()
                    }
                    if (isTracks && seekPosition != null) {
                        return segmentDataStart + seekPosition
                    }
                }
                if (seekEnd <= pos) break
                pos = seekEnd
            }
            searchFrom = contentStart + 1
        }
        return null
    }

    private fun findSegmentDataStart(buffer: ByteArray): Long? {
        val segmentId = byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67)
        val firstId = readElementId(buffer, 0)
        var startFrom = 0
        if (firstId != null && firstId.first == 0x1A45DFA3) {
            val headerSize = readVint(buffer, firstId.second)
            if (headerSize != null) {
                val afterEbml = firstId.second.toLong() + headerSize.second.toLong() + headerSize.first
                if (afterEbml in 4L until buffer.size.toLong()) {
                    startFrom = afterEbml.toInt()
                }
            }
        }
        val segPos = indexOf(buffer, segmentId, startFrom)
            .takeIf { it >= 0 }
            ?: indexOf(buffer, segmentId, 0)
        if (segPos < 0) return null
        val (_, segSizeLen) = readVint(buffer, segPos + 4) ?: return null
        val dataStart = segPos.toLong() + 4L + segSizeLen.toLong()
        return dataStart.takeIf { it <= buffer.size.toLong() }
    }

    private fun isMp4Header(bytes: ByteArray): Boolean =
        bytes.size >= 8 &&
            bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()

    private fun isEbmlHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x1A.toByte() &&
            bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() &&
            bytes[3] == 0xA3.toByte()

    private data class HeaderFetch(
        val bytes: ByteArray?,
        val rateLimited: StreamAudioProbeResult.RateLimited? = null,
        val failureReason: String? = null,
        val failureDetail: String? = null,
        val contentType: String? = null
    )

    private fun fetchBytes(
        url: String,
        range: String,
        cooldownKey: String,
        timeoutMs: Long = PROBE_TIMEOUT_MS,
        maxBytes: Long = HEADER_RANGE_BYTES
    ): HeaderFetch {
        // Derive a client with a hard call timeout so a stalled CDN cannot keep
        // an IO thread (and a debrid range request) alive past the probe budget.
        // newBuilder() shares the dispatcher and connection pool with the
        // injected client, so this is cheap.
        val probeClient = okHttpClient.newBuilder()
            .callTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
        return runCatching {
            val request = Request.Builder()
                .url(url)
                .header("Range", range)
                .build()
            probeClient.newCall(request).execute().use { response ->
                val contentType = response.header("Content-Type")
                if (!response.isSuccessful) {
                    val outcome = ProbeHttpPolicy.classify(response.code)
                    if (ProbeHttpPolicy.stopsBatch(outcome)) {
                        val cooldown = ProbeHttpPolicy.cooldownMs(
                            outcome = outcome,
                            retryAfterHeader = response.header("Retry-After")
                        )
                        recordCooldown(cooldownKey, cooldown, response.code)
                        Log.w(TAG, "Probe stopped ($cooldownKey): HTTP ${response.code}, cooldown ${cooldown}ms")
                        return HeaderFetch(
                            bytes = null,
                            rateLimited = StreamAudioProbeResult.RateLimited(
                                httpCode = response.code,
                                retryAfterMs = cooldown
                            ),
                            failureReason = "http_${response.code}",
                            contentType = contentType
                        )
                    }
                    return HeaderFetch(
                        bytes = null,
                        failureReason = "http_${response.code}",
                        failureDetail = contentType?.let { "ct=$it" },
                        contentType = contentType
                    )
                }

                val source = response.body.source()
                val buffer = Buffer()
                var totalRead = 0L
                while (totalRead < maxBytes && !source.exhausted()) {
                    val read = source.read(buffer, maxBytes - totalRead)
                    if (read == -1L) break
                    totalRead += read
                }
                HeaderFetch(
                    bytes = buffer.readByteArray(),
                    contentType = contentType
                )
            }
        }.getOrElse { error ->
            val reason = if (error is java.net.SocketTimeoutException || error is java.io.InterruptedIOException) {
                "timeout"
            } else {
                "fetch_error"
            }
            Log.d(TAG, "Header fetch failed ($reason): ${error::class.simpleName}")
            HeaderFetch(
                bytes = null,
                failureReason = reason,
                failureDetail = error::class.simpleName
            )
        }
    }

    fun parseMkvAudioTracks(buffer: ByteArray): List<ProbeAudioTrack> {
        val tracks = mutableListOf<ProbeAudioTrack>()
        val tracksId = byteArrayOf(0x16.toByte(), 0x54.toByte(), 0xAE.toByte(), 0x6B.toByte())
        var idx = 0
        var tracksPos = -1
        while (idx < buffer.size - 4) {
            val found = indexOf(buffer, tracksId, idx)
            if (found == -1) break
            // Skip SeekHead SeekID (0x53 0xAB 0x84 0x16 0x54 0xAE 0x6B)
            if (found >= 3 && buffer[found - 3] == 0x53.toByte() && buffer[found - 2] == 0xAB.toByte()) {
                idx = found + 4
                continue
            }
            tracksPos = found
            break
        }
        if (tracksPos == -1) return emptyList()

        val (size, vlen) = readVint(buffer, tracksPos + 4) ?: return emptyList()
        val end = minOf(buffer.size.toLong(), tracksPos.toLong() + 4 + vlen + size).toInt()
        var pos = tracksPos + 4 + vlen

        while (pos < end) {
            val (elId, idLen) = readElementId(buffer, pos) ?: break
            val (elSize, sizeLen) = readVint(buffer, pos + idLen) ?: break
            val contentPos = pos + idLen + sizeLen
            val elEnd = minOf(buffer.size.toLong(), contentPos.toLong() + elSize).toInt()

            if (elId == 0xAE) { // TrackEntry
                var tPos = contentPos
                var tType = 0
                var trackNumber: Int? = null
                var lang = ""
                var bcp = ""
                var name = ""
                var codec = ""
                var channels: Int? = null
                var isDefault = false
                var isForced = false

                while (tPos < elEnd) {
                    val (subId, subIdLen) = readElementId(buffer, tPos) ?: break
                    val (subSize, subSizeLen) = readVint(buffer, tPos + subIdLen) ?: break
                    val subContent = tPos + subIdLen + subSizeLen
                    if (subContent > buffer.size) break
                    val subLen = minOf(subSize.toInt(), buffer.size - subContent)
                    if (subLen < 0) break

                    when (subId) {
                        0xD7 -> { // TrackNumber
                            var v = 0
                            for (i in 0 until subLen) {
                                v = (v shl 8) or (buffer[subContent + i].toInt() and 0xFF)
                            }
                            trackNumber = v.takeIf { it > 0 }
                        }
                        0x83 -> { // TrackType
                            var v = 0
                            for (i in 0 until subLen) {
                                v = (v shl 8) or (buffer[subContent + i].toInt() and 0xFF)
                            }
                            tType = v
                        }
                        0x22B59C -> { // Language
                            lang = String(buffer, subContent, subLen, Charsets.ISO_8859_1)
                        }
                        0x22B59D -> { // LanguageBCP47
                            bcp = String(buffer, subContent, subLen, Charsets.UTF_8)
                        }
                        0x536E -> { // Name
                            name = String(buffer, subContent, subLen, Charsets.UTF_8)
                        }
                        0x86 -> { // CodecID
                            codec = String(buffer, subContent, subLen, Charsets.US_ASCII)
                        }
                        0x9F -> { // Channels
                            var v = 0
                            for (i in 0 until subLen) {
                                v = (v shl 8) or (buffer[subContent + i].toInt() and 0xFF)
                            }
                            channels = v.takeIf { it > 0 }
                        }
                        // FlagDefault (0x88) and FlagForced (0x55AA) are uint elements
                        0x88 -> {
                            isDefault = subLen > 0 && buffer[subContent] != 0.toByte()
                        }
                        0x55AA -> {
                            isForced = subLen > 0 && buffer[subContent] != 0.toByte()
                        }
                    }
                    val nextTPos = subContent.toLong() + subSize
                    if (nextTPos <= tPos || nextTPos > elEnd) break
                    tPos = nextTPos.toInt()
                }

                if (tType == 2) { // Audio track
                    tracks.add(
                        ProbeAudioTrack(
                            language = lang.trim(),
                            languageBcp47 = bcp.trim(),
                            name = name.trim(),
                            codec = codec.trim(),
                            channels = channels,
                            isDefault = isDefault,
                            isForced = isForced,
                            trackNumber = trackNumber
                        )
                    )
                }
            }
            if (elEnd <= pos) break
            pos = elEnd
        }
        return tracks
    }

    internal fun evaluateAudioTracks(
        tracks: List<ProbeAudioTrack>,
        provenance: ProbeProvenance = ProbeProvenance.MKV_EBML
    ): StreamAudioProbeResult {
        if (tracks.isEmpty()) return StreamAudioProbeResult.Inconclusive

        var hasLatino = false
        var hasCastellano = false
        var spanishTracks = 0
        val detected = mutableListOf<String>()

        for (track in tracks) {
            val bcp = track.languageBcp47.lowercase()
            val lang = track.language.lowercase()

            val displayCode = bcp.ifBlank { lang }.ifBlank { "und" }
            if (displayCode != "und") {
                detected.add(displayCode)
            }

            when (SpanishAudioRegionClassifier.classify(track.language, track.languageBcp47, track.name)) {
                SpanishAudioRegion.LATINO -> {
                    hasLatino = true
                    spanishTracks++
                }
                SpanishAudioRegion.CASTELLANO, SpanishAudioRegion.SPANISH -> {
                    hasCastellano = true
                    spanishTracks++
                }
                SpanishAudioRegion.OTHER -> Unit
            }
        }

        // Two Spanish audio tracks in one file: one of them is almost always the
        // Latino dub, even when neither the track nor the file name says so.
        if (spanishTracks >= 2) hasLatino = true

        val distinctDetected = detected.distinct()
        if (distinctDetected.isEmpty() && !hasCastellano && !hasLatino) {
            return StreamAudioProbeResult.Inconclusive
        }

        return StreamAudioProbeResult.Success(
            hasLatino = hasLatino,
            hasCastellano = hasCastellano,
            detectedLanguages = distinctDetected,
            tracks = tracks,
            provenance = provenance,
            probedAtMs = System.currentTimeMillis(),
            fromCache = false
        )
    }

    private fun readElementId(buffer: ByteArray, offset: Int): Pair<Int, Int>? {
        if (offset >= buffer.size) return null
        val b0 = buffer[offset].toInt() and 0xFF
        var mask = 0x80
        var vlen = 1
        while ((b0 and mask) == 0 && vlen <= 4) {
            mask = mask shr 1
            vlen++
        }
        if (vlen > 4 || offset + vlen > buffer.size) return null
        var id = 0
        for (i in 0 until vlen) {
            id = (id shl 8) or (buffer[offset + i].toInt() and 0xFF)
        }
        return Pair(id, vlen)
    }

    private fun readVint(buffer: ByteArray, offset: Int): Pair<Long, Int>? {
        if (offset >= buffer.size) return null
        val b0 = buffer[offset].toInt() and 0xFF
        var mask = 0x80
        var vlen = 1
        while ((b0 and mask) == 0 && vlen <= 8) {
            mask = mask shr 1
            vlen++
        }
        if (vlen > 8 || offset + vlen > buffer.size) return null
        var value = (b0 and (mask - 1)).toLong()
        for (i in 1 until vlen) {
            value = (value shl 8) or ((buffer[offset + i].toInt() and 0xFF).toLong())
        }
        return Pair(value, vlen)
    }

    private fun indexOf(source: ByteArray, target: ByteArray, fromIndex: Int): Int {
        if (target.isEmpty() || fromIndex >= source.size) return -1
        outer@ for (i in fromIndex..(source.size - target.size)) {
            for (j in target.indices) {
                if (source[i + j] != target[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private sealed interface UrlResolution {
        val cooldownKey: String
        data class Resolved(val url: String, override val cooldownKey: String) : UrlResolution
        data class RateLimited(
            val result: StreamAudioProbeResult.RateLimited,
            override val cooldownKey: String
        ) : UrlResolution
        data object Missing : UrlResolution {
            override val cooldownKey: String = ""
        }
    }

    private suspend fun resolvePlayableUrl(
        stream: Stream,
        season: Int?,
        episode: Int?
    ): UrlResolution {
        val directUrl = stream.getStreamUrl()
        if (!directUrl.isNullOrBlank()) {
            val hostKey = hostCooldownKey(directUrl)
            remainingCooldownMs(hostKey)?.let { remaining ->
                return UrlResolution.RateLimited(
                    StreamAudioProbeResult.RateLimited(429, remaining),
                    hostKey
                )
            }
            providerBudget.tryAcquire(hostKey)?.let { waitMs ->
                return UrlResolution.RateLimited(
                    StreamAudioProbeResult.RateLimited(429, waitMs),
                    hostKey
                )
            }
            return UrlResolution.Resolved(directUrl, hostKey)
        }

        // The stream screen lets TorBox streams with an unknown cache state
        // through (TorBox resolves with add_only_if_cached, so nothing is
        // queued), but the resolver only accepts isCached == true. Without this
        // the probe always ended Inconclusive for those rows.
        val resolvable = stream.asTorboxCacheUnknownResolvable()
        if (!directDebridResolver.shouldResolveToPlayableStream(resolvable)) {
            Log.d(TAG, "No playable URL to probe (service=${stream.clientResolve?.service}, cached=${stream.clientResolve?.isCached})")
            return UrlResolution.Missing
        }

        val providerKey = directDebridResolver.activeProviderIdFor(resolvable) ?: "debrid"
        // Cached resolved links cost 0 debrid API calls; check host cooldown only.
        directDebridResolver.cachedPlayableStream(resolvable, season, episode)?.getStreamUrl()?.let { cachedUrl ->
            return UrlResolution.Resolved(cachedUrl, hostCooldownKey(cachedUrl))
        }

        remainingCooldownMs(providerKey)?.let { remaining ->
            return UrlResolution.RateLimited(
                StreamAudioProbeResult.RateLimited(429, remaining),
                providerKey
            )
        }
        providerBudget.tryAcquire(providerKey)?.let { waitMs ->
            Log.d(TAG, "Probe budget reached for $providerKey (retry in ${waitMs}ms)")
            return UrlResolution.RateLimited(
                StreamAudioProbeResult.RateLimited(429, waitMs),
                providerKey
            )
        }

        return when (val resolveResult = directDebridResolver.resolve(resolvable, season, episode)) {
            is DirectDebridResolveResult.Success -> UrlResolution.Resolved(resolveResult.url, providerKey)
            is DirectDebridResolveResult.RateLimited -> {
                val cooldown = resolveResult.retryAfterMs
                    ?: ProbeHttpPolicy.defaultCooldownMs(ProbeHttpPolicy.classify(resolveResult.httpCode))
                recordCooldown(resolveResult.providerId, cooldown, resolveResult.httpCode)
                Log.w(TAG, "Debrid API stopped (${resolveResult.providerId}): HTTP ${resolveResult.httpCode}, cooldown ${cooldown}ms")
                UrlResolution.RateLimited(
                    StreamAudioProbeResult.RateLimited(resolveResult.httpCode, cooldown),
                    resolveResult.providerId
                )
            }
            else -> {
                Log.d(TAG, "Debrid resolve for probe failed: $resolveResult")
                UrlResolution.Missing
            }
        }
    }

    private fun hostCooldownKey(url: String): String {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty()
        return if (host.isNotBlank()) "http:$host" else "http:unknown"
    }

    private fun Stream.asTorboxCacheUnknownResolvable(): Stream {
        if (NativeStreamBadgeDetector.hasUncachedDebridMarker(this)) return this
        val resolve = clientResolve ?: return this
        if (resolve.isCached != null) return this
        if (!resolve.type.equals("debrid", ignoreCase = true)) return this
        if (!DebridProviders.TORBOX_ID.equals(resolve.service, ignoreCase = true)) return this
        return copy(clientResolve = resolve.copy(isCached = true))
    }

    private companion object {
        /** 256 KB header window. */
        const val HEADER_RANGE_BYTES = 262_144L

        /** 64 KB follow-up read when MKV SeekHead points past the initial 256 KB. */
        const val SEEKHEAD_RANGE_BYTES = 65_536L

        /** Guard against corrupt/absurd SeekPosition offsets (> 2 GiB). */
        const val MAX_SEEKHEAD_OFFSET_BYTES = 2L * 1024L * 1024L * 1024L

        /**
         * Per-probe wall clock budget for background batch/focus probes.
         */
        const val PROBE_TIMEOUT_MS = 8_000L

        /** Longer budget for explicit on-demand "Verificar ahora" probes (`origin = "explain"`). */
        const val EXPLAIN_PROBE_TIMEOUT_MS = 20_000L

        const val EXPLAIN_ORIGIN = "explain"

        const val INCONCLUSIVE_LRU_CAPACITY = 300
    }
}

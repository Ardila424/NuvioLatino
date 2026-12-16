package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.diagnostics.NuvioEvents
import com.nuvio.tv.core.streams.StreamAudioProbeResult
import com.nuvio.tv.domain.model.Stream
import java.util.concurrent.ConcurrentHashMap

data class LatinoAudioHint(
    val trackNumber: Int?,
    val ordinal: Int,
    val totalAudioTracks: Int,
    val name: String,
    val reason: String,
    val streamKey: String,
    val inherited: Boolean = false
)

/**
 * One-shot Latino audio track hints for streams about to start in the internal player.
 * Keyed by playback URL and consumed once via [take] so stale hints never leak to another stream.
 */
internal object LatinoAudioHints {

    private const val MAX_PENDING_HINTS = 16
    private val hintsByUrl = ConcurrentHashMap<String, LatinoAudioHint>()

    fun put(url: String?, hint: LatinoAudioHint) {
        val cleanUrl = url?.takeIf { it.isNotBlank() } ?: return
        if (hintsByUrl.size >= MAX_PENDING_HINTS) {
            hintsByUrl.clear()
        }
        hintsByUrl[cleanUrl] = hint
    }

    fun take(url: String?): LatinoAudioHint? {
        val cleanUrl = url?.takeIf { it.isNotBlank() } ?: return null
        return hintsByUrl.remove(cleanUrl)
    }

    fun fromProbeResult(
        stream: Stream,
        result: StreamAudioProbeResult,
        inherited: Boolean = false
    ): LatinoAudioHint? {
        val success = result as? StreamAudioProbeResult.Success ?: return null
        val pick = success.latinoPick() ?: return null
        return LatinoAudioHint(
            trackNumber = pick.trackNumber,
            ordinal = pick.ordinal,
            totalAudioTracks = pick.totalAudioTracks,
            name = pick.name,
            reason = pick.reason.name,
            streamKey = NuvioEvents.streamKey(stream),
            inherited = inherited
        )
    }

    internal fun clearForTest() {
        hintsByUrl.clear()
    }
}

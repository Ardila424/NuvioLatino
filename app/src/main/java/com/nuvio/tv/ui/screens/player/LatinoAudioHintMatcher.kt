package com.nuvio.tv.ui.screens.player

data class AudioTrackRef(
    val index: Int,
    val trackId: String?,
    val srcId: Int?
)

object LatinoAudioHintMatcher {

    fun match(tracks: List<AudioTrackRef>, hint: LatinoAudioHint): Int? {
        if (tracks.isEmpty()) return null
        val targetTrackNumber = hint.trackNumber
        if (targetTrackNumber != null) {
            // mpv exposes its own per-type ids (1..n) in trackId, so when the engine reports
            // srcId (container track number) only srcId may be compared. Exo puts the
            // Matroska TrackNumber in Format.id (= trackId) and has no srcId.
            val engineHasSrcId = tracks.any { it.srcId != null }
            tracks.firstOrNull { ref ->
                if (engineHasSrcId) ref.srcId == targetTrackNumber
                else ref.trackId?.toIntOrNull() == targetTrackNumber
            }?.let { return it.index }
        }
        // Only fall back to header ordinal when no audio track was dropped by the engine.
        if (tracks.size == hint.totalAudioTracks && hint.ordinal in tracks.indices) {
            return tracks[hint.ordinal].index
        }
        return null
    }
}

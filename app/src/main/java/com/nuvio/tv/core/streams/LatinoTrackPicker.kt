package com.nuvio.tv.core.streams

enum class Reason {
    CLASSIFIED,
    BY_ELIMINATION
}

data class LatinoTrackPick(
    val trackNumber: Int?,
    val ordinal: Int,
    val totalAudioTracks: Int,
    val name: String,
    val language: String,
    val channels: Int?,
    val reason: Reason
)

object LatinoTrackPicker {

    private data class ClassifiedTrack(
        val ordinal: Int,
        val track: ProbeAudioTrack,
        val region: SpanishAudioRegion
    )

    fun pick(tracks: List<ProbeAudioTrack>): LatinoTrackPick? {
        if (tracks.isEmpty()) return null
        val classified = tracks.mapIndexed { index, track ->
            ClassifiedTrack(
                ordinal = index,
                track = track,
                region = SpanishAudioRegionClassifier.classify(
                    language = track.language,
                    languageBcp47 = track.languageBcp47,
                    name = track.name
                )
            )
        }

        val comparator = compareByDescending<ClassifiedTrack> { it.track.channels ?: 0 }
            .thenByDescending { it.track.isDefault }
            .thenBy { it.ordinal }

        val latinoTracks = classified.filter { it.region == SpanishAudioRegion.LATINO }
        if (latinoTracks.isNotEmpty()) {
            val chosen = latinoTracks.sortedWith(comparator).first()
            return chosen.toPick(tracks.size, Reason.CLASSIFIED)
        }

        val spanishTracks = classified.filter { it.region != SpanishAudioRegion.OTHER }
        val castellanoTracks = spanishTracks.filter { it.region == SpanishAudioRegion.CASTELLANO }
        if (spanishTracks.size >= 2 && castellanoTracks.size == 1) {
            val nonCastellano = spanishTracks.filter { it.region != SpanishAudioRegion.CASTELLANO }
            if (nonCastellano.isNotEmpty()) {
                val chosen = nonCastellano.sortedWith(comparator).first()
                return chosen.toPick(tracks.size, Reason.BY_ELIMINATION)
            }
        }

        return null
    }

    private fun ClassifiedTrack.toPick(totalAudioTracks: Int, reason: Reason): LatinoTrackPick =
        LatinoTrackPick(
            trackNumber = track.trackNumber,
            ordinal = ordinal,
            totalAudioTracks = totalAudioTracks,
            name = track.name,
            language = track.languageBcp47.ifBlank { track.language },
            channels = track.channels,
            reason = reason
        )
}

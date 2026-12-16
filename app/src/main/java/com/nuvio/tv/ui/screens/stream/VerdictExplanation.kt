package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.core.streams.LatinoTrackPick
import com.nuvio.tv.core.streams.NativeStreamBadgeDetector
import com.nuvio.tv.core.streams.ProbeAudioTrack
import com.nuvio.tv.core.streams.ProbeProvenance
import com.nuvio.tv.core.streams.SpanishAudioRegionClassifier
import com.nuvio.tv.core.streams.StreamAudioProbeResult
import com.nuvio.tv.domain.model.Stream

enum class VerdictLevel {
    PROBED,
    INHERITED_PACK,
    BY_NAME,
    NONE
}

data class VerdictExplanation(
    val level: VerdictLevel,
    val provenance: ProbeProvenance?,
    val probedAtMs: Long?,
    val provider: String?,
    val trackLines: List<String>,
    val latinoPick: LatinoTrackPick?,
    val nameMarker: String?
)

object VerdictExplainer {

    fun explain(
        stream: Stream,
        cached: StreamAudioProbeResult?,
        inherited: StreamAudioProbeResult.Success? = null,
        latinTitles: List<String> = emptyList()
    ): VerdictExplanation {
        val provider = stream.clientResolve?.service
        val marker = NativeStreamBadgeDetector.findExplicitLatinoMarker(stream)

        if (cached is StreamAudioProbeResult.Success) {
            val pick = cached.latinoPick()
            return VerdictExplanation(
                level = VerdictLevel.PROBED,
                provenance = cached.provenance,
                probedAtMs = cached.probedAtMs,
                provider = provider,
                trackLines = formatTrackLines(cached.tracks, pick),
                latinoPick = pick,
                nameMarker = marker
            )
        }

        if (inherited != null) {
            val pick = inherited.latinoPick()
            return VerdictExplanation(
                level = VerdictLevel.INHERITED_PACK,
                provenance = inherited.provenance,
                probedAtMs = inherited.probedAtMs,
                provider = provider,
                trackLines = formatTrackLines(inherited.tracks, pick),
                latinoPick = pick,
                nameMarker = marker
            )
        }

        val hasNameBadge = NativeStreamBadgeDetector.hasExplicitLatinoMarker(stream) ||
            stream.badges.any { it.tagStyle == "latino-name" || it.name == "🇲🇽 LATINO" } ||
            NativeStreamBadgeDetector.isLatino(stream, latinTitles)
        if (hasNameBadge) {
            return VerdictExplanation(
                level = VerdictLevel.BY_NAME,
                provenance = ProbeProvenance.NAME_HEURISTIC,
                probedAtMs = null,
                provider = provider,
                trackLines = emptyList(),
                latinoPick = null,
                nameMarker = marker ?: "Latino"
            )
        }

        return VerdictExplanation(
            level = VerdictLevel.NONE,
            provenance = null,
            probedAtMs = null,
            provider = provider,
            trackLines = emptyList(),
            latinoPick = null,
            nameMarker = null
        )
    }

    private fun formatTrackLines(
        tracks: List<ProbeAudioTrack>,
        pick: LatinoTrackPick?
    ): List<String> = tracks.mapIndexed { index, track ->
        val trackNumber = track.trackNumber ?: (index + 1)
        val lang = track.languageBcp47.ifBlank { track.language }.ifBlank { "und" }
        val title = track.name.takeIf { it.isNotBlank() }?.let { "«$it»" }
        val codecAndChannels = buildList {
            if (track.codec.isNotBlank()) add(track.codec)
            track.channels?.takeIf { it > 0 }?.let { add("${it}ch") }
        }.joinToString(" ").takeIf { it.isNotBlank() }
        val region = SpanishAudioRegionClassifier.classify(
            language = track.language,
            languageBcp47 = track.languageBcp47,
            name = track.name
        ).name
        val selectedMarker = if (pick != null && pick.ordinal == index) "▶ se reproducirá" else null

        listOfNotNull(
            "Pista $trackNumber",
            lang,
            title,
            codecAndChannels,
            region,
            selectedMarker
        ).joinToString(" · ")
    }
}

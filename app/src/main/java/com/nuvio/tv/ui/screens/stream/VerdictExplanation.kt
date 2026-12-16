package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.core.latino.ReleaseGroupLatinoStats
import com.nuvio.tv.core.streams.LatinoTrackPick
import com.nuvio.tv.core.streams.NativeStreamBadgeDetector
import com.nuvio.tv.core.streams.ProbeAudioTrack
import com.nuvio.tv.core.streams.ProbeProvenance
import com.nuvio.tv.core.streams.SpanishAudioRegion
import com.nuvio.tv.core.streams.SpanishAudioRegionClassifier
import com.nuvio.tv.core.streams.StreamAudioProbeResult
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import java.util.Locale

enum class VerdictLevel {
    PROBED,
    INHERITED_PACK,
    BY_NAME,
    NONE
}

enum class CannotProbeReason {
    UNCACHED_MARKER,
    NOT_CACHED_DEBRID
}

data class GroupStatSummary(
    val group: String,
    val latinoCount: Int,
    val totalCount: Int
)

data class VerdictExplanation(
    val level: VerdictLevel,
    val provenance: ProbeProvenance?,
    val probedAtMs: Long?,
    val provider: String?,
    val trackLines: List<String>,
    val latinoPick: LatinoTrackPick?,
    val nameMarker: String?,
    val canProbe: Boolean = true,
    val cannotProbeReason: CannotProbeReason? = null,
    val ambiguousSpanishTrackCount: Int = 0,
    val groupStat: GroupStatSummary? = null
)

object VerdictExplainer {

    fun explain(
        stream: Stream,
        cached: StreamAudioProbeResult?,
        inherited: StreamAudioProbeResult.Success? = null,
        latinTitles: List<String> = emptyList(),
        groupStats: Map<String, ReleaseGroupLatinoStats.GroupStat> = emptyMap()
    ): VerdictExplanation {
        val provider = stream.clientResolve?.service
        val marker = NativeStreamBadgeDetector.findExplicitLatinoMarker(stream)
        val (canProbe, cannotProbeReason) = probeEligibility(stream)
        val groupStat = buildGroupStat(stream, groupStats)

        if (cached is StreamAudioProbeResult.Success) {
            val pick = cached.latinoPick()
            return VerdictExplanation(
                level = VerdictLevel.PROBED,
                provenance = cached.provenance,
                probedAtMs = cached.probedAtMs,
                provider = provider,
                trackLines = formatTrackLines(cached.tracks, pick),
                latinoPick = pick,
                nameMarker = marker,
                canProbe = canProbe,
                cannotProbeReason = cannotProbeReason,
                ambiguousSpanishTrackCount = countAmbiguousSpanishTracks(cached.tracks, pick),
                groupStat = groupStat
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
                nameMarker = marker,
                canProbe = canProbe,
                cannotProbeReason = cannotProbeReason,
                ambiguousSpanishTrackCount = countAmbiguousSpanishTracks(inherited.tracks, pick),
                groupStat = groupStat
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
                nameMarker = marker ?: "Latino",
                canProbe = canProbe,
                cannotProbeReason = cannotProbeReason,
                groupStat = groupStat
            )
        }

        return VerdictExplanation(
            level = VerdictLevel.NONE,
            provenance = null,
            probedAtMs = null,
            provider = provider,
            trackLines = emptyList(),
            latinoPick = null,
            nameMarker = null,
            canProbe = canProbe,
            cannotProbeReason = cannotProbeReason,
            groupStat = groupStat
        )
    }

    internal fun probeEligibility(stream: Stream): Pair<Boolean, CannotProbeReason?> {
        // Explicit "not cached" flags from the addon/debrid first, then textual markers like [TB⬇].
        if (stream.clientResolve?.isCached == false ||
            stream.debridCacheStatus?.state == StreamDebridCacheState.NOT_CACHED
        ) {
            return false to CannotProbeReason.NOT_CACHED_DEBRID
        }
        if (NativeStreamBadgeDetector.hasUncachedDebridMarker(stream)) {
            return false to CannotProbeReason.UNCACHED_MARKER
        }
        val resolve = stream.clientResolve ?: return true to null
        if (!resolve.type.equals("debrid", ignoreCase = true)) return true to null
        val isCached = resolve.isCached == true ||
            stream.debridCacheStatus?.state == StreamDebridCacheState.CACHED
        return if (isCached) true to null else false to CannotProbeReason.NOT_CACHED_DEBRID
    }

    private fun countAmbiguousSpanishTracks(
        tracks: List<ProbeAudioTrack>,
        pick: LatinoTrackPick?
    ): Int {
        if (pick != null) return 0
        val genericCount = tracks.count { track ->
            SpanishAudioRegionClassifier.classify(
                language = track.language,
                languageBcp47 = track.languageBcp47,
                name = track.name
            ) == SpanishAudioRegion.SPANISH
        }
        return if (genericCount >= 2) genericCount else 0
    }

    private fun buildGroupStat(
        stream: Stream,
        groupStats: Map<String, ReleaseGroupLatinoStats.GroupStat>
    ): GroupStatSummary? {
        val group = ReleaseGroupLatinoStats.groupOf(stream) ?: return null
        val stat = groupStats[group] ?: return null
        val total = stat.latino + stat.noLatino
        if (total <= 0) return null
        return GroupStatSummary(
            group = group.uppercase(Locale.ROOT),
            latinoCount = stat.latino,
            totalCount = total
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

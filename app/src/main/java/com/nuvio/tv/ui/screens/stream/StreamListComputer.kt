package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.core.latino.LatinoStreamRanker
import com.nuvio.tv.core.latino.ReleaseGroupLatinoStats
import com.nuvio.tv.core.streams.NativeStreamBadgeDetector
import com.nuvio.tv.domain.model.Stream

internal object StreamListComputer {

    fun isSameEpisodeSource(
        stream: Stream,
        preferredReleaseGroup: String?,
        preferredInfoHash: String?
    ): Boolean {
        val targetHash = preferredInfoHash?.lowercase()?.takeIf { it.isNotBlank() }
        val streamHash = stream.getEffectiveInfoHash()?.lowercase()?.takeIf { it.isNotBlank() }
        if (targetHash != null && streamHash == targetHash) return true

        val targetGroup = preferredReleaseGroup
            ?.lowercase()
            ?.replace(" ", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return false
        return ReleaseGroupLatinoStats.groupOf(stream) == targetGroup
    }

    fun isStreamLatino(
        stream: Stream,
        latinAlternativeTitles: List<String> = emptyList()
    ): Boolean {
        if (LatinoStreamRanker.isVerifiedNoLatino(stream)) return false
        if (LatinoStreamRanker.hasVerifiedLatinoBadge(stream)) return true
        return NativeStreamBadgeDetector.isLatino(stream, latinAlternativeTitles)
    }

    fun isStreamSpanishOrLatino(
        stream: Stream,
        latinAlternativeTitles: List<String> = emptyList()
    ): Boolean {
        if (LatinoStreamRanker.hasVerifiedLatinoBadge(stream)) return true
        return isStreamLatino(stream, latinAlternativeTitles) ||
            NativeStreamBadgeDetector.isCastellano(stream)
    }

    fun filterStreamsByQuickFilter(
        allStreams: List<Stream>,
        addonFilter: String?,
        quickFilter: StreamQuickFilter,
        latinAlternativeTitles: List<String> = emptyList()
    ): List<Stream> {
        val byAddon = if (addonFilter == null) {
            allStreams
        } else {
            allStreams.filter { it.addonName == addonFilter }
        }

        return when (quickFilter) {
            StreamQuickFilter.ALL -> byAddon
            StreamQuickFilter.LATINO_VERIFIED -> byAddon.filter {
                LatinoStreamRanker.hasVerifiedLatinoBadge(it)
            }
            StreamQuickFilter.REMUX -> byAddon.filter { NativeStreamBadgeDetector.isRemux(it) }
            StreamQuickFilter.SPANISH -> byAddon.filter {
                isStreamSpanishOrLatino(it, latinAlternativeTitles)
            }
            StreamQuickFilter.UHD_4K -> byAddon.filter { NativeStreamBadgeDetector.is4K(it) }
        }
    }

    fun computeFilteredStreams(
        allStreams: List<Stream>,
        addonFilter: String?,
        quickFilter: StreamQuickFilter,
        sortMode: StreamSortMode = StreamSortMode.CALIDAD,
        latinAlternativeTitles: List<String> = emptyList(),
        preferredReleaseGroup: String? = null,
        preferredInfoHash: String? = null
    ): List<Stream> {
        val filtered = filterStreamsByQuickFilter(
            allStreams = allStreams,
            addonFilter = addonFilter,
            quickFilter = quickFilter,
            latinAlternativeTitles = latinAlternativeTitles
        )

        if (filtered.size <= 1) return filtered

        // Identity maps: Stream is a large data class, so a HashMap lookup deep-hashes every field
        // (badges, hints, clientResolve...) on each of the ~n·log n comparisons of the sort.
        val qualityKeyMap = java.util.IdentityHashMap<Stream, LatinoStreamRanker.QualitySortKey>(filtered.size)
        for (stream in filtered) {
            qualityKeyMap[stream] = LatinoStreamRanker.qualitySortKey(stream)
        }
        val attrMap = java.util.IdentityHashMap<Stream, LatinoStreamRanker.Attributes>(filtered.size)
        if (sortMode == StreamSortMode.MEJOR_CON_LATINO) {
            for (stream in filtered) {
                attrMap[stream] = LatinoStreamRanker.attributes(stream, latinAlternativeTitles)
            }
        }

        val hasSameSourcePreference = !preferredReleaseGroup.isNullOrBlank() || !preferredInfoHash.isNullOrBlank()
        val comparator: Comparator<Stream> = when (sortMode) {
            StreamSortMode.MEJOR_CON_LATINO -> if (hasSameSourcePreference) {
                compareByDescending<Stream> {
                    (attrMap[it]?.latinoScore ?: 0) / 1_000
                }.thenByDescending {
                    qualityKeyMap[it]
                }.thenByDescending {
                    if (isSameEpisodeSource(it, preferredReleaseGroup, preferredInfoHash)) 1 else 0
                }
            } else {
                compareByDescending<Stream> {
                    (attrMap[it]?.latinoScore ?: 0) / 1_000
                }.thenByDescending {
                    qualityKeyMap[it]
                }
            }

            StreamSortMode.CALIDAD -> if (hasSameSourcePreference) {
                compareByDescending<Stream> {
                    qualityKeyMap[it]
                }.thenByDescending {
                    if (isSameEpisodeSource(it, preferredReleaseGroup, preferredInfoHash)) 1 else 0
                }
            } else {
                compareByDescending<Stream> {
                    qualityKeyMap[it]
                }
            }

            StreamSortMode.TAMANO -> compareByDescending<Stream> {
                qualityKeyMap[it]?.sizeBytes ?: 0L
            }
        }

        return filtered.sortedWith(comparator)
    }

    fun computeGroupedStreams(
        allStreams: List<Stream>,
        addonFilter: String?,
        quickFilter: StreamQuickFilter,
        sortMode: StreamSortMode = StreamSortMode.CALIDAD,
        latinAlternativeTitles: List<String> = emptyList(),
        preferredReleaseGroup: String? = null,
        preferredInfoHash: String? = null,
        groupDuplicates: Boolean = true
    ): List<StreamGroup> {
        val sorted = computeFilteredStreams(
            allStreams = allStreams,
            addonFilter = addonFilter,
            quickFilter = quickFilter,
            sortMode = sortMode,
            latinAlternativeTitles = latinAlternativeTitles,
            preferredReleaseGroup = preferredReleaseGroup,
            preferredInfoHash = preferredInfoHash
        )
        return if (groupDuplicates) {
            StreamDuplicateGrouper.group(sorted)
        } else {
            sorted.map { StreamGroup(primary = it, alternates = emptyList()) }
        }
    }
}

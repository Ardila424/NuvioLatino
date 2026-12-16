package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.core.diagnostics.NuvioEvents
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.ui.components.compactBadgeLabel
import com.nuvio.tv.ui.components.displayBadges
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Pure runtime invariants for the stream selection screen. Never throws and
 * never surfaces errors to the user; violations are emitted via [NuvioEvents].
 */
object StreamScreenInvariants {

    data class Input(
        val allStreams: List<Stream>,
        val filteredForLatino: List<Stream>?,
        val latinoChipCount: Int,
        val latinoEnabled: Boolean,
        val displayBadgesByKey: Map<String, List<StreamBadge>>? = null
    )

    data class Violation(
        val id: String,
        val detail: String
    )

    fun countDisplayedLatinoCards(
        allStreams: List<Stream>,
        latinoEnabled: Boolean,
        precomputedBadgesByKey: Map<String, List<StreamBadge>>? = null
    ): Int {
        if (!latinoEnabled) return 0
        return allStreams.count { stream ->
            val badges = precomputedBadgesByKey?.get(stream.badgeMergeKey())
                ?: stream.displayBadges(showLatinoBadges = true)
            badges.any { badge ->
                compactBadgeLabel(badge) == "LATINO ✓"
            }
        }
    }

    fun check(input: Input): List<Violation> {
        val violations = mutableListOf<Violation>()

        if (input.latinoEnabled) {
            val cardsCount = countDisplayedLatinoCards(
                allStreams = input.allStreams,
                latinoEnabled = true,
                precomputedBadgesByKey = input.displayBadgesByKey
            )
            if (input.latinoChipCount != cardsCount) {
                violations += Violation(
                    id = "chip_vs_cards",
                    detail = "chip=${input.latinoChipCount} cards=$cardsCount"
                )
            }

            val filtered = input.filteredForLatino
            if (filtered != null && filtered.size != input.latinoChipCount) {
                violations += Violation(
                    id = "filter_vs_chip",
                    detail = "filtered=${filtered.size} chip=${input.latinoChipCount}"
                )
            }
        }

        for (stream in input.allStreams) {
            val hasVerified = stream.badges.any { it.name.contains("LATINO (Verificado)") }
            val hasNoLatino = stream.badges.any { it.name.contains("Sin Latino", ignoreCase = true) }
            if (hasVerified && hasNoLatino) {
                violations += Violation(
                    id = "contradictory_badges",
                    detail = "k=${NuvioEvents.streamKey(stream)}"
                )
            }
        }

        return violations
    }

    fun checkGrouping(ungroupedCount: Int, groups: List<StreamGroup>): List<Violation> {
        val totalGrouped = groups.sumOf { 1 + it.alternates.size }
        val seen = Collections.newSetFromMap(IdentityHashMap<Stream, Boolean>(totalGrouped.coerceAtLeast(4)))
        var duplicates = 0
        for (group in groups) {
            if (!seen.add(group.primary)) duplicates++
            for (alt in group.alternates) {
                if (!seen.add(alt)) duplicates++
            }
        }
        if (totalGrouped != ungroupedCount || duplicates > 0) {
            return listOf(
                Violation(
                    id = "dedup_lost_stream",
                    detail = "in=$ungroupedCount out=$totalGrouped dup=$duplicates"
                )
            )
        }
        return emptyList()
    }
}

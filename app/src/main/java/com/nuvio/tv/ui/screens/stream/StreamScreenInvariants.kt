package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.core.diagnostics.NuvioEvents
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.components.compactBadgeLabel
import com.nuvio.tv.ui.components.displayBadges

/**
 * Pure runtime invariants for the stream selection screen. Never throws and
 * never surfaces errors to the user; violations are emitted via [NuvioEvents].
 */
object StreamScreenInvariants {

    data class Input(
        val allStreams: List<Stream>,
        val filteredForLatino: List<Stream>?,
        val latinoChipCount: Int,
        val latinoEnabled: Boolean
    )

    data class Violation(
        val id: String,
        val detail: String
    )

    fun countDisplayedLatinoCards(allStreams: List<Stream>, latinoEnabled: Boolean): Int {
        if (!latinoEnabled) return 0
        return allStreams.count { stream ->
            stream.displayBadges(showLatinoBadges = true).any { badge ->
                compactBadgeLabel(badge) == "LATINO ✓"
            }
        }
    }

    fun check(input: Input): List<Violation> {
        val violations = mutableListOf<Violation>()

        if (input.latinoEnabled) {
            val cardsCount = countDisplayedLatinoCards(input.allStreams, latinoEnabled = true)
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
}

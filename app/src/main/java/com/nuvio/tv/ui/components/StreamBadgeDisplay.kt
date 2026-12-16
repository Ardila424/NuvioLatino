package com.nuvio.tv.ui.components

import com.nuvio.tv.core.latino.LatinoStreamRanker
import com.nuvio.tv.core.streams.NativeStreamBadgeDetector
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge

/**
 * Badges exactly as the card should render them: probe/imported badges first,
 * then anything the filename/description detector can add. Keeps the stream
 * list and the in-player source panel in sync.
 */
fun Stream.displayBadges(showLatinoBadges: Boolean): List<StreamBadge> {
    val native = NativeStreamBadgeDetector.detectBadges(this)
    val allBadges = if (native.isEmpty()) {
        badges
    } else {
        val merged = LinkedHashMap<String, StreamBadge>(badges.size + native.size)
        badges.forEach { merged[it.name] = it }
        native.forEach { merged.putIfAbsent(it.name, it) }
        merged.values.toList()
    }

    val hasVerifiedLatino = allBadges.any { it.name.contains("LATINO (Verificado)") }
    val hasNoLatino = allBadges.any { it.name.contains("Sin Latino", ignoreCase = true) }
    val cleaned = allBadges.filterNot { badge ->
        (hasNoLatino &&
            badge.name.contains("LATINO", ignoreCase = true) &&
            !badge.name.contains("Sin Latino", ignoreCase = true)) ||
            (hasVerifiedLatino &&
                badge.name.contains("LATINO", ignoreCase = true) &&
                !badge.name.contains("(Verificado)") &&
                !badge.name.contains("Sin Latino", ignoreCase = true))
    }

    return if (showLatinoBadges) cleaned else cleaned.withoutLatinoProvenance()
}

internal fun List<StreamBadge>.withoutLatinoProvenance(): List<StreamBadge> =
    filterNot { it.isLatinoProvenanceBadge() }

internal object StreamDisplayBadges {

    /**
     * Incrementally recomputes the display-badge cache for [streams]: streams whose
     * object reference (`===`) matches [prevStreams] reuse their cached badge list
     * without re-running native regex detection.
     */
    fun recompute(
        prev: Map<String, List<StreamBadge>>,
        prevStreams: List<Stream>,
        streams: List<Stream>
    ): Map<String, List<StreamBadge>> {
        if (streams.isEmpty()) return emptyMap()
        val prevStreamByKey = HashMap<String, Stream>(prevStreams.size)
        for (stream in prevStreams) {
            prevStreamByKey[stream.badgeMergeKey()] = stream
        }
        val next = HashMap<String, List<StreamBadge>>(streams.size)
        for (stream in streams) {
            val key = stream.badgeMergeKey()
            val prevStream = prevStreamByKey[key]
            val cached = if (prevStream != null && prevStream === stream) prev[key] else null
            next[key] = cached ?: stream.displayBadges(showLatinoBadges = true)
        }
        return next
    }
}

fun Stream.hasVerifiedLatinoBadge(): Boolean =
    LatinoStreamRanker.hasVerifiedLatinoBadge(this)

private fun StreamBadge.isLatinoProvenanceBadge(): Boolean =
    name.contains("LATINO", ignoreCase = true) ||
        name.contains("CASTELLANO", ignoreCase = true) ||
        name.contains("ESPAÑOL", ignoreCase = true) ||
        name.contains("ESPANOL", ignoreCase = true) ||
        name.contains("SPANISH", ignoreCase = true)

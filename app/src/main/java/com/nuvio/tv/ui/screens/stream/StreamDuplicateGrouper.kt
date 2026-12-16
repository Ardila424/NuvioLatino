package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.core.latino.LatinoStreamRanker
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import java.util.Locale
import kotlin.math.abs

data class StreamGroup(
    val primary: Stream,
    val alternates: List<Stream> = emptyList()
)

/**
 * Conservatively groups duplicate copies of the exact same torrent file & debrid service
 * across different addons (Torrentio, Comet, MediaFusion, etc.) without ever dropping a source.
 */
object StreamDuplicateGrouper {

    private val HASH_40_HEX_REGEX = Regex("^[0-9a-f]{40}$")
    private val HASH_32_BASE32_REGEX = Regex("^[a-z2-7]{32}$")
    private const val MAX_SIZE_RATIO_DIFF = 0.01

    private class GroupAccumulator(
        var refSize: Long?,
        val members: MutableList<Stream> = mutableListOf()
    )

    fun group(sorted: List<Stream>): List<StreamGroup> {
        if (sorted.isEmpty()) return emptyList()

        val orderedAccumulators = ArrayList<GroupAccumulator>(sorted.size)
        val bucketsByKey = HashMap<String, MutableList<GroupAccumulator>>()

        for (stream in sorted) {
            val key = identityKey(stream)
            if (key == null) {
                orderedAccumulators += GroupAccumulator(refSize = null, members = mutableListOf(stream))
                continue
            }

            val size = knownVideoSize(stream)
            val keyBuckets = bucketsByKey.getOrPut(key) { ArrayList(2) }
            val matched = keyBuckets.firstOrNull { bucket ->
                sizesCompatible(bucket.refSize, size)
            }
            if (matched != null) {
                if (matched.refSize == null && size != null) {
                    matched.refSize = size
                }
                matched.members += stream
            } else {
                val created = GroupAccumulator(refSize = size, members = mutableListOf(stream))
                keyBuckets += created
                orderedAccumulators += created
            }
        }

        return orderedAccumulators.map { acc -> buildGroup(acc.members) }
    }

    internal fun identityKey(s: Stream): String? {
        val rawHash = s.getEffectiveInfoHash()?.trim()?.lowercase(Locale.ROOT)
            ?.takeIf { HASH_40_HEX_REGEX.matches(it) || HASH_32_BASE32_REGEX.matches(it) }
            ?: return null

        val idx = s.fileIdx ?: s.clientResolve?.fileIdx
        val fileOrName = if (idx != null) {
            "i:$idx"
        } else {
            val normalizedFilename = (s.behaviorHints?.filename ?: s.clientResolve?.filename)
                ?.lowercase(Locale.ROOT)
                ?.replace(" ", "")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            "f:$normalizedFilename"
        }

        val resolve = s.clientResolve
        val isDebrid = resolve?.type.equals("debrid", ignoreCase = true)
        val service = when {
            !resolve?.service.isNullOrBlank() -> resolve!!.service!!.trim().lowercase(Locale.ROOT)
            s.debridCacheStatus?.providerId?.isNotBlank() == true ->
                s.debridCacheStatus!!.providerId.trim().lowercase(Locale.ROOT)
            isDebrid -> "unknown"
            else -> "p2p"
        }

        return "$rawHash|$fileOrName|$service"
    }

    private fun knownVideoSize(s: Stream): Long? =
        s.behaviorHints?.videoSize?.takeIf { it > 0L }
            ?: s.clientResolve?.stream?.raw?.size?.takeIf { it > 0L }

    private fun sizesCompatible(a: Long?, b: Long?): Boolean {
        if (a == null || b == null) return true
        val max = maxOf(a, b)
        if (max <= 0L) return true
        return abs(a - b).toDouble() / max.toDouble() <= MAX_SIZE_RATIO_DIFF
    }

    private fun buildGroup(members: List<Stream>): StreamGroup {
        if (members.size == 1) {
            return StreamGroup(primary = members.first(), alternates = emptyList())
        }

        var primaryIdx = 0
        var bestPriority = memberPriority(members[0])
        for (i in 1 until members.size) {
            val priority = memberPriority(members[i])
            if (priority > bestPriority) {
                bestPriority = priority
                primaryIdx = i
            }
        }

        val primaryBase = members[primaryIdx]
        val alternates = members.filterIndexed { index, _ -> index != primaryIdx }
        val mergedPrimary = mergeVerdictBadges(primaryBase, members)
        return StreamGroup(primary = mergedPrimary, alternates = alternates)
    }

    private fun memberPriority(s: Stream): Int = when {
        !LatinoStreamRanker.isVerifiedNoLatino(s) &&
            s.badges.any { it.name.contains("LATINO (Verificado)") && it.tagStyle != "latino-name" } -> 4
        LatinoStreamRanker.hasVerifiedLatinoBadge(s) -> 3
        LatinoStreamRanker.isVerifiedNoLatino(s) ||
            s.badges.any { it.name.contains("Sin datos de audio") || it.name.contains("LATINO (heredado)") } -> 2
        else -> 1
    }

    private fun mergeVerdictBadges(primary: Stream, members: List<Stream>): Stream {
        val primaryBadgeNames = primary.badges.mapTo(HashSet()) { it.name }
        val copiedBadges = ArrayList<StreamBadge>()
        for (member in members) {
            if (member === primary) continue
            for (badge in member.badges) {
                if (isVerdictBadge(badge) && primaryBadgeNames.add(badge.name)) {
                    copiedBadges += badge
                }
            }
        }
        if (copiedBadges.isEmpty()) return primary

        val combined = primary.badges + copiedBadges
        val hasProbeLatino = combined.any {
            it.name.contains("LATINO (Verificado)") && it.tagStyle != "latino-name"
        }
        val cleaned = if (hasProbeLatino) {
            combined.filterNot {
                it.name.startsWith("🚫 Sin Latino") ||
                    it.name.contains("LATINO (heredado)") ||
                    it.name == "🇲🇽 LATINO"
            }
        } else {
            combined
        }
        return primary.copy(badges = cleaned)
    }

    private fun isVerdictBadge(badge: StreamBadge): Boolean =
        badge.name.contains("LATINO", ignoreCase = true) ||
            badge.name.contains("Sin Latino", ignoreCase = true) ||
            badge.name.contains("CASTELLANO", ignoreCase = true) ||
            badge.name.contains("ESPAÑOL", ignoreCase = true)
}

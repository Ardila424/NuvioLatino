package com.nuvio.tv.core.latino

import com.nuvio.tv.core.streams.ReleaseNameValues
import com.nuvio.tv.core.streams.StreamRankingFacts
import com.nuvio.tv.domain.model.Stream
import java.util.Locale

interface ReleaseGroupStatsStore {
    suspend fun snapshot(): Map<String, ReleaseGroupLatinoStats.GroupStat>
    fun record(group: String, cacheKey: String, hasLatino: Boolean)
}

object ReleaseGroupLatinoStats {

    const val MIN_SAMPLES_FOR_BONUS = 3
    private const val MAX_BONUS = 1.5

    data class GroupStat(
        val latino: Int,
        val noLatino: Int
    )

    fun groupOf(stream: Stream): String? {
        val parsedGroup = stream.clientResolve?.stream?.raw?.parsed?.group
        val candidateName = stream.behaviorHints?.filename
            ?: stream.clientResolve?.filename
            ?: stream.clientResolve?.torrentName
            ?: stream.title
            ?: stream.name

        val rawGroup = parsedGroup?.takeIf { it.isNotBlank() }
            ?: candidateName?.let { ReleaseNameValues.releaseGroup(it) }?.takeIf { it.isNotBlank() }
            ?: candidateName?.let { StreamRankingFacts.parse(it).group }?.takeIf { it.isNotBlank() }

        return rawGroup
            ?.lowercase(Locale.ROOT)
            ?.replace(" ", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it !in NOT_A_GROUP }
    }

    /** Suffixes the "-GROUP" regexes pick up from format tags such as "WEB-DL" or "BD-Rip". */
    private val NOT_A_GROUP = setOf("dl", "rip", "web", "webrip", "webdl", "hd", "sd", "uhd", "ray", "remux", "hdr", "dv")

    /** Beta(1, 1) posterior mean so small sample counts stay centered near 0.5. */
    fun probability(stat: GroupStat): Double =
        (stat.latino + 1.0) / (stat.latino + stat.noLatino + 2.0)

    /** Bonus in [-1.5, +1.5]; returns 0.0 until [MIN_SAMPLES_FOR_BONUS] distinct probes exist. */
    fun groupBonus(stat: GroupStat?): Double {
        if (stat == null) return 0.0
        if (stat.latino + stat.noLatino < MIN_SAMPLES_FOR_BONUS) return 0.0
        return ((probability(stat) - 0.5) * (MAX_BONUS * 2.0))
            .coerceIn(-MAX_BONUS, MAX_BONUS)
    }
}

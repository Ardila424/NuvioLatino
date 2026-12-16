package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.streams.ReleaseNameValues
import com.nuvio.tv.domain.model.Subtitle
import java.util.Locale

internal object SubtitleContinuityMatcher {

    private enum class SpanishRegion { LATINO, CASTILIAN, NEUTRAL }

    fun extractReleaseGroup(subtitle: Subtitle): String? {
        val labelTail = subtitle.label?.trim()?.let { raw ->
            if (raw.contains(" · ")) raw.substringAfterLast(" · ").trim() else raw
        }
        val urlFilename = subtitle.url
            .substringBefore('#')
            .substringBefore('?')
            .substringAfterLast('/')
            .takeIf { it.isNotBlank() }

        val candidates = listOfNotNull(labelTail, urlFilename, subtitle.id)
        for (candidate in candidates) {
            val group = ReleaseNameValues.releaseGroup(candidate)
                ?.lowercase(Locale.ROOT)
                ?.replace(" ", "")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            if (group != null) return group
        }
        return null
    }

    fun pick(
        candidates: List<Subtitle>,
        remembered: PlayerRuntimeController.RememberedSubtitleSelection.Addon,
        videoReleaseGroup: String?,
        isEpisode: Boolean
    ): Subtitle? {
        if (!isEpisode || candidates.isEmpty()) return null

        val normalizedVideoGroup = normalizeGroup(videoReleaseGroup)
        val normalizedRememberedGroup = normalizeGroup(remembered.releaseGroup)
        val rememberedRegion = detectRegion(
            listOfNotNull(remembered.label, remembered.language, remembered.id).joinToString(" ")
        )

        val eligible = candidates.withIndex().filter { (_, sub) ->
            if (sub.addonName != remembered.addonName) return@filter false
            if (!PlayerSubtitleUtils.matchesLanguageFamily(sub.lang, remembered.language)) return@filter false
            val candidateRegion = detectRegion(
                listOfNotNull(sub.label, sub.lang, sub.id).joinToString(" ")
            )
            when (rememberedRegion) {
                SpanishRegion.LATINO -> candidateRegion != SpanishRegion.CASTILIAN
                SpanishRegion.CASTILIAN -> candidateRegion != SpanishRegion.LATINO
                SpanishRegion.NEUTRAL -> true
            }
        }
        if (eligible.isEmpty()) return null

        return eligible.maxWithOrNull(
            compareBy<IndexedValue<Subtitle>> { (_, sub) ->
                val subGroup = extractReleaseGroup(sub)
                val subRegion = detectRegion(listOfNotNull(sub.label, sub.lang, sub.id).joinToString(" "))
                var score = 0
                if (normalizedVideoGroup != null && subGroup == normalizedVideoGroup) {
                    score += 1_000
                }
                if (normalizedRememberedGroup != null && subGroup == normalizedRememberedGroup) {
                    score += 500
                }
                if (rememberedRegion != SpanishRegion.NEUTRAL && subRegion == rememberedRegion) {
                    score += 200
                }
                score
            }.thenByDescending { -it.index }
        )?.value
    }

    private fun normalizeGroup(raw: String?): String? =
        raw?.lowercase(Locale.ROOT)
            ?.replace(" ", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun detectRegion(text: String): SpanishRegion {
        val lower = text.lowercase(Locale.ROOT)
        val hasLatino = lower.contains("es lat") ||
            PlayerSubtitleUtils.LATINO_TAGS.any { lower.contains(it) }
        val hasCastilian = lower.contains("es esp") ||
            PlayerSubtitleUtils.CASTILIAN_TAGS.any { lower.contains(it) }
        return when {
            hasLatino && !hasCastilian -> SpanishRegion.LATINO
            hasCastilian && !hasLatino -> SpanishRegion.CASTILIAN
            else -> SpanishRegion.NEUTRAL
        }
    }
}

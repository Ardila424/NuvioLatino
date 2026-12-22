package com.nuvio.tv.core.latino

import com.nuvio.tv.core.debrid.StreamTextSizeParser
import com.nuvio.tv.core.streams.NativeStreamBadgeDetector
import com.nuvio.tv.domain.model.Stream

/**
 * Pure ranking policy for the stream list. Kept free of Compose/ViewModel state
 * so the ordering rules can be unit-tested.
 *
 * Language tiers (higher wins):
 * 600 verified Latino
 * 500 verified Castellano (probe said "Sin Latino" but a Spanish track exists)
 * 450 filename/title says Latino (unverified)
 * 400 filename/title says Spanish/Castellano (unverified)
 * 300 unknown (not probed yet — never bury these below confirmed misses)
 * 100 verified: no Spanish at all
 */
internal object LatinoStreamRanker {

    private const val TIER_VERIFIED_LATINO = 600
    private const val TIER_VERIFIED_CASTELLANO = 500
    private const val TIER_LIKELY_LATINO = 450
    private const val TIER_LIKELY_SPANISH = 400
    private const val TIER_UNKNOWN = 300
    private const val TIER_NO_SPANISH = 100

    data class Attributes(
        val latinoScore: Int,
        val qualityScore: Int,
        val resolutionScore: Int,
        val hdrScore: Int,
        val sizeBytes: Long
    )

    data class QualitySortKey(
        val isRemux: Boolean,
        val isImax: Boolean,
        val sourceQuality: Int,
        val resolution: Int,
        val hdr: Int,
        val sizeBytes: Long
    ) : Comparable<QualitySortKey> {
        override fun compareTo(other: QualitySortKey): Int {
            // 4K always leads (user request): a 1080p REMUX must not sit above every 4K source.
            // Inside each tier the order stays REMUX > IMAX > source > resolution > HDR > size.
            val is4kTier = resolution >= UHD_RESOLUTION_SCORE
            val otherIs4kTier = other.resolution >= UHD_RESOLUTION_SCORE
            // On devices that cannot decode 4K, 4K goes last instead: it would only fail there.
            if (is4kTier != otherIs4kTier) return if (is4kTier == uhdPlaybackSupported) 1 else -1
            if (isRemux != other.isRemux) return if (isRemux) 1 else -1
            if (isImax != other.isImax) return if (isImax) 1 else -1
            if (sourceQuality != other.sourceQuality) return sourceQuality.compareTo(other.sourceQuality)
            if (resolution != other.resolution) return resolution.compareTo(other.resolution)
            if (hdr != other.hdr) return hdr.compareTo(other.hdr)
            return sizeBytes.compareTo(other.sizeBytes)
        }
    }

    private const val UHD_RESOLUTION_SCORE = 40

    /** Set at startup from the device decoders (VideoDecoderCapabilities). */
    @Volatile
    var uhdPlaybackSupported: Boolean = true

    private val DV_REGEX = Regex("""(?i)(^|[^a-z0-9])dv([^a-z0-9]|$)""")

    fun isVerifiedLatino(stream: Stream): Boolean =
        !isVerifiedNoLatino(stream) &&
            stream.badges.any { it.name.contains("LATINO (Verificado)") }

    fun isVerifiedNoLatino(stream: Stream): Boolean =
        stream.badges.any {
            it.name.startsWith("🚫 Sin Latino") || it.name.contains("Sin Latino", ignoreCase = true)
        }

    /**
     * Single predicate shared by StreamCard, QuickFilterChips, the LATINO_VERIFIED
     * filter, the source menu count, and the hint: true iff the stream displays
     * `LATINO ✓` (file-verified or explicit Latino marker, unless probed as Sin Latino).
     */
    fun hasVerifiedLatinoBadge(stream: Stream): Boolean {
        if (isVerifiedNoLatino(stream)) return false
        return stream.badges.any { it.name.contains("LATINO (Verificado)") } ||
            NativeStreamBadgeDetector.hasExplicitLatinoMarker(stream)
    }

    /** Non-network priority for probing REMUX candidates (higher = probe sooner). */
    fun remuxProbePriority(stream: Stream, latinTitles: List<String> = emptyList()): Int = when {
        NativeStreamBadgeDetector.hasExplicitLatinoMarker(stream) ||
            NativeStreamBadgeDetector.isLatino(stream, latinTitles) -> 4
        NativeStreamBadgeDetector.isCastellano(stream) -> 3
        NativeStreamBadgeDetector.isMulti(stream) -> 2
        else -> 1
    }

    fun remuxProbeScore(
        stream: Stream,
        latinTitles: List<String> = emptyList(),
        stats: Map<String, ReleaseGroupLatinoStats.GroupStat> = emptyMap(),
        isInheritedPack: Boolean = false
    ): Double {
        val base = remuxProbePriority(stream, latinTitles).toDouble()
        val bonus = ReleaseGroupLatinoStats.groupOf(stream)?.let { group ->
            ReleaseGroupLatinoStats.groupBonus(stats[group])
        } ?: 0.0
        val packBoost = if (isInheritedPack) 2.0 else 0.0
        return base + bonus + packBoost
    }

    /** A "🚫 Sin Latino (SPA, …)" probe result still declares Spanish audio. */
    fun isVerifiedNoLatinoWithSpanish(stream: Stream): Boolean {
        val badge = stream.badges.firstOrNull { it.name.startsWith("🚫 Sin Latino") } ?: return false
        return badge.name.contains("SPA") ||
            badge.name.contains("ES-") ||
            badge.name.contains("ES,") ||
            badge.name.contains("ES)")
    }

    fun languageTier(stream: Stream, latinTitles: List<String> = emptyList()): Int {
        val verifiedLatino = isVerifiedLatino(stream)
        val verifiedNoLatino = isVerifiedNoLatino(stream)
        val verifiedCastellano = isVerifiedNoLatinoWithSpanish(stream)
        val likelyLatino = !verifiedLatino && !verifiedNoLatino &&
            NativeStreamBadgeDetector.isLatino(stream, latinTitles)
        val likelySpanish = !verifiedNoLatino &&
            NativeStreamBadgeDetector.isCastellano(stream)

        return when {
            verifiedLatino -> TIER_VERIFIED_LATINO
            verifiedCastellano -> TIER_VERIFIED_CASTELLANO
            likelyLatino -> TIER_LIKELY_LATINO
            likelySpanish -> TIER_LIKELY_SPANISH
            verifiedNoLatino -> TIER_NO_SPANISH
            else -> TIER_UNKNOWN
        }
    }

    fun attributes(stream: Stream, latinTitles: List<String> = emptyList()): Attributes {
        val text = contentText(stream)
        val quality = qualityScore(stream, text)
        val resolution = resolutionScore(stream, text)
        val hdr = hdrScore(stream, text)
        val size = StreamTextSizeParser.effectiveSizeBytes(stream) ?: 0L
        val sizeTieBreak = (size / 1_000_000_000L).coerceAtMost(50L).toInt()

        return Attributes(
            latinoScore = languageTier(stream, latinTitles) * 1_000 +
                quality * 10 +
                resolution +
                hdr +
                sizeTieBreak,
            qualityScore = quality * 100 + resolution * 10 + hdr,
            resolutionScore = resolution,
            hdrScore = hdr,
            sizeBytes = size
        )
    }

    fun isImax(stream: Stream): Boolean = NativeStreamBadgeDetector.isImax(stream)

    fun qualitySortKey(stream: Stream): QualitySortKey {
        val text = contentText(stream)
        return QualitySortKey(
            isRemux = NativeStreamBadgeDetector.isRemux(stream),
            isImax = isImax(stream),
            sourceQuality = sourceQualityScore(text),
            resolution = resolutionScore(stream, text),
            hdr = hdrScore(stream, text),
            sizeBytes = StreamTextSizeParser.effectiveSizeBytes(stream) ?: 0L
        )
    }

    fun qualityScore(stream: Stream): Int = qualityScore(stream, contentText(stream))

    private fun qualityScore(stream: Stream, text: String): Int {
        if (NativeStreamBadgeDetector.isRemux(stream)) return 60
        return sourceQualityScore(text)
    }

    private fun sourceQualityScore(text: String): Int = when {
        text.contains("bluray") || text.contains("blu-ray") || text.contains("bdrip") -> 50
        text.contains("web-dl") || text.contains("webdl") || text.contains("web dl") -> 40
        text.contains("webrip") || text.contains("web-rip") -> 30
        text.contains("hdrip") || text.contains("brrip") || text.contains("dvdrip") -> 20
        else -> 10
    }

    fun resolutionScore(stream: Stream): Int = resolutionScore(stream, contentText(stream))

    private fun resolutionScore(stream: Stream, text: String): Int {
        if (NativeStreamBadgeDetector.is4K(stream)) return UHD_RESOLUTION_SCORE
        return when {
            text.contains("1080") -> 30
            text.contains("720") -> 10
            else -> 0
        }
    }

    fun hdrScore(stream: Stream): Int = hdrScore(stream, contentText(stream))

    private fun hdrScore(stream: Stream, text: String): Int {
        val parsedHdr = stream.clientResolve?.stream?.raw?.parsed?.hdr.orEmpty()
        val hasDv = text.contains("dolby vision") ||
            text.contains("dovi") ||
            DV_REGEX.containsMatchIn(text) ||
            parsedHdr.any { it.equals("dv", ignoreCase = true) || it.contains("dolby vision", ignoreCase = true) }
        if (hasDv) return 10

        val hasHdr10Plus = text.contains("hdr10+") ||
            text.contains("hdr10plus") ||
            parsedHdr.any { it.contains("hdr10+", ignoreCase = true) }
        if (hasHdr10Plus) return 9

        val hasHdr = text.contains("hdr") ||
            parsedHdr.any { it.contains("hdr", ignoreCase = true) }
        if (hasHdr) return 8
        return 0
    }

    private fun contentText(stream: Stream): String = buildString {
        append(stream.name.orEmpty()).append(' ')
        append(stream.title.orEmpty()).append(' ')
        append(stream.description.orEmpty()).append(' ')
        append(stream.quality.orEmpty()).append(' ')
        append(stream.behaviorHints?.filename.orEmpty()).append(' ')
        append(stream.clientResolve?.filename.orEmpty()).append(' ')
        append(stream.clientResolve?.torrentName.orEmpty()).append(' ')
        append(stream.clientResolve?.stream?.raw?.parsed?.quality.orEmpty())
    }.lowercase()
}

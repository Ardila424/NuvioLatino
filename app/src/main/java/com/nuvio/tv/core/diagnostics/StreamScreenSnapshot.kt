package com.nuvio.tv.core.diagnostics

import com.nuvio.tv.core.latino.LatinoStreamRanker
import com.nuvio.tv.core.streams.NativeStreamBadgeDetector
import com.nuvio.tv.core.streams.StreamAudioProbeResult
import com.nuvio.tv.data.local.VerdictFeedbackEntry
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.StreamClientResolve
import com.nuvio.tv.domain.model.StreamClientResolveParsed
import com.nuvio.tv.domain.model.StreamClientResolveRaw
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import com.nuvio.tv.ui.screens.stream.StreamListComputer
import com.nuvio.tv.ui.screens.stream.StreamQuickFilter
import com.nuvio.tv.ui.screens.stream.StreamScreenInvariants
import com.nuvio.tv.ui.screens.stream.StreamSortMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI

/**
 * Pure, token-free diagnostic snapshot of the stream screen state for LAN export (D2)
 * and offline JVM replay tests.
 *
 * Uses kotlinx.serialization (safe on JVM unit tests where `org.json` returns null)
 * and excludes/redacts all private URLs, tokens, headers, ClearKey secrets, and magnets.
 */
object StreamScreenSnapshot {

    const val SCHEMA_VERSION = 1
    private const val MAX_TEXT_LENGTH = 240
    private const val MAX_FEEDBACK_ENTRIES = 50

    private val json = Json {
        prettyPrint = false
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Serializable
    data class Bundle(
        val schemaVersion: Int = SCHEMA_VERSION,
        val appVersion: String,
        val capturedAtMs: Long,
        val videoId: String,
        val contentType: String,
        val season: Int? = null,
        val episode: Int? = null,
        val selectedQuickFilter: String,
        val selectedSortMode: String,
        val selectedAddonFilter: String? = null,
        val latinAlternativeTitles: List<String> = emptyList(),
        val latinoEnabled: Boolean = true,
        val preferredReleaseGroup: String? = null,
        val preferredInfoHash: String? = null,
        val chipCounts: ChipCounts,
        val streams: List<StreamEntry>,
        val cachedProbes: Map<String, CachedProbeSummary> = emptyMap(),
        val verdictFeedback: List<VerdictFeedbackEntry> = emptyList(),
        val events: List<String> = emptyList(),
        val violations: List<String> = emptyList()
    )

    @Serializable
    data class ChipCounts(
        val all: Int,
        val latinoChip: Int,
        val latinoCards: Int,
        val spanish: Int,
        val remux: Int,
        val uhd4k: Int
    )

    @Serializable
    data class StreamEntry(
        val streamKey: String,
        val name: String? = null,
        val title: String? = null,
        val description: String? = null,
        val addonName: String,
        val urlHost: String? = null,
        val infoHash: String? = null,
        val fileIdx: Int? = null,
        val behaviorHints: BehaviorHintsEntry? = null,
        val clientResolve: ClientResolveEntry? = null,
        val debridCacheStatus: DebridCacheStatusEntry? = null,
        val badges: List<BadgeEntry> = emptyList()
    )

    @Serializable
    data class BehaviorHintsEntry(
        val bingeGroup: String? = null,
        val filename: String? = null,
        val videoSize: Long? = null
    )

    @Serializable
    data class ClientResolveEntry(
        val type: String? = null,
        val service: String? = null,
        val isCached: Boolean? = null,
        val infoHash: String? = null,
        val fileIdx: Int? = null,
        val torrentName: String? = null,
        val filename: String? = null,
        val raw: ClientResolveRawEntry? = null
    )

    @Serializable
    data class ClientResolveRawEntry(
        val torrentName: String? = null,
        val filename: String? = null,
        val size: Long? = null,
        val folderSize: Long? = null,
        val parsed: ClientResolveParsedEntry? = null
    )

    @Serializable
    data class ClientResolveParsedEntry(
        val rawTitle: String? = null,
        val parsedTitle: String? = null,
        val year: Int? = null,
        val resolution: String? = null,
        val quality: String? = null,
        val hdr: List<String>? = null,
        val codec: String? = null,
        val audio: List<String>? = null,
        val channels: List<String>? = null,
        val languages: List<String>? = null,
        val group: String? = null
    )

    @Serializable
    data class DebridCacheStatusEntry(
        val providerId: String,
        val providerName: String,
        val state: String,
        val cachedName: String? = null,
        val cachedSize: Long? = null
    )

    @Serializable
    data class BadgeEntry(
        val name: String,
        val tagColor: String = "",
        val tagStyle: String = "",
        val textColor: String = "",
        val borderColor: String = ""
    )

    @Serializable
    data class CachedProbeSummary(
        val hasLatino: Boolean,
        val hasCastellano: Boolean,
        val detectedLanguages: List<String> = emptyList(),
        val provenance: String,
        val trackCount: Int,
        val latinoPickTrackNumber: Int? = null,
        val latinoPickLanguage: String? = null,
        val latinoPickName: String? = null,
        val probedAtMs: Long? = null
    )

    data class Input(
        val appVersion: String,
        val capturedAtMs: Long = System.currentTimeMillis(),
        val videoId: String,
        val contentType: String,
        val season: Int? = null,
        val episode: Int? = null,
        val selectedQuickFilter: StreamQuickFilter = StreamQuickFilter.ALL,
        val selectedSortMode: StreamSortMode = StreamSortMode.MEJOR_CON_LATINO,
        val selectedAddonFilter: String? = null,
        val latinAlternativeTitles: List<String> = emptyList(),
        val latinoEnabled: Boolean = true,
        val preferredReleaseGroup: String? = null,
        val preferredInfoHash: String? = null,
        val chipCounts: ChipCounts? = null,
        val streams: List<Stream> = emptyList(),
        val cachedProbes: Map<String, CachedProbeSummary> = emptyMap(),
        val verdictFeedback: List<VerdictFeedbackEntry> = emptyList(),
        val events: List<String> = emptyList(),
        val violations: List<String> = emptyList()
    )

    fun build(input: Input): String {
        val counts = input.chipCounts ?: computeChipCounts(
            streams = input.streams,
            latinAlternativeTitles = input.latinAlternativeTitles,
            latinoEnabled = input.latinoEnabled
        )
        val bundle = Bundle(
            schemaVersion = SCHEMA_VERSION,
            appVersion = cleanText(input.appVersion).orEmpty(),
            capturedAtMs = input.capturedAtMs,
            videoId = cleanText(input.videoId).orEmpty(),
            contentType = cleanText(input.contentType).orEmpty(),
            season = input.season,
            episode = input.episode,
            selectedQuickFilter = input.selectedQuickFilter.name,
            selectedSortMode = input.selectedSortMode.name,
            selectedAddonFilter = cleanText(input.selectedAddonFilter),
            latinAlternativeTitles = input.latinAlternativeTitles.mapNotNull { cleanText(it) },
            latinoEnabled = input.latinoEnabled,
            preferredReleaseGroup = cleanText(input.preferredReleaseGroup),
            preferredInfoHash = cleanText(input.preferredInfoHash),
            chipCounts = counts,
            streams = input.streams.map { it.toEntry() },
            cachedProbes = input.cachedProbes.mapNotNull { (k, v) ->
                val cleanKey = cleanText(k) ?: return@mapNotNull null
                cleanKey to v.copy(
                    detectedLanguages = v.detectedLanguages.mapNotNull { cleanText(it) },
                    provenance = cleanText(v.provenance).orEmpty(),
                    latinoPickLanguage = cleanText(v.latinoPickLanguage),
                    latinoPickName = cleanText(v.latinoPickName)
                )
            }.toMap(),
            verdictFeedback = input.verdictFeedback.takeLast(MAX_FEEDBACK_ENTRIES).map { entry ->
                entry.copy(
                    nameHash = cleanText(entry.nameHash).orEmpty(),
                    releaseName = cleanText(entry.releaseName).orEmpty(),
                    verdict = cleanText(entry.verdict).orEmpty(),
                    userSays = cleanText(entry.userSays).orEmpty(),
                    provenance = cleanText(entry.provenance).orEmpty()
                )
            },
            events = input.events.mapNotNull { cleanLineText(it) },
            violations = input.violations.mapNotNull { cleanLineText(it) }
        )
        return json.encodeToString(bundle)
    }

    fun computeChipCounts(
        streams: List<Stream>,
        latinAlternativeTitles: List<String> = emptyList(),
        latinoEnabled: Boolean = true
    ): ChipCounts = ChipCounts(
        all = streams.size,
        latinoChip = if (latinoEnabled) {
            streams.count { LatinoStreamRanker.hasVerifiedLatinoBadge(it) }
        } else {
            0
        },
        latinoCards = StreamScreenInvariants.countDisplayedLatinoCards(streams, latinoEnabled),
        spanish = streams.count {
            StreamListComputer.isStreamSpanishOrLatino(it, latinAlternativeTitles)
        },
        remux = streams.count { NativeStreamBadgeDetector.isRemux(it) },
        uhd4k = streams.count { NativeStreamBadgeDetector.is4K(it) }
    )

    fun summarizeProbe(result: StreamAudioProbeResult.Success): CachedProbeSummary {
        val pick = result.latinoPick()
        return CachedProbeSummary(
            hasLatino = result.hasLatino,
            hasCastellano = result.hasCastellano,
            detectedLanguages = result.detectedLanguages.mapNotNull { cleanText(it) },
            provenance = result.provenance.name,
            trackCount = result.tracks.size,
            latinoPickTrackNumber = pick?.trackNumber,
            latinoPickLanguage = cleanText(pick?.language),
            latinoPickName = cleanText(pick?.name),
            probedAtMs = result.probedAtMs
        )
    }

    private fun Stream.toEntry(): StreamEntry = StreamEntry(
        streamKey = NuvioEvents.streamKey(this),
        name = cleanText(name),
        title = cleanText(title),
        description = cleanText(description),
        addonName = cleanText(addonName).orEmpty(),
        urlHost = extractSafeHost(url),
        infoHash = cleanText(infoHash),
        fileIdx = fileIdx,
        behaviorHints = behaviorHints?.toEntry(),
        clientResolve = clientResolve?.toEntry(),
        debridCacheStatus = debridCacheStatus?.toEntry(),
        badges = badges.map { it.toEntry() }
    )

    private fun StreamBehaviorHints.toEntry(): BehaviorHintsEntry = BehaviorHintsEntry(
        bingeGroup = cleanText(bingeGroup),
        filename = cleanText(filename),
        videoSize = videoSize
    )

    private fun StreamClientResolve.toEntry(): ClientResolveEntry = ClientResolveEntry(
        type = cleanText(type),
        service = cleanText(service),
        isCached = isCached,
        infoHash = cleanText(infoHash),
        fileIdx = fileIdx,
        torrentName = cleanText(torrentName),
        filename = cleanText(filename),
        raw = stream?.raw?.toEntry()
    )

    private fun StreamClientResolveRaw.toEntry(): ClientResolveRawEntry = ClientResolveRawEntry(
        torrentName = cleanText(torrentName),
        filename = cleanText(filename),
        size = size,
        folderSize = folderSize,
        parsed = parsed?.toEntry()
    )

    private fun StreamClientResolveParsed.toEntry(): ClientResolveParsedEntry = ClientResolveParsedEntry(
        rawTitle = cleanText(rawTitle),
        parsedTitle = cleanText(parsedTitle),
        year = year,
        resolution = cleanText(resolution),
        quality = cleanText(quality),
        hdr = hdr?.mapNotNull { cleanText(it) },
        codec = cleanText(codec),
        audio = audio?.mapNotNull { cleanText(it) },
        channels = channels?.mapNotNull { cleanText(it) },
        languages = languages?.mapNotNull { cleanText(it) },
        group = cleanText(group)
    )

    private fun StreamDebridCacheStatus.toEntry(): DebridCacheStatusEntry = DebridCacheStatusEntry(
        providerId = cleanText(providerId).orEmpty(),
        providerName = cleanText(providerName).orEmpty(),
        state = state.name,
        cachedName = cleanText(cachedName),
        cachedSize = cachedSize
    )

    private fun StreamBadge.toEntry(): BadgeEntry = BadgeEntry(
        name = cleanText(name).orEmpty(),
        tagColor = cleanText(tagColor).orEmpty(),
        tagStyle = cleanText(tagStyle).orEmpty(),
        textColor = cleanText(textColor).orEmpty(),
        borderColor = cleanText(borderColor).orEmpty()
    )

    internal fun extractSafeHost(rawUrl: String?): String? {
        val candidate = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val scheme = candidate.substringBefore("://", "").lowercase()
        if (scheme != "http" && scheme != "https") return null
        val parsed = runCatching { URI(candidate) }.getOrNull() ?: return null
        val host = parsed.host?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return cleanText(host)
    }

    internal fun cleanText(value: String?): String? =
        value?.trim()
            ?.let(::redactSensitiveText)
            ?.replace(Regex("\\s+"), " ")
            ?.takeIf { it.isNotBlank() }
            ?.take(MAX_TEXT_LENGTH)

    private fun cleanLineText(value: String?): String? =
        value?.replace('\r', ' ')
            ?.replace('\n', ' ')
            ?.trim()
            ?.let(::redactSensitiveText)
            ?.takeIf { it.isNotBlank() }

    internal fun redactSensitiveText(text: String): String =
        text
            .replace(Regex("""(?:https?|nntps?)://\S+""", RegexOption.IGNORE_CASE), "[redacted-url]")
            .replace(Regex("""magnet:\?\S+""", RegexOption.IGNORE_CASE), "[redacted-magnet]")
            .replace(
                Regex("""(?i)\b(authorization|proxy-authorization|cookie|set-cookie)\b\s*:\s*[^\r\n]+"""),
                "$1: [redacted]"
            )
            .replace(Regex("""(?i)\b(bearer|token|apikey|api_key)\b\s*[:=]\s*\S+"""), "$1=[redacted]")
            .replace(Regex("""(?i)\b(authorization|proxy-authorization|cookie|set-cookie)\b\s*=\s*\S+"""), "$1=[redacted]")
}

package com.nuvio.tv.testing

import com.nuvio.tv.core.diagnostics.StreamScreenSnapshot
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.StreamClientResolve
import com.nuvio.tv.domain.model.StreamClientResolveParsed
import com.nuvio.tv.domain.model.StreamClientResolveRaw
import com.nuvio.tv.domain.model.StreamClientResolveStream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import com.nuvio.tv.ui.screens.stream.StreamQuickFilter
import com.nuvio.tv.ui.screens.stream.StreamSortMode
import kotlinx.serialization.json.Json

internal object StreamBundleFixture {

    private val json = Json { ignoreUnknownKeys = true }

    data class LoadedBundle(
        val bundle: StreamScreenSnapshot.Bundle,
        val streams: List<Stream>,
        val quickFilter: StreamQuickFilter,
        val sortMode: StreamSortMode
    )

    fun parse(jsonText: String): LoadedBundle {
        val bundle = json.decodeFromString<StreamScreenSnapshot.Bundle>(jsonText)
        val streams = bundle.streams.map { it.toStream() }
        val quickFilter = runCatching { StreamQuickFilter.valueOf(bundle.selectedQuickFilter) }
            .getOrDefault(StreamQuickFilter.ALL)
        val sortMode = runCatching { StreamSortMode.valueOf(bundle.selectedSortMode) }
            .getOrDefault(StreamSortMode.MEJOR_CON_LATINO)
        return LoadedBundle(
            bundle = bundle,
            streams = streams,
            quickFilter = quickFilter,
            sortMode = sortMode
        )
    }

    fun loadResource(resourcePath: String): LoadedBundle {
        val normalized = if (resourcePath.startsWith("/")) resourcePath else "/$resourcePath"
        val stream = requireNotNull(StreamBundleFixture::class.java.getResourceAsStream(normalized)) {
            "Test resource not found: $normalized"
        }
        val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return parse(text)
    }

    private fun StreamScreenSnapshot.StreamEntry.toStream(): Stream = Stream(
        name = name,
        title = title,
        description = description,
        url = null,
        ytId = null,
        infoHash = infoHash,
        fileIdx = fileIdx,
        externalUrl = null,
        behaviorHints = behaviorHints?.let { hints ->
            StreamBehaviorHints(
                notWebReady = null,
                bingeGroup = hints.bingeGroup,
                countryWhitelist = null,
                proxyHeaders = null,
                videoSize = hints.videoSize,
                filename = hints.filename
            )
        },
        addonName = addonName,
        addonLogo = null,
        clientResolve = clientResolve?.let { resolve ->
            StreamClientResolve(
                type = resolve.type ?: resolve.service?.let { "debrid" },
                infoHash = resolve.infoHash,
                fileIdx = resolve.fileIdx,
                magnetUri = null,
                sources = null,
                torrentName = resolve.torrentName,
                filename = resolve.filename,
                mediaType = null,
                mediaId = null,
                mediaOnlyId = null,
                title = null,
                season = null,
                episode = null,
                service = resolve.service,
                serviceIndex = null,
                serviceExtension = null,
                isCached = resolve.isCached,
                stream = resolve.raw?.let { raw ->
                    StreamClientResolveStream(
                        raw = StreamClientResolveRaw(
                            torrentName = raw.torrentName,
                            filename = raw.filename,
                            size = raw.size,
                            folderSize = raw.folderSize,
                            tracker = null,
                            indexer = null,
                            network = null,
                            parsed = raw.parsed?.let { p ->
                                StreamClientResolveParsed(
                                    rawTitle = p.rawTitle,
                                    parsedTitle = p.parsedTitle,
                                    year = p.year,
                                    resolution = p.resolution,
                                    seasons = null,
                                    episodes = null,
                                    quality = p.quality,
                                    hdr = p.hdr,
                                    codec = p.codec,
                                    audio = p.audio,
                                    channels = p.channels,
                                    languages = p.languages,
                                    group = p.group,
                                    network = null,
                                    edition = null,
                                    duration = null,
                                    bitDepth = null,
                                    extended = null,
                                    theatrical = null,
                                    remastered = null,
                                    unrated = null
                                )
                            }
                        )
                    )
                }
            )
        },
        debridCacheStatus = debridCacheStatus?.let { status ->
            StreamDebridCacheStatus(
                providerId = status.providerId,
                providerName = status.providerName,
                state = runCatching { StreamDebridCacheState.valueOf(status.state) }
                    .getOrDefault(StreamDebridCacheState.UNKNOWN),
                cachedName = status.cachedName,
                cachedSize = status.cachedSize
            )
        },
        badges = badges.map { badge ->
            StreamBadge(
                name = badge.name,
                imageURL = "",
                tagColor = badge.tagColor,
                tagStyle = badge.tagStyle,
                textColor = badge.textColor,
                borderColor = badge.borderColor
            )
        }
    )
}

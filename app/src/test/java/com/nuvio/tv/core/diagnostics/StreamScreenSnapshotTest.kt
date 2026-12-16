package com.nuvio.tv.core.diagnostics

import com.nuvio.tv.core.server.DiagnosticsBundleServer
import com.nuvio.tv.core.streams.ProbeAudioTrack
import com.nuvio.tv.core.streams.ProbeProvenance
import com.nuvio.tv.core.streams.StreamAudioProbeResult
import com.nuvio.tv.data.local.VerdictFeedbackEntry
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.mediaserver.ServerPlaybackTarget
import com.nuvio.tv.domain.model.ProxyHeaders
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.StreamClientResolve
import com.nuvio.tv.domain.model.StreamClientResolveParsed
import com.nuvio.tv.domain.model.StreamClientResolveRaw
import com.nuvio.tv.domain.model.StreamClientResolveStream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import com.nuvio.tv.testing.StreamBundleFixture
import com.nuvio.tv.ui.screens.stream.StreamListComputer
import com.nuvio.tv.ui.screens.stream.StreamQuickFilter
import com.nuvio.tv.ui.screens.stream.StreamSortMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

class StreamScreenSnapshotTest {

    @Test
    fun `build excludes and redacts every sensitive field and token`() {
        val sensitiveStream = Stream(
            name = "TorBox · 4K REMUX",
            title = "Movie.2026.REMUX.LATINO-BTM token=EMBEDDED_TITLE_SECRET https://leaky-title.example.com/key=123",
            description = "Authorization: Bearer EMBEDDED_DESC_SECRET",
            url = "https://user:pass@secret-cdn.example.com/dl/URL_PATH_SECRET/Movie.mkv?apikey=QUERY_APIKEY_SECRET&token=QUERY_TOKEN_SECRET",
            ytId = null,
            infoHash = "abcdef0123456789abcdef0123456789abcdef01",
            fileIdx = 1,
            externalUrl = "https://external.example.com/EXTERNAL_URL_SECRET",
            behaviorHints = StreamBehaviorHints(
                notWebReady = true,
                bingeGroup = "group-latino-4k",
                countryWhitelist = listOf("MX"),
                proxyHeaders = ProxyHeaders(
                    request = mapOf("Authorization" to "Bearer PROXY_REQ_HEADER_SECRET"),
                    response = mapOf("Set-Cookie" to "session=PROXY_RES_COOKIE_SECRET")
                ),
                videoSize = 64_000_000_000L,
                filename = "Movie.2026.2160p.REMUX.LATINO-BTM.mkv",
                clearKeys = "00112233445566778899aabbccddeeff:CLEARKEY_HEX_SECRET"
            ),
            addonName = "Torrentio",
            addonLogo = null,
            sources = listOf("udp://tracker.secret.example.com:6969", "SOURCES_LIST_SECRET"),
            clientResolve = StreamClientResolve(
                type = "debrid",
                infoHash = "abcdef0123456789abcdef0123456789abcdef01",
                fileIdx = 1,
                magnetUri = "magnet:?xt=urn:btih:abcdef0123456789abcdef0123456789abcdef01&tr=http://MAGNET_SECRET",
                sources = listOf("wss://cr.example.com/CR_SOURCES_SECRET"),
                torrentName = "Movie.2026.2160p.REMUX.LATINO-BTM",
                filename = "Movie.2026.2160p.REMUX.LATINO-BTM.mkv",
                mediaType = "movie",
                mediaId = "tt1234567",
                mediaOnlyId = "tt1234567",
                title = "Movie",
                season = null,
                episode = null,
                service = "torbox",
                serviceIndex = 0,
                serviceExtension = null,
                isCached = true,
                stream = StreamClientResolveStream(
                    raw = StreamClientResolveRaw(
                        torrentName = "Movie.2026.2160p.REMUX.LATINO-BTM",
                        filename = "Movie.2026.2160p.REMUX.LATINO-BTM.mkv",
                        size = 64_000_000_000L,
                        folderSize = 64_000_000_000L,
                        tracker = "PRIVATE_TRACKER",
                        indexer = "INDEXER",
                        network = null,
                        parsed = StreamClientResolveParsed(
                            rawTitle = "Movie.2026.2160p.REMUX.LATINO-BTM",
                            parsedTitle = "Movie",
                            year = 2026,
                            resolution = "4k",
                            seasons = null,
                            episodes = null,
                            quality = "BluRay REMUX",
                            hdr = listOf("DV"),
                            codec = "hevc",
                            audio = listOf("AC3"),
                            channels = listOf("5.1"),
                            languages = listOf("es-419"),
                            group = "BTM",
                            network = null,
                            edition = null,
                            duration = null,
                            bitDepth = null,
                            extended = null,
                            theatrical = null,
                            remastered = null,
                            unrated = null
                        )
                    )
                )
            ),
            debridCacheStatus = StreamDebridCacheStatus(
                providerId = "torbox",
                providerName = "TorBox",
                state = StreamDebridCacheState.CACHED,
                cachedName = "Movie.2026.2160p.REMUX.LATINO-BTM.mkv",
                cachedSize = 64_000_000_000L
            ),
            badges = listOf(
                StreamBadge(
                    name = "🇲🇽 LATINO (Verificado)",
                    imageURL = "https://badge-secret.example.com/BADGE_IMAGE_SECRET.png",
                    tagColor = "#059669",
                    tagStyle = "",
                    textColor = "#FFFFFF",
                    borderColor = "#10B981"
                )
            ),
            nzbUrl = "https://nzb.example.com/get?apikey=NZB_URL_SECRET",
            servers = listOf("news.secret-server.example.com", "SERVERS_FIELD_SECRET"),
            serverTarget = ServerPlaybackTarget(
                item = ServerItemRef(connectionId = "SERVER_CONN_SECRET", itemId = "SERVER_ITEM_SECRET"),
                mediaSourceId = "SERVER_MEDIA_SECRET"
            )
        )

        val streamKey = NuvioEvents.streamKey(sensitiveStream)
        val probeSummary = StreamScreenSnapshot.summarizeProbe(
            StreamAudioProbeResult.Success(
                hasLatino = true,
                hasCastellano = false,
                detectedLanguages = listOf("es-419", "en"),
                tracks = listOf(
                    ProbeAudioTrack(
                        language = "spa",
                        languageBcp47 = "es-419",
                        name = "Español Latino",
                        codec = "A_AC3",
                        channels = 6,
                        trackNumber = 2
                    )
                ),
                provenance = ProbeProvenance.MKV_EBML,
                probedAtMs = 1_765_840_000_000L
            )
        )
        val feedback = (1..60).map { idx ->
            VerdictFeedbackEntry(
                nameHash = "hash$idx",
                releaseName = "Release.$idx https://leaky-feedback.example.com/FEEDBACK_SECRET",
                verdict = "VERIFIED",
                userSays = "WRONG",
                provenance = "MKV_EBML",
                ts = 1_765_840_000_000L + idx
            )
        }

        val jsonText = StreamScreenSnapshot.build(
            StreamScreenSnapshot.Input(
                appVersion = "1.1.0-latino.4",
                capturedAtMs = 1_765_840_123_000L,
                videoId = "tt1234567",
                contentType = "movie",
                selectedQuickFilter = StreamQuickFilter.LATINO_VERIFIED,
                selectedSortMode = StreamSortMode.MEJOR_CON_LATINO,
                latinAlternativeTitles = listOf("Película Secreta"),
                streams = listOf(sensitiveStream),
                cachedProbes = mapOf(streamKey to probeSummary),
                verdictFeedback = feedback,
                events = listOf("""{"t":1,"ev":"probe_start","msg":"https://leaky-event.example.com/EVENT_SECRET"}"""),
                violations = emptyList()
            )
        )

        val forbiddenSecrets = listOf(
            "URL_PATH_SECRET",
            "QUERY_APIKEY_SECRET",
            "QUERY_TOKEN_SECRET",
            "EXTERNAL_URL_SECRET",
            "NZB_URL_SECRET",
            "SERVERS_FIELD_SECRET",
            "SOURCES_LIST_SECRET",
            "PROXY_REQ_HEADER_SECRET",
            "PROXY_RES_COOKIE_SECRET",
            "CLEARKEY_HEX_SECRET",
            "MAGNET_SECRET",
            "CR_SOURCES_SECRET",
            "SERVER_CONN_SECRET",
            "SERVER_ITEM_SECRET",
            "SERVER_MEDIA_SECRET",
            "BADGE_IMAGE_SECRET",
            "EMBEDDED_TITLE_SECRET",
            "EMBEDDED_DESC_SECRET",
            "FEEDBACK_SECRET",
            "EVENT_SECRET",
            "leaky-title.example.com",
            "leaky-feedback.example.com",
            "leaky-event.example.com",
            "\"externalUrl\"",
            "\"nzbUrl\"",
            "\"proxyHeaders\"",
            "\"clearKeys\"",
            "\"magnetUri\"",
            "\"serverTarget\"",
            "\"servers\"",
            "\"sources\""
        )
        for (secret in forbiddenSecrets) {
            assertFalse("Sensitive secret leaked into snapshot JSON: $secret", jsonText.contains(secret))
        }

        // Round-trip through StreamBundleFixture preserves filter/sort fields and caps feedback at 50
        val loaded = StreamBundleFixture.parse(jsonText)
        assertEquals(1, loaded.bundle.schemaVersion)
        assertEquals(50, loaded.bundle.verdictFeedback.size)
        assertEquals("secret-cdn.example.com", loaded.bundle.streams.single().urlHost)

        val roundTripped = loaded.streams.single()
        assertEquals("group-latino-4k", roundTripped.behaviorHints?.bingeGroup)
        assertEquals("Movie.2026.2160p.REMUX.LATINO-BTM.mkv", roundTripped.behaviorHints?.filename)
        assertEquals(64_000_000_000L, roundTripped.behaviorHints?.videoSize)
        assertEquals("torbox", roundTripped.clientResolve?.service)
        assertEquals(true, roundTripped.clientResolve?.isCached)
        assertEquals(StreamDebridCacheState.CACHED, roundTripped.debridCacheStatus?.state)
        assertEquals(1, roundTripped.badges.size)

        val expectedFiltered = StreamListComputer.filterStreamsByQuickFilter(
            allStreams = listOf(sensitiveStream),
            addonFilter = null,
            quickFilter = StreamQuickFilter.LATINO_VERIFIED,
            latinAlternativeTitles = listOf("Película Secreta")
        )
        val replayedFiltered = StreamListComputer.filterStreamsByQuickFilter(
            allStreams = loaded.streams,
            addonFilter = null,
            quickFilter = StreamQuickFilter.LATINO_VERIFIED,
            latinAlternativeTitles = loaded.bundle.latinAlternativeTitles
        )
        assertEquals(expectedFiltered.size, replayedFiltered.size)
        assertEquals(expectedFiltered.single().addonName, replayedFiltered.single().addonName)
        assertEquals(expectedFiltered.single().infoHash, replayedFiltered.single().infoHash)
    }

    @Test
    fun `bundle server requires token and serves bundle and events`() {
        val server = DiagnosticsBundleServer.startOnAvailablePort(
            token = "AbCd1234",
            bundleProvider = { """{"schemaVersion":1,"streams":[]}""" },
            eventsProvider = { listOf("""{"ev":"screen_streams_loaded"}""") },
            startPort = 18096,
            maxAttempts = 10
        )
        assertNotNull(server)
        try {
            val port = server!!.listeningPort
            val denied = request("http://127.0.0.1:$port/bundle.json")
            assertEquals(403, denied.first)

            val wrongToken = request("http://127.0.0.1:$port/bundle.json?t=wrong")
            assertEquals(403, wrongToken.first)

            val bundleResp = request("http://127.0.0.1:$port/bundle.json?t=AbCd1234")
            assertEquals(200, bundleResp.first)
            assertTrue(bundleResp.second.contains("\"schemaVersion\":1"))

            val eventsResp = request("http://127.0.0.1:$port/events.jsonl?t=AbCd1234")
            assertEquals(200, eventsResp.first)
            assertTrue(eventsResp.second.contains("\"ev\":\"screen_streams_loaded\""))

            val indexResp = request("http://127.0.0.1:$port/?t=AbCd1234")
            assertEquals(200, indexResp.first)
            assertTrue(indexResp.second.contains("/bundle.json?t=AbCd1234"))
        } finally {
            server?.stop()
        }
    }

    private fun request(urlString: String): Pair<Int, String> {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5_000
            readTimeout = 5_000
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: ByteArrayInputStream(ByteArray(0)))
        val body = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        conn.disconnect()
        return code to body
    }
}

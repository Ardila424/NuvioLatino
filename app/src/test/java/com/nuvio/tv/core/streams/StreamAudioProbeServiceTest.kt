package com.nuvio.tv.core.streams

import com.nuvio.tv.core.debrid.DirectDebridResolveResult
import com.nuvio.tv.core.debrid.DirectDebridResolver
import com.nuvio.tv.core.diagnostics.NuvioEvents
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamClientResolve
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class StreamAudioProbeServiceTest {

    private class FakeAudioProbeCache : AudioProbeCache {
        val entries = mutableMapOf<String, StreamAudioProbeResult>()
        val packEntries = mutableMapOf<String, StreamAudioProbeResult.Success>()
        override suspend fun get(cacheKey: String): StreamAudioProbeResult? = entries[cacheKey]
        override suspend fun put(cacheKey: String, result: StreamAudioProbeResult) {
            entries[cacheKey] = result
        }
        override suspend fun getPack(infoHash: String): StreamAudioProbeResult.Success? =
            packEntries[infoHash.lowercase()]
        override suspend fun putPack(infoHash: String, result: StreamAudioProbeResult.Success) {
            packEntries[infoHash.lowercase()] = result
        }
    }

    private fun newService(
        cache: AudioProbeCache = FakeAudioProbeCache()
    ) = StreamAudioProbeService(
        directDebridResolver = mockk(relaxed = true),
        okHttpClient = OkHttpClient(),
        audioProbeCache = cache
    )

    private fun httpStream(url: String) = Stream(
        name = "Test stream",
        title = null,
        description = null,
        url = url,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = "test-addon",
        addonLogo = null
    )

    @Test
    fun `evaluateAudioTracks with es-419 BCP47 identifies latino and not castellano`() {
        val tracks = listOf(
            ProbeAudioTrack(language = "eng", languageBcp47 = "en", name = "Original", codec = "A_TRUEHD"),
            ProbeAudioTrack(language = "spa", languageBcp47 = "es-419", name = "BTM DD 5.1", codec = "A_AC3")
        )
        val result = newService().evaluateAudioTracks(tracks)
        assertTrue(result is StreamAudioProbeResult.Success)
        val success = result as StreamAudioProbeResult.Success
        assertTrue(success.hasLatino)
        assertFalse(success.hasCastellano)
        assertTrue(success.hasSpanish)
        assertTrue(success.detectedLanguages.contains("es-419"))
        assertTrue(success.detectedLanguages.contains("en"))
        assertEquals(tracks, success.tracks)
        assertEquals(ProbeProvenance.MKV_EBML, success.provenance)
    }

    @Test
    fun `evaluateAudioTracks with es-es BCP47 identifies castellano and not latino`() {
        val tracks = listOf(
            ProbeAudioTrack(language = "eng", languageBcp47 = "en", name = "Original", codec = "A_TRUEHD"),
            ProbeAudioTrack(language = "spa", languageBcp47 = "es-es", name = "Castellano 5.1", codec = "A_AC3")
        )
        val result = newService().evaluateAudioTracks(tracks)
        assertTrue(result is StreamAudioProbeResult.Success)
        val success = result as StreamAudioProbeResult.Success
        assertFalse(success.hasLatino)
        assertTrue(success.hasCastellano)
        assertTrue(success.hasSpanish)
    }

    @Test
    fun `evaluateAudioTracks recognizes LA and EU region abbreviations on Spanish tracks`() {
        val tracks = listOf(
            ProbeAudioTrack(language = "spa", languageBcp47 = "", name = "BTM DDP5.1 LA", codec = "A_EAC3"),
            ProbeAudioTrack(language = "spa", languageBcp47 = "", name = "BTM DDP5.1 EU", codec = "A_EAC3")
        )
        val result = newService().evaluateAudioTracks(tracks)
        assertTrue(result is StreamAudioProbeResult.Success)
        val success = result as StreamAudioProbeResult.Success
        assertTrue(success.hasLatino)
        assertTrue(success.hasCastellano)
    }

    @Test
    fun `evaluateAudioTracks recognizes MX marker on Spanish track`() {
        val tracks = listOf(
            ProbeAudioTrack(language = "spa", languageBcp47 = "", name = "BTM DDP5.1 MX", codec = "A_EAC3")
        )
        val result = newService().evaluateAudioTracks(tracks)
        assertTrue(result is StreamAudioProbeResult.Success)
        assertTrue((result as StreamAudioProbeResult.Success).hasLatino)
    }

    @Test
    fun `evaluateAudioTracks does not read LA or EU from non-Spanish tracks`() {
        val tracks = listOf(
            ProbeAudioTrack(language = "eng", languageBcp47 = "en", name = "LA Commentary", codec = "A_AAC"),
            ProbeAudioTrack(language = "fra", languageBcp47 = "fr", name = "EU Version", codec = "A_AAC")
        )
        val result = newService().evaluateAudioTracks(tracks)
        assertTrue(result is StreamAudioProbeResult.Success)
        val success = result as StreamAudioProbeResult.Success
        assertFalse(success.hasLatino)
        assertFalse(success.hasCastellano)
    }

    @Test
    fun `evaluateAudioTracks with non-spanish languages identifies no spanish`() {
        val tracks = listOf(
            ProbeAudioTrack(language = "eng", languageBcp47 = "en", name = "English", codec = "A_TRUEHD"),
            ProbeAudioTrack(language = "fra", languageBcp47 = "fr", name = "French", codec = "A_AC3"),
            ProbeAudioTrack(language = "deu", languageBcp47 = "de", name = "German", codec = "A_AC3")
        )
        val result = newService().evaluateAudioTracks(tracks)
        assertTrue(result is StreamAudioProbeResult.Success)
        val success = result as StreamAudioProbeResult.Success
        assertFalse(success.hasLatino)
        assertFalse(success.hasCastellano)
        assertFalse(success.hasSpanish)
        assertEquals(listOf("en", "fr", "de"), success.detectedLanguages)
    }

    @Test
    fun `evaluateAudioTracks with empty tracks returns Inconclusive`() {
        assertEquals(StreamAudioProbeResult.Inconclusive, newService().evaluateAudioTracks(emptyList()))
    }

    @Test
    fun `parseMkvAudioTracks parses synthesized EBML Tracks element`() {
        val service = newService()
        val parsed = service.parseMkvAudioTracks(buildMkvTracksElement())
        assertEquals(1, parsed.size)
        val track = parsed[0]
        assertEquals("spa", track.language)
        assertEquals("es-419", track.languageBcp47)
        assertEquals("Latino", track.name)

        val eval = service.evaluateAudioTracks(parsed)
        assertTrue(eval is StreamAudioProbeResult.Success)
        val success = eval as StreamAudioProbeResult.Success
        assertTrue(success.hasLatino)
        assertFalse(success.hasCastellano)
    }

    @Test
    fun `probe returns verified MKV verdict from a header-only range request`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setBody(Buffer().write(ebmlHeader + buildMkvTracksElement()))
            )

            val result = newService().probeStreamAudio(
                httpStream(server.url("/movie.mkv").toString())
            )

            assertTrue(result is StreamAudioProbeResult.Success)
            val success = result as StreamAudioProbeResult.Success
            assertTrue(success.hasLatino)
            assertEquals(ProbeProvenance.MKV_EBML, success.provenance)
            assertEquals(1, success.tracks.size)

            val request = server.takeRequest()
            assertEquals("bytes=0-262143", request.getHeader("Range"))
        }
    }

    @Test
    fun `probe returns Inconclusive for a non-container body`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("this is not a media container")
            )

            val result = newService().probeStreamAudio(
                httpStream(server.url("/unknown.bin").toString())
            )

            assertEquals(StreamAudioProbeResult.Inconclusive, result)
        }
    }

    @Test
    fun `probe returns RateLimited on 429 and stops further requests during cooldown`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(429)
                    .setHeader("Retry-After", "30")
            )
            // Fallback in case the implementation wrongly retries instead of
            // respecting the cooldown (would otherwise block the test).
            server.enqueue(MockResponse().setResponseCode(200).setBody("nope"))

            val service = newService()
            val first = service.probeStreamAudio(httpStream(server.url("/a.mkv").toString()))

            assertTrue(first is StreamAudioProbeResult.RateLimited)
            val limited = first as StreamAudioProbeResult.RateLimited
            assertEquals(429, limited.httpCode)
            assertEquals(30_000L, limited.retryAfterMs)

            val second = service.probeStreamAudio(httpStream(server.url("/b.mkv").toString()))
            assertTrue(second is StreamAudioProbeResult.RateLimited)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `probe returns RateLimited on 403 forbidden`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))

            val result = newService().probeStreamAudio(
                httpStream(server.url("/expired.mkv").toString())
            )

            assertTrue(result is StreamAudioProbeResult.RateLimited)
            assertEquals(403, (result as StreamAudioProbeResult.RateLimited).httpCode)
        }
    }

    @Test
    fun `probe caches terminal results and does not refetch`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setBody(Buffer().write(ebmlHeader + buildMkvTracksElement()))
            )

            val service = newService()
            val stream = httpStream(server.url("/cached.mkv").toString())
            val first = service.probeStreamAudio(stream)
            val second = service.probeStreamAudio(stream)

            assertTrue(first is StreamAudioProbeResult.Success)
            assertTrue(second is StreamAudioProbeResult.Success)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `second service instance reuses the persistent cache`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setBody(Buffer().write(ebmlHeader + buildMkvTracksElement()))
            )
            // Fallback so a wrong second request fails fast instead of hanging.
            server.enqueue(MockResponse().setResponseCode(200).setBody("nope"))

            val cache = FakeAudioProbeCache()
            val stream = httpStream(server.url("/persisted.mkv").toString())

            val first = newService(cache).probeStreamAudio(stream)
            val second = newService(cache).probeStreamAudio(stream)

            assertTrue(first is StreamAudioProbeResult.Success)
            assertTrue(second is StreamAudioProbeResult.Success)
            assertEquals(1, server.requestCount)
            assertEquals(1, cache.entries.size)
        }
    }

    @Test
    fun `inconclusive results are persisted so they are not refetched`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setBody("not a container"))

            val cache = FakeAudioProbeCache()
            val service = newService(cache)
            val stream = httpStream(server.url("/plain.bin").toString())

            val first = service.probeStreamAudio(stream)
            val second = service.probeStreamAudio(stream)

            assertEquals(StreamAudioProbeResult.Inconclusive, first)
            assertEquals(StreamAudioProbeResult.Inconclusive, second)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `probe verifies HLS master playlist languages`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        #EXTM3U
                        #EXT-X-MEDIA:TYPE=AUDIO,NAME="Latino",LANGUAGE="es-419",DEFAULT=YES
                        """.trimIndent()
                    )
            )

            val result = newService().probeStreamAudio(
                httpStream(server.url("/master.m3u8").toString())
            )

            assertTrue(result is StreamAudioProbeResult.Success)
            val success = result as StreamAudioProbeResult.Success
            assertTrue(success.hasLatino)
            assertEquals(ProbeProvenance.HLS_PLAYLIST, success.provenance)
        }
    }

    @Test
    fun `probe verifies faststart MP4 audio track`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setBody(Buffer().write(mp4WithAudio(language = "spa", codec = "ac-3")))
            )

            val result = newService().probeStreamAudio(
                httpStream(server.url("/movie.mp4").toString())
            )

            assertTrue(result is StreamAudioProbeResult.Success)
            val success = result as StreamAudioProbeResult.Success
            assertTrue(success.hasCastellano)
            assertEquals(ProbeProvenance.MP4_MOOV, success.provenance)
            assertEquals("ac-3", success.tracks.single().codec)
        }
    }

    @Test
    fun `rate limit on one host does not block another host`() = runBlocking {
        MockWebServer().use { limitedServer ->
            MockWebServer().use { healthyServer ->
                limitedServer.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "60"))
                healthyServer.enqueue(
                    MockResponse()
                        .setResponseCode(206)
                        .setBody(Buffer().write(ebmlHeader + buildMkvTracksElement()))
                )

                // Cooldown is keyed by host name (not port), so the two loopback servers
                // must be reached through different host names.
                val limitedUrl = { path: String ->
                    limitedServer.url(path).newBuilder().host("127.0.0.1").build().toString()
                }
                val healthyUrl = healthyServer.url("/ok.mkv").newBuilder().host("localhost").build().toString()

                val service = newService()
                val first = service.probeStreamAudio(httpStream(limitedUrl("/a.mkv")))
                assertTrue(first is StreamAudioProbeResult.RateLimited)

                // Same server is cooled down, different host succeeds
                val retrySame = service.probeStreamAudio(httpStream(limitedUrl("/b.mkv")))
                assertTrue(retrySame is StreamAudioProbeResult.RateLimited)
                assertEquals(1, limitedServer.requestCount)

                val otherHost = service.probeStreamAudio(httpStream(healthyUrl))
                assertTrue(otherHost is StreamAudioProbeResult.Success)
                assertEquals(1, healthyServer.requestCount)
            }
        }
    }

    @Test
    fun `debrid api RateLimited puts provider in cooldown without further resolver calls`() = runBlocking {
        val resolver = mockk<DirectDebridResolver>(relaxed = true)
        coEvery { resolver.shouldResolveToPlayableStream(any()) } returns true
        coEvery { resolver.cachedPlayableStream(any(), any(), any()) } returns null
        coEvery { resolver.activeProviderIdFor(any()) } returns "torbox"
        coEvery { resolver.resolve(any(), any(), any()) } returns DirectDebridResolveResult.RateLimited(
            providerId = "torbox",
            httpCode = 429,
            retryAfterMs = 30_000L
        )

        val service = StreamAudioProbeService(
            directDebridResolver = resolver,
            okHttpClient = OkHttpClient(),
            audioProbeCache = FakeAudioProbeCache()
        )
        fun torboxStream(hash: String) = httpStream("").copy(
            url = null,
            clientResolve = StreamClientResolve(
                type = "debrid", infoHash = hash, fileIdx = 0, magnetUri = null, sources = null,
                torrentName = null, filename = null, mediaType = "movie", mediaId = "tt1",
                mediaOnlyId = "tt1", title = null, season = null, episode = null,
                service = "torbox", serviceIndex = 0, serviceExtension = "TB", isCached = true
            )
        )

        val first = service.probeStreamAudio(torboxStream("hash1"))
        val second = service.probeStreamAudio(torboxStream("hash2"))
        assertTrue(first is StreamAudioProbeResult.RateLimited)
        assertTrue(second is StreamAudioProbeResult.RateLimited)
        coVerify(exactly = 1) { resolver.resolve(any(), any(), any()) }
    }

    @Test
    fun `concurrent probes for same stream coalesce to a single network call`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setBody(Buffer().write(ebmlHeader + buildMkvTracksElement()))
                    .setHeadersDelay(150, java.util.concurrent.TimeUnit.MILLISECONDS)
            )

            val service = newService()
            val stream = httpStream(server.url("/same.mkv").toString())
            val results = listOf(
                async { service.probeStreamAudio(stream) },
                async { service.probeStreamAudio(stream) }
            ).awaitAll()

            assertTrue(results.all { it is StreamAudioProbeResult.Success })
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `parseMkvAudioTracks reads TrackNumber 0xD7`() {
        val trackEntryContent = ByteArrayOutputStream().apply {
            write(byteArrayOf(0xD7.toByte(), 0x81.toByte(), 0x03.toByte())) // TrackNumber = 3
            write(byteArrayOf(0x83.toByte(), 0x81.toByte(), 0x02.toByte())) // TrackType = 2 (audio)
            write(byteArrayOf(0x22.toByte(), 0xB5.toByte(), 0x9C.toByte(), 0x83.toByte()))
            write("spa".toByteArray(Charsets.ISO_8859_1))
            write(byteArrayOf(0x22.toByte(), 0xB5.toByte(), 0x9D.toByte(), 0x86.toByte()))
            write("es-419".toByteArray(Charsets.UTF_8))
            write(byteArrayOf(0x53.toByte(), 0x6E.toByte(), 0x86.toByte()))
            write("Latino".toByteArray(Charsets.UTF_8))
        }.toByteArray()
        val trackEntryBytes = ByteArrayOutputStream().apply {
            write(0xAE)
            write(0x80 or trackEntryContent.size)
            write(trackEntryContent)
        }.toByteArray()
        val tracksElement = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x16, 0x54, 0xAE.toByte(), 0x6B))
            write(0x80 or trackEntryBytes.size)
            write(trackEntryBytes)
        }.toByteArray()

        val parsed = newService().parseMkvAudioTracks(ebmlHeader + tracksElement)
        assertEquals(1, parsed.size)
        assertEquals(3, parsed.first().trackNumber)
        assertEquals("Latino", parsed.first().name)
    }

    @Test
    fun `inheritedPackResult shares verdict across pack episodes only when season is present and key not cached`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setBody(Buffer().write(ebmlHeader + buildMkvTracksElement()))
            )

            val service = newService()
            val ep1 = httpStream(server.url("/ep1.mkv").toString()).copy(
                infoHash = "PACKHASH123",
                fileIdx = 0,
                behaviorHints = com.nuvio.tv.domain.model.StreamBehaviorHints(
                    notWebReady = null,
                    bingeGroup = null,
                    countryWhitelist = null,
                    proxyHeaders = null,
                    videoSize = 10_000_000L
                )
            )
            val ep2SamePack = ep1.copy(
                url = server.url("/ep2.mkv").toString(),
                fileIdx = 1,
                behaviorHints = ep1.behaviorHints?.copy(videoSize = 11_000_000L)
            )

            val probeRes = service.probeStreamAudio(ep1, season = 1, episode = 1)
            assertTrue(probeRes is StreamAudioProbeResult.Success)

            // Movie (season == null) does not inherit pack verdict
            assertEquals(null, service.inheritedPackResult(ep2SamePack, season = null))
            // Already-cached episode 1 does not fall back to inherited
            assertEquals(null, service.inheritedPackResult(ep1, season = 1))
            // Episode 2 of the same pack inherits without hitting network
            val inherited = service.inheritedPackResult(ep2SamePack, season = 1)
            assertTrue(inherited != null && inherited.hasLatino)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `follows MKV SeekHead past 256KB with single extra CDN read and no extra debrid resolve`() = runBlocking {
        val tracksBody = buildMkvTracksElement()
        val tracksFileOffset = 270_000L
        val headPayload = buildMkvSeekHeadHeader(tracksFileOffset)
        val paddedHead = headPayload + ByteArray(262_144 - headPayload.size)

        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val range = request.getHeader("Range").orEmpty()
                    return if (range == "bytes=0-262143") {
                        MockResponse().setResponseCode(206).setBody(Buffer().write(paddedHead))
                    } else if (range.startsWith("bytes=$tracksFileOffset-")) {
                        MockResponse().setResponseCode(206).setBody(Buffer().write(tracksBody))
                    } else {
                        MockResponse().setResponseCode(416)
                    }
                }
            }

            val resolver = mockk<DirectDebridResolver>(relaxed = true)
            coEvery { resolver.shouldResolveToPlayableStream(any()) } returns true
            coEvery { resolver.activeProviderIdFor(any()) } returns "torbox"
            coEvery { resolver.cachedPlayableStream(any(), any(), any()) } returns null
            coEvery { resolver.resolve(any(), any(), any()) } returns
                DirectDebridResolveResult.Success(
                    url = server.url("/movie.mkv").toString(),
                    filename = "movie.mkv",
                    videoSize = null
                )

            val service = StreamAudioProbeService(
                directDebridResolver = resolver,
                okHttpClient = OkHttpClient(),
                audioProbeCache = FakeAudioProbeCache()
            )
            val debridStream = httpStream("https://addon.example/placeholder").copy(
                url = null,
                infoHash = "seekheadhash1",
                clientResolve = StreamClientResolve(
                    type = "debrid",
                    infoHash = "seekheadhash1",
                    fileIdx = 0,
                    magnetUri = null,
                    sources = null,
                    torrentName = null,
                    filename = null,
                    mediaType = null,
                    mediaId = null,
                    mediaOnlyId = null,
                    title = null,
                    season = null,
                    episode = null,
                    service = "torbox",
                    serviceIndex = null,
                    serviceExtension = null,
                    isCached = true
                )
            )

            val result = service.probeStreamAudio(debridStream)
            assertTrue("Expected Success, got $result", result is StreamAudioProbeResult.Success)
            assertTrue((result as StreamAudioProbeResult.Success).hasLatino)
            assertEquals(2, server.requestCount)
            coVerify(exactly = 1) { resolver.resolve(any(), any(), any()) }
        }
    }

    @Test
    fun `html response returns Inconclusive with not_media reason and content-type plus hex`() = runBlocking {
        NuvioEvents.resetForTest()
        NuvioEvents.debugBuildProvider = { false }
        NuvioEvents.settingEnabled = true
        NuvioEvents.logSink = {}
        try {
            MockWebServer().use { server ->
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("<html><body>Downloading torrent...</body></html>")
                )

                val result = newService().probeStreamAudio(httpStream(server.url("/downloading").toString()))
                assertEquals(StreamAudioProbeResult.Inconclusive, result)

                val verdict = NuvioEvents.snapshot().last { it.contains("\"ev\":\"probe_verdict\"") }
                assertTrue(verdict.contains("\"reason\":\"not_media\""))
                assertTrue(verdict.contains("text/html"))
                assertTrue(verdict.contains("3c68746d"))
            }
        } finally {
            NuvioEvents.resetForTest()
        }
    }

    @Test
    fun `http 404 returns Inconclusive with http_404 reason`() = runBlocking {
        NuvioEvents.resetForTest()
        NuvioEvents.debugBuildProvider = { false }
        NuvioEvents.settingEnabled = true
        NuvioEvents.logSink = {}
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(404).setBody("Not found"))

                val service = newService()
                val stream = httpStream(server.url("/missing.mkv").toString())
                val result = service.probeStreamAudio(stream)
                assertEquals(StreamAudioProbeResult.Inconclusive, result)

                val verdict = NuvioEvents.snapshot().last { it.contains("\"ev\":\"probe_verdict\"") }
                assertTrue(verdict.contains("\"reason\":\"http_404\""))
                assertEquals("http_404", service.lastInconclusiveReason(stream))
            }
        } finally {
            NuvioEvents.resetForTest()
        }
    }

    @Test
    fun `lastInconclusiveReason stores latest reason per stream and clears on success`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(206).setBody(Buffer().write(ebmlHeader + buildMkvTracksElement())))

            val service = newService()
            val stream = httpStream(server.url("/retry.mkv").toString())

            assertEquals(null, service.lastInconclusiveReason(stream))
            assertEquals(StreamAudioProbeResult.Inconclusive, service.probeStreamAudio(stream))
            assertEquals("http_404", service.lastInconclusiveReason(stream))

            val success = service.probeStreamAudio(stream, forceRefresh = true)
            assertTrue(success is StreamAudioProbeResult.Success)
            assertEquals(null, service.lastInconclusiveReason(stream))
        }
    }

    @Test
    fun `absurd SeekHead offset beyond 2GB is rejected without extra request`() = runBlocking {
        NuvioEvents.resetForTest()
        NuvioEvents.debugBuildProvider = { false }
        NuvioEvents.settingEnabled = true
        NuvioEvents.logSink = {}
        try {
            val headPayload = buildMkvSeekHeadHeader(3_000_000_000L)
            MockWebServer().use { server ->
                server.enqueue(
                    MockResponse()
                        .setResponseCode(206)
                        .setBody(Buffer().write(headPayload))
                )

                val result = newService().probeStreamAudio(httpStream(server.url("/badseek.mkv").toString()))
                assertEquals(StreamAudioProbeResult.Inconclusive, result)
                assertEquals(1, server.requestCount)

                val verdict = NuvioEvents.snapshot().last { it.contains("\"ev\":\"probe_verdict\"") }
                assertTrue(verdict.contains("\"reason\":\"mkv_no_tracks_in_header\""))
            }
        } finally {
            NuvioEvents.resetForTest()
        }
    }

    private fun buildMkvSeekHeadHeader(tracksAbsoluteOffset: Long): ByteArray {
        val segmentDataStart = 4L + 4L + 8L // ebmlHeader(4 bytes) + SegmentID(4) + 8-byte VINT size
        val relativeSeekPos = tracksAbsoluteOffset - segmentDataStart
        check(relativeSeekPos >= 0L)

        val seekPosBytes = byteArrayOf(
            ((relativeSeekPos ushr 24) and 0xFF).toByte(),
            ((relativeSeekPos ushr 16) and 0xFF).toByte(),
            ((relativeSeekPos ushr 8) and 0xFF).toByte(),
            (relativeSeekPos and 0xFF).toByte()
        )
        val seekEntryContent = ByteArrayOutputStream().apply {
            // SeekID = 0x53AB (len 4): 0x16 0x54 0xAE 0x6B (Tracks)
            write(byteArrayOf(0x53, 0xAB.toByte(), 0x84.toByte(), 0x16, 0x54, 0xAE.toByte(), 0x6B))
            // SeekPosition = 0x53AC (len 4)
            write(byteArrayOf(0x53, 0xAC.toByte(), 0x84.toByte()))
            write(seekPosBytes)
        }.toByteArray()
        val seekEntry = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x4D, 0xBB.toByte()))
            write(0x80 or seekEntryContent.size)
            write(seekEntryContent)
        }.toByteArray()
        val seekHead = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x11, 0x4D, 0x9B.toByte(), 0x74))
            write(0x80 or seekEntry.size)
            write(seekEntry)
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            write(ebmlHeader)
            write(byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67))
            write(byteArrayOf(0x01, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
            write(seekHead)
        }.toByteArray()
    }

    private fun mp4WithAudio(language: String, codec: String): ByteArray {
        fun u32(value: Int) = byteArrayOf(
            (value ushr 24).toByte(),
            (value ushr 16).toByte(),
            (value ushr 8).toByte(),
            value.toByte()
        )

        fun box(type: String, content: ByteArray): ByteArray =
            ByteArrayOutputStream().apply {
                write(u32(8 + content.size))
                write(type.toByteArray(Charsets.US_ASCII))
                write(content)
            }.toByteArray()

        fun fullBox(type: String, payload: ByteArray) =
            box(type, byteArrayOf(0, 0, 0, 0) + payload)

        val lang = ((language[0].code - 0x60) shl 10) or
            ((language[1].code - 0x60) shl 5) or
            (language[2].code - 0x60)
        val mdhd = fullBox(
            "mdhd",
            ByteArray(4) + ByteArray(4) + u32(1_000) + ByteArray(4) +
                byteArrayOf((lang shr 8).toByte(), lang.toByte())
        )
        val hdlr = fullBox(
            "hdlr",
            ByteArray(4) + "soun".toByteArray(Charsets.US_ASCII) + ByteArray(12) + byteArrayOf(0)
        )
        val stsd = fullBox("stsd", u32(1) + box(codec, ByteArray(8)))
        val mdia = box("mdia", mdhd + hdlr + box("minf", box("stbl", stsd)))

        return box(
            "ftyp",
            "isom".toByteArray(Charsets.US_ASCII) + u32(0x200) +
                "isomiso2".toByteArray(Charsets.US_ASCII)
        ) + box("moov", box("trak", mdia))
    }

    private companion object {
        val ebmlHeader = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())

        /**
         * Minimal Tracks element containing one audio TrackEntry:
         * TrackType=2, Language="spa", LanguageBCP47="es-419", Name="Latino".
         */
        fun buildMkvTracksElement(): ByteArray {
            val trackEntryContent = ByteArrayOutputStream().apply {
                write(byteArrayOf(0x83.toByte(), 0x81.toByte(), 0x02.toByte()))
                write(byteArrayOf(0x22.toByte(), 0xB5.toByte(), 0x9C.toByte(), 0x83.toByte()))
                write("spa".toByteArray(Charsets.ISO_8859_1))
                write(byteArrayOf(0x22.toByte(), 0xB5.toByte(), 0x9D.toByte(), 0x86.toByte()))
                write("es-419".toByteArray(Charsets.UTF_8))
                write(byteArrayOf(0x53.toByte(), 0x6E.toByte(), 0x86.toByte()))
                write("Latino".toByteArray(Charsets.UTF_8))
            }.toByteArray()

            val trackEntryBytes = ByteArrayOutputStream().apply {
                write(0xAE)
                write(0x80 or trackEntryContent.size)
                write(trackEntryContent)
            }.toByteArray()

            return ByteArrayOutputStream().apply {
                write(byteArrayOf(0x16, 0x54, 0xAE.toByte(), 0x6B))
                write(0x80 or trackEntryBytes.size)
                write(trackEntryBytes)
            }.toByteArray()
        }
    }
}

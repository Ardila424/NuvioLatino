package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.R
import com.nuvio.tv.core.latino.ReleaseGroupLatinoStats
import com.nuvio.tv.core.streams.ProbeAudioTrack
import com.nuvio.tv.core.streams.ProbeProvenance
import com.nuvio.tv.core.streams.Reason
import com.nuvio.tv.core.streams.StreamAudioProbeResult
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.StreamClientResolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VerdictExplainerTest {

    @Test
    fun `probed level lists tracks and marks chosen latino track`() {
        val stream = baseStream(name = "[TB] Movie.2024.REMUX", service = "torbox")
        val probed = StreamAudioProbeResult.Success(
            hasLatino = true,
            hasCastellano = true,
            detectedLanguages = listOf("en", "es-es", "es-419"),
            tracks = listOf(
                ProbeAudioTrack("eng", "en", "English", "A_TRUEHD", channels = 8, trackNumber = 1),
                ProbeAudioTrack("spa", "es-es", "Castellano", "A_AC3", channels = 6, trackNumber = 2),
                ProbeAudioTrack("spa", "es-419", "Latino", "A_AC3", channels = 6, trackNumber = 3)
            ),
            provenance = ProbeProvenance.MKV_EBML,
            probedAtMs = 1_700_000_000_000L
        )

        val explanation = VerdictExplainer.explain(stream, cached = probed)

        assertEquals(VerdictLevel.PROBED, explanation.level)
        assertEquals(ProbeProvenance.MKV_EBML, explanation.provenance)
        assertEquals("torbox", explanation.provider)
        assertEquals(1_700_000_000_000L, explanation.probedAtMs)
        assertEquals(3, explanation.trackLines.size)
        assertEquals(Reason.CLASSIFIED, explanation.latinoPick?.reason)
        assertTrue(explanation.trackLines[2].contains("▶ se reproducirá"))
        assertTrue(!explanation.trackLines[1].contains("▶ se reproducirá"))
    }

    @Test
    fun `inherited pack level uses inherited tracks when cached probe is absent`() {
        val stream = baseStream(name = "Series.S01E02.REMUX", service = "torbox")
        val inherited = StreamAudioProbeResult.Success(
            hasLatino = true,
            hasCastellano = false,
            detectedLanguages = listOf("es-419"),
            tracks = listOf(
                ProbeAudioTrack("spa", "es-419", "Latino", "A_EAC3", channels = 6, trackNumber = 2)
            ),
            provenance = ProbeProvenance.MKV_EBML,
            probedAtMs = 1_700_000_000_000L
        )

        val explanation = VerdictExplainer.explain(stream, cached = null, inherited = inherited)

        assertEquals(VerdictLevel.INHERITED_PACK, explanation.level)
        assertEquals(1, explanation.trackLines.size)
        assertTrue(explanation.trackLines[0].contains("▶ se reproducirá"))
    }

    @Test
    fun `by name level detects explicit marker`() {
        val stream = baseStream(name = "Movie.2024.1080p.LATAM.WEB-DL", service = "torbox")

        val explanation = VerdictExplainer.explain(stream, cached = null)

        assertEquals(VerdictLevel.BY_NAME, explanation.level)
        assertEquals(ProbeProvenance.NAME_HEURISTIC, explanation.provenance)
        assertNotNull(explanation.nameMarker)
        assertTrue(explanation.trackLines.isEmpty())
    }

    @Test
    fun `none level when no probe, pack, or name marker exists`() {
        val stream = baseStream(name = "Movie.2024.1080p.English.WEB-DL", service = null)

        val explanation = VerdictExplainer.explain(stream, cached = null)

        assertEquals(VerdictLevel.NONE, explanation.level)
        assertNull(explanation.provenance)
        assertNull(explanation.nameMarker)
        assertTrue(explanation.trackLines.isEmpty())
    }

    @Test
    fun `two generic spanish tracks report ambiguous notice with null picker`() {
        val stream = baseStream(name = "Movie.2024.REMUX-BTM", service = "torbox")
        val probed = StreamAudioProbeResult.Success(
            hasLatino = false,
            hasCastellano = true,
            detectedLanguages = listOf("en", "spa", "spa"),
            tracks = listOf(
                ProbeAudioTrack("eng", "en", "English", "A_TRUEHD", channels = 8, trackNumber = 1),
                ProbeAudioTrack("spa", "es", "Español", "A_AC3", channels = 6, trackNumber = 2),
                ProbeAudioTrack("spa", "es", "Español", "A_AC3", channels = 6, trackNumber = 3)
            ),
            provenance = ProbeProvenance.MKV_EBML
        )

        val explanation = VerdictExplainer.explain(stream, cached = probed)

        assertNull(explanation.latinoPick)
        assertEquals(2, explanation.ambiguousSpanishTrackCount)
    }

    @Test
    fun `probe eligibility blocks uncached debrid markers and uncached debrid resolve`() {
        val uncachedMarker = baseStream(name = "[TB⬇] Movie.2024.REMUX-BTM", service = "torbox")
        val uncachedDebrid = baseStream(name = "Movie.2024.REMUX-BTM", service = "torbox", isCached = false)

        val exp1 = VerdictExplainer.explain(uncachedMarker, cached = null)
        val exp2 = VerdictExplainer.explain(uncachedDebrid, cached = null)

        assertFalse(exp1.canProbe)
        assertEquals(CannotProbeReason.UNCACHED_MARKER, exp1.cannotProbeReason)
        assertFalse(exp2.canProbe)
        assertEquals(CannotProbeReason.NOT_CACHED_DEBRID, exp2.cannotProbeReason)
    }

    @Test
    fun `group stats are surfaced only when samples exist`() {
        val stream = baseStream(name = "Movie.2024.2160p.REMUX-BTM", service = "torbox")
        val stats = mapOf("btm" to ReleaseGroupLatinoStats.GroupStat(latino = 9, noLatino = 1))

        val withStats = VerdictExplainer.explain(stream, cached = null, groupStats = stats)
        val withoutStats = VerdictExplainer.explain(stream, cached = null, groupStats = emptyMap())

        assertEquals(GroupStatSummary(group = "BTM", latinoCount = 9, totalCount = 10), withStats.groupStat)
        assertNull(withoutStats.groupStat)
    }

    @Test
    fun `maps every inconclusive reason to user-friendly string resource`() {
        assertEquals(
            InconclusiveUiMessage(R.string.verdict_reason_timeout),
            VerdictExplainer.inconclusiveMessage("timeout")
        )
        assertEquals(
            InconclusiveUiMessage(R.string.verdict_reason_http_error, httpCode = 404),
            VerdictExplainer.inconclusiveMessage("http_404")
        )
        assertEquals(
            InconclusiveUiMessage(R.string.verdict_reason_http_error, httpCode = 503),
            VerdictExplainer.inconclusiveMessage("http_503")
        )
        assertEquals(
            InconclusiveUiMessage(R.string.verdict_reason_not_media),
            VerdictExplainer.inconclusiveMessage("not_media")
        )
        assertEquals(
            InconclusiveUiMessage(R.string.verdict_reason_no_tracks_in_header),
            VerdictExplainer.inconclusiveMessage("mkv_no_tracks_in_header")
        )
        assertEquals(
            InconclusiveUiMessage(R.string.verdict_reason_no_tracks_in_header),
            VerdictExplainer.inconclusiveMessage("mp4_no_moov")
        )
        assertEquals(
            InconclusiveUiMessage(R.string.verdict_reason_hls_no_audio),
            VerdictExplainer.inconclusiveMessage("hls_no_audio")
        )
        assertEquals(
            InconclusiveUiMessage(R.string.verdict_reason_parse_error),
            VerdictExplainer.inconclusiveMessage("parse_error")
        )
        assertEquals(
            InconclusiveUiMessage(R.string.verdict_reason_no_playable_url),
            VerdictExplainer.inconclusiveMessage("no_playable_url")
        )
        assertNull(VerdictExplainer.inconclusiveMessage(null))
        assertNull(VerdictExplainer.inconclusiveMessage("unknown_custom"))
    }

    private fun baseStream(name: String, service: String?, isCached: Boolean = true) = Stream(
        name = name,
        title = null,
        description = null,
        url = "https://cdn.example/video.mkv",
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(
            notWebReady = null,
            bingeGroup = null,
            countryWhitelist = null,
            proxyHeaders = null
        ),
        addonName = "Torrentio",
        addonLogo = null,
        clientResolve = service?.let {
            StreamClientResolve(
                type = "debrid",
                infoHash = null,
                fileIdx = null,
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
                service = it,
                serviceIndex = null,
                serviceExtension = null,
                isCached = isCached
            )
        }
    )
}

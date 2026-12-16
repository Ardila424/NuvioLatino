package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LatinoAudioHintMatcherTest {

    @Test
    fun `matches by Exo trackId`() {
        val tracks = listOf(
            AudioTrackRef(index = 0, trackId = "2", srcId = null),
            AudioTrackRef(index = 1, trackId = "4", srcId = null)
        )
        val hint = LatinoAudioHint(
            trackNumber = 4,
            ordinal = 0,
            totalAudioTracks = 3,
            name = "Latino",
            reason = "CLASSIFIED",
            streamKey = "abc123"
        )

        assertEquals(1, LatinoAudioHintMatcher.match(tracks, hint))
    }

    @Test
    fun `matches by mpv srcId`() {
        val tracks = listOf(
            AudioTrackRef(index = 0, trackId = "1", srcId = 2),
            AudioTrackRef(index = 1, trackId = "2", srcId = 5)
        )
        val hint = LatinoAudioHint(
            trackNumber = 5,
            ordinal = 0,
            totalAudioTracks = 3,
            name = "Latino",
            reason = "CLASSIFIED",
            streamKey = "abc123"
        )

        assertEquals(1, LatinoAudioHintMatcher.match(tracks, hint))
    }

    @Test
    fun `mpv per-type id is never compared with the container track number`() {
        // MKV audio tracks 2, 3, 4 -> mpv audio ids 1, 2, 3. Latino is MKV track 3 (mpv id 2).
        val tracks = listOf(
            AudioTrackRef(index = 0, trackId = "1", srcId = 2),
            AudioTrackRef(index = 1, trackId = "2", srcId = 3),
            AudioTrackRef(index = 2, trackId = "3", srcId = 4)
        )
        val hint = LatinoAudioHint(
            trackNumber = 3,
            ordinal = 1,
            totalAudioTracks = 3,
            name = "Latino",
            reason = "CLASSIFIED",
            streamKey = "abc123"
        )

        assertEquals(1, LatinoAudioHintMatcher.match(tracks, hint))
    }

    @Test
    fun `falls back to ordinal when total audio tracks matches`() {
        val tracks = listOf(
            AudioTrackRef(index = 0, trackId = null, srcId = null),
            AudioTrackRef(index = 1, trackId = null, srcId = null),
            AudioTrackRef(index = 2, trackId = null, srcId = null)
        )
        val hint = LatinoAudioHint(
            trackNumber = null,
            ordinal = 2,
            totalAudioTracks = 3,
            name = "Latino",
            reason = "BY_ELIMINATION",
            streamKey = "abc123"
        )

        assertEquals(2, LatinoAudioHintMatcher.match(tracks, hint))
    }

    @Test
    fun `returns null when falling back to ordinal and total audio tracks differs`() {
        val tracks = listOf(
            AudioTrackRef(index = 0, trackId = null, srcId = null),
            AudioTrackRef(index = 1, trackId = null, srcId = null)
        )
        val hint = LatinoAudioHint(
            trackNumber = null,
            ordinal = 1,
            totalAudioTracks = 3,
            name = "Latino",
            reason = "CLASSIFIED",
            streamKey = "abc123"
        )

        assertNull(LatinoAudioHintMatcher.match(tracks, hint))
    }
}

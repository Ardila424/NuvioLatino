package com.nuvio.tv.core.streams

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LatinoTrackPickerTest {

    @Test
    fun `picks latino track over castellano`() {
        val tracks = listOf(
            ProbeAudioTrack(language = "eng", languageBcp47 = "en", name = "English", codec = "A_TRUEHD", channels = 8, trackNumber = 2),
            ProbeAudioTrack(language = "spa", languageBcp47 = "es-es", name = "Castellano", codec = "A_AC3", channels = 6, trackNumber = 3),
            ProbeAudioTrack(language = "spa", languageBcp47 = "es-419", name = "Latino", codec = "A_AC3", channels = 6, trackNumber = 4)
        )

        val pick = LatinoTrackPicker.pick(tracks)
        assertNotNull(pick)
        assertEquals(4, pick?.trackNumber)
        assertEquals(2, pick?.ordinal)
        assertEquals(3, pick?.totalAudioTracks)
        assertEquals(Reason.CLASSIFIED, pick?.reason)
    }

    @Test
    fun `among two latino tracks picks highest channel count`() {
        val tracks = listOf(
            ProbeAudioTrack(language = "spa", languageBcp47 = "es-419", name = "Latino 2.0", codec = "A_AC3", channels = 2, isDefault = true, trackNumber = 2),
            ProbeAudioTrack(language = "spa", languageBcp47 = "es-mx", name = "Latino 5.1", codec = "A_EAC3", channels = 6, isDefault = false, trackNumber = 3)
        )

        val pick = LatinoTrackPicker.pick(tracks)
        assertNotNull(pick)
        assertEquals(3, pick?.trackNumber)
        assertEquals(1, pick?.ordinal)
        assertEquals(Reason.CLASSIFIED, pick?.reason)
    }

    @Test
    fun `castellano plus generic spanish picks non-castellano by elimination`() {
        val tracks = listOf(
            ProbeAudioTrack(language = "spa", languageBcp47 = "es-es", name = "Español España", codec = "A_AC3", channels = 6, trackNumber = 2),
            ProbeAudioTrack(language = "spa", languageBcp47 = "es", name = "Español", codec = "A_AC3", channels = 6, trackNumber = 3)
        )

        val pick = LatinoTrackPicker.pick(tracks)
        assertNotNull(pick)
        assertEquals(3, pick?.trackNumber)
        assertEquals(1, pick?.ordinal)
        assertEquals(Reason.BY_ELIMINATION, pick?.reason)
    }

    @Test
    fun `two generic spanish tracks return null without guessing`() {
        val tracks = listOf(
            ProbeAudioTrack(language = "spa", languageBcp47 = "es", name = "Spanish 1", codec = "A_AC3", channels = 6, trackNumber = 2),
            ProbeAudioTrack(language = "spa", languageBcp47 = "es", name = "Spanish 2", codec = "A_AC3", channels = 6, trackNumber = 3)
        )

        assertNull(LatinoTrackPicker.pick(tracks))
    }

    @Test
    fun `no spanish tracks return null`() {
        val tracks = listOf(
            ProbeAudioTrack(language = "eng", languageBcp47 = "en", name = "English", codec = "A_TRUEHD", channels = 8, trackNumber = 2),
            ProbeAudioTrack(language = "jpn", languageBcp47 = "ja", name = "Japanese", codec = "A_AAC", channels = 2, trackNumber = 3)
        )

        assertNull(LatinoTrackPicker.pick(tracks))
    }
}

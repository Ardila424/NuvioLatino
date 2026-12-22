package com.nuvio.tv.core.player

import android.media.MediaCodecList
import android.util.Log

/**
 * Whether this device has a hardware or software decoder that can play 4K HEVC, the codec of
 * nearly every 4K source. Boxes such as the Chromecast HD fail those with
 * NO_EXCEEDS_CAPABILITIES, so the source list must not put 4K first there.
 */
object VideoDecoderCapabilities {
    private const val TAG = "VideoDecoderCaps"

    fun supportsUhdHevc(): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            !info.isEncoder &&
                info.supportedTypes.any { it.equals("video/hevc", ignoreCase = true) } &&
                runCatching {
                    info.getCapabilitiesForType("video/hevc").videoCapabilities
                        ?.isSizeSupported(3840, 2160) == true
                }.getOrDefault(false)
        }
    }.onFailure {
        Log.w(TAG, "decoder query failed; assuming 4K support", it)
    }.getOrDefault(true)
}

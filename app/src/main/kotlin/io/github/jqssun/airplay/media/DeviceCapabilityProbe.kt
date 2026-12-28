package io.github.jqssun.airplay.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import io.buzincast.core.DeviceCapabilities
import io.buzincast.core.VideoMode

/** Query the actual AVC decoder; no inference from TV panel marketing resolution. */
object DeviceCapabilityProbe {
    private val candidates = listOf(VideoMode(1280,720,30), VideoMode(1280,720,60), VideoMode(1920,1080,30), VideoMode(1920,1080,60))
    fun read(): DeviceCapabilities = read { MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos }

    internal fun read(codecInventory: () -> Array<MediaCodecInfo>): DeviceCapabilities =
        read(codecInventory) { codec -> codec.getCapabilitiesForType("video/avc") }

    internal fun read(
        codecInventory: () -> Array<MediaCodecInfo>,
        readCapabilities: (MediaCodecInfo) -> MediaCodecInfo.CodecCapabilities,
    ): DeviceCapabilities {
        val modes = mutableSetOf<VideoMode>()
        var lowLatency = false
        val inventory = runCatching(codecInventory).getOrElse { return DeviceCapabilities(modes, lowLatency) }
        for (codec in inventory) {
            // Each codec entry is independent. A stale platform inventory
            // record must not suppress capabilities from usable later codecs.
            runCatching {
                if (codec.isEncoder || codec.supportedTypes.none { it.equals("video/avc", true) }) return@runCatching
                val caps = readCapabilities(codec)
                val video = caps.videoCapabilities ?: return@runCatching
                candidates.filterTo(modes) { video.areSizeAndRateSupported(it.width, it.height, it.fps.toDouble()) }
                if (Build.VERSION.SDK_INT >= 30 && caps.isFeatureSupported("low-latency")) lowLatency = true
            }
        }
        return DeviceCapabilities(modes, lowLatency)
    }
}

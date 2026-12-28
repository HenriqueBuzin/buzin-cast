package io.github.jqssun.airplay.media

import android.media.*
import io.buzincast.media.*
import io.github.jqssun.airplay.renderer.VideoRenderer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** If native AudioTrack.play() fails, release its allocation and preserve the original error. */
internal fun startRelayAudioOutput(play: () -> Unit, release: () -> Unit) {
    try {
        play()
    } catch (failure: Exception) {
        runCatching { release() }
        throw failure
    }
}

class RelayPlayback internal constructor(
    private val renderer: VideoRenderer,
    private val openAudio: () -> AudioOutput,
    private val videoSize: (Int, Int) -> Unit,
) {
    constructor(renderer: VideoRenderer, videoSize: (Int, Int) -> Unit) :
        this(renderer, ::openAndroidAudio, videoSize)

    internal interface AudioOutput {
        fun write(data: ByteArray)
        fun stop()
        fun release()
    }

    private class AndroidAudioOutput(val track: AudioTrack) : AudioOutput {
        override fun write(data: ByteArray) { track.write(data, 0, data.size) }
        override fun stop() { track.stop() }
        override fun release() { track.release() }
    }

    // A decoder/write may outlive the bounded stop join. Every worker owns its
    // own queue, output and timeline, never the replacement's resources.
    private class Session {
        val queue = ArrayBlockingQueue<MirrorPacket.Audio>(64)
        @Volatile var active = true
        @Volatile var output: AudioOutput? = null
        @Volatile var base = Long.MIN_VALUE
        @Volatile var clock = 0L
        var width = 0
        var height = 0
        var hevc = false
        lateinit var thread: Thread
    }
    @Volatile private var current: Session? = null

    private fun ensureSession(): Session {
        current?.takeIf { it.active }?.let { return it }
        val session = Session()
        current = session
        session.thread = Thread({ playAudio(session) }, "buzin-relay-audio")
        session.thread.start()
        return session
    }

    private fun playAudio(session: Session) {
        var output: AudioOutput? = null
        try {
            while (session.active) {
                val audio = session.queue.poll(300, TimeUnit.MILLISECONDS) ?: continue
                if (!session.active) break
                require(audio.sampleRate == 44100 && audio.channels == 2)
                val owned = output ?: openAudio().also {
                    output = it
                    session.output = it
                }
                val base = session.base
                val waitNs = if (base != Long.MIN_VALUE) session.clock + audio.ptsNs - base - System.nanoTime() - 60_000_000 else 0
                if (waitNs in 1..500_000_000) Thread.sleep(waitNs / 1_000_000, (waitNs % 1_000_000).toInt())
                if (!session.active) break
                owned.write(audio.data)
            }
        } catch (_: Exception) {
            // Invalid or unavailable audio terminates only this worker.
        } finally {
            session.active = false
            session.queue.clear()
            runCatching { output?.stop() }
            runCatching { output?.release() }
            session.output = null
        }
    }

    @Synchronized fun accept(packet: MirrorPacket) {
        when (packet) {
            is MirrorPacket.Video -> {
                val session = ensureSession()
                if (session.width != packet.width || session.height != packet.height || session.hevc != packet.hevc) {
                    session.width = packet.width; session.height = packet.height; session.hevc = packet.hevc
                    renderer.selectDecoders(session.width, session.height, 30, session.hevc)
                    renderer.setResolution(session.width, session.height); renderer.startSession()
                    videoSize(session.width, session.height)
                }
                if (session.base == Long.MIN_VALUE) {
                    session.clock = System.nanoTime() + 120_000_000
                    // Publish the clock before the volatile base.
                    session.base = packet.ptsNs
                }
                renderer.feedFrame(packet.data, session.clock + packet.ptsNs - session.base, packet.hevc)
            }
            is MirrorPacket.Audio -> check(ensureSession().queue.offer(packet)) { "Buffer de retransmissão cheio" }
            MirrorPacket.End -> stop()
        }
    }

    @Synchronized fun stop(stopVideo: Boolean = true) {
        val retired = current
        current = null
        retired?.let {
            it.active = false
            it.queue.clear()
            it.thread.interrupt()
            it.thread.join(1000)
        }
        if (stopVideo) renderer.stopSession()
    }

    companion object {
        private fun openAndroidAudio(): AudioOutput {
            val minimum = AudioTrack.getMinBufferSize(44100, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build(),
                maxOf(minimum * 4, 32768), AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE
            )
            startRelayAudioOutput(track::play, track::release)
            return AndroidAudioOutput(track)
        }
    }
}

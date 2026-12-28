package io.github.jqssun.airplay

import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.buzincast.media.MirrorPacket
import io.github.jqssun.airplay.media.RelayPlayback
import io.github.jqssun.airplay.media.startRelayAudioOutput
import io.github.jqssun.airplay.renderer.DecoderSelector
import io.github.jqssun.airplay.renderer.VideoRenderer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Real silent AudioTrack output and real renderer; no peer TV or media download. */
@RunWith(AndroidJUnit4::class)
class RelayPlaybackContractTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private data class Session(val relay: RelayPlayback, val renderer: VideoRenderer,
                               val sizes: CopyOnWriteArrayList<Pair<Int, Int>>)
    private val sessions = mutableListOf<Session>()
    private fun session(openAudio: (() -> RelayPlayback.AudioOutput)? = null): Session {
        val renderer = VideoRenderer(context)
        val sizes = CopyOnWriteArrayList<Pair<Int, Int>>()
        val playback = if (openAudio == null) RelayPlayback(renderer) { width, height -> sizes += width to height }
            else RelayPlayback(renderer, openAudio) { width, height -> sizes += width to height }
        return Session(playback, renderer, sizes)
            .also { sessions += it }
    }
    @After fun cleanup() {
        sessions.forEach { it.relay.stop(); it.renderer.release() }
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }
    @Suppress("UNCHECKED_CAST")
    private fun <T> field(target: Any, name: String): T =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target) as T
    private fun owner(session: Session): Any? = field(session.relay, "current")
    private fun worker(session: Session): Thread? = owner(session)?.let { field(it, "thread") }
    private fun track(session: Session): AudioTrack? =
        owner(session)?.let { field<Any?>(it, "output") }?.let { field(it, "track") }
    private fun queue(session: Session): ArrayBlockingQueue<MirrorPacket.Audio> = field(requireNotNull(owner(session)), "queue")
    private fun <T> sessionField(session: Session, name: String): T = field(requireNotNull(owner(session)), name)
    private fun await(message: String, timeoutMs: Long = 10000, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return
            Thread.sleep(2)
        }
        fail(message)
    }
    private fun silentAudio(pts: Long = 0, rate: Int = 44100, channels: Int = 2) =
        MirrorPacket.Audio(ByteArray(4410 * 4), pts, rate, channels)
    private fun played(session: Session): AudioTrack {
        repeat(4) { session.relay.accept(silentAudio()) }
        await("Relay did not initialize a playing AudioTrack") {
            track(session)?.let { it.state == AudioTrack.STATE_INITIALIZED && it.playState == AudioTrack.PLAYSTATE_PLAYING } == true
        }
        val output = requireNotNull(track(session))
        assertEquals(44100, output.sampleRate)
        assertEquals(2, output.channelCount)
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, output.audioFormat)
        await("Silent PCM was not consumed by the real AudioTrack") { output.playbackHeadPosition >= 4 * 4410 }
        return output
    }
    private fun assertStopped(session: Session, retired: Any, oldTrack: AudioTrack? = null) {
        assertFalse("Stopped relay retained a live audio worker", field<Thread>(retired, "thread").isAlive)
        assertFalse(field<Boolean>(retired, "active"))
        assertNull(owner(session)); assertNull(worker(session)); assertNull(track(session))
        assertNull(field<Any?>(retired, "output"))
        assertTrue(field<ArrayBlockingQueue<MirrorPacket.Audio>>(retired, "queue").isEmpty())
        if (oldTrack != null) assertEquals("Stopped relay did not release its AudioTrack", AudioTrack.STATE_UNINITIALIZED, oldTrack.state)
    }

    @Test fun audioTrackStartFailureReleasesItsAllocationWithoutMaskingTheOriginalError() {
        for (cleanupFails in listOf(false, true)) {
            val operations = mutableListOf<String>()
            val original = IllegalStateException("Native track failed to start")
            val reported = assertThrows(IllegalStateException::class.java) {
                startRelayAudioOutput(play = {
                    operations += "play"
                    throw original
                }, release = {
                    operations += "release"
                    if (cleanupFails) throw IllegalStateException("Native release also failed")
                })
            }
            assertSame(original, reported)
            assertEquals(listOf("play", "release"), operations)
        }
        val operations = mutableListOf<String>()
        startRelayAudioOutput({ operations += "play" }, { operations += "release" })
        assertEquals("Successful startup released its live output", listOf("play"), operations)
    }

    @Test fun silentAudioReleasesItsTrackAndWorkerAndRestartsWithNewOwners() {
        val session = session()
        session.relay.stop(false) // Stopping an idle receiver is safe.
        session.relay.accept(MirrorPacket.End)
        assertNull("An idle End unnecessarily started an audio worker", owner(session))
        val firstTrack = played(session)
        val firstWorker = requireNotNull(worker(session))
        val firstOwner = requireNotNull(owner(session))
        session.relay.stop(false)
        assertStopped(session, firstOwner, firstTrack)
        val secondTrack = played(session)
        val secondWorker = requireNotNull(worker(session))
        val secondOwner = requireNotNull(owner(session))
        assertNotSame(firstTrack, secondTrack); assertNotSame(firstWorker, secondWorker)
        assertNotSame(firstOwner, secondOwner)
        session.relay.accept(MirrorPacket.End)
        assertStopped(session, secondOwner, secondTrack)
        session.relay.stop()
    }

    @Test fun invalidAudioFormatsEndTheirWorkerAndDoNotPoisonTheNextSession() {
        val session = session()
        for ((rate, channels) in listOf(48000 to 2, 44100 to 1)) {
            session.relay.accept(silentAudio(rate = rate, channels = channels))
            val rejectedWorker = requireNotNull(worker(session))
            rejectedWorker.join(5000)
            assertFalse("Invalid audio left the worker running", rejectedWorker.isAlive)
            assertFalse(sessionField<Boolean>(session, "active"))
            assertNull(track(session)); assertTrue(queue(session).isEmpty())
            val output = played(session)
            val replacement = requireNotNull(worker(session))
            val replacementOwner = requireNotNull(owner(session))
            assertNotSame(rejectedWorker, replacement)
            session.relay.stop(false)
            assertStopped(session, replacementOwner, output)
        }
    }

    @Test fun aBlockedOldAudioWriteCannotConsumeOrReleaseTheReplacementOutput() {
        val entered = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val opened = AtomicInteger()
        val oldStopped = AtomicInteger()
        val oldReleased = AtomicInteger()
        val nextStopped = AtomicInteger()
        val nextReleased = AtomicInteger()
        val nextWrites = CopyOnWriteArrayList<ByteArray>()
        val oldOutput = object : RelayPlayback.AudioOutput {
            override fun write(data: ByteArray) {
                entered.countDown()
                // Model an output blocked in a native write that cannot be
                // interrupted by Thread.interrupt(), even after the join.
                val deadline = SystemClock.elapsedRealtime() + 15_000
                while (releaseWrite.count != 0L && SystemClock.elapsedRealtime() < deadline) {
                    try { releaseWrite.await(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
                }
            }
            override fun stop() {
                oldStopped.incrementAndGet()
                throw IllegalStateException("Old output stop failed")
            }
            override fun release() { oldReleased.incrementAndGet() }
        }
        val nextOutput = object : RelayPlayback.AudioOutput {
            override fun write(data: ByteArray) { nextWrites += data.copyOf() }
            override fun stop() { nextStopped.incrementAndGet() }
            override fun release() { nextReleased.incrementAndGet() }
        }
        val session = session { if (opened.incrementAndGet() == 1) oldOutput else nextOutput }
        try {
            session.relay.accept(silentAudio())
            assertTrue("The old output never entered its blocking write", entered.await(5, TimeUnit.SECONDS))
            val old = requireNotNull(owner(session))
            val oldWorker = requireNotNull(worker(session))
            session.relay.accept(MirrorPacket.Audio(byteArrayOf(9, 9, 9, 9), 1))
            session.relay.stop(false)
            assertTrue("The fixture must still be blocked beyond the bounded join", oldWorker.isAlive)
            assertFalse(field<Boolean>(old, "active"))
            assertTrue(field<ArrayBlockingQueue<MirrorPacket.Audio>>(old, "queue").isEmpty())
            assertNull(owner(session))

            val fresh = byteArrayOf(1, 2, 3, 4)
            session.relay.accept(MirrorPacket.Audio(fresh, 2))
            await("Replacement PCM never reached its own output") { nextWrites.size == 1 }
            val replacement = requireNotNull(owner(session))
            assertNotSame(old, replacement)
            assertArrayEquals(fresh, nextWrites.single())
            assertEquals(2, opened.get())

            releaseWrite.countDown()
            oldWorker.join(5000)
            assertFalse("Retired audio worker did not exit", oldWorker.isAlive)
            assertEquals(1, oldStopped.get())
            assertEquals("A failing stop must still release the old output", 1, oldReleased.get())
            assertNull(field<Any?>(old, "output"))
            assertSame(replacement, owner(session))
            assertTrue(field<Boolean>(replacement, "active"))
            assertSame(nextOutput, field<Any?>(replacement, "output"))
            assertEquals(0, nextStopped.get()); assertEquals(0, nextReleased.get())

            val following = byteArrayOf(5, 6, 7, 8)
            session.relay.accept(MirrorPacket.Audio(following, 3))
            await("The retiring worker broke replacement playback") { nextWrites.size == 2 }
            assertArrayEquals(following, nextWrites.last())
            session.relay.stop(false)
            assertStopped(session, replacement)
            assertEquals(1, nextStopped.get()); assertEquals(1, nextReleased.get())
        } finally {
            releaseWrite.countDown()
            session.relay.stop(false)
        }
    }

    @Test fun audioOutputAllocationAndWriteFailuresRetireOnlyTheAffectedWorker() {
        val attempts = AtomicInteger()
        val stopped = AtomicInteger()
        val released = AtomicInteger()
        val healthyWrites = AtomicInteger()
        val session = session {
            val attempt = attempts.incrementAndGet()
            if (attempt == 1) throw IllegalStateException("No audio device")
            object : RelayPlayback.AudioOutput {
                override fun write(data: ByteArray) {
                    if (attempt == 2) throw IllegalStateException("Audio write failed")
                    healthyWrites.incrementAndGet()
                }
                override fun stop() { stopped.incrementAndGet() }
                override fun release() { released.incrementAndGet() }
            }
        }
        repeat(2) {
            session.relay.accept(silentAudio())
            val failed = requireNotNull(owner(session))
            val thread = field<Thread>(failed, "thread")
            thread.join(5000)
            assertFalse(thread.isAlive)
            assertFalse(field<Boolean>(failed, "active"))
            assertNull(field<Any?>(failed, "output"))
            assertTrue(field<ArrayBlockingQueue<MirrorPacket.Audio>>(failed, "queue").isEmpty())
            assertEquals(it, stopped.get())
            assertEquals(it, released.get())
        }
        session.relay.accept(silentAudio())
        await("A fresh audio session did not recover") { healthyWrites.get() == 1 }
        val recovered = requireNotNull(owner(session))
        session.relay.stop(false)
        assertStopped(session, recovered)
        assertEquals(3, attempts.get())
        assertEquals(2, stopped.get())
        assertEquals(2, released.get())
    }

    private fun video(session: Session, pts: Long, width: Int = 640, height: Int = 360, hevc: Boolean = false) {
        // Reference NAL, not a keyframe: exercises routing without starting a codec.
        session.relay.accept(MirrorPacket.Video(byteArrayOf(0, 0, 0, 1, 1, 0), pts, width, height, hevc))
    }

    @Test fun decoderRestartScansForAvcAndHevcAccessUnits() {
        val renderer = session().renderer
        val classify = VideoRenderer::class.java
            .getDeclaredMethod("_isKeyframe", ByteArray::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        fun canRestart(packet: ByteArray, hevc: Boolean) = classify.invoke(renderer, packet, hevc) as Boolean
        fun nal(header: Int, short: Boolean = false) =
            (if (short) byteArrayOf(0, 0, 1) else byteArrayOf(0, 0, 0, 1)) + header.toByte()

        assertFalse(canRestart(byteArrayOf(0, 0, 0, 1), hevc = false))
        assertFalse(canRestart(byteArrayOf(0, 3, 0, 1, 0x65), hevc = false))
        assertFalse(canRestart(byteArrayOf(0, 0, 0, 2, 0x65), hevc = false))
        assertFalse(canRestart(nal(0x61), hevc = false))
        assertTrue(canRestart(nal(0x65), hevc = false)) // AVC IDR.
        assertTrue(canRestart(nal(0x61) + nal(0x67), hevc = false)) // AVC SPS after a reference slice.
        assertTrue(canRestart(nal(0x65, short = true), hevc = false))
        assertTrue(canRestart(nal(0x61, short = true) + nal(0x67), hevc = false))
        assertFalse(canRestart(nal(0x61, short = true), hevc = false))
        assertFalse(canRestart(nal(0xE5, short = true), hevc = false)) // forbidden_zero_bit is set.
        assertFalse(canRestart(byteArrayOf(0, 0, 1), hevc = false))
        assertFalse(canRestart(byteArrayOf(0, 0, 3, 1, 0x65), hevc = false))

        assertFalse(canRestart(nal(1 shl 1), hevc = true))
        for (type in listOf(16, 17, 18, 19, 20, 21, 32, 33)) {
            assertTrue("HEVC NAL type $type did not qualify for decoder restart", canRestart(nal(type shl 1), hevc = true))
            assertTrue(canRestart(nal(type shl 1, short = true), hevc = true))
        }
        assertFalse(canRestart(nal(22 shl 1, short = true), hevc = true))
        assertFalse(canRestart(nal((19 shl 1) or 0x80, short = true), hevc = true))
        assertTrue(canRestart(byteArrayOf(9, 0, 0, 2) + nal(33 shl 1), hevc = true))
    }

    @Test fun decoderFormatRespectsSdrFrameDropAndInputSizeSettings() {
        val renderer = session().renderer
        val mime = DecoderSelector.AVC
        assertFalse(renderer.selectDecoders(64, 48, 24, h265 = false))
        val decoder = requireNotNull(field<MediaCodecInfo?>(renderer, "avcDecoder"))
        val method = VideoRenderer::class.java.getDeclaredMethod("_format", String::class.java, MediaCodecInfo::class.java)
            .apply { isAccessible = true }
        fun format() = method.invoke(renderer, mime, decoder) as MediaFormat

        renderer.setResolution(64, 48)
        renderer.enforceSdr = true
        renderer.keyAllowFrameDrop = true
        val sdr = format()
        assertEquals(24, sdr.getInteger(MediaFormat.KEY_FRAME_RATE))
        assertEquals(1024 * 1024, sdr.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
        assertEquals(MediaFormat.COLOR_STANDARD_BT709, sdr.getInteger(MediaFormat.KEY_COLOR_STANDARD))
        assertEquals(MediaFormat.COLOR_RANGE_LIMITED, sdr.getInteger(MediaFormat.KEY_COLOR_RANGE))
        assertEquals(MediaFormat.COLOR_TRANSFER_SDR_VIDEO, sdr.getInteger(MediaFormat.KEY_COLOR_TRANSFER))

        renderer.setResolution(1920, 1080)
        renderer.enforceSdr = false
        renderer.keyAllowFrameDrop = false
        val passthrough = format()
        assertEquals(1920 * 1080 * 3 / 4, passthrough.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
        for (key in listOf(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_RANGE, MediaFormat.KEY_COLOR_TRANSFER)) {
            assertFalse("Disabled SDR override still set $key", passthrough.containsKey(key))
        }

        if (Build.VERSION.SDK_INT >= 29) {
            assertEquals(1, sdr.getInteger(MediaFormat.KEY_ALLOW_FRAME_DROP))
            assertEquals(0, passthrough.getInteger(MediaFormat.KEY_ALLOW_FRAME_DROP))
        } else {
            assertFalse(sdr.containsKey(MediaFormat.KEY_ALLOW_FRAME_DROP))
            assertFalse(passthrough.containsKey(MediaFormat.KEY_ALLOW_FRAME_DROP))
        }
    }

    @Test fun advertisedResolutionTracksTheCurrentlySelectedDecoders() {
        val renderer = session().renderer
        fun bounds(info: MediaCodecInfo, mime: String): Pair<Int, Int> {
            val video = requireNotNull(info.getCapabilitiesForType(mime).videoCapabilities)
            return video.supportedWidths.upper to video.supportedHeights.upper
        }

        assertEquals(1920 to 1080, renderer.maxResolution())
        assertFalse(renderer.selectDecoders(64, 48, fps = 24, h265 = false))
        val avc = requireNotNull(field<MediaCodecInfo?>(renderer, "avcDecoder"))
        val avcBounds = bounds(avc, DecoderSelector.AVC)
        assertEquals(avcBounds, renderer.maxResolution())

        val selectedHevc = renderer.selectDecoders(64, 48, fps = 24, h265 = true)
        val hevc = field<MediaCodecInfo?>(renderer, "hevcDecoder")
        assertEquals(hevc != null, selectedHevc)
        val expected = hevc?.let {
            val hevcBounds = bounds(it, DecoderSelector.HEVC)
            minOf(avcBounds.first, hevcBounds.first) to minOf(avcBounds.second, hevcBounds.second)
        } ?: avcBounds
        assertEquals(expected, renderer.maxResolution())

        assertFalse(renderer.selectDecoders(64, 48, fps = 24, h265 = false))
        assertNull(field<MediaCodecInfo?>(renderer, "hevcDecoder"))
        assertEquals(avcBounds, renderer.maxResolution())
    }

    @Test fun benchmarkPublishesFrameStatisticsOnlyWhenEnabled() {
        val renderer = session().renderer
        val window = VideoRenderer::class.java.getDeclaredField("_lastStatReset").apply { isAccessible = true }
        val reference = ByteArray(1000).apply { this[3] = 1; this[4] = 0x61 }
        val lines = mutableListOf<String>()
        renderer.setResolution(640, 360)
        renderer.startSession()
        renderer.benchmarkLogCallback = { lines += it }

        renderer.benchmarkLog = false
        window.setLong(renderer, 0L)
        renderer.feedFrame(reference, 0L, isH265 = false)
        // Keep both samples in the same reporting window even on a busy emulator.
        window.setLong(renderer, System.currentTimeMillis() + 60_000L)
        renderer.feedFrame(reference, 1L, isH265 = false)
        assertTrue(lines.isEmpty())

        renderer.benchmarkLog = true
        window.setLong(renderer, 0L)
        renderer.feedFrame(reference, 2L, isH265 = false)
        assertEquals(2, renderer.fps)
        assertEquals(16_000L, renderer.bitrateBps)
        assertEquals(3L, renderer.frameCount)
        assertEquals("fps=2 bitrate=16kbps jitter=0us frames=2 dropped=0 codec= res=640x360", lines.single())

        renderer.benchmarkLogCallback = null
        window.setLong(renderer, 0L)
        renderer.feedFrame(reference, 3L, isH265 = false)
        assertEquals(1, lines.size)
        assertEquals(1, renderer.fps)
        assertEquals(8_000L, renderer.bitrateBps)
        assertEquals(4L, renderer.frameCount)

        renderer.startSession()
        assertEquals(0, renderer.fps)
        assertEquals(0L, renderer.bitrateBps)
        assertEquals(0L, renderer.frameCount)
    }

    @Test fun videoChangesAnnounceDimensionsAndOnlyNewSessionsResetTheClockAnchor() {
        val session = session()
        val firstPts = 1_000_000_000L
        val before = System.nanoTime()
        video(session, firstPts)
        val after = System.nanoTime()
        val anchor = sessionField<Long>(session, "clock")
        assertTrue("Initial clock was not anchored with the startup delay", anchor in before + 120_000_000..after + 120_000_000)
        assertEquals(firstPts, sessionField<Long>(session, "base"))
        assertEquals(listOf(640 to 360), session.sizes.toList())
        video(session, firstPts + 33_000_000)
        assertEquals(1, session.sizes.size)
        assertEquals(anchor, sessionField<Long>(session, "clock"))
        video(session, firstPts + 66_000_000, height = 480)
        video(session, firstPts + 99_000_000, width = 854, height = 480)
        video(session, firstPts + 132_000_000, width = 854, height = 480, hevc = true)
        assertEquals(listOf(640 to 360, 640 to 480, 854 to 480, 854 to 480), session.sizes.toList())
        assertTrue(sessionField<Boolean>(session, "hevc"))
        assertNull("Reference NAL incorrectly started a decoder", field<Any?>(session.renderer, "codec"))
        val oldWorker = requireNotNull(worker(session))
        val retired = requireNotNull(owner(session))
        session.relay.stop(false)
        assertStopped(session, retired)
        val nextPts = 9_000_000_000L
        val nextBefore = System.nanoTime()
        video(session, nextPts)
        val nextAfter = System.nanoTime()
        assertEquals(nextPts, sessionField<Long>(session, "base"))
        assertTrue(sessionField<Long>(session, "clock") in nextBefore + 120_000_000..nextAfter + 120_000_000)
        assertEquals(640 to 360, session.sizes.last())
        assertFalse(sessionField<Boolean>(session, "hevc"))
        assertNotSame(oldWorker, worker(session))
    }

    @Test fun pacingHasABoundedWaitAndQueueOverflowCanBeStoppedWithoutLeakingOutput() {
        val session = session()
        val output = played(session)
        val base = 1_000_000_000L
        video(session, base)
        // Leave time for emulator scheduling while still detecting a wait for the packet timestamp.
        session.relay.accept(silentAudio(base + 30_000_000_000L))
        await("Far-future PCM exceeded the bounded pacing policy", 8000) { output.playbackHeadPosition >= 5 * 4410 }
        await("Audio queue did not drain before the pacing case") { queue(session).isEmpty() }
        val clock = sessionField<Long>(session, "clock")
        val desiredWrite = System.nanoTime() + 450_000_000L
        val pts = base + desiredWrite - clock + 60_000_000L
        session.relay.accept(MirrorPacket.Audio(ByteArray(4), pts))
        val pacedWorker = requireNotNull(worker(session))
        await("Worker never entered the real pacing sleep", 400) {
            pacedWorker.state == Thread.State.TIMED_WAITING && pacedWorker.stackTrace.any {
                it.className == "java.lang.Thread" && it.methodName == "sleep"
            }
        }
        repeat(64) { session.relay.accept(MirrorPacket.Audio(ByteArray(4), pts)) }
        assertEquals("Paced worker did not retain the bounded queue", 64, queue(session).size)
        try {
            session.relay.accept(MirrorPacket.Audio(ByteArray(4), pts))
            fail("Relay silently accepted an overflowing audio queue")
        } catch (error: IllegalStateException) {
            assertEquals("Buffer de retransmissão cheio", error.message)
        }
        val retired = requireNotNull(owner(session))
        session.relay.stop(false)
        assertStopped(session, retired, output)
    }
}

package io.github.jqssun.airplay

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.buzincast.core.PlaybackRecovery
import io.buzincast.core.Protocol
import io.buzincast.core.SessionCoordinator
import io.buzincast.core.SessionKind
import io.buzincast.core.SessionToken
import io.github.jqssun.airplay.renderer.AirPlayVideoPlayer
import io.github.jqssun.airplay.renderer.PlaybackSnapshot
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Runs Media3 on Android using synthetic local video fixtures. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class AirPlayVideoPlayerContractTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val sessions = SessionCoordinator()
    private val snapshots = mutableListOf<Pair<SessionToken, PlaybackSnapshot>>()
    private val recoveries = mutableListOf<Pair<SessionToken, String>>()
    private val failures = mutableListOf<Pair<SessionToken, String>>()
    private val ended = mutableListOf<SessionToken>()
    private lateinit var renderer: AirPlayVideoPlayer
    private lateinit var fixture: File
    private var subtitle: File? = null

    private fun <T> main(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (!main(condition)) {
            assertTrue(description, SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(20)
        }
    }

    private fun token() = requireNotNull(sessions.claim(Protocol.AIRPLAY, SessionKind.MEDIA, replace = true))
    private fun playerField(name: String) = AirPlayVideoPlayer::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.get(renderer)
    private fun player() = playerField("player") as ExoPlayer

    @Before fun prepare() {
        fixture = File.createTempFile("playback-contract", ".mp4", context.cacheDir)
        instrumentation.context.assets.open("download/sample.mp4").use { input ->
            fixture.outputStream().use { input.copyTo(it) }
        }
        renderer = main {
            AirPlayVideoPlayer(context).apply {
                onPlaybackInfo = { owner, snapshot -> snapshots += owner to snapshot }
                onRecovery = { owner, message -> recoveries += owner to message }
                onError = { owner, message -> failures += owner to message }
                onEnded = { ended += it }
            }
        }
    }

    @After fun cleanup() {
        if (::renderer.isInitialized) {
            renderer.stop()
            main { }
        }
        subtitle?.delete()
        if (::fixture.isInitialized) fixture.delete()
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }

    @Test fun pausedVideoPreservesSurfacePositionAndSubtitleControls() {
        val owner = token()
        val firstTexture = SurfaceTexture(false)
        val secondTexture = SurfaceTexture(false)
        val first = Surface(firstTexture)
        val second = Surface(secondTexture)
        try {
            renderer.setSurface(first)
            renderer.play(Uri.fromFile(fixture).toString(), 0f, token = owner)
            renderer.setRate(0f, owner)
            await("The paused fixture never reached a known duration") {
                snapshots.lastOrNull()?.second?.let { it.ready && !it.playWhenReady && it.duration == 1f } == true
            }

            renderer.setSurface(second)
            renderer.clearSurface(first)
            renderer.setScrubbing(true)
            main {
                assertSame(second, playerField("pendingSurface"))
                assertTrue(player().isScrubbingModeEnabled)
            }
            renderer.setScrubbing(false)
            renderer.scrub(0.25f, owner)
            renderer.setSkipSilence(true)
            renderer.setSpeed(1.5f, owner)
            await("The player did not publish the updated paused position and controls") {
                snapshots.last().second.let {
                    it.position == 0.25f && it.skipSilence && it.speed == 1.5f && it.rate == 0f && !it.playWhenReady
                }
            }
            renderer.seekBy(-1_000)
            main { assertEquals(0L, player().currentPosition) }
            renderer.scrub(0.25f)
            main { assertEquals(250L, player().currentPosition) }

            val caption = File.createTempFile("playback-contract", ".vtt", context.cacheDir).also { subtitle = it }
            caption.writeText("WEBVTT\n\n00:00:00.200 --> 00:00:00.800\nBuzinCast\n")
            renderer.setSubtitle(Uri.fromFile(caption))
            main {
                val configs = requireNotNull(player().currentMediaItem?.localConfiguration).subtitleConfigurations
                assertEquals(Uri.fromFile(caption), configs.single().uri)
                assertEquals(250L, player().currentPosition)
                assertFalse(player().playWhenReady)
            }
            renderer.setSubtitle(null)
            renderer.clearSurface(second)
            main {
                assertTrue(requireNotNull(player().currentMediaItem?.localConfiguration).subtitleConfigurations.isEmpty())
                assertNull(playerField("pendingSurface"))
            }
            renderer.stop(owner)
            main {
                assertNull(playerField("player"))
                assertEquals(owner to PlaybackSnapshot(0f, -1f, 0f, false, false), snapshots.last())
            }
        } finally {
            renderer.stop()
            main { }
            second.release()
            secondTexture.release()
            first.release()
            firstTexture.release()
        }
    }

    @Test fun surfaceCallbacksDetachInlineBeforeTheHolderCanReleaseTheBuffer() {
        val firstTexture = SurfaceTexture(false)
        val secondTexture = SurfaceTexture(false)
        val first = Surface(firstTexture)
        val second = Surface(secondTexture)
        try {
            main {
                renderer.setSurface(first)
                assertSame(first, playerField("pendingSurface"))
                renderer.setSurface(second)
                renderer.clearSurface(first)
                assertSame(second, playerField("pendingSurface"))
                renderer.clearSurface(second)
                assertNull(playerField("pendingSurface"))
            }
            second.release()
            main {
                renderer.setSurface(second)
                assertNull(playerField("pendingSurface"))
            }
        } finally {
            second.release()
            secondTexture.release()
            first.release()
            firstTexture.release()
        }
    }

    @Test fun playbackStartsWhenItsPendingSurfaceWasReleasedBeforeOpeningTheVideo() {
        val texture = SurfaceTexture(false)
        val retired = Surface(texture)
        val replacement = Surface(texture)
        val owner = token()
        try {
            main {
                renderer.setSurface(retired)
                assertSame(retired, playerField("pendingSurface"))
                retired.release()
                assertFalse(retired.isValid)
            }

            renderer.play(Uri.fromFile(fixture).toString(), 0.25f, token = owner)
            renderer.setPlaying(false, owner)
            await("The player did not become ready without a valid display surface") {
                player().playbackState == Player.STATE_READY && !player().playWhenReady
            }

            main {
                val original = player()
                assertEquals(250L, original.currentPosition)
                renderer.setSurface(replacement)
                renderer.clearSurface(retired)
                assertSame(replacement, playerField("pendingSurface"))
                assertSame(original, player())
                assertTrue(failures.isEmpty())
            }
        } finally {
            renderer.stop(owner)
            main { renderer.clearSurface(replacement) }
            replacement.release()
            retired.release()
            texture.release()
        }
    }

    @Test fun commandsAndCallbacksFromAReplacedSessionLeaveItsSuccessorIntact() {
        val first = token()
        val url = Uri.fromFile(fixture).toString()
        renderer.play(url, 0f, token = first)
        renderer.setRate(0f, first)
        val previous = main { playerField("activeListener") as Player.Listener }
        val current = token()
        renderer.play(url, 0f, token = current)
        renderer.setRate(0f, current)
        renderer.setClientGain(0.75f, current)
        renderer.setRate(2f, first)
        renderer.setClientGain(0.25f, first)
        renderer.setPlaying(true, first)
        renderer.setSpeed(3f, first)
        renderer.scrub(0.5f, first)
        renderer.stop(first)
        val networkFailure = PlaybackException("Offline", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)

        main {
            var title: String? = null
            var size: Triple<Int, Int, Float>? = null
            renderer.onTitle = { _, name -> title = name }
            renderer.onVideoSize = { _, width, height, aspect -> size = Triple(width, height, aspect) }
            val active = playerField("activeListener") as Player.Listener
            val cues = CueGroup(listOf(Cue.Builder().setText("Caption").build()), 0)
            active.onCues(cues)
            active.onMediaMetadataChanged(MediaMetadata.Builder().setTitle("Current").build())
            active.onVideoSizeChanged(VideoSize(320, 180, 2f))
            assertEquals(Triple(640, 180, 640f / 180), size)
            active.onVideoSizeChanged(VideoSize.UNKNOWN)
            assertEquals(Triple(640, 180, 640f / 180), size)
            val snapshotCount = snapshots.size
            val recoveryCount = recoveries.size

            previous.onCues(CueGroup(emptyList(), 0))
            previous.onMediaMetadataChanged(MediaMetadata.EMPTY)
            previous.onVideoSizeChanged(VideoSize(640, 320))
            previous.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            previous.onPlaybackStateChanged(Player.STATE_READY)
            previous.onPlaybackStateChanged(Player.STATE_ENDED)
            previous.onPlayerError(networkFailure)
            assertEquals("Caption", renderer.subtitleText.value)
            assertEquals("Current", title)
            assertEquals(Triple(640, 180, 640f / 180), size)
            assertEquals(snapshotCount, snapshots.size)
            assertEquals(recoveryCount, recoveries.size)
            assertTrue(failures.isEmpty())
            assertTrue(ended.isEmpty())
            assertFalse(player().playWhenReady)
            assertEquals(0L, player().currentPosition)
            assertEquals(1f, player().playbackParameters.speed, 0f)
            assertEquals(0.75f, player().volume, 0f)

            active.onPlayerError(networkFailure)
            assertEquals(current, recoveries.last().first)
            assertTrue(recoveries.last().second.isNotBlank())
            assertTrue(failures.isEmpty())
            active.onCues(CueGroup(emptyList(), 0))
            active.onMediaMetadataChanged(MediaMetadata.EMPTY)
            assertEquals("", renderer.subtitleText.value)
            assertNull(title)
        }
    }

    @Test fun controlsQueuedAfterStopLeaveTheNextVideoAtItsDefaults() {
        val first = token()
        val url = Uri.fromFile(fixture).toString()
        renderer.play(url, 0f, token = first)
        renderer.setRate(0f, first)
        await("First video never became ready") { player().playbackState == Player.STATE_READY }

        renderer.stop(first)
        renderer.scrub(1f)
        renderer.setSubtitle(Uri.fromFile(File(fixture.parentFile, "unused-caption.vtt")))
        renderer.setScrubbing(true)
        renderer.setRate(2f, first)
        renderer.setPlaying(true)
        renderer.setSpeed(3f)
        renderer.setSkipSilence(true)
        renderer.seekBy(500)
        main {
            assertNull(playerField("player"))
            assertEquals("", renderer.subtitleText.value)
            assertEquals(first, snapshots.last().first)
            assertEquals(-1f, snapshots.last().second.duration, 0f)
            assertTrue(failures.isEmpty())
        }

        val second = token()
        renderer.play(url, 0f, token = second)
        renderer.setRate(0f, second)
        await("Next video never became ready") { player().playbackState == Player.STATE_READY }
        main {
            val next = player()
            assertEquals(0L, next.currentPosition)
            assertEquals(1f, next.playbackParameters.speed, 0f)
            assertFalse(next.isScrubbingModeEnabled)
            assertFalse(next.skipSilenceEnabled)
            assertTrue(requireNotNull(next.currentMediaItem?.localConfiguration).subtitleConfigurations.isEmpty())
            assertEquals(second, snapshots.last().first)
            assertTrue(failures.isEmpty())
        }
    }

    @Test fun missingLocalVideoReportsAnErrorAndEndsTheOwningSession() {
        val owner = token()
        val missing = File(fixture.parentFile, "${fixture.name}.missing")
        renderer.play(Uri.fromFile(missing).toString(), 0f, token = owner)
        await("The missing fixture did not end playback") { ended.contains(owner) }
        main {
            assertEquals(listOf(owner), ended)
            assertEquals(owner to "ERROR_CODE_IO_FILE_NOT_FOUND", failures.single())
            assertTrue(recoveries.none { it.second.isNotEmpty() })
        }
    }

    @Test fun disabledRecoveryReportsNetworkFailureAndEndsTheOwningSession() {
        val owner = token()
        main { renderer.recoveryEnabled = { false } }
        renderer.play(Uri.fromFile(fixture).toString(), 0f, token = owner)
        renderer.setRate(0f, owner)
        main {
            val listener = playerField("activeListener") as Player.Listener
            listener.onPlayerError(PlaybackException("Offline", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
            assertEquals(listOf(owner to "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"), failures)
            assertEquals(listOf(owner), ended)
            assertTrue(recoveries.none { it.second.isNotEmpty() })
        }
    }

    @Test fun recoverableNetworkFailureRepreparesThePausedPlayerForTheSameOwner() {
        val owner = token()
        renderer.play(Uri.fromFile(fixture).toString(), 0f, token = owner)
        renderer.setPlaying(false, owner)
        await("The fixture did not become ready before recovery") { player().playbackState == Player.STATE_READY }

        val original = main {
            val current = player()
            current.stop()
            assertEquals(Player.STATE_IDLE, current.playbackState)
            recoveries.clear()
            val listener = playerField("activeListener") as Player.Listener
            listener.onPlayerError(PlaybackException("Temporary network failure", null,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
            assertEquals(owner to context.getString(R.string.network_playback_retry, 1), recoveries.single())
            current
        }

        await("The recovery retry did not prepare the same paused player") {
            player() === original && !original.playWhenReady && original.playbackState == Player.STATE_READY &&
                recoveries.lastOrNull() == (owner to "")
        }
        main {
            assertTrue(failures.isEmpty())
            assertTrue(ended.isEmpty())
            assertTrue(recoveries.all { it.first == owner })
        }
    }

    @Test fun queuedRecoveryDoesNotReprepareAReplacementVideo() {
        val url = Uri.fromFile(fixture).toString()
        val first = token()
        renderer.play(url, 0f, token = first)
        renderer.setPlaying(false, first)
        await("The first video did not become ready") { player().playbackState == Player.STATE_READY }

        val next = token()
        val observationFinished = CountDownLatch(1)
        val networkFailure = PlaybackException("Offline", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        val retryDelay = requireNotNull(PlaybackRecovery().nextDelay(networkFailure.errorCode, enabled = true))
        val handler = Handler(Looper.getMainLooper())
        main {
            recoveries.clear()
            val failedListener = playerField("activeListener") as Player.Listener
            failedListener.onPlayerError(networkFailure)
            assertEquals(listOf(first to context.getString(R.string.network_playback_retry, 1)), recoveries)
            renderer.play(url, 0f, token = next)
            renderer.setPlaying(false, next)
            // Put the replacement in IDLE before the first retry is due. A
            // stale prepare() would change its state even though it is paused.
            handler.post { player().stop() }
            handler.postDelayed({ observationFinished.countDown() }, retryDelay + 250)
        }
        assertTrue("The main queue never reached the retry deadline", observationFinished.await(10, TimeUnit.SECONDS))
        main {
            assertEquals(next, playerField("currentToken"))
            assertEquals("The previous session restarted the replacement", Player.STATE_IDLE, player().playbackState)
            assertFalse(player().playWhenReady)
            assertTrue(failures.isEmpty())
            assertTrue(ended.isEmpty())
        }
    }

    @Test fun exhaustedNetworkRecoveryEndsTheSessionAndResetsForTheNextVideo() {
        val url = Uri.fromFile(fixture).toString()
        val first = token()
        val offline = PlaybackException("Offline", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        renderer.play(url, 0f, token = first)
        renderer.setPlaying(false, first)
        await("The first video did not become ready") { player().playbackState == Player.STATE_READY }

        main {
            val listener = playerField("activeListener") as Player.Listener
            recoveries.clear()
            repeat(4) { listener.onPlayerError(offline) }
            assertEquals((1..3).map { first to context.getString(R.string.network_playback_retry, it) }, recoveries)
            assertEquals(listOf(first to "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"), failures)
            assertEquals(listOf(first), ended)
        }

        val next = token()
        renderer.play(url, 0f, token = next)
        renderer.setPlaying(false, next)
        await("The replacement video did not become ready") { player().playbackState == Player.STATE_READY }
        main {
            val listener = playerField("activeListener") as Player.Listener
            recoveries.clear()
            listener.onPlayerError(offline)
            assertEquals(listOf(next to context.getString(R.string.network_playback_retry, 1)), recoveries)
            assertEquals(listOf(first), ended)
        }
    }

    @Test fun pausedVideoKeepsItsRelativeSeekWhileWaitingForItsHttpBody() {
        val owner = token()
        val headersDelivered = CountDownLatch(1)
        val releaseBody = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        val video = fixture.readBytes()
        try {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val response = executor.submit {
                    try {
                        while (!server.isClosed) server.accept().use { client ->
                            client.soTimeout = 5_000
                            val request = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                            check(request.readLine()?.startsWith("GET /video.mp4 ") == true)
                            val range = generateSequence { request.readLine()?.takeIf(String::isNotEmpty) }
                                .toList()
                                .firstOrNull { it.startsWith("Range: bytes=", ignoreCase = true) }
                                ?.substringAfter('=')?.substringBefore('-')?.toInt()
                            val start = range ?: 0
                            check(start in video.indices)
                            val headers = buildString {
                                append(if (range == null) "HTTP/1.1 200 OK\r\n" else "HTTP/1.1 206 Partial Content\r\n")
                                append("Content-Type: video/mp4\r\nAccept-Ranges: bytes\r\n")
                                if (range != null) append("Content-Range: bytes $start-${video.lastIndex}/${video.size}\r\n")
                                append("Content-Length: ${video.size - start}\r\nConnection: close\r\n\r\n")
                            }
                            val output = client.getOutputStream()
                            output.write(headers.toByteArray(Charsets.US_ASCII))
                            output.flush()
                            headersDelivered.countDown()
                            check(releaseBody.await(15, TimeUnit.SECONDS))
                            output.write(video, start, video.size - start)
                            output.flush()
                        }
                    } catch (error: SocketException) {
                        if (!server.isClosed) throw error
                    }
                }
                try {
                    renderer.play("http://127.0.0.1:${server.localPort}/video.mp4", 0f, token = owner)
                    renderer.setPlaying(false, owner)
                    assertTrue("The player did not request the video", headersDelivered.await(10, TimeUnit.SECONDS))
                    await("The paused player did not report buffering while waiting for video data") {
                        val latest = snapshots.lastOrNull() ?: return@await false
                        latest.first == owner && latest.second.let { it.buffering && !it.ready && !it.playWhenReady }
                    }
                    main { assertEquals(C.TIME_UNSET, player().duration) }
                    renderer.seekBy(250)
                    main {
                        assertEquals(250L, player().currentPosition)
                        assertFalse(player().playWhenReady)
                    }
                    releaseBody.countDown()
                    await("The paused player did not report readiness after receiving the video") {
                        if (response.isDone) response.get()
                        check(failures.isEmpty()) { "Playback failed after the seek: $failures" }
                        val latest = snapshots.lastOrNull() ?: return@await false
                        latest.first == owner && latest.second.let { !it.buffering && it.ready && !it.playWhenReady }
                    }
                    main {
                        val latest = snapshots.last().second
                        assertEquals("The seek was lost when the timeline became available: $latest",
                            0.25f, latest.position, 0.001f)
                        assertEquals(250L, player().currentPosition)
                    }
                    main { assertTrue(failures.isEmpty()) }
                } finally {
                    releaseBody.countDown()
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun textCaptionsIgnoreBitmapCuesAndKeepTheDisplayLengthBounded() {
        val owner = token()
        renderer.play(Uri.fromFile(fixture).toString(), 0f, token = owner)
        renderer.setRate(0f, owner)
        val image = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            main {
                val listener = playerField("activeListener") as Player.Listener
                listener.onCues(CueGroup(listOf(
                    Cue.Builder().setText("first").build(),
                    Cue.Builder().setBitmap(image).build(),
                    Cue.Builder().setText("x".repeat(4_000)).build(),
                ), 0))
                assertEquals("first\n" + "x".repeat(3_994), renderer.subtitleText.value)
                listener.onCues(CueGroup(listOf(Cue.Builder().setBitmap(image).build()), 0))
                assertEquals("", renderer.subtitleText.value)
            }
        } finally {
            image.recycle()
        }
    }

    @Test fun playbackBoundsRelativeSeekingAndOnlyResetsGainWhenRequested() {
        val location = Uri.fromFile(fixture).toString()
        renderer.seekBy(5_000)
        renderer.setSubtitle(null)
        renderer.setClientGain(0.35f)
        main { assertNull(playerField("player")) }

        val airPlay = token()
        renderer.play(location, 0f, token = airPlay, resetGain = false)
        renderer.setRate(0f, airPlay)
        await("The paused video's duration was not reported") {
            snapshots.lastOrNull()?.let { (owner, snapshot) ->
                owner == airPlay && snapshot.ready && !snapshot.playWhenReady && snapshot.duration == 1f
            } == true
        }
        main { assertEquals(0.35f, player().volume, 0f) }
        renderer.seekBy(5_000)
        main {
            // Media3 can report the last playable millisecond at the end of the clip.
            val position = player().currentPosition
            assertTrue("Seek did not land at the end: $position", position in 999L..1_000L)
            assertFalse(player().playWhenReady)
        }

        val replacement = token()
        renderer.play(location, 0f, token = replacement)
        renderer.setRate(0f, replacement)
        main {
            assertEquals(1f, player().volume, 0f)
            assertFalse(player().playWhenReady)
        }
    }

    @Test fun liveHlsReadinessTracksThePlayerStateWhilePaused() {
        val live = File(fixture.parentFile, "${fixture.name}.live")
        assertTrue(live.mkdir())
        val owner = token()
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        val publisher = Executors.newSingleThreadScheduledExecutor()
        try {
            instrumentation.context.assets.open("playback/live-hls-segment.ts").use { input ->
                File(live, "sample.ts").outputStream().use { input.copyTo(it) }
            }
            val playlist = File(live, "live.m3u8")
            val pending = File(live, "live.next")
            fun publish(segmentCount: Int) {
                pending.writeText(buildString {
                    append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:100\n")
                    append("#EXT-X-PLAYLIST-TYPE:EVENT\n")
                    repeat(segmentCount) { index ->
                        if (index > 0) append("#EXT-X-DISCONTINUITY\n")
                        append("#EXTINF:1.0,\nsample.ts\n")
                    }
                })
                check(pending.renameTo(playlist)) { "Could not publish the live test playlist" }
            }
            var segmentCount = 5
            publish(segmentCount)
            val updates = publisher.scheduleAtFixedRate({ publish(++segmentCount) }, 1, 1, TimeUnit.SECONDS)

            renderer.setSurface(surface)
            renderer.play(Uri.fromFile(playlist).toString(), 0f, token = owner)
            await("The live timeline did not become ready before pausing") {
                if (updates.isDone) updates.get()
                check(failures.isEmpty()) { "Live playback failed: $failures" }
                player().isCurrentMediaItemLive && player().playbackState == Player.STATE_READY
            }
            renderer.setRate(0f, owner)
            await("The live timeline did not report paused readiness") {
                if (updates.isDone) updates.get()
                check(failures.isEmpty()) { "Paused live playback failed: $failures" }
                player().isCurrentMediaItemLive && player().playbackState == Player.STATE_READY &&
                    snapshots.lastOrNull()?.let { (token, snapshot) ->
                        token == owner && snapshot.ready && !snapshot.playWhenReady && snapshot.rate == 0f
                    } == true
            }
            main {
                val first = snapshots.first()
                assertEquals(owner, first.first)
                assertFalse(first.second.ready)
                assertTrue(failures.isEmpty())
            }
        } finally {
            publisher.shutdownNow()
            assertTrue("The live playlist publisher did not stop", publisher.awaitTermination(5, TimeUnit.SECONDS))
            renderer.stop(owner)
            main { renderer.clearSurface(surface) }
            surface.release()
            texture.release()
            live.deleteRecursively()
        }
    }

    @Test fun activeVideoPublishesEffectiveRateAndReportsNaturalEndForItsOwner() {
        instrumentation.context.assets.open("playback/remote-seek.mp4").use { input ->
            fixture.outputStream().use { input.copyTo(it) }
        }
        val owner = token()
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        try {
            renderer.setSurface(surface)
            renderer.play(Uri.fromFile(fixture).toString(), 0f, token = owner)
            renderer.setRate(1.5f, owner)
            await("The playing video did not publish the requested effective rate") {
                snapshots.lastOrNull()?.let { (token, snapshot) ->
                    token == owner && snapshot.ready && snapshot.playWhenReady &&
                        !snapshot.buffering && snapshot.rate == 1.5f && snapshot.duration == 40f
                } == true
            }

            renderer.scrub(39.5f, owner)
            await("The player did not report reaching the end of the video") { ended.isNotEmpty() }
            main {
                assertEquals(Player.STATE_ENDED, player().playbackState)
                assertEquals(listOf(owner), ended)
                assertTrue(failures.isEmpty())
            }
        } finally {
            renderer.stop(owner)
            main { renderer.clearSurface(surface) }
            surface.release()
            texture.release()
        }
    }

    @Test fun playbackCanFinishAndReleaseWithoutObservers() {
        val owner = token()
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        try {
            main {
                renderer.onPlaybackInfo = null
                renderer.onRecovery = null
                renderer.onError = null
                renderer.onEnded = null
            }
            renderer.setSurface(surface)
            renderer.play(Uri.fromFile(fixture).toString(), 0f, token = owner)
            await("The video did not reach its end without callbacks") { player().playbackState == Player.STATE_ENDED }

            renderer.stop(owner)
            main {
                assertNull("The unobserved player was not released", playerField("player"))
                assertNull(playerField("currentToken"))
            }

            val failedOwner = token()
            val unavailable = File(fixture.parentFile, "${fixture.name}.missing")
            renderer.play(Uri.fromFile(unavailable).toString(), 0f, token = failedOwner)
            await("The unobserved player did not reach an error state") {
                player().playerError != null && player().playbackState == Player.STATE_IDLE
            }
            renderer.stop(failedOwner)
            main {
                assertNull("The failed player was not released", playerField("player"))
                assertNull(playerField("currentToken"))
            }
        } finally {
            renderer.stop()
            main { renderer.clearSurface(surface) }
            surface.release()
            texture.release()
        }
    }
}

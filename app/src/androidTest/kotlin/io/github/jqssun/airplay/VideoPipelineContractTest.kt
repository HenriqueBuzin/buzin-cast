package io.github.jqssun.airplay

import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecList
import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.GLES11Ext
import android.opengl.Matrix
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.buzincast.media.NalUnits
import io.github.jqssun.airplay.renderer.DecoderSelector
import io.github.jqssun.airplay.renderer.EglCore
import io.github.jqssun.airplay.renderer.VideoPipeline
import io.github.jqssun.airplay.renderer.VideoRenderer
import io.github.jqssun.airplay.renderer.stopAndReleaseVideoDecoder
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class VideoPipelineContractTest {
    private val pipeline = VideoPipeline()
    private var observerEgl: EglCore? = null

    @After fun cleanup() {
        pipeline.release()
        observerEgl?.close()
        observerEgl = null
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }

    @Test fun decoderResourceCleanupAlwaysAttemptsReleaseEvenWhenStoppingFails() {
        // MediaCodec's exceptional states vary across vendors. Fault-inject the
        // two platform operations at the real cleanup boundary while the other
        // contracts exercise playback and stop with actual MediaCodec instances.
        for (stopFails in listOf(false, true)) {
            for (releaseFails in listOf(false, true)) {
                val operations = mutableListOf<String>()
                stopAndReleaseVideoDecoder(
                    stop = {
                        operations += "stop"
                        if (stopFails) throw IllegalStateException("Decoder stop failed")
                    },
                    release = {
                        operations += "release"
                        if (releaseFails) throw IllegalStateException("Decoder release failed")
                    },
                )
                assertEquals("stopFails=$stopFails, releaseFails=$releaseFails",
                    listOf("stop", "release"), operations)
            }
        }
    }

    @Test fun pipelineLifecycleRealEglAllocationFailuresRetireAndPermitAPixelProducingRetry() {
        // Reject an unavailable display, then send EGL_NO_DISPLAY to one
        // platform operation at a time with valid preceding resources.
        // A bad config attribute tests selection. Do not pass out-of-range
        // versions to GFXSTREAM: API37 crashes natively while logging 99.
        val requests = listOf(
            Triple(EglCore.Request(display = EGL14.EGL_NO_DISPLAY), "EGL display", null),
            Triple(EglCore.Request(initializationDisplay = EGL14.EGL_NO_DISPLAY), "EGL initialization", EGL14.EGL_BAD_DISPLAY),
            Triple(EglCore.Request(redSizeAttribute = 0x7ffffffe), "EGL config", null),
            Triple(EglCore.Request(contextDisplay = EGL14.EGL_NO_DISPLAY), "EGL context", EGL14.EGL_BAD_DISPLAY),
            Triple(EglCore.Request(pbufferDisplay = EGL14.EGL_NO_DISPLAY), "EGL pbuffer", EGL14.EGL_BAD_DISPLAY),
            Triple(EglCore.Request(bindingDisplay = EGL14.EGL_NO_DISPLAY), "EGL make current", EGL14.EGL_BAD_DISPLAY),
        )
        for ((request, stage, expectedError) in requests) {
            assertEquals(EGL14.EGL_NO_CONTEXT, EGL14.eglGetCurrentContext())
            val failure = assertThrows(IllegalStateException::class.java) { EglCore(request).use {} }
            assertTrue("Expected allocation stage $stage, got: ${failure.message}", failure.message.orEmpty().startsWith(stage))
            if (expectedError != null) assertEquals("$stage: $expectedError", failure.message)
            assertEquals("Failed EGL construction retained a current context", EGL14.EGL_NO_CONTEXT, EGL14.eglGetCurrentContext())
            assertEquals(EGL14.EGL_NO_SURFACE, EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW))

            val recovered = EglCore()
            try {
                assertNotEquals(EGL14.EGL_NO_CONTEXT, EGL14.eglGetCurrentContext())
                assertNotEquals(EGL14.EGL_NO_SURFACE, EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW))
                GLES20.glViewport(0, 0, 1, 1)
                GLES20.glClearColor(0f, 1f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                val pixel = ByteBuffer.allocateDirect(4)
                GLES20.glReadPixels(0, 0, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixel)
                assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError())
                assertEquals(listOf(0, 255, 0), (0..2).map { pixel.get(it).toInt() and 255 })
            } finally {
                recovered.close()
                recovered.close() // Retirement must be idempotent.
            }
            assertEquals(EGL14.EGL_NO_CONTEXT, EGL14.eglGetCurrentContext())
            assertEquals(EGL14.EGL_NO_SURFACE, EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW))
        }
    }

    @Test fun pipelineLifecycleClosingAnUnboundEglCorePreservesTheCurrentContext() {
        EglCore().use { first ->
            val originalContext = EGL14.eglGetCurrentContext()
            val originalSurface = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
            val second = EglCore()
            try {
                assertNotEquals(originalContext, EGL14.eglGetCurrentContext())
                assertTrue(first.makeCurrent())
                second.close()
                assertEquals("Closing a non-current EGL core unbound a different context", originalContext, EGL14.eglGetCurrentContext())
                assertEquals(originalSurface, EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW))
                GLES20.glViewport(0, 0, 1, 1)
                GLES20.glClearColor(1f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                val pixel = ByteBuffer.allocateDirect(4)
                GLES20.glReadPixels(0, 0, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixel)
                assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError())
                assertEquals(listOf(255, 0, 0), (0..2).map { pixel.get(it).toInt() and 255 })
            } finally {
                second.close()
            }
        }
        assertEquals(EGL14.EGL_NO_CONTEXT, EGL14.eglGetCurrentContext())
    }

    @Test fun aFailedEglStartupCanBeRetriedWithoutKeepingAnInputSurface() {
        val attempts = AtomicInteger()
        val recovering = VideoPipeline {
            if (attempts.incrementAndGet() == 1) EglCore(EglCore.Request(redSizeAttribute = 0x7ffffffe))
            else EglCore()
        }
        try {
            recovering.start()
            assertEquals(1, attempts.get())
            assertNull("A failed startup left an input surface", recovering.inputSurface)
            recovering.release()

            recovering.start()
            val input = requireNotNull(recovering.inputSurface)
            assertTrue(input.isValid)

            recovering.start()
            assertEquals("Starting a running pipeline should not create more GL state", 2, attempts.get())
            assertSame(input, recovering.inputSurface)

            recovering.release()
            assertNull(recovering.inputSurface)
            assertFalse("The recovered surface survived release", input.isValid)
        } finally {
            recovering.release()
        }
    }

    @Test fun pipelineLifecycleReleasesPartialGlStartupBeforeRetry() {
        val attempts = AtomicInteger()
        val retiredTexture = AtomicReference<SurfaceTexture>()
        val recovering = VideoPipeline(::EglCore, { texture ->
            if (attempts.incrementAndGet() == 1) {
                retiredTexture.set(texture)
                error("Input surface allocation failed after EGL initialization")
            }
            Surface(texture)
        }, { it.updateTexImage() })
        try {
            recovering.setVideoSize(64, 64)
            recovering.start()
            assertNull(recovering.inputSurface)
            assertNull(pipelineField(recovering, "egl"))
            assertNull(pipelineField(recovering, "surfaceTexture"))
            assertEquals(false, pipelineField(recovering, "running"))
            if (Build.VERSION.SDK_INT >= 26) assertTrue(retiredTexture.get().isReleased)

            // Retry directly, without requiring the caller to clean up first.
            recovering.start()
            assertEquals(2, attempts.get())
            assertNotSame(retiredTexture.get(), pipelineField(recovering, "surfaceTexture"))
            assertTrue(requireNotNull(recovering.inputSurface).isValid)
        } finally {
            recovering.release()
        }
    }

    @Test fun pipelineLifecycleRecoversAfterFrameConsumptionFails() {
        val consumed = AtomicInteger()
        val producerFinished = CountDownLatch(1)
        val recovering = VideoPipeline(::EglCore, { Surface(it) }, { texture ->
            texture.updateTexImage()
            if (consumed.incrementAndGet() == 1) {
                // API28 can invoke the consumer while eglSwapBuffers is
                // still unwinding. Retire the failed input only after the
                // actual producer has completed its publish and EGL cleanup.
                check(producerFinished.await(10, TimeUnit.SECONDS)) { "Producer did not finish publishing" }
                error("Frame consumption failed")
            }
        })
        displayProbe(64, 64).use { reader ->
            try {
                recovering.setVideoSize(64, 64)
                recovering.start()
                recovering.setDisplaySurface(reader.surface)
                val retired = requireNotNull(recovering.inputSurface)
                val worker = pipelineField(recovering, "thread") as Thread
                try {
                    postColor(retired, Color.MAGENTA)
                } finally {
                    producerFinished.countDown()
                }
                worker.join(10_000)
                assertFalse("Failed GL worker did not exit", worker.isAlive)
                assertEquals(1, consumed.get())
                assertNull(recovering.inputSurface)
                assertFalse(retired.isValid)
                assertNull(pipelineField(recovering, "egl"))
                assertNull(pipelineField(recovering, "surfaceTexture"))
                assertNull("Failed frame was presented", reader.acquireLatestFrame())

                recovering.start()
                val fresh = requireNotNull(recovering.inputSurface)
                assertNotSame(retired, fresh)
                // The display remains attached even though its EGL window was recreated.
                postColor(fresh, Color.CYAN)
                awaitPixels(reader, Color.CYAN, Color.CYAN)
            } finally {
                recovering.release()
            }
        }
    }

    @Test fun pipelineLifecycleSerializesRestartWhileReleaseJoinsOldWorker() {
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val allocations = AtomicInteger()
        val consumed = AtomicInteger()
        val failure = AtomicReference<Throwable?>()
        val recovering = VideoPipeline({ allocations.incrementAndGet(); EglCore() }, { Surface(it) }, { texture ->
            texture.updateTexImage()
            if (consumed.incrementAndGet() == 1) {
                entered.countDown()
                check(unblock.await(15, TimeUnit.SECONDS)) { "Timed out waiting to finish old GL frame" }
            }
        })
        val release = Thread { runCatching { recovering.release() }.onFailure { failure.set(it) } }
        val restart = Thread { runCatching { recovering.start() }.onFailure { failure.set(it) } }
        try {
            recovering.setVideoSize(64, 64)
            recovering.start()
            val retired = requireNotNull(recovering.inputSurface)
            postColor(retired, Color.BLUE)
            assertTrue("Old GL worker never entered frame update", entered.await(10, TimeUnit.SECONDS))
            release.start()
            val stoppingDeadline = SystemClock.elapsedRealtime() + 5_000
            while (pipelineField(recovering, "running") == true && SystemClock.elapsedRealtime() < stoppingDeadline) {
                SystemClock.sleep(10)
            }
            assertEquals(false, pipelineField(recovering, "running"))
            restart.start()
            val blockedDeadline = SystemClock.elapsedRealtime() + 5_000
            while (restart.state != Thread.State.BLOCKED && restart.isAlive && SystemClock.elapsedRealtime() < blockedDeadline) {
                SystemClock.sleep(10)
            }
            assertEquals("Restart must wait for the old GL owner", Thread.State.BLOCKED, restart.state)
            assertEquals(1, allocations.get())

            unblock.countDown()
            release.join(10_000)
            restart.join(10_000)
            assertFalse(release.isAlive)
            assertFalse(restart.isAlive)
            assertNull(failure.get())
            assertEquals(2, allocations.get())
            assertFalse(retired.isValid)
            val fresh = requireNotNull(recovering.inputSurface)
            assertNotSame(retired, fresh)
            assertTrue(fresh.isValid)
        } finally {
            unblock.countDown()
            release.join(10_000)
            restart.join(10_000)
            recovering.release()
        }
    }

    @Test fun pipelineLifecycleCpuReaderPublishesSuccessiveCanvasColors() {
        // A CPU producer/consumer control remains useful, independently of
        // the GLES-to-CPU buffer path that returned stale pixels on API31/32.
        // Production VideoPipeline displays frames to a graphics surface,
        // not to an ImageReader; that path uses the GPU observer below.
        val size = 64
        ImageReader.newInstance(size, size, PixelFormat.RGBA_8888, 3).use { reader ->
            for (color in listOf(Color.GREEN, Color.RED, Color.BLUE)) {
                postCanvasColor(reader.surface, color)
                awaitCpuColors(reader, color to color) { image ->
                    pixel(image, 32, 32) to pixel(image, 1, 32)
                }
            }
        }
    }

    @Test fun pipelineLifecycleEglWindowPublishesSuccessiveColorsToGpuConsumer() {
        val size = 64
        displayProbe(size, size).use { reader ->
            val egl = requireNotNull(observerEgl)
            val window = egl.windowSurface(reader.surface)
            assertNotEquals(EGL14.EGL_NO_SURFACE, window)
            val graphics = "vendor=${GLES20.glGetString(GLES20.GL_VENDOR)}, " +
                "renderer=${GLES20.glGetString(GLES20.GL_RENDERER)}, " +
                "version=${GLES20.glGetString(GLES20.GL_VERSION)}"
            android.util.Log.i("VideoPipelineContract", graphics)
            try {
                for ((expected, rgb) in listOf(
                    Color.GREEN to floatArrayOf(0f, 1f, 0f),
                    Color.RED to floatArrayOf(1f, 0f, 0f),
                    Color.BLUE to floatArrayOf(0f, 0f, 1f),
                )) {
                    assertTrue(egl.makeCurrent(window))
                    GLES20.glViewport(0, 0, size, size)
                    GLES20.glClearColor(rgb[0], rgb[1], rgb[2], 1f)
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                    val pixel = ByteBuffer.allocateDirect(4)
                    GLES20.glReadPixels(size / 2, size / 2, 1, 1, GLES20.GL_RGBA,
                        GLES20.GL_UNSIGNED_BYTE, pixel)
                    assertEquals("GPU producer readback error ($graphics)", GLES20.GL_NO_ERROR, GLES20.glGetError())
                    assertEquals("GPU producer framebuffer differs ($graphics)", expected, rgba(pixel))
                    assertTrue(egl.swap(window))
                    awaitPixels(reader, expected, expected)
                }
                // Calibrate the observer's top-left coordinates against the
                // producer's known GL pattern, before testing orientation in
                // the real pipeline. Neither color can match a stale frame.
                assertTrue(egl.makeCurrent(window))
                GLES20.glViewport(0, 0, size, size)
                GLES20.glClearColor(0f, 0f, 1f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
                GLES20.glScissor(0, size / 2, size, size / 2)
                GLES20.glClearColor(1f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
                assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError())
                assertTrue(egl.swap(window))
                awaitColors(reader, Color.RED to Color.BLUE) { frame ->
                    frame.pixel(32, 16) to frame.pixel(32, 48)
                }
            } finally {
                egl.makeCurrent()
                egl.destroySurface(window)
            }
        }
    }

    @Test fun pipelineLifecycleRetainsAndUpdatesFramesFromAnEglProducer() {
        val size = 64
        pipeline.setVideoSize(size, size)
        pipeline.start()
        val texture = inputTexture()
        val input = requireNotNull(pipeline.inputSurface)
        displayProbe(size, size).use { reader ->
            try {
                EglCore().use { producer ->
                    val sourceWindow = producer.windowSurface(input)
                    assertNotEquals(EGL14.EGL_NO_SURFACE, sourceWindow)
                    assertTrue(producer.makeCurrent(sourceWindow))
                    try {
                        fun draw(red: Float, green: Float, blue: Float) {
                            assertTrue(producer.makeCurrent(sourceWindow))
                            GLES20.glViewport(0, 0, size, size)
                            GLES20.glClearColor(red, green, blue, 1f)
                            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                            assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError())
                            assertTrue("EGL producer could not publish its frame", producer.swap(sourceWindow))
                        }
                        draw(0f, 1f, 0f)
                        awaitFirstConsumedFrame()
                        pipeline.setDisplaySurface(reader.surface)
                        awaitPixels(reader, Color.GREEN, Color.GREEN)
                        val timestamp = texture.timestamp
                        draw(1f, 0f, 0f)
                        awaitConsumedFrame(texture, timestamp)
                        awaitPixels(reader, Color.RED, Color.RED)
                    } finally {
                        producer.makeCurrent()
                        producer.destroySurface(sourceWindow)
                        // Retire the consumer while this EGL display owner
                        // still exists, then close the producer context.
                        pipeline.release()
                    }
                }
            } finally {
                pipeline.release()
            }
        }
    }

    @Test fun pipelineLifecycleRestartsFromShortAnnexBAvcPrefix() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val renderer = VideoRenderer(context)
        val active = VideoRenderer::class.java.getDeclaredField("codec").apply { isAccessible = true }
        val queued = VideoRenderer::class.java.getDeclaredField("firstFrameQueued").apply { isAccessible = true }
        val (keyframe, reference) = avcFrames()
        fun short(frame: ByteArray) = NalUnits.split(frame).fold(byteArrayOf()) { data, nal ->
            data + byteArrayOf(0, 0, 1) + nal
        }
        try {
            renderer.selectDecoders(32, 32, fps = 10, h265 = false)
            renderer.setResolution(32, 32)
            renderer.startSession()
            renderer.feedFrame(short(reference), 100_000_000L, isH265 = false)
            assertNull("A reference slice cannot start the decoder", active.get(renderer))
            renderer.feedFrame(short(keyframe), 200_000_000L, isH265 = false)
            val started = requireNotNull(active.get(renderer)) { "The valid short-prefix AVC keyframe was discarded" }
            assertTrue("The actual decoder did not accept the access unit", queued.getBoolean(renderer))
            renderer.feedFrame(reference, 300_000_000L, isH265 = false)
            assertSame(started, active.get(renderer))
            renderer.stopSession()
            assertNull(active.get(renderer))
        } finally {
            renderer.release()
        }
    }

    @Test fun pipelineLifecycleDecoderWaitsForKeyframeAfterLosingItsInputSurface() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val renderer = VideoRenderer(context)
        val codec = VideoRenderer::class.java.getDeclaredField("codec").apply { isAccessible = true }
        val inputPipeline = VideoRenderer::class.java.getDeclaredField("pipeline")
            .apply { isAccessible = true }.get(renderer) as VideoPipeline
        val (keyframe, reference) = avcFrames()
        try {
            renderer.selectDecoders(32, 32, fps = 10, h265 = false)
            renderer.setResolution(32, 32)
            renderer.startSession()
            renderer.feedFrame(keyframe, 100_000_000L, isH265 = false)
            val oldCodec = requireNotNull(codec.get(renderer))
            val oldSurface = requireNotNull(inputPipeline.inputSurface)
            inputPipeline.release()
            assertFalse(oldSurface.isValid)

            renderer.feedFrame(reference, 200_000_000L, isH265 = false)
            assertNull("Reference frame reused a decoder whose EGL input was destroyed", codec.get(renderer))
            assertNull(inputPipeline.inputSurface)
            renderer.feedFrame(keyframe, 300_000_000L, isH265 = false)
            val newCodec = requireNotNull(codec.get(renderer))
            assertNotSame(oldCodec, newCodec)
            assertTrue(requireNotNull(inputPipeline.inputSurface).isValid)
        } finally {
            renderer.release()
        }
    }

    private fun pipelineField(owner: VideoPipeline, name: String): Any? =
        VideoPipeline::class.java.getDeclaredField(name).apply { isAccessible = true }.get(owner)

    private fun postColor(surface: Surface, color: Int) {
        if (Build.VERSION.SDK_INT == 28) {
            postEglFrame(surface, color)
        } else {
            postCanvasColor(surface, color)
        }
    }

    private fun postCanvasColor(surface: Surface, color: Int) {
        val canvas = surface.lockCanvas(null)
        try {
            canvas.drawColor(color)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
    }

    // Android 9's ranchu gralloc can SIGSEGV in Surface.lockCanvas while a
    // SurfaceTexture and GPU display observer are active (run 52309587929,
    // QemuPipeStream::allocBuffer -> gralloc_lock -> nativeLockCanvas).
    // Publish genuine frames through the platform EGL window on that API.
    // Do not replace the independent CPU-to-CPU calibration or any consumer,
    // timestamp, pixel, lifecycle or absence-of-frame assertion.
    private fun postEglFrame(surface: Surface, color: Int, top: Int? = null) {
        val egl = observerEgl ?: EglCore().also { observerEgl = it }
        val window = egl.windowSurface(surface)
        assertNotEquals("Input EGL window was not created", EGL14.EGL_NO_SURFACE, window)
        try {
            assertTrue("Input EGL window was not bound", egl.makeCurrent(window))
            val width = egl.query(window, EGL14.EGL_WIDTH)
            val height = egl.query(window, EGL14.EGL_HEIGHT)
            assertTrue("Input EGL window has no pixels", width > 0 && height > 0)
            GLES20.glViewport(0, 0, width, height)
            fun clear(value: Int) {
                GLES20.glClearColor(Color.red(value) / 255f, Color.green(value) / 255f, Color.blue(value) / 255f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            }
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            clear(color)
            if (top != null) {
                GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
                GLES20.glScissor(0, height / 2, width, height - height / 2)
                clear(top)
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            }
            assertEquals("Input EGL producer failed", GLES20.GL_NO_ERROR, GLES20.glGetError())
            assertTrue("Input EGL producer could not publish the frame", egl.swap(window))
        } finally {
            egl.makeCurrent()
            egl.destroySurface(window)
        }
    }

    @Test fun retainedVideoFrameRepaintsOnDisplayReplacementAndMarginChanges() {
        val size = 64
        pipeline.setVideoSize(size, size)
        pipeline.start()
        val input = requireNotNull(pipeline.inputSurface)
        assertTrue(input.isValid)
        pipeline.start()
        assertSame(input, pipeline.inputSurface)
        displayProbe(size, size).use { first ->
            displayProbe(96, size).use { second ->
                fun awaitWideDisplay(insideOriginalPicture: Int) {
                    awaitColors(second, listOf(Color.MAGENTA, Color.BLACK, insideOriginalPicture, Color.MAGENTA)) { frame ->
                        listOf(48, 1, 17, 23).map { x -> frame.pixel(x, 32) }
                    }
                }
                try {
                    pipeline.setDisplaySurface(first.surface)
                    postColor(input, Color.MAGENTA)
                    awaitPixels(first, Color.MAGENTA, Color.MAGENTA)

                    pipeline.setDisplaySurface(second.surface)
                    awaitWideDisplay(Color.MAGENTA)
                    assertSame(input, pipeline.inputSurface)
                    pipeline.setMarginPercent(15)
                    awaitWideDisplay(Color.BLACK)
                    pipeline.setMarginPercent(-5)
                    awaitWideDisplay(Color.MAGENTA)

                    // A subsequent display should show the frame received during detachment.
                    val texture = inputTexture()
                    val previousFrame = texture.timestamp
                    pipeline.setDisplaySurface(null)
                    postColor(input, Color.CYAN)
                    awaitConsumedFrame(texture, previousFrame)
                    pipeline.setDisplaySurface(first.surface)
                    awaitPixels(first, Color.CYAN, Color.CYAN)
                } finally {
                    pipeline.release()
                }
            }
        }
        assertNull(pipeline.inputSurface)
        assertFalse(input.isValid)
    }

    @Test fun firstFrameConsumedWithoutADisplayKeepsItsOrientationWhenOneAttaches() {
        val size = 64
        pipeline.setVideoSize(size, size)
        pipeline.start()
        val input = requireNotNull(pipeline.inputSurface)
        drawOrientationPattern(input, size)
        awaitFirstConsumedFrame()

        displayProbe(size, size).use { reader ->
            try {
                pipeline.setDisplaySurface(reader.surface)
                awaitColors(reader, Color.RED to Color.BLUE) { image ->
                    image.pixel(32, 16) to image.pixel(32, 48)
                }
            } finally {
                pipeline.release()
            }
        }
    }

    @Test fun restartingThePipelineDoesNotRenderUntilTheNewSessionHasAFrame() {
        val size = 64
        fun drawColor(color: Int) {
            val input = requireNotNull(pipeline.inputSurface)
            postColor(input, color)
        }
        displayProbe(size, size).use { first ->
            displayProbe(size, size).use { second ->
                try {
                    pipeline.setVideoSize(size, size)
                    pipeline.start()
                    pipeline.setDisplaySurface(first.surface)
                    drawColor(Color.MAGENTA)
                    awaitPixels(first, Color.MAGENTA, Color.MAGENTA)
                    pipeline.release()

                    pipeline.start()
                    pipeline.setDisplaySurface(second.surface)
                    assertFalse("A new session presented an image before it received a frame",
                        second.awaitFrame(1_000))
                    drawColor(Color.CYAN)
                    awaitPixels(second, Color.CYAN, Color.CYAN)
                } finally {
                    pipeline.release()
                }
            }
        }
    }

    @Test fun aDisplayAttachedBeforeItsFirstFrameRendersTheSameOrientation() {
        val size = 64
        pipeline.setVideoSize(size, size)
        pipeline.start()
        val input = requireNotNull(pipeline.inputSurface)

        displayProbe(size, size).use { reader ->
            try {
                pipeline.setDisplaySurface(reader.surface)
                drawOrientationPattern(input, size)
                awaitColors(reader, Color.RED to Color.BLUE) { image ->
                    image.pixel(32, 16) to image.pixel(32, 48)
                }
            } finally {
                pipeline.release()
            }
        }
    }

    @Test fun aFrameReceivedBeforeVideoSizeIsKnownIsRepaintedOnceLayoutIsReady() {
        verifyFrameRetainedUntilSizeIsKnown()
    }

    @Test fun aKnownWidthDoesNotRenderUntilTheHeightIsKnown() {
        pipeline.setVideoSize(64, 0)
        verifyFrameRetainedUntilSizeIsKnown()
    }

    private fun verifyFrameRetainedUntilSizeIsKnown() {
        val size = 64
        pipeline.start()
        val input = requireNotNull(pipeline.inputSurface)
        val texture = inputTexture()

        displayProbe(size, size).use { reader ->
            try {
                pipeline.setDisplaySurface(reader.surface)
                for (color in listOf(Color.RED, Color.BLUE)) {
                    val previousTimestamp = texture.timestamp
                    postColor(input, color)
                    awaitConsumedFrame(texture, previousTimestamp)
                }
                assertNull(reader.acquireLatestFrame())

                pipeline.setVideoSize(size, size)
                // No new frame or unrelated margin change should be
                // required for the already-consumed blue frame to appear.
                awaitPixels(reader, Color.BLUE, Color.BLUE)
            } finally {
                pipeline.release()
            }
        }
    }

    @Test fun releasedDisplayDoesNotPreventRenderingToTheNextSurface() {
        val size = 64
        pipeline.start()
        pipeline.setVideoSize(size, size)
        val input = requireNotNull(pipeline.inputSurface)

        displayProbe(size, size).use { retired ->
            val invalidDisplay = retired.surface
            invalidDisplay.release()
            assertFalse(invalidDisplay.isValid)
            pipeline.setDisplaySurface(invalidDisplay)

            postColor(input, Color.CYAN)
            awaitFirstConsumedFrame()
        }

        displayProbe(size, size).use { replacement ->
            try {
                pipeline.setDisplaySurface(replacement.surface)
                awaitPixels(replacement, Color.CYAN, Color.CYAN)
                assertSame(input, pipeline.inputSurface)
            } finally {
                pipeline.release()
            }
        }
    }

    @Test fun aDisplayAlreadyOwnedByAnotherProducerDoesNotLoseTheVideoFrame() {
        val size = 64
        displayProbe(size, size).use { busy ->
            displayProbe(size, size).use { replacement ->
                EglCore().use { owner ->
                    val occupied = owner.windowSurface(busy.surface)
                    assertNotEquals(EGL14.EGL_NO_SURFACE, occupied)
                    try {
                        pipeline.setVideoSize(size, size)
                        pipeline.start()
                        pipeline.setDisplaySurface(busy.surface)
                        val input = requireNotNull(pipeline.inputSurface)
                        postColor(input, Color.CYAN)
                        awaitFirstConsumedFrame()

                        pipeline.setDisplaySurface(replacement.surface)
                        awaitPixels(replacement, Color.CYAN, Color.CYAN)
                        assertSame(input, pipeline.inputSurface)
                    } finally {
                        pipeline.release()
                        owner.destroySurface(occupied)
                    }
                }
            }
        }
    }

    @Test fun avcFramesReachTheDisplayWithScheduledAndImmediateRelease() {
        // Legacy OMX requires the constrained-baseline fixture. The newer
        // Goldfish decoder accepts it but yields no frames at that size.
        val legacy = Build.VERSION.SDK_INT < 26
        val width = if (legacy) 32 else 64
        val height = if (legacy) 32 else 48
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val frames = avcFrames(legacy)

        for (scheduled in listOf(true, false)) {
            displayProbe(width, height).use { reader ->
                val renderer = VideoRenderer(context)
                try {
                    renderer.scheduledOutputBufferRelease = scheduled
                    renderer.selectDecoders(width, height, fps = 10, h265 = false)
                    renderer.setResolution(width, height)
                    renderer.setSurface(reader.surface)
                    renderer.startSession()
                    var coloredFrame = false
                    var images = 0
                    fun readFrame() {
                        reader.acquireLatestFrame()?.let {
                            images++
                            val color = it.pixel(width / 2, if (legacy) height / 2 else 10)
                            val matches = if (legacy) Color.blue(color) > 160 && Color.red(color) < 80
                                else Color.red(color) > 80
                            if (matches) coloredFrame = true
                        }
                    }
                    var sent = 0L
                    // Allow extra input for decoders that buffer multiple access units before rendering.
                    while (!coloredFrame && sent < frames.size * 3L) {
                        for (frame in frames) {
                            renderer.feedFrame(frame, 1_000_000_000L + sent * 100_000_000L, isH265 = false)
                            sent++
                            val nextFrame = SystemClock.elapsedRealtime() + 100L
                            do {
                                readFrame()
                                SystemClock.sleep(10)
                            } while (SystemClock.elapsedRealtime() < nextFrame)
                        }
                    }
                    val deadline = SystemClock.elapsedRealtime() + 5_000L
                    while (!coloredFrame && SystemClock.elapsedRealtime() < deadline) {
                        readFrame()
                        SystemClock.sleep(20)
                    }
                    assertTrue("No decoded color for scheduled=$scheduled, images=$images, codec=${renderer.codecName}",
                        coloredFrame)
                    assertTrue(renderer.codecName.startsWith("H.264"))
                    assertEquals(sent, renderer.frameCount)
                } finally {
                    renderer.release()
                }
            }
        }
    }

    @Test fun pipelineLifecycleDropsAFrameWhenAllRealCodecInputBuffersAreOwnedAndRecovers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val renderer = VideoRenderer(context)
        val codecField = VideoRenderer::class.java.getDeclaredField("codec").apply { isAccessible = true }
        val queued = VideoRenderer::class.java.getDeclaredField("firstFrameQueued").apply { isAccessible = true }
        val drain = VideoRenderer::class.java.getDeclaredMethod("drainOutput").apply { isAccessible = true }
        val legacy = Build.VERSION.SDK_INT < 26
        val width = if (legacy) 32 else 64
        val height = if (legacy) 32 else 48
        val (keyframe, reference) = avcFrames(legacy)
        try {
            renderer.selectDecoders(width, height, fps = 10, h265 = false)
            renderer.setResolution(width, height)
            renderer.startSession()
            renderer.feedFrame(keyframe, 100_000_000L, isH265 = false)
            val codec = requireNotNull(codecField.get(renderer) as? MediaCodec)
            assertTrue("Initial keyframe never reached the real codec", queued.getBoolean(renderer))
            val held = linkedSetOf<Int>()
            val deadline = SystemClock.elapsedRealtime() + 10_000
            var quietSince = SystemClock.elapsedRealtime()
            // Hold the *actual* synchronous decoder input indices instead of
            // faking dequeueInputBuffer() to report backpressure. The pool's
            // capacity is vendor-defined (the deprecated inputBuffers array
            // need not describe the number of simultaneously available slots).
            // Require sustained exhaustion, not a transient TRY_AGAIN_LATER.
            while (SystemClock.elapsedRealtime() < deadline &&
                (held.isEmpty() || SystemClock.elapsedRealtime() - quietSince < 600)) {
                drain.invoke(renderer)
                val index = codec.dequeueInputBuffer(20_000)
                if (index >= 0) {
                    assertTrue("Decoder returned an already-owned input index", held.add(index))
                    assertTrue("Decoder allocated an unbounded number of input indices", held.size <= 128)
                    quietSince = SystemClock.elapsedRealtime()
                } else {
                    assertEquals(MediaCodec.INFO_TRY_AGAIN_LATER, index)
                }
            }
            assertTrue("No real input buffer was acquired", held.isNotEmpty())
            assertTrue("The codec did not reach sustained input exhaustion", SystemClock.elapsedRealtime() - quietSince >= 600)
            assertEquals(MediaCodec.INFO_TRY_AGAIN_LATER, codec.dequeueInputBuffer(20_000))
            assertEquals(0L, renderer.droppedFrames)
            renderer.feedFrame(reference, 200_000_000L, isH265 = false)
            assertSame("Backpressure retired an otherwise live decoder", codec, codecField.get(renderer))
            assertEquals("An exhausted input pool did not account for the dropped reference frame", 1L, renderer.droppedFrames)
            assertEquals(2L, renderer.frameCount)

            // Stopping the old decoder relinquishes the held native indices.
            // The next session must accept a new actual keyframe.
            renderer.stopSession()
            assertNull(codecField.get(renderer))
            renderer.startSession()
            renderer.feedFrame(keyframe, 300_000_000L, isH265 = false)
            assertNotSame(codec, requireNotNull(codecField.get(renderer)))
            assertTrue(queued.getBoolean(renderer))
            assertEquals(0L, renderer.droppedFrames)
            assertEquals(1L, renderer.frameCount)
        } finally {
            renderer.release()
        }
    }

    @Test fun invalidSelectedCodecAdvertisesSafeBoundsAndRecoversThroughSoftware() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val renderer = VideoRenderer(context)
        val avcSelection = VideoRenderer::class.java.getDeclaredField("avcDecoder").apply { isAccessible = true }
        val activeCodec = VideoRenderer::class.java.getDeclaredField("codec").apply { isAccessible = true }
        val queued = VideoRenderer::class.java.getDeclaredField("firstFrameQueued").apply { isAccessible = true }
        // Model a stale/broken codec inventory entry with an actual Android
        // audio-only decoder. Its AVC capability lookup and video configuration
        // must fail, while an actual AVC software decoder can recover.
        val incompatible = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.first {
            !it.isEncoder && it.supportedTypes.isNotEmpty() && it.supportedTypes.all { mime -> mime.startsWith("audio/") }
        }
        val width = 32
        val height = 32
        val software = requireNotNull(renderer.selector.software(DecoderSelector.AVC, width, height)) {
            "The emulator must provide a software AVC decoder for fallback"
        }
        try {
            renderer.selectDecoders(width, height, fps = 10, h265 = false)
            avcSelection.set(renderer, incompatible)
            assertEquals("An unavailable video capability must not be advertised as an unsupported size",
                1920 to 1080, renderer.maxResolution())
            renderer.setResolution(width, height)
            renderer.startSession()
            val keyframe = avcFrames().first()
            renderer.feedFrame(keyframe, 100_000_000L, isH265 = false)
            val recovered = requireNotNull(activeCodec.get(renderer) as? MediaCodec) {
                "The real codec retry ladder did not recover with the software decoder"
            }
            assertNotEquals("The incompatible codec remained installed", incompatible.name, recovered.name)
            assertTrue("Expected software decoder ${software.name}, got ${recovered.name}",
                recovered.name == software.name || recovered.codecInfo.name == software.name)
            assertTrue("The recovered decoder did not accept the keyframe", queued.getBoolean(renderer))
            assertEquals(1L, renderer.frameCount)
            renderer.stopSession()
            assertNull("Stopping the recovered decoder retained its owner", activeCodec.get(renderer))
        } finally {
            renderer.release()
        }
    }

    @Test fun switchingCodecsWaitsForANewKeyframeAndRecoversWhenNoDecoderWasSelected() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val renderer = VideoRenderer(context)
        val codec = VideoRenderer::class.java.getDeclaredField("codec").apply { isAccessible = true }
        val inputPipeline = VideoRenderer::class.java.getDeclaredField("pipeline")
            .apply { isAccessible = true }.get(renderer) as VideoPipeline
        val (keyframe, reference) = avcFrames()
        val hevcUnits = context.assets.open("mirror/sample.h265").use { NalUnits.split(it.readBytes()) }
        val startCode = byteArrayOf(0, 0, 0, 1)
        val hevcReference = startCode + hevcUnits.first { NalUnits.type(it, hevc = true) == 1 }
        val hevcConfiguration = startCode + hevcUnits.first { NalUnits.type(it, hevc = true) == 32 }
        try {
            assertFalse(renderer.selectDecoders(32, 32, fps = 10, h265 = false))
            renderer.startSession()
            renderer.feedFrame(keyframe, 0, isH265 = false)
            assertNull("A decoder opened before receiving a size", codec.get(renderer))
            renderer.setResolution(32, 0)
            renderer.feedFrame(keyframe, 20_000_000L, isH265 = false)
            assertNull("A decoder opened before receiving a height", codec.get(renderer))
            assertNull(inputPipeline.inputSurface)
            renderer.setResolution(32, 32)
            renderer.feedFrame(reference, 100_000_000L, isH265 = false)
            assertNull("A reference frame opened a decoder", codec.get(renderer))

            renderer.feedFrame(keyframe, 200_000_000L, isH265 = false)
            val original = requireNotNull(codec.get(renderer))
            val surface = requireNotNull(inputPipeline.inputSurface)
            renderer.feedFrame(hevcReference, 300_000_000L, isH265 = true)
            assertNull("The old AVC decoder survived the codec change", codec.get(renderer))
            assertSame(surface, inputPipeline.inputSurface)

            renderer.feedFrame(hevcConfiguration, 350_000_000L, isH265 = true)
            assertNull("An unselected HEVC decoder was opened", codec.get(renderer))
            assertSame(surface, inputPipeline.inputSurface)

            renderer.feedFrame(reference, 400_000_000L, isH265 = false)
            assertNull(codec.get(renderer))
            renderer.feedFrame(keyframe, 500_000_000L, isH265 = false)
            assertNotSame(original, requireNotNull(codec.get(renderer)))
            assertSame(surface, inputPipeline.inputSurface)
        } finally {
            renderer.release()
        }
    }

    private fun drawOrientationPattern(input: Surface, size: Int) {
        if (Build.VERSION.SDK_INT == 28) {
            postEglFrame(input, Color.BLUE, top = Color.RED)
            return
        }
        val paint = Paint().apply { color = Color.RED }
        val canvas = input.lockCanvas(null)
        try {
            canvas.drawColor(Color.BLUE)
            canvas.drawRect(0f, 0f, size.toFloat(), size / 2f, paint)
        } finally {
            input.unlockCanvasAndPost(canvas)
        }
    }

    private fun inputTexture() = VideoPipeline::class.java.getDeclaredField("surfaceTexture")
        .apply { isAccessible = true }.get(pipeline) as SurfaceTexture

    private fun awaitFirstConsumedFrame() = awaitConsumedFrame(inputTexture(), 0L)

    private fun awaitConsumedFrame(texture: SurfaceTexture, previousTimestamp: Long) {
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (texture.timestamp == previousTimestamp && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20)
        assertTrue("The frame was not consumed before display attachment", texture.timestamp != previousTimestamp)
    }

    private fun avcFrames(legacy: Boolean = true): List<ByteArray> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // The blue legacy fixture is the Annex B version of the baseline MP4.
        val assets = if (legacy) instrumentation.context.assets else instrumentation.targetContext.assets
        val path = if (legacy) "playback/mirror-baseline.h264" else "mirror/sample.h264"
        val nals = assets.open(path).use { NalUnits.split(it.readBytes()) }
        val units = mutableListOf<MutableList<ByteArray>>()
        for (nal in nals) {
            if (units.isEmpty() || NalUnits.type(nal, hevc = false) == 9) units += mutableListOf<ByteArray>()
            units.last().add(nal)
        }
        val startCode = byteArrayOf(0, 0, 0, 1)
        val frames = units.map { unit -> unit.fold(byteArrayOf()) { frame, nal -> frame + startCode + nal } }
        assertEquals(10, frames.size)
        return frames
    }

    private fun displayProbe(width: Int, height: Int): GpuDisplayProbe {
        val egl = observerEgl ?: EglCore().also { observerEgl = it }
        return GpuDisplayProbe(egl, width, height)
    }

    private fun awaitPixels(reader: GpuDisplayProbe, center: Int, edge: Int) =
        awaitColors(reader, center to edge) { frame -> frame.pixel(32, 32) to frame.pixel(1, 32) }

    private fun <T> awaitColors(reader: GpuDisplayProbe, expected: T, sample: (GpuDisplayProbe) -> T) {
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        var observed: T? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            reader.acquireLatestFrame()?.let { observed = sample(it) }
            if (observed == expected) return
            SystemClock.sleep(20)
        }
        assertEquals("Last rendered GPU display pixel colors", expected, observed)
    }

    private fun <T> awaitCpuColors(reader: ImageReader, expected: T, sample: (Image) -> T) {
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        var observed: T? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            reader.acquireLatestImage()?.use { observed = sample(it) }
            if (observed == expected) return
            SystemClock.sleep(20)
        }
        assertEquals("Last rendered pixel colors", expected, observed)
    }

    private class GpuDisplayProbe(
        private val egl: EglCore,
        private val width: Int,
        private val height: Int,
    ) : AutoCloseable {
        private val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        private val textures = IntArray(1)
        private val events = AtomicInteger()
        private var consumedEvents = 0
        private var timestamp = Long.MIN_VALUE
        private val texture: SurfaceTexture
        val surface: Surface
        private val program: Int
        private val position: Int
        private val uv: Int
        private val sampler: Int
        private val transform = FloatArray(16)
        private val quad = ByteBuffer.allocateDirect(8 * 4).order(java.nio.ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

        init {
            assertTrue(egl.makeCurrent())
            GLES20.glGenTextures(1, textures, 0)
            assertNotEquals(0, textures[0])
            GLES20.glBindTexture(target, textures[0])
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            texture = SurfaceTexture(textures[0])
            texture.setDefaultBufferSize(width, height)
            texture.setOnFrameAvailableListener({ events.incrementAndGet() }, Handler(Looper.getMainLooper()))
            surface = Surface(texture)
            val vertex = shader(GLES20.GL_VERTEX_SHADER,
                "attribute vec2 position; void main(){gl_Position=vec4(position,0.0,1.0);}")
            val fragment = shader(GLES20.GL_FRAGMENT_SHADER, """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                uniform samplerExternalOES frame;
                uniform vec2 uv;
                void main(){gl_FragColor=texture2D(frame,uv);}
            """.trimIndent())
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vertex)
            GLES20.glAttachShader(program, fragment)
            GLES20.glLinkProgram(program)
            val linked = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
            GLES20.glDeleteShader(vertex)
            GLES20.glDeleteShader(fragment)
            assertEquals(GLES20.glGetProgramInfoLog(program), GLES20.GL_TRUE, linked[0])
            position = GLES20.glGetAttribLocation(program, "position")
            uv = GLES20.glGetUniformLocation(program, "uv")
            sampler = GLES20.glGetUniformLocation(program, "frame")
            assertTrue(position >= 0 && uv >= 0 && sampler >= 0)
        }

        private fun shader(type: Int, source: String): Int {
            val id = GLES20.glCreateShader(type)
            GLES20.glShaderSource(id, source)
            GLES20.glCompileShader(id)
            val status = IntArray(1)
            GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] != GLES20.GL_TRUE) {
                val error = GLES20.glGetShaderInfoLog(id)
                GLES20.glDeleteShader(id)
                throw AssertionError("GPU observer shader: $error")
            }
            return id
        }

        fun awaitFrame(timeoutMs: Long): Boolean {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (events.get() == consumedEvents && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(10)
            return events.get() != consumedEvents
        }

        fun acquireLatestFrame(): GpuDisplayProbe? {
            val notified = events.get()
            if (notified == consumedEvents) return null
            assertTrue(egl.makeCurrent())
            texture.updateTexImage()
            consumedEvents = notified
            // A late callback for a frame already latched is not a new frame.
            if (texture.timestamp == timestamp) return null
            timestamp = texture.timestamp
            texture.getTransformMatrix(transform)
            assertEquals("GPU consumer texture update error", GLES20.GL_NO_ERROR, GLES20.glGetError())
            return this
        }

        fun pixel(x: Int, y: Int): Int {
            require(x in 0 until width && y in 0 until height)
            assertNotEquals("No GPU frame has been latched", Long.MIN_VALUE, timestamp)
            assertTrue(egl.makeCurrent())
            val sample = FloatArray(4)
            // Match ImageReader's top-left pixel coordinates; SurfaceTexture
            // expects normalized GL coordinates and supplies the buffer transform.
            Matrix.multiplyMV(sample, 0, transform, 0,
                floatArrayOf((x + 0.5f) / width, 1f - (y + 0.5f) / height, 0f, 1f), 0)
            GLES20.glViewport(0, 0, 1, 1)
            GLES20.glClearColor(1f, 1f, 1f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(target, textures[0])
            GLES20.glUniform1i(sampler, 0)
            GLES20.glUniform2f(uv, sample[0], sample[1])
            GLES20.glEnableVertexAttribArray(position)
            quad.position(0)
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(position)
            val pixel = ByteBuffer.allocateDirect(4)
            GLES20.glReadPixels(0, 0, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixel)
            assertEquals("GPU consumer sample error", GLES20.GL_NO_ERROR, GLES20.glGetError())
            return rgba(pixel)
        }

        override fun close() {
            egl.makeCurrent()
            texture.setOnFrameAvailableListener(null)
            surface.release()
            texture.release()
            GLES20.glDeleteProgram(program)
            GLES20.glDeleteTextures(1, textures, 0)
        }
    }

    private companion object {
        fun rgba(pixel: ByteBuffer): Int = Color.rgb(pixel.get(0).toInt() and 0xff,
            pixel.get(1).toInt() and 0xff, pixel.get(2).toInt() and 0xff)
    }

    private fun pixel(image: Image, x: Int, y: Int): Int {
        val plane = image.planes.single()
        val index = y * plane.rowStride + x * plane.pixelStride
        val data = plane.buffer
        return Color.rgb(data.get(index).toInt() and 0xff,
            data.get(index + 1).toInt() and 0xff, data.get(index + 2).toInt() and 0xff)
    }
}

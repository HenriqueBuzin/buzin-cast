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
import android.opengl.EGLConfig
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

    @After fun cleanup() {
        pipeline.release()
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

    @Test fun aFailedEglStartupCanBeRetriedWithoutKeepingAnInputSurface() {
        val attempts = AtomicInteger()
        val recovering = VideoPipeline {
            check(attempts.incrementAndGet() > 1) { "Initial EGL configuration unavailable" }
            EglCore()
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
        val recovering = VideoPipeline(::EglCore, { Surface(it) }, { texture ->
            texture.updateTexImage()
            if (consumed.incrementAndGet() == 1) error("Frame consumption failed")
        })
        val format = windowPixelFormat()
        ImageReader.newInstance(64, 64, format, 3).use { reader ->
            try {
                recovering.setVideoSize(64, 64)
                recovering.start()
                recovering.setDisplaySurface(reader.surface)
                val retired = requireNotNull(recovering.inputSurface)
                val worker = pipelineField(recovering, "thread") as Thread
                postColor(retired, Color.MAGENTA)
                worker.join(10_000)
                assertFalse("Failed GL worker did not exit", worker.isAlive)
                assertEquals(1, consumed.get())
                assertNull(recovering.inputSurface)
                assertFalse(retired.isValid)
                assertNull(pipelineField(recovering, "egl"))
                assertNull(pipelineField(recovering, "surfaceTexture"))
                reader.acquireLatestImage().use { assertNull("Failed frame was presented", it) }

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

    @Test fun pipelineLifecycleEglWindowPublishesSuccessiveColorsWithoutExternalTexture() {
        // Isolate the actual EGL window and ImageReader from SurfaceTexture,
        // external-OES sampling and MediaCodec. If the GPU's own readback and
        // the consumer disagree, retain both pieces of evidence rather than
        // treating a stale/black pixel as a passing video frame.
        val size = 64
        val format = windowPixelFormat()
        ImageReader.newInstance(size, size, format, 3).use { reader ->
            EglCore().use { egl ->
                val window = egl.windowSurface(reader.surface)
                assertNotEquals(EGL14.EGL_NO_SURFACE, window)
                assertTrue(egl.makeCurrent(window))
                val graphics = "vendor=${GLES20.glGetString(GLES20.GL_VENDOR)}, " +
                    "renderer=${GLES20.glGetString(GLES20.GL_RENDERER)}, " +
                    "version=${GLES20.glGetString(GLES20.GL_VERSION)}, visual=$format"
                android.util.Log.i("VideoPipelineContract", graphics)
                try {
                    for ((expected, components) in listOf(
                        Color.GREEN to floatArrayOf(0f, 1f, 0f),
                        Color.RED to floatArrayOf(1f, 0f, 0f),
                        Color.BLUE to floatArrayOf(0f, 0f, 1f),
                    )) {
                        GLES20.glViewport(0, 0, size, size)
                        GLES20.glClearColor(components[0], components[1], components[2], 1f)
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                        val pixel = ByteBuffer.allocateDirect(4)
                        GLES20.glReadPixels(size / 2, size / 2, 1, 1, GLES20.GL_RGBA,
                            GLES20.GL_UNSIGNED_BYTE, pixel)
                        assertEquals("GPU readback failed ($graphics)", GLES20.GL_NO_ERROR, GLES20.glGetError())
                        val readback = Color.rgb(pixel.get(0).toInt() and 0xff,
                            pixel.get(1).toInt() and 0xff, pixel.get(2).toInt() and 0xff)
                        assertEquals("GPU framebuffer differs from clear color ($graphics)", expected, readback)
                        assertTrue("EGL window could not present the verified GPU frame ($graphics)", egl.swap(window))
                        awaitPixels(reader, expected, expected)
                    }
                } finally {
                    egl.makeCurrent()
                    egl.destroySurface(window)
                }
            }
        }
    }

    @Test fun pipelineLifecycleEglWindowPublishesSuccessiveColorsToGpuConsumer() {
        // Independent real BufferQueue consumer: sample the published external
        // texture on the GPU instead of reading ImageReader's CPU-mapped buffer.
        // The original ImageReader contract remains mandatory and unchanged.
        val size = 64
        EglCore().use { egl ->
            assertTrue(egl.makeCurrent())
            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            assertNotEquals(0, textures[0])
            val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
            GLES20.glBindTexture(target, textures[0])
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            val consumer = SurfaceTexture(textures[0])
            val surface = Surface(consumer)
            val frames = AtomicInteger()
            consumer.setDefaultBufferSize(size, size)
            consumer.setOnFrameAvailableListener({ frames.incrementAndGet() }, Handler(Looper.getMainLooper()))
            var program = 0
            var vertex = 0
            var fragment = 0
            val window = egl.windowSurface(surface)
            try {
                assertNotEquals(EGL14.EGL_NO_SURFACE, window)
                fun shader(type: Int, source: String): Int {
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
                vertex = shader(GLES20.GL_VERTEX_SHADER,
                    "attribute vec2 position; void main(){gl_Position=vec4(position,0.0,1.0);}")
                fragment = shader(GLES20.GL_FRAGMENT_SHADER, """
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
                assertEquals(GLES20.glGetProgramInfoLog(program), GLES20.GL_TRUE, linked[0])
                val position = GLES20.glGetAttribLocation(program, "position")
                val uv = GLES20.glGetUniformLocation(program, "uv")
                val sampler = GLES20.glGetUniformLocation(program, "frame")
                assertTrue(position >= 0 && uv >= 0 && sampler >= 0)
                val quad = ByteBuffer.allocateDirect(8 * 4).order(java.nio.ByteOrder.nativeOrder())
                    .asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
                var previousTimestamp = Long.MIN_VALUE
                for ((expected, rgb) in listOf(
                    Color.GREEN to floatArrayOf(0f, 1f, 0f),
                    Color.RED to floatArrayOf(1f, 0f, 0f),
                    Color.BLUE to floatArrayOf(0f, 0f, 1f),
                )) {
                    val before = frames.get()
                    assertTrue(egl.makeCurrent(window))
                    GLES20.glViewport(0, 0, size, size)
                    GLES20.glClearColor(rgb[0], rgb[1], rgb[2], 1f)
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                    assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError())
                    assertTrue(egl.swap(window))
                    val deadline = SystemClock.uptimeMillis() + 10_000
                    while (frames.get() == before && SystemClock.uptimeMillis() < deadline) {
                        SystemClock.sleep(10)
                    }
                    assertTrue("GPU consumer did not receive a new published frame", frames.get() > before)
                    assertTrue(egl.makeCurrent())
                    consumer.updateTexImage()
                    assertTrue("GPU consumer retained its previous frame", consumer.timestamp != previousTimestamp)
                    previousTimestamp = consumer.timestamp
                    val transform = FloatArray(16)
                    val center = FloatArray(4)
                    consumer.getTransformMatrix(transform)
                    Matrix.multiplyMV(center, 0, transform, 0, floatArrayOf(0.5f, 0.5f, 0f, 1f), 0)
                    GLES20.glViewport(0, 0, 1, 1)
                    GLES20.glUseProgram(program)
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                    GLES20.glBindTexture(target, textures[0])
                    GLES20.glUniform1i(sampler, 0)
                    GLES20.glUniform2f(uv, center[0], center[1])
                    GLES20.glEnableVertexAttribArray(position)
                    GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, quad)
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                    GLES20.glDisableVertexAttribArray(position)
                    val pixel = ByteBuffer.allocateDirect(4)
                    GLES20.glReadPixels(0, 0, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixel)
                    assertEquals("GPU consumer GL error", GLES20.GL_NO_ERROR, GLES20.glGetError())
                    val actual = Color.rgb(pixel.get(0).toInt() and 0xff, pixel.get(1).toInt() and 0xff,
                        pixel.get(2).toInt() and 0xff)
                    assertEquals("GPU consumer received the wrong published frame", expected, actual)
                }
            } finally {
                egl.makeCurrent()
                if (window != EGL14.EGL_NO_SURFACE) egl.destroySurface(window)
                surface.release()
                consumer.release()
                if (program != 0) GLES20.glDeleteProgram(program)
                if (vertex != 0) GLES20.glDeleteShader(vertex)
                if (fragment != 0) GLES20.glDeleteShader(fragment)
                GLES20.glDeleteTextures(1, textures, 0)
            }
        }
    }

    @Test fun pipelineLifecycleRetainsAndUpdatesFramesFromAnEglProducer() {
        val size = 64
        val format = windowPixelFormat()
        pipeline.setVideoSize(size, size)
        pipeline.start()
        val texture = inputTexture()
        val input = requireNotNull(pipeline.inputSurface)
        ImageReader.newInstance(size, size, format, 3).use { reader ->
            try {
                EglCore().use { producer ->
                    val sourceWindow = producer.windowSurface(input)
                    assertNotEquals(EGL14.EGL_NO_SURFACE, sourceWindow)
                    assertTrue(producer.makeCurrent(sourceWindow))
                    try {
                        fun draw(red: Float, green: Float, blue: Float) {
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
        val canvas = surface.lockCanvas(null)
        try {
            canvas.drawColor(color)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
    }

    @Test fun retainedVideoFrameRepaintsOnDisplayReplacementAndMarginChanges() {
        val size = 64
        val format = windowPixelFormat()
        pipeline.setVideoSize(size, size)
        pipeline.start()
        val input = requireNotNull(pipeline.inputSurface)
        assertTrue(input.isValid)
        pipeline.start()
        assertSame(input, pipeline.inputSurface)
        ImageReader.newInstance(size, size, format, 3).use { first ->
            ImageReader.newInstance(96, size, format, 3).use { second ->
                fun awaitWideDisplay(insideOriginalPicture: Int) {
                    awaitColors(second, listOf(Color.MAGENTA, Color.BLACK, insideOriginalPicture, Color.MAGENTA)) { frame ->
                        listOf(48, 1, 17, 23).map { x -> pixel(frame, x, 32) }
                    }
                }
                try {
                    pipeline.setDisplaySurface(first.surface)
                    val canvas = input.lockCanvas(null)
                    try {
                        canvas.drawColor(Color.MAGENTA)
                    } finally {
                        input.unlockCanvasAndPost(canvas)
                    }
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
                    val offscreen = input.lockCanvas(null)
                    try {
                        offscreen.drawColor(Color.CYAN)
                    } finally {
                        input.unlockCanvasAndPost(offscreen)
                    }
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
        val format = windowPixelFormat()
        pipeline.setVideoSize(size, size)
        pipeline.start()
        val input = requireNotNull(pipeline.inputSurface)
        drawOrientationPattern(input, size)
        awaitFirstConsumedFrame()

        ImageReader.newInstance(size, size, format, 3).use { reader ->
            try {
                pipeline.setDisplaySurface(reader.surface)
                awaitColors(reader, Color.RED to Color.BLUE) { image ->
                    pixel(image, 32, 16) to pixel(image, 32, 48)
                }
            } finally {
                pipeline.release()
            }
        }
    }

    @Test fun restartingThePipelineDoesNotRenderUntilTheNewSessionHasAFrame() {
        val size = 64
        val format = windowPixelFormat()
        fun drawColor(color: Int) {
            val input = requireNotNull(pipeline.inputSurface)
            val canvas = input.lockCanvas(null)
            try {
                canvas.drawColor(color)
            } finally {
                input.unlockCanvasAndPost(canvas)
            }
        }
        ImageReader.newInstance(size, size, format, 3).use { first ->
            ImageReader.newInstance(size, size, format, 3).use { second ->
                try {
                    pipeline.setVideoSize(size, size)
                    pipeline.start()
                    pipeline.setDisplaySurface(first.surface)
                    drawColor(Color.MAGENTA)
                    awaitPixels(first, Color.MAGENTA, Color.MAGENTA)
                    pipeline.release()

                    val presented = CountDownLatch(1)
                    second.setOnImageAvailableListener({ presented.countDown() }, Handler(Looper.getMainLooper()))
                    pipeline.start()
                    pipeline.setDisplaySurface(second.surface)
                    assertFalse("A new session presented an image before it received a frame",
                        presented.await(1, TimeUnit.SECONDS))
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
        val format = windowPixelFormat()
        pipeline.setVideoSize(size, size)
        pipeline.start()
        val input = requireNotNull(pipeline.inputSurface)

        ImageReader.newInstance(size, size, format, 3).use { reader ->
            try {
                pipeline.setDisplaySurface(reader.surface)
                drawOrientationPattern(input, size)
                awaitColors(reader, Color.RED to Color.BLUE) { image ->
                    pixel(image, 32, 16) to pixel(image, 32, 48)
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
        val format = windowPixelFormat()
        pipeline.start()
        val input = requireNotNull(pipeline.inputSurface)
        val texture = inputTexture()

        ImageReader.newInstance(size, size, format, 3).use { reader ->
            try {
                pipeline.setDisplaySurface(reader.surface)
                for (color in listOf(Color.RED, Color.BLUE)) {
                    val previousTimestamp = texture.timestamp
                    val canvas = input.lockCanvas(null)
                    try {
                        canvas.drawColor(color)
                    } finally {
                        input.unlockCanvasAndPost(canvas)
                    }
                    awaitConsumedFrame(texture, previousTimestamp)
                }
                reader.acquireLatestImage().use { assertNull(it) }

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
        val format = windowPixelFormat()
        pipeline.start()
        pipeline.setVideoSize(size, size)
        val input = requireNotNull(pipeline.inputSurface)

        ImageReader.newInstance(size, size, format, 3).use { retired ->
            val invalidDisplay = retired.surface
            invalidDisplay.release()
            assertFalse(invalidDisplay.isValid)
            pipeline.setDisplaySurface(invalidDisplay)

            val canvas = input.lockCanvas(null)
            try {
                canvas.drawColor(Color.CYAN)
            } finally {
                input.unlockCanvasAndPost(canvas)
            }
            awaitFirstConsumedFrame()
        }

        ImageReader.newInstance(size, size, format, 3).use { replacement ->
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
        val format = windowPixelFormat()
        ImageReader.newInstance(size, size, format, 3).use { busy ->
            ImageReader.newInstance(size, size, format, 3).use { replacement ->
                EglCore().use { owner ->
                    val occupied = owner.windowSurface(busy.surface)
                    assertNotEquals(EGL14.EGL_NO_SURFACE, occupied)
                    try {
                        pipeline.setVideoSize(size, size)
                        pipeline.start()
                        pipeline.setDisplaySurface(busy.surface)
                        val input = requireNotNull(pipeline.inputSurface)
                        val canvas = input.lockCanvas(null)
                        try {
                            canvas.drawColor(Color.CYAN)
                        } finally {
                            input.unlockCanvasAndPost(canvas)
                        }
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

        val format = windowPixelFormat()
        for (scheduled in listOf(true, false)) {
            ImageReader.newInstance(width, height, format, 3).use { reader ->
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
                        reader.acquireLatestImage()?.use {
                            images++
                            val color = pixel(it, width / 2, if (legacy) height / 2 else 10)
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

    private fun windowPixelFormat(): Int = EglCore().use { egl ->
        // EGL can select RGBX or RGBA. ImageReader must match the producer's native format.
        val config = EglCore::class.java.getDeclaredField("config")
            .apply { isAccessible = true }.get(egl) as EGLConfig
        val value = IntArray(1)
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(EGL14.eglGetConfigAttrib(display, config, EGL14.EGL_NATIVE_VISUAL_ID, value, 0))
        check(value[0] in listOf(PixelFormat.RGBX_8888, PixelFormat.RGBA_8888, PixelFormat.RGB_888))
        value[0]
    }

    private fun awaitPixels(reader: ImageReader, center: Int, edge: Int) =
        awaitColors(reader, center to edge) { image -> pixel(image, 32, 32) to pixel(image, 1, 32) }

    private fun <T> awaitColors(reader: ImageReader, expected: T, sample: (Image) -> T) {
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        var observed: T? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            reader.acquireLatestImage()?.use { observed = sample(it) }
            if (observed == expected) return
            SystemClock.sleep(20)
        }
        assertEquals("Last rendered pixel colors", expected, observed)
    }

    private fun pixel(image: Image, x: Int, y: Int): Int {
        val plane = image.planes.single()
        val index = y * plane.rowStride + x * plane.pixelStride
        val data = plane.buffer
        return Color.rgb(data.get(index).toInt() and 0xff,
            data.get(index + 1).toInt() and 0xff, data.get(index + 2).toInt() and 0xff)
    }
}

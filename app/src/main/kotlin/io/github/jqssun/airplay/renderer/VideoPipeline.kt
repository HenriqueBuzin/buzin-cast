package io.github.jqssun.airplay.renderer

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

// decodes into an app-owned SurfaceTexture that outlives display surface
// gl thread blits it to any surface attached, so fullscreen toggles re-point display without restarting codec
class VideoPipeline internal constructor(
    private val createEgl: () -> EglCore,
    private val createInputSurface: (SurfaceTexture) -> Surface,
    private val updateTexture: (SurfaceTexture) -> Unit,
) {

    internal constructor(createEgl: () -> EglCore) : this(createEgl, { Surface(it) }, { it.updateTexImage() })
    constructor() : this(::EglCore)

    private val lock = Object()
    // A start must not install EGL state while release is joining the old GL
    // thread. The worker never acquires this separate lifecycle monitor.
    private val lifecycleLock = Any()
    private var thread: Thread? = null
    @Volatile private var running = false

    private var egl: EglCore? = null
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var winW = 0
    private var winH = 0

    private var oesTex = 0
    private var program = 0
    private var aPos = 0
    private var aTex = 0
    private var uTexMatrix = 0
    private val texMatrix = FloatArray(16)
    private var hasFrame = false

    private var surfaceTexture: SurfaceTexture? = null
    @Volatile var inputSurface: Surface? = null; private set

    @Volatile private var frameAvailable = false
    private var pendingDisplay: Surface? = null
    private var displayDirty = false
    @Volatile private var videoW = 0
    @Volatile private var videoH = 0
    @Volatile private var marginPercent = 0
    private var layoutDirty = false
    fun setMarginPercent(percent: Int) = synchronized(lock) {
        marginPercent = percent.coerceIn(0, 10); layoutDirty = true; lock.notifyAll()
    }

    fun start() {
        synchronized(lifecycleLock) {
            val retired = synchronized(lock) {
                while (running && inputSurface == null) lock.wait()
                if (running) return
                thread
            }
            retired?.join()
            synchronized(lock) {
                running = true
                thread = Thread({ _loop() }, "VideoPipeline").also { it.start() }
                while (inputSurface == null && running) lock.wait()
            }
        }
    }

    fun setDisplaySurface(surface: Surface?) = synchronized(lock) {
        pendingDisplay = surface
        displayDirty = true
        lock.notifyAll()
    }

    fun setVideoSize(w: Int, h: Int) {
        synchronized(lock) {
            if (videoW == w && videoH == h) return
            videoW = w
            videoH = h
            if (w > 0 && h > 0) surfaceTexture?.setDefaultBufferSize(w, h)
            // The retained frame can become renderable without another
            // decoder callback (e.g. negotiated resolution arrives late).
            layoutDirty = true
            lock.notifyAll()
        }
    }

    fun release() = synchronized(lifecycleLock) {
        val retired = synchronized(lock) {
            running = false
            lock.notifyAll()
            thread
        }
        retired?.join()
        thread = null
    }

    private fun _loop() {
        try {
            egl = createEgl()
            _initGl()
            Matrix.setIdentityM(texMatrix, 0)
            synchronized(lock) {
                inputSurface = createInputSurface(requireNotNull(surfaceTexture))
                lock.notifyAll()
            }
            while (true) {
                var newDisplay: Surface? = null
                var displayChanged = false
                var doFrame = false
                var repaint = false
                synchronized(lock) {
                    while (running && !frameAvailable && !displayDirty && !layoutDirty) lock.wait()
                    if (layoutDirty) { layoutDirty = false; repaint = true }
                    if (running && displayDirty) {
                        newDisplay = pendingDisplay
                        displayChanged = true
                        displayDirty = false
                    }
                    if (running && frameAvailable) {
                        frameAvailable = false
                        doFrame = true
                    }
                }
                if (!running) break
                if (displayChanged) _bindDisplay(newDisplay)
                if (doFrame) _consumeAndDraw()
                else if (repaint && hasFrame && window != EGL14.EGL_NO_SURFACE) { egl?.makeCurrent(window); _render() }
            }
        } catch (e: Exception) {
            Log.e(TAG, "GL pipeline failed", e)
        } finally {
            try {
                _releaseGl()
            } finally {
                synchronized(lock) { running = false; lock.notifyAll() }
            }
        }
    }

    private fun _bindDisplay(surface: Surface?) {
        val egl = egl ?: return
        if (window != EGL14.EGL_NO_SURFACE) {
            egl.makeCurrent()
            egl.destroySurface(window)
            window = EGL14.EGL_NO_SURFACE
        }
        if (surface == null || !surface.isValid) return
        window = egl.windowSurface(surface)
        if (window == EGL14.EGL_NO_SURFACE) {
            Log.w(TAG, "eglCreateWindowSurface failed: ${EGL14.eglGetError()}")
            return
        }
        egl.makeCurrent(window)
        winW = egl.query(window, EGL14.EGL_WIDTH)
        winH = egl.query(window, EGL14.EGL_HEIGHT)
        // an idle source sends no new frames, so repaint last one or new surface stays black
        if (hasFrame) _render()
    }

    private fun _consumeAndDraw() {
        val st = surfaceTexture ?: return
        val egl = egl ?: return
        val displayAttached = window != EGL14.EGL_NO_SURFACE
        // Keep consuming offscreen so the decoder can continue while displays change.
        if (displayAttached) egl.makeCurrent(window) else egl.makeCurrent()
        updateTexture(st)
        hasFrame = true
        if (displayAttached) _render()
    }

    private fun _render() {
        // EGL surface dimensions may change without replacing the Surface object.
        winW = egl?.query(window, EGL14.EGL_WIDTH) ?: winW
        winH = egl?.query(window, EGL14.EGL_HEIGHT) ?: winH
        val fit = synchronized(lock) {
            if (winW <= 0 || winH <= 0 || videoW <= 0 || videoH <= 0) return
            io.buzincast.media.DisplayFit.viewport(winW, winH, videoW, videoH, marginPercent)
        }
        GLES20.glViewport(0, 0, winW, winH)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        // A retained frame is drawn only after the display's EGL surface is current.
        surfaceTexture?.getTransformMatrix(texMatrix)
        GLES20.glViewport(fit.x, fit.y, fit.width, fit.height)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, POS)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, TEX)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)
        egl?.swap(window)
    }

    private fun _initGl() {
        program = _buildProgram()
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        aTex = GLES20.glGetAttribLocation(program, "aTex")
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        oesTex = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val texture = SurfaceTexture(oesTex)
        synchronized(lock) {
            // Own the texture before performing setup that can throw.
            surfaceTexture = texture
            if (videoW > 0 && videoH > 0) texture.setDefaultBufferSize(videoW, videoH)
            texture.setOnFrameAvailableListener { source ->
                synchronized(lock) {
                    if (surfaceTexture === source) {
                        frameAvailable = true
                        lock.notifyAll()
                    }
                }
            }
        }
    }

    private fun _buildProgram(): Int {
        val vs = _shader(GLES20.GL_VERTEX_SHADER, VERT)
        val fs = _shader(GLES20.GL_FRAGMENT_SHADER, FRAG)
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vs)
            GLES20.glAttachShader(it, fs)
            GLES20.glLinkProgram(it)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
        }
    }

    private fun _shader(type: Int, src: String): Int {
        return GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, src)
            GLES20.glCompileShader(it)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) Log.e(TAG, "shader compile failed: ${GLES20.glGetShaderInfoLog(it)}")
        }
    }

    private fun _releaseGl() {
        // The renderer reuses this pipeline with a new texture for the next session.
        val (retiredTexture, retiredInput) = synchronized(lock) {
            frameAvailable = false
            // A still-attached display may be rebound after a failed GL
            // session, but the next texture must not present an old frame.
            displayDirty = pendingDisplay != null
            (surfaceTexture to inputSurface).also { surfaceTexture = null; inputSurface = null }
        }
        hasFrame = false
        runCatching { retiredTexture?.setOnFrameAvailableListener(null) }
        runCatching { retiredInput?.release() }
        runCatching { retiredTexture?.release() }
        val retiredEgl = egl
        val retiredWindow = window
        egl = null
        window = EGL14.EGL_NO_SURFACE
        retiredEgl?.let {
            runCatching { if (retiredWindow != EGL14.EGL_NO_SURFACE) it.destroySurface(retiredWindow) }
            runCatching { it.close() }
        }
    }

    companion object {
        private const val TAG = "VideoPipeline"

        private val POS = _fb(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        private val TEX = _fb(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))

        private fun _fb(a: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder())
                .asFloatBuffer().apply { put(a); position(0) }

        private const val VERT =
            "attribute vec2 aPos;\n" +
            "attribute vec2 aTex;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "  vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;\n" +
            "}\n"

        private const val FRAG =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "varying vec2 vTex;\n" +
            "uniform samplerExternalOES sTex;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(sTex, vTex);\n" +
            "}\n"
    }
}

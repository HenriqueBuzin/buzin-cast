package io.github.jqssun.airplay.renderer

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.view.Surface

class EglCore internal constructor(request: Request) : AutoCloseable {

    // A request is internal so the failure contracts can exercise the actual
    // platform EGL allocator instead of substituting a fake context.
    internal class Request(
        val redSize: Int = 8,
        val redSizeAttribute: Int = EGL14.EGL_RED_SIZE,
        // An explicit EGL_NO_DISPLAY exercises the platform's real
        // EGL_BAD_DISPLAY return at the requested allocation stage without
        // sending a malformed version or dimension into a vendor driver.
        val display: EGLDisplay? = null,
        val initializationDisplay: EGLDisplay? = null,
        val contextDisplay: EGLDisplay? = null,
        val pbufferDisplay: EGLDisplay? = null,
        val bindingDisplay: EGLDisplay? = null,
    )

    constructor() : this(Request())

    private val display: EGLDisplay = request.display ?: EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val config: EGLConfig
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var initialized = false

    init {
        try {
            check(display != EGL14.EGL_NO_DISPLAY) { "EGL display: ${EGL14.eglGetError()}" }
            check(EGL14.eglInitialize(request.initializationDisplay ?: display, IntArray(1), 0, IntArray(1), 0)) {
                "EGL initialization: ${EGL14.eglGetError()}"
            }
            initialized = true
            val attribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                request.redSizeAttribute, request.redSize, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0)) {
                "EGL config selection: ${EGL14.eglGetError()}"
            }
            config = configs[0] ?: error("EGL config unavailable")
            context = EGL14.eglCreateContext(
                request.contextDisplay ?: display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            )
            check(context != EGL14.EGL_NO_CONTEXT) { "EGL context: ${EGL14.eglGetError()}" }
            pbuffer = EGL14.eglCreatePbufferSurface(
                request.pbufferDisplay ?: display, config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
            )
            check(pbuffer != EGL14.EGL_NO_SURFACE) { "EGL pbuffer: ${EGL14.eglGetError()}" }
            check(bind(request.bindingDisplay ?: display, pbuffer)) {
                "EGL make current: ${EGL14.eglGetError()}"
            }
        } catch (failure: Throwable) {
            // The constructor has not returned, so no caller owns the
            // partially initialized resources. Retire them before propagating.
            try { close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    private fun bind(target: EGLDisplay, surface: EGLSurface) =
        EGL14.eglMakeCurrent(target, surface, surface, context)

    fun makeCurrent(surface: EGLSurface = pbuffer) = bind(display, surface)

    fun windowSurface(surface: Surface): EGLSurface =
        EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)

    fun destroySurface(surface: EGLSurface) = EGL14.eglDestroySurface(display, surface)

    fun swap(surface: EGLSurface) = EGL14.eglSwapBuffers(display, surface)

    fun query(surface: EGLSurface, what: Int): Int {
        val v = IntArray(1)
        EGL14.eglQuerySurface(display, surface, what, v, 0)
        return v[0]
    }

    override fun close() {
        if (!initialized) return
        initialized = false
        // If allocation failed before binding our context, do not unbind
        // another context that already belongs to the caller's thread.
        if (context != EGL14.EGL_NO_CONTEXT && EGL14.eglGetCurrentContext() == context) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        }
        if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
        pbuffer = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
    }
}

package com.locket.app.core.media

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.util.Size
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** SDR center-square rendering into the recorder's encoder surface.
 * All operations are serialized on the camera worker. No CPU frame copies.
 * The destination belongs to MediaRecorder; the source belongs to this bridge. */
internal class SquareVideoGlBridge(
    private val size: Size,
    destination: Surface,
    worker: Handler,
    private val onError: (Throwable) -> Unit
) : AutoCloseable {
    private var display = EGL14.EGL_NO_DISPLAY
    private var context = EGL14.EGL_NO_CONTEXT
    private var window = EGL14.EGL_NO_SURFACE
    private var initialized = false
    private var textureId = 0
    private var program = 0
    private var texture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var closed = false
    private var enabled = false
    private var lastTimestamp = Long.MIN_VALUE
    private var timestampOffsetNs: Long? = null
    private var lastPresentationNs = Long.MIN_VALUE
    private val matrix = FloatArray(16)
    private val positions = floats(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val coords = floats(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
    private var pos = -1
    private var uv = -1
    private var transform = -1
    private var crop = -1
    private var sampler = -1
    val inputSurface: Surface get() = checkNotNull(surface)
    val hasFrame: Boolean get() = lastTimestamp != Long.MIN_VALUE

    init {
        try {
            require(minOf(size.width, size.height) >= 720)
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY)
            check(EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0))
            initialized = true
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val attributes = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, 0x3142, 1, EGL14.EGL_NONE)
            check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0)
            val config = checkNotNull(configs[0])
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(context != EGL14.EGL_NO_CONTEXT)
            window = EGL14.eglCreateWindowSurface(display, config, destination, intArrayOf(EGL14.EGL_NONE), 0)
            check(window != EGL14.EGL_NO_SURFACE)
            check(EGL14.eglMakeCurrent(display, window, window, context))
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            textureId = ids[0]
            check(textureId != 0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            program = GLES20.glCreateProgram()
            check(program != 0)
            val vertex = compile(GLES20.GL_VERTEX_SHADER, VERTEX)
            try {
                val fragment = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT)
                try {
                    GLES20.glAttachShader(program, vertex)
                    GLES20.glAttachShader(program, fragment)
                    GLES20.glLinkProgram(program)
                    val status = IntArray(1)
                    GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
                    check(status[0] == GLES20.GL_TRUE) { GLES20.glGetProgramInfoLog(program) }
                } finally { GLES20.glDeleteShader(fragment) }
            } finally { GLES20.glDeleteShader(vertex) }
            pos = GLES20.glGetAttribLocation(program, "aPosition")
            uv = GLES20.glGetAttribLocation(program, "aTexCoord")
            transform = GLES20.glGetUniformLocation(program, "uTextureMatrix")
            crop = GLES20.glGetUniformLocation(program, "uCrop")
            sampler = GLES20.glGetUniformLocation(program, "uTexture")
            check(listOf(pos, uv, transform, crop, sampler).all { it >= 0 })
            val source = SurfaceTexture(textureId)
            texture = source
            source.setDefaultBufferSize(size.width, size.height)
            surface = Surface(source)
            source.setOnFrameAvailableListener({ if (!closed) render() }, worker)
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun start() { check(!closed); enabled = true }
    fun stop() { enabled = false }

    private fun render() {
        try {
            check(EGL14.eglMakeCurrent(display, window, window, context))
            val source = checkNotNull(texture)
            source.updateTexImage()
            if (!enabled) return
            val timestamp = source.timestamp
            if (timestamp <= 0L || timestamp <= lastTimestamp) return
            source.getTransformMatrix(matrix)
            GLES20.glViewport(0, 0, 720, 720)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glUniform1i(sampler, 0)
            GLES20.glUniformMatrix4fv(transform, 1, false, matrix, 0)
            val side = minOf(size.width, size.height).toFloat()
            GLES20.glUniform2f(crop, side / size.width, side / size.height)
            positions.position(0)
            coords.position(0)
            GLES20.glEnableVertexAttribArray(pos)
            GLES20.glEnableVertexAttribArray(uv)
            GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, positions)
            GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 0, coords)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            check(GLES20.glGetError() == GLES20.GL_NO_ERROR)
            // SurfaceTexture may use BOOTTIME or a sensor-specific clock.
            // MediaRecorder's encoder/audio pipeline uses monotonic time.
            // Map once per recording, preserving the real frame intervals.
            val now = System.nanoTime()
            val offset = timestampOffsetNs ?: run {
                val bootNow = android.os.SystemClock.elapsedRealtimeNanos()
                val fromBoot = timestamp - (bootNow - now)
                val mapped = when {
                    kotlin.math.abs(timestamp - now) < 1_000_000_000L -> timestamp
                    kotlin.math.abs(fromBoot - now) < 1_000_000_000L -> fromBoot
                    else -> now
                }
                (mapped - timestamp).also { timestampOffsetNs = it }
            }
            val presentation = (timestamp + offset).coerceAtMost(now)
                .coerceAtLeast(lastPresentationNs + 1L)
            check(EGLExt.eglPresentationTimeANDROID(display, window, presentation))
            check(EGL14.eglSwapBuffers(display, window))
            lastTimestamp = timestamp
            lastPresentationNs = presentation
        } catch (failure: Throwable) {
            if (enabled) {
                enabled = false
                onError(failure)
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        enabled = false
        runCatching { texture?.setOnFrameAvailableListener(null) }
        runCatching { surface?.release() }
        runCatching { texture?.release() }
        surface = null
        texture = null
        if (initialized) {
            if (context != EGL14.EGL_NO_CONTEXT && window != EGL14.EGL_NO_SURFACE &&
                EGL14.eglMakeCurrent(display, window, window, context)) {
                if (program != 0) GLES20.glDeleteProgram(program)
                if (textureId != 0) GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            }
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
            EGL14.eglReleaseThread()
            initialized = false
        }
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val message = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            error(message)
        }
        return shader
    }

    private companion object {
        fun floats(vararg values: Float) = ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(values); position(0) }
        const val VERTEX = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTextureMatrix;
            uniform vec2 uCrop;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vec2 cropped = (aTexCoord - 0.5) * uCrop + 0.5;
                vTexCoord = (uTextureMatrix * vec4(cropped, 0.0, 1.0)).xy;
            }
        """
        const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexture;
            varying vec2 vTexCoord;
            void main() { gl_FragColor = texture2D(uTexture, vTexCoord); }
        """
    }
}

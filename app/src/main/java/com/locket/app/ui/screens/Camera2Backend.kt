package com.locket.app.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraExtensionSession
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.ExtensionSessionConfiguration
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.ExifInterface
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.TextureView
import com.locket.app.model.MomentVideoLimits
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import androidx.camera.extensions.ExtensionMode
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Real native Camera2 backend. It deliberately does not use CameraX or
 * Camera2Interop: preview, still JPEG and MediaRecorder recording are driven
 * directly through CameraManager/CameraDevice/CameraCaptureSession.
 *
 * One instance owns one lens opening. [close] is idempotent and invalidates
 * every pending callback through [generation]; late onOpened devices are
 * closed immediately. All hardware callbacks run on one bounded worker.
 */
internal class Camera2Engine(
    context: Context,
    private val frontCamera: Boolean,
    private val stabilization: Boolean,
    private val highQualityStill: Boolean,
    private val requestedExtension: Int,
    private val onReady: (Caps) -> Unit,
    private val onFailure: (CameraOpenFailure, String) -> Unit
) {
    internal data class Caps(
        val hasFlash: Boolean,
        val exposureRange: IntRange?,
        val minZoom: Float,
        val maxZoom: Float,
        val focusSupported: Boolean,
        val extensionActive: Boolean
    )

    internal data class Still(val bytes: ByteArray, val rotationDegrees: Int, val width: Int, val height: Int)

    val textureView: TextureView = TextureView(context)

    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val closed = AtomicBoolean(false)
    @Volatile private var generation = 0
    @Volatile var isReady = false
        private set
    @Volatile var zoomRatio = 1f
        private set

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var device: CameraDevice? = null
    @Volatile private var session: CameraCaptureSession? = null
    @Volatile private var extensionSession: CameraExtensionSession? = null
    private var extensionSpec: NativeExtensionSpec? = null
    @Volatile private var extensionKeys: Set<CaptureRequest.Key<*>> = emptySet()
    private fun workerExecutor(): Executor = Executor { command -> handler?.post(command) }
    private var imageReader: ImageReader? = null
    @Volatile private var recorder: MediaRecorder? = null
    private var previewSurface: Surface? = null
    @Volatile private var characteristics: CameraCharacteristics? = null
    @Volatile private var sensorOrientation = 0
    @Volatile private var previewSize = Size(1440, 1080)
    @Volatile private var geometryReady = false
    private val release = CompletableDeferred<Boolean>()
    // Only the camera worker mutates these two ownership flags.
    private var openingOrOpen = false
    private var cleanupDone = false
    private var stillSize = Size(960, 720)
    private var videoSize = Size(1280, 720)
    private var photoPreviewSize = previewSize
    private var recordingPreviewSize = videoSize
    private var directSquareAvailable = false
    @Volatile private var lastRecordingMode = 0
    // A broken optimized output is not retried on this lens during this process,
    // including after the camera engine is recreated for photo/review.
    fun rejectInvalidSquareRecording() {
        val mode = lastRecordingMode
        if (mode != 0) {
            rejectedSquareModes.add(frontCamera to mode)
            Log.w(TAG, "Rejecting square recording mode $mode for this lens")
        }
    }
    private var gpuInputSize: Size? = null
    private var gpuSquareRejected = false
    private var squareBridge: SquareVideoGlBridge? = null
    private fun recordingTarget(): Surface? = squareBridge?.inputSurface ?: recorder?.surface
    private fun releaseSquareBridge() { squareBridge?.close(); squareBridge = null }
    private var activeArray: Rect? = null
    @Volatile private var exposureIndex = 0
    private var sessionRevision = 0
    private var meteringRegion: MeteringRectangle? = null
    private val repeatingQueued = AtomicBoolean(false)
    @Volatile private var recordingActive = false
    @Volatile private var lowLightBoostRequested = false
    private var readyNotified = false
    private var stillContinuation: ((Result<Still>) -> Unit)? = null
    private var recordFinalize: ((String?) -> Unit)? = null
    private var recordStarted: (() -> Unit)? = null

    private val previewListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            if (closed.get()) return
            openCamera()
        }
        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            if (geometryReady && !closed.get()) {
                surface.setDefaultBufferSize(previewSize.width, previewSize.height)
                configureTransform(width, height)
            }
        }
        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
            // The engine owns teardown; returning true lets TextureView release
            // its SurfaceTexture after close() has dropped the session.
            return true
        }
        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
            if (!readyNotified && !closed.get() && geometryReady && (session != null || extensionSession != null) && surface.timestamp > 0L) {
                configureTransform(textureView.width, textureView.height)
                readyNotified = true
                isReady = true
                val caps = caps()
                textureView.post { if (!closed.get()) onReady(caps) }
            }
        }
    }

    fun open() {
        if (closed.get()) return
        val worker = HandlerThread("locket-camera2").apply { start() }
        thread = worker
        handler = Handler(worker.looper)
        textureView.surfaceTextureListener = previewListener
        if (textureView.isAvailable) {
            openCamera()
        }
    }

    /** Release on the owning worker, not the UI thread. The next engine may
     * open only after CameraDevice.onClosed (or proof no open was pending). */
    fun close(): CompletableDeferred<Boolean> {
        if (!closed.compareAndSet(false, true)) return release
        generation++
        isReady = false
        textureView.surfaceTextureListener = null
        val worker = handler
        if (worker == null) {
            release.complete(true)
            return release
        }
        worker.post {
            val pendingStill = stillContinuation
            stillContinuation = null
            pendingStill?.invoke(Result.failure(IllegalStateException("Camera đã đóng")))
            val finalize = recordFinalize
            recordFinalize = null
            recordStarted = null
            val wasRecording = recordingActive
            recordingActive = false
            squareBridge?.stop()
            runCatching { session?.stopRepeating() }
            releaseSquareBridge()
            runCatching { if (wasRecording) recorder?.stop() }
            runCatching { recorder?.reset() }
            runCatching { recorder?.release() }
            recorder = null
            if (finalize != null) Handler(android.os.Looper.getMainLooper()).post { finalize("cancelled") }
            // Closing the session/device cancels pending requests. Avoid a
            // synchronous abortCaptures binder call on every lens flip.
            if (Build.VERSION.SDK_INT >= 31) runCatching { extensionSession?.close() }
            extensionSession = null
            runCatching { session?.close() }
            session = null
            runCatching { device?.close() }
            device = null
            runCatching { imageReader?.close() }
            imageReader = null
            runCatching { previewSurface?.release() }
            previewSurface = null
            cleanupDone = true
            if (!openingOrOpen) finishClose(true)
            // Callers bound their wait; retain the callback looper until a
            // late onOpened can close its device and onClosed confirms it.
        }
        return release
    }

    private fun finishClose(confirmed: Boolean) {
        if (!release.complete(confirmed)) return
        // Remove the watchdog before quitting; no idle thread is retained.
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        thread = null
        handler = null
    }

    /**
     * Keep the TextureView content transform at identity. Some implementations
     * return the raw surface from getBitmap even when setTransform is active.
     * Read the untransformed surface, then render the exact same view matrix
     * used by the live preview into the visible viewport.
     */
    fun snapshot(): Bitmap? {
        if (closed.get() || !isReady) return null
        val width = textureView.width
        val height = textureView.height
        if (width <= 0 || height <= 0) return null
        return runCatching {
            val matrix = Matrix(textureView.matrix)
            if (matrix.isIdentity) return@runCatching textureView.bitmap
            // Sample at the displayed scale before cropping, rather than
            // stretching a viewport-sized readback and losing detail.
            val readWidth = maxOf(width, (width * abs(textureView.scaleX)).roundToInt())
            val readHeight = maxOf(height, (height * abs(textureView.scaleY)).roundToInt())
            val raw = textureView.getBitmap(readWidth, readHeight) ?: return@runCatching null
            try {
                matrix.preScale(width.toFloat() / raw.width, height.toFloat() / raw.height)
                val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    Canvas(output).drawBitmap(raw, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
                    output
                } catch (error: Throwable) {
                    output.recycle()
                    throw error
                }
            } finally {
                raw.recycle()
            }
        }.getOrNull()
    }

    fun setZoom(ratio: Float) {
        val caps = caps()
        val next = ratio.coerceIn(caps.minZoom, caps.maxZoom)
        if (next == zoomRatio) return
        zoomRatio = next
        if ((session != null || extensionSession != null) && !recordingActive) startPreviewRepeating()
        else if (session != null) startRecordingRepeating()
    }

    fun setExposure(index: Int) {
        val range = caps().exposureRange ?: return
        val next = index.coerceIn(range.first, range.last)
        if (next == exposureIndex) return
        exposureIndex = next
        if ((session != null || extensionSession != null) && !recordingActive) startPreviewRepeating()
        else if (session != null) startRecordingRepeating()
    }

    /** Map a view tap into sensor metering coordinates. Returns false when
     * the device has no AF/AE regions to meter with. */
    fun meterAt(x: Float, y: Float, viewWidth: Int, viewHeight: Int): Boolean {
        val chars = characteristics ?: return false
        val array = activeArray ?: return false
        val maxAf = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        val maxAe = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        if (maxAf == 0 && maxAe == 0) return false
        if (session == null || viewWidth <= 0 || viewHeight <= 0) return false
        // Invert the actual view transform rather than assuming the long
        // sensor axis is horizontal in the displayed square.
        val inverse = Matrix()
        if (!textureView.matrix.invert(inverse)) return false
        val point = floatArrayOf(x, y)
        inverse.mapPoints(point)
        var fx = (point[0] / viewWidth).coerceIn(0f, 1f)
        val fy = (point[1] / viewHeight).coerceIn(0f, 1f)
        if (frontCamera) fx = 1f - fx
        val (sx, sy) = when (sensorOrientation % 360) {
            90 -> fy to 1f - fx
            180 -> 1f - fx to 1f - fy
            270 -> 1f - fy to fx
            else -> fx to fy
        }
        // On CONTROL_ZOOM_RATIO devices the coordinate system is already
        // zoom-adjusted; applying the software crop again double-counts zoom.
        val crop = if (Build.VERSION.SDK_INT >= 30 &&
            chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null) array else cropRegion()
        val cx = crop.left + sx * crop.width()
        val cy = crop.top + sy * crop.height()
        val half = (minOf(crop.width(), crop.height()) * 0.06f).roundToInt().coerceAtLeast(1)
        val region = MeteringRectangle(
            Rect(
                (cx - half).roundToInt().coerceIn(array.left, array.right - 1),
                (cy - half).roundToInt().coerceIn(array.top, array.bottom - 1),
                (cx + half).roundToInt().coerceIn(array.left + 1, array.right),
                (cy + half).roundToInt().coerceIn(array.top + 1, array.bottom)
            ), MeteringRectangle.METERING_WEIGHT_MAX
        )
        val gen = generation
        handler?.post {
            if (closed.get() || gen != generation) return@post
            val dev = device ?: return@post
            val sess = session ?: return@post
            runCatching {
                val builder = dev.createCaptureRequest(if (recordingActive) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
                previewSurface?.let { builder.addTarget(it) }
                if (recordingActive) recordingTarget()?.let { builder.addTarget(it) }
                meteringRegion = region
                applyCommon(builder, recording = recordingActive)
                if (maxAf > 0 && chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                        ?.any { it == CaptureRequest.CONTROL_AF_MODE_AUTO ||
                            it == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE ||
                            it == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO } == true) {
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                }
                sess.capture(builder.build(), null, handler)
                // Release tap metering after a bounded interval like CameraX.
                handler?.postDelayed({
                    if (!closed.get() && meteringRegion === region) {
                        meteringRegion = null
                        queueRepeating()
                    }
                }, 5_000L)
                // Restore continuous AF/AE repeating after the trigger.
                if (recordingActive) startRecordingRepeating() else startPreviewRepeating()
            }
        }
        return true
    }

    /** Apply the shared preference without replacing the session or lens. */
    fun setLowLightBoost(enabled: Boolean) {
        if (lowLightBoostRequested == enabled) return
        lowLightBoostRequested = enabled
        if (extensionSession != null) return
        if (recordingActive) startRecordingRepeating() else startPreviewRepeating()
    }

    suspend fun captureStill(flashOn: Boolean, flashAuto: Boolean): Still {
        check(!closed.get() && device != null && (session != null || extensionSession != null) && imageReader != null) {
            "Camera2 chưa sẵn sàng chụp"
        }
        val result = withTimeoutOrNull(if (extensionSession != null) 25_000L else 8_000L) {
            suspendCancellableCoroutine<Result<Still>> { continuation ->
                stillContinuation = { outcome ->
                    if (continuation.isActive) continuation.resume(outcome)
                }
                continuation.invokeOnCancellation {
                    if (stillContinuation != null) stillContinuation = null
                }
                val gen = generation
                handler?.post {
                    if (closed.get() || gen != generation) {
                        stillContinuation?.invoke(Result.failure(IllegalStateException("Camera đã đóng")))
                        stillContinuation = null
                        return@post
                    }
                    val dev = device
                    val sess = session
                    val reader = imageReader
                    if (dev == null || (sess == null && extensionSession == null) || reader == null) {
                        stillContinuation?.invoke(Result.failure(IllegalStateException("Camera2 chưa sẵn sàng")))
                        stillContinuation = null
                        return@post
                    }
                    runCatching {
                        val builder = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                        builder.addTarget(reader.surface)
                        if (Build.VERSION.SDK_INT >= 31 && extensionSession != null) {
                            applyExtensionControls(builder, still = true)
                            checkNotNull(extensionSession).capture(builder.build(), workerExecutor(),
                                object : CameraExtensionSession.ExtensionCaptureCallback() {
                                    override fun onCaptureFailed(session: CameraExtensionSession, request: CaptureRequest) {
                                        stillContinuation?.invoke(Result.failure(IllegalStateException("Chụp Extension thất bại")))
                                        stillContinuation = null
                                    }
                                    override fun onCaptureSequenceAborted(session: CameraExtensionSession, sequenceId: Int) {
                                        stillContinuation?.invoke(Result.failure(IllegalStateException("Chụp Extension bị hủy")))
                                        stillContinuation = null
                                    }
                                })
                            return@runCatching
                        }
                        applyCommon(builder, recording = false, stillCapture = true)
                        builder.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation())
                        builder.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
                        val hasFlash = caps().hasFlash
                        builder.set(
                            CaptureRequest.CONTROL_AE_MODE,
                            when {
                                hasFlash && flashOn -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                                hasFlash && flashAuto -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                                else -> CaptureRequest.CONTROL_AE_MODE_ON
                            }
                        )
                        checkNotNull(sess).capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureFailed(
                                session: CameraCaptureSession,
                                request: CaptureRequest,
                                failure: CaptureFailure
                            ) {
                                stillContinuation?.invoke(
                                    Result.failure(IllegalStateException("Chụp thất bại (${failure.reason})"))
                                )
                                stillContinuation = null
                                if (!closed.get() && !recordingActive) startPreviewRepeating()
                            }
                            override fun onCaptureCompleted(
                                session: CameraCaptureSession,
                                request: CaptureRequest,
                                result: TotalCaptureResult
                            ) {
                                if (!closed.get() && !recordingActive) startPreviewRepeating()
                            }
                        }, handler)
                    }.onFailure { error ->
                        stillContinuation?.invoke(Result.failure(error))
                        stillContinuation = null
                    }
                }
            }
        } ?: run {
            if (extensionSession != null) fail(CameraOpenFailure.SESSION_CONFIGURATION, "Chụp Extension quá thời gian chờ")
            throw IllegalStateException("Chụp ảnh quá thời gian chờ")
        }
        return result.getOrThrow()
    }

    /**
     * Hold-to-record through MediaRecorder. The session is reconfigured to
     * include the recorder surface, then restored to preview+still on stop.
     * [onFinalize] receives null on success or an error tag; the caller owns
     * validating/deleting [file].
     */
    fun startRecording(
        file: File,
        audioEnabled: Boolean,
        mirrorVideo: Boolean,
        onStarted: () -> Unit,
        onFinalize: (String?) -> Unit
    ) {
        if (closed.get() || recordingActive || device == null || extensionSession != null) {
            onFinalize("not-ready")
            return
        }
        lastRecordingMode = 0
        recordStarted = onStarted
        recordFinalize = onFinalize
        val gen = generation
        handler?.post {
            if (closed.get() || gen != generation) {
                finishRecording("cancelled")
                return@post
            }
            // Only switch paths before the recorder actually starts. GPU mode
            // is automatically eligible for ordinary rear SDR capture.
            val gpuEligible = EXPERIMENTAL_SQUARE_RECORDING && !frontCamera && !mirrorVideo && !gpuSquareRejected &&
                (frontCamera to 2) !in rejectedSquareModes &&
                gpuInputSize != null && !highQualityStill && extensionSpec == null &&
                runCatching { supportsSquareAvc(fpsRange(recording = true)?.upper?.coerceIn(1, 30) ?: 30) }.getOrDefault(false)
            // 0 = standard, 1 = direct HAL square, 2 = EGL square.
            fun attempt(mode: Int) {
                if (closed.get() || gen != generation || recordFinalize == null) return
                val direct = mode == 1
                val gpu = mode == 2
                val size = if (mode != 0) Size(720, 720) else videoSize
                fun failed(reason: String) {
                    if (mode != 0 && !closed.get() && gen == generation && recordFinalize != null) {
                        if (direct) directSquareAvailable = false else gpuSquareRejected = true
                        rejectedSquareModes.add(frontCamera to mode)
                        recordingActive = false
                        runCatching { session?.stopRepeating() }
                        runCatching { session?.close() }
                        session = null
                        releaseSquareBridge()
                        runCatching { recorder?.reset() }
                        runCatching { recorder?.release() }
                        recorder = null
                        file.delete()
                        Log.w(TAG, "Square recording mode $mode unavailable ($reason); retrying compatible route")
                        attempt(if (direct && gpuEligible) 2 else 0)
                    } else finishRecording(reason)
                }
                try {
                    val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(appContext) else @Suppress("DEPRECATION") MediaRecorder()
                    recorder = rec
                    if (audioEnabled) rec.setAudioSource(MediaRecorder.AudioSource.MIC)
                    rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
                    rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    rec.setOutputFile(file.absolutePath)
                    rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                    rec.setVideoSize(size.width, size.height)
                    val recordFps = fpsRange(recording = true)?.upper?.coerceIn(1, 30) ?: 30
                    rec.setVideoFrameRate(recordFps)
                    // A direct output does not get the usual 4 Mbps SDR export.
                    rec.setVideoEncodingBitRate(if (mode != 0) 4_000_000 else videoBitRate(recordFps))
                    if (audioEnabled) {
                        rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                        rec.setAudioEncodingBitRate(128_000)
                        rec.setAudioSamplingRate(44_100)
                    }
                    // Standard recorder receives sensor-native frames. Apply display
                    // orientation once in MP4 metadata; Media3 handles final crop/mirror.
                    val orientationHint = jpegOrientation()
                    rec.setOrientationHint(orientationHint)
                    rec.setMaxDuration(MomentVideoLimits.MAX_DURATION_MS.toInt())
                    rec.setMaxFileSize(MomentVideoLimits.MAX_BYTES)
                    rec.setOnInfoListener { _, what, _ ->
                        if (recorder === rec && recordingActive &&
                            (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                                what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED)
                        ) stopRecording(limitReached = true)
                    }
                    rec.setOnErrorListener { _, _, _ ->
                        if (recorder === rec && recordingActive) stopRecording(error = true)
                    }
                    rec.prepare()
                    if (gpu) {
                        squareBridge = SquareVideoGlBridge(checkNotNull(gpuInputSize), rec.surface, checkNotNull(handler)) { failure ->
                            Log.w(TAG, "GPU square recording failed", failure)
                            gpuSquareRejected = true
                            if (recorder === rec && recordingActive) stopRecording(error = true)
                        }
                    }
                    val target = checkNotNull(recordingTarget())
                    val surfaces = listOfNotNull(previewSurface, target)
                    createSession(surfaces, gen, recordingPreviewSize) { configured ->
                        if (closed.get() || gen != generation || recorder !== rec || recordFinalize == null) return@createSession
                        if (!configured) {
                            failed("session-configuration")
                            return@createSession
                        }
                        handler?.post {
                            if (closed.get() || gen != generation || recorder !== rec || recordFinalize == null) return@post
                            try {
                                val builder = checkNotNull(device).createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                                builder.addTarget(checkNotNull(previewSurface))
                                builder.addTarget(target)
                                applyCommon(builder, recording = true)
                                checkNotNull(session).setRepeatingRequest(builder.build(), null, handler)
                                rec.start()
                                lastRecordingMode = mode
                                recordingActive = true
                                squareBridge?.start()
                                if (gpu) handler?.postDelayed({
                                    val bridge = squareBridge
                                    if (recorder === rec && recordingActive && bridge != null && !bridge.hasFrame) {
                                        gpuSquareRejected = true
                                        stopRecording(error = true)
                                    }
                                }, 2000L)
                                Log.d(TAG, "Recording started: ${size.width}x${size.height}, mode=$mode, front=$frontCamera, orientation=$orientationHint, fps=$recordFps")
                                val started = recordStarted
                                recordStarted = null
                                if (started != null) textureView.post { if (!closed.get() && recordingActive) started() }
                            } catch (e: Exception) {
                                Log.w(TAG, "Camera2 recorder start failed", e)
                                recordingActive = false
                                failed("recorder-start")
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Camera2 recorder prepare failed", e)
                    failed("recorder-prepare")
                }
            }
            // Stability baseline: only the standard path until direct HAL/EGL
            // output geometry and rotation are verified on real devices.
            attempt(if (!EXPERIMENTAL_SQUARE_RECORDING) 0
                else if (directSquareAvailable && !mirrorVideo && (frontCamera to 1) !in rejectedSquareModes) 1
                else if (gpuEligible) 2 else 0)
        }
    }

    fun stopRecording(limitReached: Boolean = false, error: Boolean = false) {
        val gen = generation
        handler?.post {
            if (gen != generation || closed.get() || recordFinalize == null) return@post
            val wasActive = recordingActive
            recordingActive = false
            var stopError = error
            squareBridge?.stop()
            if (wasActive) {
                // Stop feeding the recorder surface before finalizing its muxer.
                // In-flight frames may drain normally; don't abort the capture queue.
                runCatching { session?.stopRepeating() }
                try {
                    recorder?.stop()
                } catch (e: Exception) {
                    // stop() throws when no valid frames were recorded.
                    stopError = true
                }
            }
            if (stopError) rejectInvalidSquareRecording()
            if (squareBridge != null) {
                runCatching { session?.close() }
                session = null
                releaseSquareBridge()
            }
            runCatching { recorder?.reset() }
            runCatching { recorder?.release() }
            recorder = null
            // Restore the preview+still session before reporting completion so
            // the viewfinder is live again behind the review transition.
            if (!closed.get()) {
                val surfaces = listOfNotNull(previewSurface, imageReader?.surface)
                createSession(surfaces, gen) { configured ->
                    if (configured) startPreviewRepeating()
                    else fail(CameraOpenFailure.SESSION_CONFIGURATION, "Không khôi phục được preview Camera2")
                }
            }
            val finalize = recordFinalize
            recordFinalize = null
            recordStarted = null
            val error = when {
                stopError -> "recorder-error"
                !wasActive -> "cancelled"
                limitReached -> null // valid file at the configured limit
                else -> null
            }
            if (finalize != null) textureView.post { finalize(error) }
        }
    }

    private fun finishRecording(error: String?) {
        val finalize = recordFinalize
        recordFinalize = null
        recordStarted = null
        if (error != null) {
            if (squareBridge != null) {
                runCatching { session?.stopRepeating() }
                runCatching { session?.close() }
                session = null
                releaseSquareBridge()
            }
            runCatching { recorder?.reset() }
            runCatching { recorder?.release() }
            recorder = null
            recordingActive = false
            if (!closed.get() && device != null) {
                val surfaces = listOfNotNull(previewSurface, imageReader?.surface)
                createSession(surfaces, generation) { configured ->
                    if (configured) startPreviewRepeating()
                    else fail(CameraOpenFailure.SESSION_CONFIGURATION, "Không khôi phục được preview Camera2")
                }
            }
        }
        if (finalize != null) textureView.post { finalize(error) }
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        if (closed.get() || device != null) return
        val gen = generation
        handler?.post {
            // Surface availability and open() may both enqueue an opening.
            // Check ownership on the worker before allocating any surfaces.
            if (closed.get() || gen != generation || openingOrOpen) return@post
            try {
                val cameraId = selectCameraId()
                    ?: run {
                        fail(CameraOpenFailure.BACKEND_UNSUPPORTED, "Thiết bị không có camera này")
                        return@post
                    }
                val chars = manager.getCameraCharacteristics(cameraId)
                characteristics = chars
                sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?: run {
                        fail(CameraOpenFailure.BACKEND_UNSUPPORTED, "Camera không hỗ trợ stream")
                        return@post
                    }
                stillSize = chooseSize(
                    map.getOutputSizes(ImageFormat.JPEG),
                    if (highQualityStill) 4096 else 960,
                    if (highQualityStill) 3072 else 720
                )
                val previewOptions = map.getOutputSizes(SurfaceTexture::class.java)
                // For HQ stills, use the same stream aspect when available so
                // the ISP's centered stream crop covers the same sensor region.
                val matchingPreview = if (highQualityStill) previewOptions?.filter {
                    it.width.toLong() * stillSize.height == stillSize.width.toLong() * it.height
                }?.takeIf { it.isNotEmpty() }?.toTypedArray() else null
                previewSize = chooseSize(matchingPreview ?: previewOptions, 1600, 1200)
                if (Build.VERSION.SDK_INT >= 31) {
                    extensionSpec = nativeExtensionSpec(manager, cameraId, requestedExtension)
                    extensionSpec?.let { spec ->
                        stillSize = chooseSize(spec.jpegSizes.toTypedArray(), 4096, 3072)
                        val matching = spec.previewSizes.filter {
                            it.width.toLong() * stillSize.height == stillSize.width.toLong() * it.height
                        }
                        previewSize = chooseSize((matching.ifEmpty { spec.previewSizes }).toTypedArray(), 1600, 1200)
                        extensionKeys = spec.keys
                    }
                }
                val videoOptions = map.getOutputSizes(MediaRecorder::class.java)
                videoSize = chooseSize(videoOptions, 1280, 720, preferVideoAspect = true)
                // For normal snapshots, retain one preview buffer and sensor
                // aspect through preview -> record -> preview. Changing the
                // buffer aspect on a still-latched TextureView frame stretches
                // it until the first frame of the replacement session arrives.
                // A supported 4:3 recording with the same 720px short edge
                // preserves the usual photo field of view without losing
                // square output resolution. Otherwise use the HD recorder's
                // aspect for the normal preview from the outset.
                if (!highQualityStill && extensionSpec == null) {
                    videoOptions.orEmpty().firstOrNull { size ->
                        minOf(size.width, size.height) == 720 &&
                            size.width.toLong() * previewSize.height == previewSize.width.toLong() * size.height
                    }?.let { videoSize = it }
                }
                val videoAspect = videoSize.width.toDouble() / videoSize.height
                val videoArea = videoSize.width.toLong() * videoSize.height
                val matchedPreview = previewOptions.orEmpty()
                    .filter { it.width > 0 && it.height > 0 }
                    .minWithOrNull(compareBy<Size> {
                        abs(it.width.toDouble() / it.height - videoAspect)
                    }.thenBy { abs(it.width.toLong() * it.height - videoArea) })
                if (!highQualityStill && extensionSpec == null && matchedPreview != null) {
                    // Preserve a proven same-aspect photo preview if possible;
                    // use exactly that same buffer in the recording session.
                    if (previewSize.width.toLong() * videoSize.height !=
                        videoSize.width.toLong() * previewSize.height) previewSize = matchedPreview
                }
                photoPreviewSize = previewSize
                recordingPreviewSize = if (!highQualityStill && extensionSpec == null) photoPreviewSize
                    else matchedPreview ?: photoPreviewSize
                // For a landscape sensor, a preview aspect between square
                // and the active array aspect can show the same center-square
                // sensor region as a square recorder. Do not change the
                // preview buffer or narrow its FOV just to enable direct mode.
                val array = activeArray
                val sensorAspect = if (array != null && array.height() > 0)
                    array.width().toDouble() / array.height() else 0.0
                val previewAspect = recordingPreviewSize.width.toDouble() / recordingPreviewSize.height
                val square = Size(720, 720)
                val recordFps = fpsRange(recording = true)?.upper?.coerceIn(1, 30) ?: 30
                directSquareAvailable = EXPERIMENTAL_SQUARE_RECORDING && !highQualityStill && extensionSpec == null &&
                    photoPreviewSize == recordingPreviewSize &&
                    previewAspect >= 1.0 && previewAspect <= sensorAspect + 0.001 &&
                    videoOptions.orEmpty().contains(square) &&
                    runCatching {
                        val minDuration = map.getOutputMinFrameDuration(MediaRecorder::class.java, square)
                        (minDuration == 0L || minDuration <= 1_000_000_000L / recordFps + 1_000_000L) &&
                            supportsSquareAvc(recordFps)
                    }.getOrDefault(false)
                // Choose a bounded same-aspect PRIVATE source for EGL so
                // the center crop matches the existing viewfinder geometry.
                gpuInputSize = if (EXPERIMENTAL_SQUARE_RECORDING && !highQualityStill && extensionSpec == null &&
                    photoPreviewSize == recordingPreviewSize) {
                    previewOptions.orEmpty().filter { size ->
                        minOf(size.width, size.height) >= 720 &&
                            size.width.toLong() * size.height <= 2_100_000L &&
                            size.width.toLong() * recordingPreviewSize.height ==
                                recordingPreviewSize.width.toLong() * size.height &&
                            runCatching {
                                val duration = map.getOutputMinFrameDuration(SurfaceTexture::class.java, size)
                                duration == 0L || duration <= 1_000_000_000L / recordFps + 1_000_000L
                            }.getOrDefault(false)
                    }.minByOrNull { it.width.toLong() * it.height }
                } else null
                val texture = textureView.surfaceTexture
                    ?: run {
                        fail(CameraOpenFailure.PREVIEW_TIMEOUT, "Preview chưa sẵn sàng")
                        return@post
                    }
                texture.setDefaultBufferSize(previewSize.width, previewSize.height)
                geometryReady = true
                textureView.post {
                    if (!closed.get()) configureTransform(textureView.width, textureView.height)
                }
                previewSurface?.release()
                previewSurface = Surface(texture)
                imageReader?.close()
                imageReader = ImageReader.newInstance(
                    stillSize.width, stillSize.height, ImageFormat.JPEG, 2
                ).apply {
                    setOnImageAvailableListener({ reader ->
                        val image = runCatching { reader.acquireLatestImage() }.getOrNull()
                        if (image == null) return@setOnImageAvailableListener
                        try {
                            val buffer = image.planes[0].buffer.duplicate()
                            val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
                            // The HAL may rotate pixels OR write EXIF orientation.
                            // Decode the JPEG's actual orientation, not the requested
                            // angle (which would rotate some devices twice).
                            val rotation = runCatching {
                                when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)) {
                                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                                    ExifInterface.ORIENTATION_NORMAL -> 0
                                    else -> jpegOrientation()
                                }
                            }.getOrDefault(jpegOrientation())
                            val still = Still(bytes, rotation, image.width, image.height)
                            stillContinuation?.invoke(Result.success(still))
                        } catch (e: Exception) {
                            stillContinuation?.invoke(Result.failure(e))
                        } finally {
                            stillContinuation = null
                            image.close()
                        }
                    }, handler)
                }
                openingOrOpen = true
                manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                    override fun onClosed(camera: CameraDevice) {
                        openingOrOpen = false
                        if (closed.get() && cleanupDone) finishClose(true)
                    }
                    override fun onOpened(camera: CameraDevice) {
                        if (closed.get() || gen != generation) {
                            camera.close()
                            return
                        }
                        device = camera
                        val surfaces = listOfNotNull(previewSurface, imageReader?.surface)
                        if (Build.VERSION.SDK_INT >= 31 && extensionSpec != null) {
                            createExtensionSession(camera, surfaces, gen, checkNotNull(extensionSpec))
                        } else {
                            createSession(surfaces, gen) { configured ->
                                if (configured) startPreviewRepeating()
                                else fail(CameraOpenFailure.SESSION_CONFIGURATION, "Không cấu hình được phiên camera")
                            }
                        }
                    }
                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        if (device === camera) device = null
                        if (!closed.get() && gen == generation) {
                            fail(CameraOpenFailure.DISCONNECTED, "Camera bị ngắt kết nối")
                        }
                    }
                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (device === camera) device = null
                        if (closed.get() || gen != generation) return
                        val failure = when (error) {
                            CameraDevice.StateCallback.ERROR_CAMERA_IN_USE,
                            CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> CameraOpenFailure.CAMERA_IN_USE
                            CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> CameraOpenFailure.CAMERA_DISABLED
                            CameraDevice.StateCallback.ERROR_CAMERA_DEVICE,
                            CameraDevice.StateCallback.ERROR_CAMERA_SERVICE -> CameraOpenFailure.SESSION_CONFIGURATION
                            else -> CameraOpenFailure.UNKNOWN
                        }
                        fail(failure, "Không thể mở camera ($error)")
                    }
                }, handler)
            } catch (e: SecurityException) {
                openingOrOpen = false
                fail(CameraOpenFailure.PERMISSION, "Chưa có quyền camera")
            } catch (e: Exception) {
                openingOrOpen = false
                Log.w(TAG, "Camera2 open failed", e)
                fail(CameraOpenFailure.SESSION_CONFIGURATION, "Không thể mở camera: ${e.message ?: "lỗi không xác định"}")
            }
        }
    }

    @android.annotation.TargetApi(31)
    private fun createExtensionSession(dev: CameraDevice, surfaces: List<Surface>, gen: Int, spec: NativeExtensionSpec) {
        try {
            val config = ExtensionSessionConfiguration(spec.mode, surfaces.map { OutputConfiguration(it) },
                workerExecutor(), object : CameraExtensionSession.StateCallback() {
                    override fun onConfigured(session: CameraExtensionSession) {
                        if (closed.get() || gen != generation) {
                            session.close()
                            return
                        }
                        extensionSession = session
                        queueRepeating()
                    }
                    override fun onConfigureFailed(session: CameraExtensionSession) {
                        runCatching { session.close() }
                        if (!closed.get() && gen == generation)
                            fail(CameraOpenFailure.SESSION_CONFIGURATION, "Không cấu hình được Extension")
                    }
                })
            dev.createExtensionSession(config)
        } catch (e: Exception) {
            Log.w(TAG, "Camera2 extension session failed", e)
            fail(CameraOpenFailure.SESSION_CONFIGURATION, "Không mở được Extension")
        }
    }

    @android.annotation.TargetApi(31)
    private fun applyExtensionControls(builder: CaptureRequest.Builder, still: Boolean) {
        // API 31/32 do not expose request-key negotiation. Use OEM defaults.
        if (Build.VERSION.SDK_INT < 33) return
        if (CaptureRequest.CONTROL_ZOOM_RATIO in extensionKeys)
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio)
        if (CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION in extensionKeys)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposureIndex)
        if (still && CaptureRequest.JPEG_ORIENTATION in extensionKeys)
            builder.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation())
        if (still && CaptureRequest.JPEG_QUALITY in extensionKeys)
            builder.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
    }

    private fun createSession(
        surfaces: List<Surface>, gen: Int, bufferSize: Size = photoPreviewSize,
        onConfigured: (Boolean) -> Unit
    ) {
        val dev = device
        if (dev == null || closed.get() || gen != generation || surfaces.isEmpty()) {
            onConfigured(false)
            return
        }
        val revision = ++sessionRevision
        val previous = session
        session = null
        try {
            if (previewSize != bufferSize) {
                // A different buffer geometry cannot reuse the old output.
                runCatching { previous?.close() }
                val texture = checkNotNull(textureView.surfaceTexture)
                previewSize = bufferSize
                texture.setDefaultBufferSize(bufferSize.width, bufferSize.height)
                textureView.post {
                    if (!closed.get()) configureTransform(textureView.width, textureView.height)
                }
            }
            // For unchanged preview outputs, let CameraDevice replace the
            // previous session itself so HAL can reuse the stream configuration.
            @Suppress("DEPRECATION")
            dev.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (closed.get() || gen != generation || revision != sessionRevision) {
                        configured.close()
                        return
                    }
                    session = configured
                    onConfigured(true)
                }
                override fun onConfigureFailed(failed: CameraCaptureSession) {
                    failed.close()
                    if (!closed.get() && gen == generation && revision == sessionRevision) onConfigured(false)
                }
            }, handler)
        } catch (e: Exception) {
            runCatching { previous?.close() }
            Log.w(TAG, "Camera2 session create failed", e)
            onConfigured(false)
        }
    }

    private fun startPreviewRepeating() = queueRepeating()
    private fun startRecordingRepeating() = queueRepeating()

    // Coalesce rapid pinch/EV changes into one pending request. Resolve the
    // current session on the worker, never submit against a captured old one.
    private fun queueRepeating() {
        val worker = handler ?: return
        if (closed.get() || !repeatingQueued.compareAndSet(false, true)) return
        if (!worker.post {
            repeatingQueued.set(false)
            if (closed.get()) return@post
            val dev = device ?: return@post
            val surface = previewSurface ?: return@post
            if (Build.VERSION.SDK_INT >= 31) {
                val ext = extensionSession
                if (ext != null) {
                    runCatching {
                        val request = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                        request.addTarget(surface)
                        applyExtensionControls(request, still = false)
                        ext.setRepeatingRequest(request.build(), workerExecutor(),
                            object : CameraExtensionSession.ExtensionCaptureCallback() {})
                    }.onFailure {
                        Log.w(TAG, "Camera2 extension preview failed", it)
                        fail(CameraOpenFailure.SESSION_CONFIGURATION, "Không chạy được Extension")
                    }
                    return@post
                }
            }
            val sess = session ?: return@post
            val recording = recordingActive
            runCatching {
                val builder = dev.createCaptureRequest(if (recording) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
                builder.addTarget(surface)
                if (recording) builder.addTarget(checkNotNull(recordingTarget()))
                applyCommon(builder, recording = recording)
                sess.setRepeatingRequest(builder.build(), null, worker)
            }.onFailure { Log.w(TAG, "Camera2 repeating request failed", it) }
        }) repeatingQueued.set(false)
    }

    private fun applyCommon(builder: CaptureRequest.Builder, recording: Boolean, stillCapture: Boolean = false) {
        val chars = characteristics
        val targetRange = fpsRange(recording)
        val boostRange = if (lowLightBoostRequested && !stillCapture) {
            nativeLowLightRange(chars)?.let { supported ->
                // Low-light boost must not silently replace the recording FPS
                // range with a slower or wider one after the encoder is configured.
                if (recording) targetRange?.takeIf { it.upper <= 30 } else supported
            }
        } else null
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        val afModes = chars?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        val preferredAf = if (recording) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        val afMode = listOf(preferredAf, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
            CaptureRequest.CONTROL_AF_MODE_AUTO, CaptureRequest.CONTROL_AF_MODE_OFF)
            .firstOrNull { afModes?.contains(it) == true }
        afMode?.let { builder.set(CaptureRequest.CONTROL_AF_MODE, it) }
        meteringRegion?.let { region ->
            if ((chars?.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0)
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
            if ((chars?.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0)
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
        }
        builder.set(CaptureRequest.CONTROL_AE_MODE,
            if (Build.VERSION.SDK_INT >= 35 && boostRange != null)
                CaptureRequest.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY
            else CaptureRequest.CONTROL_AE_MODE_ON)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        // The same automatic antibanding policy for both templates avoids
        // a template-specific switch in exposure under artificial lighting.
        if (chars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)
                ?.contains(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO) == true) {
            builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO)
        }
        // Native low-light boost requires an advertised FPS range capped at 30.
        (boostRange ?: targetRange)?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        val compensationRange = chars?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        if (compensationRange != null && compensationRange.upper > compensationRange.lower) {
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                exposureIndex.coerceIn(compensationRange.lower, compensationRange.upper))
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val zoomRange = chars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (zoomRange != null) {
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio.coerceIn(zoomRange.lower, zoomRange.upper))
            } else {
                builder.set(CaptureRequest.SCALER_CROP_REGION, cropRegion())
            }
        } else {
            builder.set(CaptureRequest.SCALER_CROP_REGION, cropRegion())
        }
        // Match the CameraX preview policy: do not crop the HQ photo preview
        // through electronic stabilization. Prefer preview stabilization where
        // supported; do not request competing optical and electronic modes.
        val videoModes = chars?.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
        val optical = chars?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        val stabilize = stabilization && !stillCapture && (recording || !highQualityStill)
        val electronicMode = when {
            !stabilize -> CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            Build.VERSION.SDK_INT >= 33 && videoModes?.contains(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION) == true ->
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
            videoModes?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true ->
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            else -> CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
        }
        if (videoModes?.contains(electronicMode) == true) {
            builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, electronicMode)
        }
        val opticalMode = if (stabilize && electronicMode == CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON else CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
        if (!stillCapture && optical?.contains(opticalMode) == true) {
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, opticalMode)
        }
    }

    private fun fpsRange(recording: Boolean): Range<Int>? {
        val ranges = characteristics
            ?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.toList().orEmpty()
        if (ranges.isEmpty()) return null
        return if (recording) {
            // Prefer the widest supported variable range capped at 30.
            // This lets AE lengthen exposure in dim scenes rather than
            // forcing the sensor to jump to a fixed 30 fps exposure.
            ranges.filter { it.upper == 30 }.minByOrNull { it.lower }
                ?: ranges.filter { it.upper < 30 }.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenByDescending { it.lower })
                ?: ranges.minWithOrNull(compareBy<Range<Int>> { abs(it.upper - 30) }.thenByDescending { it.lower })
        } else {
            adaptivePhotoPreviewFps(ranges)
        }
    }

    private fun cropRegion(): Rect {
        val array = activeArray ?: return Rect(0, 0, previewSize.width, previewSize.height)
        if (zoomRatio <= 1.01f) return Rect(array)
        val width = (array.width() / zoomRatio).roundToInt().coerceAtLeast(1)
        val height = (array.height() / zoomRatio).roundToInt().coerceAtLeast(1)
        val left = array.left + (array.width() - width) / 2
        val top = array.top + (array.height() - height) / 2
        return Rect(left, top, left + width, top + height)
    }

    private fun caps(): Caps {
        val chars = characteristics
        val exposure = chars?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val maxDigitalZoom = chars?.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        val zoomRange = if (Build.VERSION.SDK_INT >= 30) {
            chars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        } else null
        return Caps(
            hasFlash = extensionSession == null && chars?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
            exposureRange = exposure?.takeIf { it.upper > it.lower &&
                (extensionSession == null || CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION in extensionKeys) }?.let { it.lower..it.upper },
            minZoom = if (extensionSession != null && CaptureRequest.CONTROL_ZOOM_RATIO !in extensionKeys) 1f else zoomRange?.lower ?: 1f,
            maxZoom = if (extensionSession != null && CaptureRequest.CONTROL_ZOOM_RATIO !in extensionKeys) 1f else (zoomRange?.upper ?: maxDigitalZoom).coerceAtLeast(1f),
            focusSupported = extensionSession == null && (chars?.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0,
            extensionActive = extensionSession != null
        )
    }

    private fun selectCameraId(): String? = selectNativeCameraId(manager, frontCamera)

    private fun chooseSize(sizes: Array<Size>?, targetWidth: Int, targetHeight: Int, preferVideoAspect: Boolean = false): Size {
        val options = sizes?.filter { it.width > 0 && it.height > 0 }.orEmpty()
        if (options.isEmpty()) return Size(targetWidth, targetHeight)
        val targetArea = targetWidth.toLong() * targetHeight
        // Prefer 4:3 (the viewfinder/still geometry), closest area to target,
        // never upscale beyond a sane bound for preview-sized targets.
        return options.minWithOrNull(
            compareBy<Size> { size ->
                val targetAspect = if (preferVideoAspect) 16f / 9f else 4f / 3f
                val aspectPenalty = abs(size.width.toFloat() / size.height - targetAspect) * 10_000_000L
                val area = size.width.toLong() * size.height
                aspectPenalty + abs(area - targetArea)
            }
        ) ?: Size(targetWidth, targetHeight)
    }

    private fun supportsSquareAvc(frameRate: Int): Boolean =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
            codec.isEncoder && runCatching {
                val caps = codec.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                val video = caps.videoCapabilities ?: return@runCatching false
                caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) &&
                    video.areSizeAndRateSupported(720, 720, frameRate.toDouble()) &&
                    video.bitrateRange.contains(4_000_000)
            }.getOrDefault(false)
        }

    private fun videoBitRate(frameRate: Int): Int {
        val pixels = videoSize.width.toLong() * videoSize.height
        // ~0.12 bit/pixel/frame, bounded for upload-friendly files.
        return (pixels * frameRate * 12 / 100).toInt().coerceIn(2_000_000, 16_000_000)
    }

    private fun displayRotationDegrees(): Int = when (textureView.display?.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    private fun jpegOrientation(): Int {
        val rotation = displayRotationDegrees()
        return if (frontCamera) {
            (sensorOrientation + rotation) % 360
        } else {
            (sensorOrientation - rotation + 360) % 360
        }
    }

    /** TextureView already applies the camera's natural sensor orientation
     * and front mirror via the producer transform. Undo its implicit stretch,
     * center-crop with one physical scale, then compensate display rotation. */
    private fun configureTransform(viewWidth: Int, viewHeight: Int) {
        if (!geometryReady || viewWidth <= 0 || viewHeight <= 0) return
        val rotation = displayRotationDegrees()
        val sensorSwaps = sensorOrientation % 180 != 0
        val naturalWidth = if (sensorSwaps) previewSize.height.toFloat() else previewSize.width.toFloat()
        val naturalHeight = if (sensorSwaps) previewSize.width.toFloat() else previewSize.height.toFloat()
        val displaySwaps = rotation % 180 != 0
        val orientedWidth = if (displaySwaps) naturalHeight else naturalWidth
        val orientedHeight = if (displaySwaps) naturalWidth else naturalHeight
        val scale = maxOf(viewWidth / orientedWidth, viewHeight / orientedHeight)
        val cx = viewWidth / 2f
        val cy = viewHeight / 2f
        // View properties transform the rendered content, not the surface
        // readback. The containing square clips the expanded view. snapshot()
        // and tap metering use this same matrix, avoiding OEM-dependent
        // double/missing application of TextureView.setTransform().
        textureView.pivotX = cx
        textureView.pivotY = cy
        textureView.scaleX = naturalWidth * scale / viewWidth
        textureView.scaleY = naturalHeight * scale / viewHeight
        textureView.rotation = -rotation.toFloat()
    }

    private fun fail(failure: CameraOpenFailure, message: String) {
        if (closed.get()) return
        isReady = false
        Handler(android.os.Looper.getMainLooper()).post { if (!closed.get()) onFailure(failure, message) }
    }

    private companion object {
        const val TAG = "LocketCamera2"
        // Do not enable until preview/output orientation, crop, mirror and
        // recording session transitions are verified on physical devices.
        const val EXPERIMENTAL_SQUARE_RECORDING = false
        val rejectedSquareModes = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<Boolean, Int>>()
    }
}

/** Prefer variable 60 fps when available, then variable 30 fps.
 * Never impose a 30 fps minimum on a dim scene or invent a HAL range. */
internal fun adaptivePhotoPreviewFps(ranges: Collection<Range<Int>>): Range<Int>? =
    ranges.filter { it.lower in 1..29 && it.upper in 30..60 }
        .maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenByDescending { it.lower })

/** The same advertised native capabilities drive Settings and capture requests. */
internal fun nativeLowLightRange(chars: CameraCharacteristics?): Range<Int>? {
    if (Build.VERSION.SDK_INT < 35 || chars == null) return null
    if (chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)?.contains(
            CaptureRequest.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY) != true) return null
    return chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        ?.filter { it.upper <= 30 }
        ?.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })
}

internal data class NativeCameraSettingsSupport(
    val front: Boolean, val lowLight: Boolean, val stabilization: Boolean,
    val extensions: Set<Int>
)

internal fun queryNativeCameraSettingsSupport(context: Context): NativeCameraSettingsSupport {
    val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val ids = listOfNotNull(selectNativeCameraId(manager, false), selectNativeCameraId(manager, true)).distinct()
    val cameras = ids.mapNotNull { id ->
        runCatching { manager.getCameraCharacteristics(id) }.getOrNull()
    }
    return NativeCameraSettingsSupport(
        front = cameras.any { it.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT },
        lowLight = cameras.any { nativeLowLightRange(it) != null },
        extensions = if (Build.VERSION.SDK_INT >= 31) {
            listOf(ExtensionMode.HDR, ExtensionMode.NIGHT, ExtensionMode.BOKEH, ExtensionMode.FACE_RETOUCH, ExtensionMode.AUTO)
                .filter { mode -> ids.any { id -> nativeExtensionSpec(manager, id, mode) != null } }.toSet()
        } else emptySet(),
        stabilization = cameras.any { chars ->
            val video = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            val optical = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            video?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true ||
                (Build.VERSION.SDK_INT >= 33 && video?.contains(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION) == true) ||
                optical?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        }
    )
}

private data class NativeExtensionSpec(
    val mode: Int, val previewSizes: List<Size>, val jpegSizes: List<Size>,
    val keys: Set<CaptureRequest.Key<*>>
)

@android.annotation.TargetApi(31)
private fun nativeExtensionSpec(manager: CameraManager, id: String, preference: Int): NativeExtensionSpec? {
    if (Build.VERSION.SDK_INT < 31) return null
    val mode = when (preference) {
        ExtensionMode.HDR -> CameraExtensionCharacteristics.EXTENSION_HDR
        ExtensionMode.NIGHT -> CameraExtensionCharacteristics.EXTENSION_NIGHT
        ExtensionMode.BOKEH -> CameraExtensionCharacteristics.EXTENSION_BOKEH
        ExtensionMode.FACE_RETOUCH -> CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH
        ExtensionMode.AUTO -> CameraExtensionCharacteristics.EXTENSION_AUTOMATIC
        else -> return null
    }
    return runCatching {
        val chars = manager.getCameraExtensionCharacteristics(id)
        if (mode !in chars.supportedExtensions) return@runCatching null
        val previews = chars.getExtensionSupportedSizes(mode, SurfaceTexture::class.java)
        val jpegs = chars.getExtensionSupportedSizes(mode, ImageFormat.JPEG)
        if (previews.isEmpty() || jpegs.isEmpty()) return@runCatching null
        val keys: Set<CaptureRequest.Key<*>> = if (Build.VERSION.SDK_INT >= 33)
            chars.getAvailableCaptureRequestKeys(mode) else emptySet()
        NativeExtensionSpec(mode, previews, jpegs, keys)
    }.getOrNull()
}

private fun selectNativeCameraId(manager: CameraManager, frontCamera: Boolean): String? {
    val wanted = if (frontCamera) {
        CameraCharacteristics.LENS_FACING_FRONT
    } else {
        CameraCharacteristics.LENS_FACING_BACK
    }
    val candidates = manager.cameraIdList.filter { id ->
        manager.getCameraCharacteristics(id)
            .get(CameraCharacteristics.LENS_FACING) == wanted
    }
    if (candidates.isEmpty()) return null
    // Prefer a logical multi-camera / main lens: largest active array with
    // a full hardware level, instead of assuming IDs "0"/"1".
    return candidates.maxByOrNull { id ->
        val chars = manager.getCameraCharacteristics(id)
        val array = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val area = (array?.width()?.toLong() ?: 0L) * (array?.height()?.toLong() ?: 0L)
        val level = when (chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL,
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> 2L
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> 1L
            else -> 0L
        }
        level * 1_000_000_000_000L + area
    }
}

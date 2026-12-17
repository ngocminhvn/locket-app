package com.locket.app.ui.screens

import androidx.compose.foundation.interaction.MutableInteractionSource

import android.Manifest
import com.locket.app.model.MomentVideoLimits
import android.content.Context
import android.content.ContextWrapper
import android.app.Activity
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect as AndroidRect
import android.graphics.RectF
import android.net.Uri
import android.os.SystemClock
import android.util.Range
import android.util.Rational
import android.util.Size as AndroidSize
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.camera.video.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import android.media.MediaMetadataRetriever
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.common.util.concurrent.ListenableFuture
import com.locket.app.ui.LocketViewModel
import com.locket.app.ui.components.*
import com.locket.app.ui.theme.*
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlin.math.abs
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun CameraScreen(
    viewModel: LocketViewModel,
    onNavigate: (String) -> Unit,
    onOpenFriends: () -> Unit,
    onOpenProfile: () -> Unit,
    onSwipeEnabledChange: (Boolean) -> Unit = {},
    sharedHeaderHeight: Dp? = null,
    sharedFooterHeight: Dp? = null,
    onReviewVisibleChange: (Boolean) -> Unit = {},
    chromeProgress: () -> Float = { 1f },
    chromeOffsetPx: () -> Float = { 0f },
    pauseCamera: Boolean = false,
    newMoments: Int = 0
) {
    val currentChromeProgress by rememberUpdatedState(chromeProgress)
    val chromeReady by remember { derivedStateOf { currentChromeProgress() >= 0.999f } }
    val context = LocalContext.current
    val rootView = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val cameraPreferences by rememberCameraPreferences()
    // Apply the explicitly selected backend at a safe capture boundary.
    var effectiveBackend by remember {
        mutableStateOf(cameraPreferences.engine.initialBackend())
    }
    var camera2Engine by remember { mutableStateOf<Camera2Engine?>(null) }
    var screenFlashActive by remember { mutableStateOf(false) }
    val activity = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()
    }
    var extensionActive by remember { mutableStateOf(false) }

    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val uploadPreviews by viewModel.uploadPreviews.collectAsStateWithLifecycle()
    val unfinishedUploads = remember(uploadPreviews, currentUser.uid) {
        uploadPreviews.filter { it.owner == currentUser.uid && it.status != LocketViewModel.UploadPreviewStatus.CONFIRMED }
            .sortedWith(compareBy<LocketViewModel.UploadPreview> { it.status != LocketViewModel.UploadPreviewStatus.FAILED }.thenBy { it.id })
    }
    val nextUpload = unfinishedUploads.firstOrNull()
    var pendingPickerOpen by remember(currentUser.uid) { mutableStateOf(false) }
    LaunchedEffect(unfinishedUploads.isEmpty()) {
        if (unfinishedUploads.isEmpty()) pendingPickerOpen = false
    }
    val friends by viewModel.friends.collectAsStateWithLifecycle()
    // Use the same cached group snapshot as Conversations, including on tab re-entry.
    val cachedGroupRows by viewModel.groupRows.collectAsStateWithLifecycle()
    val groupProfiles = rememberGroupMemberProfiles(viewModel, currentUser.uid, friends, cachedGroupRows.orEmpty())
    val groups = remember(currentUser.uid, groupProfiles, cachedGroupRows) {
        val owner = currentUser.uid
        fun com.google.gson.JsonObject.string(key: String): String? = get(key)
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }
        cachedGroupRows?.mapNotNull { row ->
            val id = row.string("id") ?: return@mapNotNull null
            val members = row.get("users")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { it.takeIf { u -> u.isJsonObject }?.asJsonObject?.string("user_id") }.orEmpty()
            if (owner !in members) return@mapNotNull null
            val title = row.string("name") ?: members.filter { it != owner }.joinToString(", ") { uid ->
                groupMemberName(uid, groupProfiles)
            }.ifBlank { "Nhóm" }
            MomentRecipientGroup(id, title, row.string("image_url"), members,
                groupProfiles.filterKeys { it in members })
        }?.distinctBy { it.id }
    }
    var rollcallOpen by remember(currentUser.uid) { mutableStateOf(false) }
    if (rollcallOpen) RollcallBrowseDialog(viewModel, currentUser.uid, friends) { rollcallOpen = false }
    val isSyncing by viewModel.isSyncing.collectAsStateWithLifecycle()
    val (streakDay, streakZone) = rememberHistoryDate()
    val ownHistoryHasMore by viewModel.serverOwnHistoryHasMore.collectAsStateWithLifecycle()
    val ownHistoryCoveredThrough by viewModel.ownHistoryCoveredThrough.collectAsStateWithLifecycle()
    val cameraStreakState by remember(viewModel, currentUser.uid, streakDay, streakZone) {
        viewModel.observeOwnStreak(currentUser.uid, streakDay, streakZone)
    }.collectAsStateWithLifecycle(LocketViewModel.OwnStreakDisplay(0, false))
    val cameraStreak = cameraStreakState.count
    val streakBoundary = streakDay.minusDays(cameraStreak.toLong() + 1).atStartOfDay(streakZone).toEpochSecond()
    val showCameraStreak = currentUser.uid.isNotBlank() && cameraStreak > 0 && (cameraStreakState.authoritative || !ownHistoryHasMore ||
        (ownHistoryCoveredThrough?.let { it < streakBoundary } == true))
    // Ban dang duoc tra loi rieng (dat khi bam vao moment cua ban do o Home)
    val replyToFriend by viewModel.replyToFriend.collectAsStateWithLifecycle()

    // Roi man hinh camera thi huy muc tieu tra loi, tranh gui nham lan sau
    DisposableEffect(Unit) {
        onDispose { viewModel.setReplyToFriend(null) }
    }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    var cameraPermissionDenied by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        cameraPermissionDenied = !granted
    }

    var frontCamera by remember { mutableStateOf(true) }
    val cameraSelector = if (frontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
    var cameraError by remember { mutableStateOf<String?>(null) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var pinchingCamera by remember { mutableStateOf(false) }
    var cameraZoomRatio by remember { mutableFloatStateOf(1f) }
    var zoomLimits by remember { mutableStateOf<ZoomState?>(null) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusRegionSupported by remember { mutableStateOf(false) }
    var focusSerial by remember { mutableIntStateOf(0) }
    var exposureDragging by remember { mutableStateOf(false) }
    var exposureIndex by remember { mutableIntStateOf(0) }
    var exposureRange by remember { mutableStateOf<IntRange?>(null) }
    var hasFlash by remember { mutableStateOf(false) }
    var flashMode by remember { mutableStateOf(ImageCapture.FLASH_MODE_OFF) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var videoSession by remember { mutableStateOf(false) }
    var boundVideoSession by remember { mutableStateOf(false) }
    var videoStreamReady by remember { mutableStateOf(false) }
    var boundVideoHdr by remember { mutableStateOf(false) }
    // Runtime failures are remembered per lens for this camera screen, not written
    // into the user's HDR preference. A new screen can try HDR again.
    var hdrFailedLenses by remember { mutableStateOf(emptySet<Boolean>()) }
    var holdingShutter by remember { mutableStateOf(false) }
    var resumeZoom by remember { mutableStateOf<Float?>(null) }
    var audioPermissionAsked by remember { mutableStateOf(false) }
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var camera2Recording by remember { mutableStateOf(false) }
    var discardCamera2Recording by remember { mutableStateOf(false) }
    val isRecording = recording != null || camera2Recording
    var recordingStartedAt by remember { mutableLongStateOf(0L) }
    var recordingElapsedMs by remember { mutableLongStateOf(0L) }
    var processingVideo by remember { mutableStateOf(false) }
    var videoReviewPending by remember { mutableStateOf(false) }
    var videoThumbnail by remember { mutableStateOf<Bitmap?>(null) }
    var videoPreparationJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var capturingPhoto by remember { mutableStateOf(false) }
    var creativeCompositing by remember { mutableStateOf(false) }
    var processingFrame by remember { mutableStateOf<Bitmap?>(null) }
    var capturedVideo by remember { mutableStateOf<File?>(null) }
    var screenActive by remember { mutableStateOf(true) }
    val previewView = remember(context) {
        PreviewView(context).apply {
            // TextureView supports transformed frame readback without the
            // SurfaceView PixelCopy wait and composes correctly inside the pager.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    var hasAudioPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val audioPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasAudioPermission = it
        if (!it) {
            reportFailure(
                "Giữ nút chụp lần nữa để quay video không tiếng.",
                title = "Chưa cấp quyền micrô",
                retryLabel = "Mở Cài đặt"
            ) { context.openAppPermissionSettings() }
        }
    }
    DisposableEffect(lifecycleOwner, context) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                hasCameraPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                hasAudioPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // State for captured or selected photo review
    var capturedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var galleryCrop by remember { mutableStateOf<GalleryCropSource?>(null) }
    // Keep original camera JPEG bytes separate from the cropped review/upload bitmap.
    var capturedOriginalJpeg by remember { mutableStateOf<ByteArray?>(null) }
    var capturedUploadOriginal by remember { mutableStateOf<ByteArray?>(null) }
    var captureDetails by remember { mutableStateOf<String?>(null) }
    var photoCaptureStarted by remember { mutableStateOf<Long?>(null) }
    var returnFrame by remember { mutableStateOf<Bitmap?>(null) }
    var recordingEndFrame by remember { mutableStateOf<Bitmap?>(null) }
    var lensFlipFrame by remember { mutableStateOf<Bitmap?>(null) }
    val lensFlipAlpha = remember { Animatable(1f) }
    var cameraLifecycleStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
    }
    val cameraCovered = pauseCamera || rollcallOpen || pendingPickerOpen || !cameraLifecycleStarted
    // Keep the recorder session alive while its pending review frame is visible.
    val cameraPaused = cameraCovered || (capturedBitmap != null && !camera2Recording)
    LaunchedEffect(returnFrame, lensFlipFrame, videoStreamReady, cameraPaused, cameraError) {
        val snapshot = lensFlipFrame ?: return@LaunchedEffect
        if (cameraPaused || (returnFrame != null && returnFrame !== snapshot)) {
            lensFlipFrame = null
        } else if (returnFrame === snapshot) {
            lensFlipAlpha.snapTo(1f)
        } else if (videoStreamReady) {
            lensFlipAlpha.animateTo(0f, tween(120))
            if (lensFlipFrame === snapshot) lensFlipFrame = null
        } else if (cameraError != null) {
            lensFlipFrame = null
        }
    }
    var creativeTemplate by remember { mutableStateOf<BoothTemplate?>(null) }
    val creativeMode = if (creativeTemplate == null) CreativeCaptureMode.NORMAL else CreativeCaptureMode.BOOTH
    val activeBoothTemplate = creativeTemplate.takeIf { capturedBitmap == null }
    val boothTemplatePreview by produceState<Bitmap?>(null, activeBoothTemplate) {
        value = null
        val template = activeBoothTemplate ?: return@produceState
        var unpublished: Bitmap? = null
        try {
            withContext(Dispatchers.IO) { unpublished = template.decode(context,8) }
            value = unpublished
            unpublished = null // Published bitmaps may still belong to a Compose draw/display list.
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){android.util.Log.w("LocketCamera","Cannot decode booth preview",e)}
        finally { unpublished?.recycle() }
    }
    var creativeTimer by remember { mutableIntStateOf(0) }
    var creativeMenu by remember { mutableStateOf(false) }
    var boothPreviewOpen by remember(activeBoothTemplate) { mutableStateOf(false) }
    var cameraLook by remember { mutableStateOf(CameraLook()) }
    val previewLook = if (holdingShutter || isRecording || videoSession || capturedBitmap != null)
        CameraLook() else cameraLook
    LaunchedEffect(previewView,previewLook) { setLiveCameraLook(previewView,previewLook) }
    var creativeBusy by remember { mutableStateOf(false) }
    var creativeJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var creativeCountdown by remember { mutableIntStateOf(0) }
    var creativeShot by remember { mutableIntStateOf(0) }
    var manualBoothShutter by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    // These small, immutable thumbnails are only retained during a booth run.
    // Full-size captures stay in the capture coroutine and are recycled there.
    var boothThumbnails by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    var boothFilling by remember { mutableStateOf<Bitmap?>(null) }
    val boothFill = remember { Animatable(0f) }
    LaunchedEffect(cameraCovered) { if (cameraCovered) creativeJob?.cancel() }
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            cameraLifecycleStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) creativeJob?.cancel()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        cameraLifecycleStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            creativeJob?.cancel()
        }
    }
    androidx.activity.compose.BackHandler(enabled = creativeBusy) { creativeJob?.cancel() }
    val canSwipe = !creativeBusy && !pinchingCamera && !exposureDragging && !holdingShutter && !isRecording && !processingVideo && !capturingPhoto && capturedBitmap == null && galleryCrop == null
    val engineReady = if (effectiveBackend == CameraBackend.CAMERA2) {
        videoStreamReady && camera2Engine?.isReady == true
    } else boundCamera != null
    // Never interrupt capture, recording, creative work or review.
    LaunchedEffect(cameraPreferences.engine, cameraPaused, capturingPhoto, isRecording, holdingShutter, creativeBusy, capturedBitmap == null) {
        if (capturingPhoto || isRecording || holdingShutter || creativeBusy || capturedBitmap != null) return@LaunchedEffect
        effectiveBackend = cameraPreferences.engine.initialBackend()
    }
    SideEffect {
        onSwipeEnabledChange(canSwipe)
        onReviewVisibleChange(capturedBitmap != null)
    }

    fun clearCapture(lastFrame: Bitmap? = null) {
        if (camera2Recording && videoReviewPending) discardCamera2Recording = true
        recordingEndFrame = null
        videoPreparationJob?.cancel()
        videoPreparationJob = null
        videoReviewPending = false
        videoThumbnail = null
        returnFrame = lastFrame?.takeIf { hasCameraPermission && !cameraCovered }
        capturedBitmap = null
        galleryCrop = null
        processingFrame = null
        capturedOriginalJpeg = null
        capturedUploadOriginal = null
        captureDetails = null
        photoCaptureStarted = null
        capturedVideo?.delete()
        capturedVideo = null
    }

    DisposableEffect(Unit) {
        screenActive = true
        onDispose {
            screenActive = false
            holdingShutter = false
            recording?.stop()
            videoPreparationJob?.cancel()
            capturedVideo?.delete()
        }
    }

    // Video keeps its own standard session when a photo extension is selected.
    val nativeExtensionFailures = remember { mutableStateOf(emptySet<Pair<Boolean, Int>>()) }
    val requestedExtension = if (videoSession ||
        (effectiveBackend == CameraBackend.CAMERA2 && (frontCamera to cameraPreferences.extension) in nativeExtensionFailures.value)) {
        ExtensionMode.NONE
    } else cameraPreferences.extension
    val requestedHighQuality = !videoSession && requestedExtension == ExtensionMode.NONE && cameraPreferences.highQualityPhoto
    val requestedVideoHdr = effectiveBackend == CameraBackend.CAMERAX &&
        videoSession && cameraPreferences.videoHdr && frontCamera !in hdrFailedLenses
    val capabilities = remember(context.applicationContext) { mutableMapOf<CameraSelector, CameraCapabilities>() }
    val extensionSelectors = remember(context.applicationContext) { mutableMapOf<Pair<CameraSelector, Int>, CameraSelector>() }
    DisposableEffect(hasCameraPermission, cameraSelector, lifecycleOwner, previewView, requestedExtension,
        videoSession, requestedVideoHdr, requestedHighQuality, cameraPreferences.stabilization,
        cameraPreferences.selfieFlash && frontCamera, cameraPreferences.mirror && frontCamera, activity, cameraPaused,
        effectiveBackend) {
        if (effectiveBackend != CameraBackend.CAMERAX) return@DisposableEffect onDispose { }
        var active = true
        var provider: ProcessCameraProvider? = null
        var ownedUseCases = emptyArray<UseCase>()
        var ownedCameraInfo: CameraInfo? = null
        fun unbindOwned() {
            if (ownedUseCases.isEmpty()) return
            provider?.unbind(*ownedUseCases)
            ownedUseCases = emptyArray()
        }
        fun releaseOwned(): CompletableDeferred<Boolean> {
            if (ownedUseCases.isEmpty()) return CameraReleaseGate.cameraX ?: CompletableDeferred(true)
            val release = awaitCameraXRelease(ownedCameraInfo) { unbindOwned() }
            CameraReleaseGate.cameraX = release
            ownedCameraInfo = null
            return release
        }
        val openingStarted = SystemClock.elapsedRealtime()
        var firstStreamLogged = false
        val streamObserver = androidx.lifecycle.Observer<PreviewView.StreamState> { state ->
            if (active) videoStreamReady = boundCamera != null && state == PreviewView.StreamState.STREAMING
            if (active && !firstStreamLogged && boundCamera != null && state == PreviewView.StreamState.STREAMING) {
                firstStreamLogged = true
                if (resumeZoom == null) returnFrame = null
                android.util.Log.d("LocketCamera", "preview streaming after ${SystemClock.elapsedRealtime() - openingStarted}ms")
            }
        }
        // A covered camera releases hardware while retaining the selected lens.
        if (cameraCovered) returnFrame = null
        if (cameraPaused && resumeZoom == null && (boundCamera != null || camera2Engine?.isReady == true)) {
            resumeZoom = cameraZoomRatio
        }
        boundCamera = null
        pinchingCamera = false
        // A photo/video session change is not a front/rear lens change.
        // Retain the zoom selector while CameraX rebinds the same camera.
        if (resumeZoom == null) {
            cameraZoomRatio = 1f
            zoomLimits = null
        }
        focusPoint = null
        focusRegionSupported = false
        exposureDragging = false
        exposureIndex = 0
        exposureRange = null
        imageCapture = null
        videoCapture = null
        hasFlash = false
        cameraError = null
        extensionActive = false
        boundVideoSession = false
        videoStreamReady = false
        boundVideoHdr = false
        val job = if (hasCameraPermission && !cameraPaused &&
            effectiveBackend == CameraBackend.CAMERAX) scope.launch {
            try {
                val nativeRelease = CameraReleaseGate.native
                if (nativeRelease != null && withTimeoutOrNull(8_500L) { nativeRelease.await() } != true) {
                    cameraError = "Camera2 chưa giải phóng camera, hãy mở lại ứng dụng"
                    return@launch
                }
                val cameraProvider = ProcessCameraProvider.awaitInstance(context.applicationContext)
                android.util.Log.d("LocketCamera", "provider ready after ${SystemClock.elapsedRealtime() - openingStarted}ms")
                if (!active) return@launch
                provider = cameraProvider
                val standard = capabilities[cameraSelector] ?: try {
                    CameraCapabilities(cameraProvider.getCameraInfo(cameraSelector)).also {
                        capabilities[cameraSelector] = it
                    }
                } catch (_: IllegalArgumentException) {
                    cameraError = "Thiết bị không có camera này"
                    returnFrame = null
                    return@launch
                }
                val selected = if (requestedExtension == ExtensionMode.NONE) cameraSelector else {
                    val key = cameraSelector to requestedExtension
                    extensionSelectors[key] ?: try {
                        val manager = withContext(Dispatchers.IO) {
                            ExtensionsManager.getInstance(context.applicationContext, cameraProvider)
                        }
                        val selector = if (manager.isExtensionAvailable(cameraSelector, requestedExtension)) {
                            manager.getExtensionEnabledCameraSelector(cameraSelector, requestedExtension)
                        } else cameraSelector
                        extensionSelectors[key] = selector
                        selector
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { cameraSelector }
                }
                val rotation = previewView.display?.rotation ?: android.view.Surface.ROTATION_0
                val viewPort = previewView.viewPort
                    ?: ViewPort.Builder(Rational(1, 1), rotation).setScaleType(ViewPort.FILL_CENTER).build()
                previewView.setScreenFlashWindow(activity?.window)
                fun bind(selector: CameraSelector, extension: Boolean, hdr: Boolean, advanced: Boolean, includeVideo: Boolean, constrainFps: Boolean = true): Camera {
                    unbindOwned()
                    val preview = Preview.Builder().setTargetRotation(rotation).apply {
                        // Do not constrain the live stream to the upload resolution.
                        // Keep the ordinary photo preview SDR, avoiding HDR-to-SDR shifts.
                        if (!hdr && !extension) setDynamicRange(DynamicRange.SDR)
                        // Prefer an advertised variable range that can reach 60
                        // but allows longer exposure in dim light. If none is
                        // suitable, let CameraX choose its normal AE range.
                        if (constrainFps && !extension && !videoSession && !requestedHighQuality) {
                            adaptivePhotoPreviewFps(cameraProvider.getCameraInfo(selector).supportedFrameRateRanges)
                                ?.let { setTargetFrameRate(it) }
                        }
                        // Preview stabilization can narrow the live field of view relative to
                        // a full-resolution still. Keep it for quick photos/video, not HQ stills.
                        if (advanced && cameraPreferences.stabilization && !extension &&
                            standard.stabilization && !requestedHighQuality) setPreviewStabilizationEnabled(true)
                    }.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                    // In a dedicated video session, ImageCapture is unnecessary and
                    // can force unsupported HDR stream combinations on some devices.
                    val photo = if (videoSession && includeVideo && !extension) null else ImageCapture.Builder()
                        .setTargetRotation(rotation)
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                        .apply {
                            if (!extension && advanced) setResolutionSelector(cameraPhotoResolutionSelector(requestedHighQuality))
                        }
                        .build()
                    if (photo != null && frontCamera && !extension && cameraPreferences.selfieFlash && activity != null) {
                        previewView.screenFlash?.let { photo.setScreenFlash(it) }
                    }
                    val group = UseCaseGroup.Builder().setViewPort(viewPort).addUseCase(preview)
                    photo?.let { group.addUseCase(it) }
                    val video = if (includeVideo && !extension) {
                        val range = if (hdr && standard.hlgVideo) DynamicRange.HLG_10_BIT else DynamicRange.SDR
                        val selector = if (range == DynamicRange.HLG_10_BIT) {
                            val supported = standard.videoCapabilities.getSupportedQualities(range)
                            val quality = listOf(Quality.HD, Quality.FHD, Quality.SD, Quality.UHD)
                                .firstOrNull { it in supported } ?: supported.firstOrNull()
                                ?: error("Không có chất lượng video HDR phù hợp")
                            QualitySelector.from(quality)
                        } else QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD))
                        val recorder = Recorder.Builder().setQualitySelector(selector).build()
                        VideoCapture.Builder(recorder).apply {
                            // Recording stays 30 fps by default even though the
                            // preview may run at up to 60.
                            if (constrainFps) setTargetFrameRate(Range(30, 30))
                            setMirrorMode(if (cameraPreferences.mirror) MirrorMode.MIRROR_MODE_ON_FRONT_ONLY else MirrorMode.MIRROR_MODE_OFF)
                            if (hdr && standard.hlgVideo) {
                                setDynamicRange(DynamicRange.HLG_10_BIT)
                            }
                        }.build().also { group.addUseCase(it) }
                    } else null
                    ownedUseCases = listOfNotNull<UseCase>(preview, photo, video).toTypedArray()
                    ownedCameraInfo = cameraProvider.getCameraInfo(selector)
                    val bound = try {
                        cameraProvider.bindToLifecycle(lifecycleOwner, selector, group.build())
                    } catch (e: IllegalArgumentException) {
                        throw CameraSessionConfigurationException(e)
                    }
                    return bound.also {
                        ownedCameraInfo = it.cameraInfo
                        imageCapture = photo
                        videoCapture = video
                        extensionActive = extension
                        boundVideoHdr = video != null && hdr && standard.hlgVideo
                    }
                }
                val camera = if (videoSession) {
                    // Prefer HLG at a supported quality, without stabilization or a
                    // still stream. Fallback remains a dedicated SDR video session.
                    val tryHdr = requestedVideoHdr && standard.hlgVideo
                    if (tryHdr) {
                        try { bind(cameraSelector, false, true, false, true) }
                        catch (e: Exception) {
                            android.util.Log.w("LocketCamera", "HDR video bind failed; using SDR", e)
                            bind(cameraSelector, false, false, false, true)
                        }
                    } else bind(cameraSelector, false, false, false, true)
                } else if (selected != cameraSelector) {
                    try { bind(selected, true, false, false, false) }
                    catch (_: Exception) {
                        try { bind(cameraSelector, false, false, true, true) }
                        catch (_: Exception) {
                            try { bind(cameraSelector, false, false, false, true) }
                            catch (_: Exception) {
                                try { bind(cameraSelector, false, false, false, true, constrainFps = false) }
                                catch (_: Exception) { bind(cameraSelector, false, false, false, false, constrainFps = false) }
                            }
                        }
                    }
                } else if (requestedHighQuality) {
                    // Prefer a photo-only session so the video stream does not constrain still resolution.
                    // Fall back to default photo sizing if the preferred configuration cannot bind.
                    // Keep the proven still-capture session: ZSL may bind successfully
                    // yet fail to stream on some devices.
                    try { bind(cameraSelector, false, false, true, false) }
                    catch (_: Exception) {
                        try { bind(cameraSelector, false, false, false, false) }
                        catch (_: Exception) { bind(cameraSelector, false, false, false, true) }
                    }
                } else {
                    try { bind(cameraSelector, false, requestedVideoHdr, true, true) }
                    catch (_: Exception) {
                        try { bind(cameraSelector, false, false, false, true) }
                        catch (_: Exception) {
                            try { bind(cameraSelector, false, false, false, true, constrainFps = false) }
                            catch (_: Exception) { bind(cameraSelector, false, false, false, false, constrainFps = false) }
                        }
                    }
                }
                boundCamera = camera
                android.util.Log.d("LocketCamera", "use cases bound after ${SystemClock.elapsedRealtime() - openingStarted}ms")
                zoomLimits = camera.cameraInfo.zoomState.value
                cameraZoomRatio = resumeZoom?.let { ratio ->
                    zoomLimits?.let { ratio.coerceIn(it.minZoomRatio, it.maxZoomRatio) }
                } ?: zoomLimits?.zoomRatio ?: 1f
                val exposure = camera.cameraInfo.exposureState
                exposureIndex = exposure.exposureCompensationIndex
                exposureRange = if (exposure.isExposureCompensationSupported &&
                    exposure.exposureCompensationRange.upper > exposure.exposureCompensationRange.lower) {
                    exposure.exposureCompensationRange.lower..exposure.exposureCompensationRange.upper
                } else null
                hasFlash = if (extensionActive) camera.cameraInfo.hasFlashUnit() else standard.hasFlash
                previewView.previewStreamState.observe(lifecycleOwner, streamObserver)
                resumeZoom?.let { ratio ->
                    val limits = camera.cameraInfo.zoomState.value
                    if (limits != null) {
                        val target = ratio.coerceIn(limits.minZoomRatio, limits.maxZoomRatio)
                        cameraZoomRatio = target
                        if (target != limits.zoomRatio) {
                            val zoomRequest = camera.cameraControl.setZoomRatio(target)
                            val restored = withTimeoutOrNull(2000) {
                                suspendCancellableCoroutine<Boolean> { continuation ->
                                    zoomRequest.addListener({
                                        continuation.resume(runCatching { zoomRequest.get() }.isSuccess)
                                    }, mainExecutor)
                                }
                            }
                            if (!active) return@launch
                            if (restored != true && cameraZoomRatio == target) {
                                cameraZoomRatio = camera.cameraInfo.zoomState.value?.zoomRatio ?: target
                            }
                        }
                    }
                    resumeZoom = null
                    if (firstStreamLogged) returnFrame = null
                }
                boundVideoSession = videoSession
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                if (active) {
                    releaseOwned()
                    returnFrame = null
                    boundCamera = null
                    imageCapture = null
                    videoCapture = null
                    cameraError = "Không thể mở camera: ${e.localizedMessage ?: "lỗi không xác định"}"
                }
            }
        } else null
        onDispose {
            active = false
            job?.cancel()
            previewView.previewStreamState.removeObserver(streamObserver)
            releaseOwned()
            previewView.setScreenFlashWindow(null)
        }
    }

    // Report a stalled preview without silently switching the chosen engine.
    LaunchedEffect(effectiveBackend, boundCamera, videoStreamReady, cameraPaused) {
        if (effectiveBackend != CameraBackend.CAMERAX || boundCamera == null ||
            videoStreamReady || cameraPaused) return@LaunchedEffect
        delay(5_000)
        if (effectiveBackend == CameraBackend.CAMERAX && boundCamera != null &&
            !videoStreamReady && !cameraPaused && !capturingPhoto &&
            !isRecording && !holdingShutter) {
            cameraError = "CameraX chưa có khung hình, hãy thử đổi camera"
        }
    }

    // Only the active backend owns preview state. Await the actual previous
    // device closure, including when this screen was disposed and recreated.
    DisposableEffect(effectiveBackend, frontCamera, cameraPaused, hasCameraPermission,
        cameraPreferences.stabilization, requestedHighQuality, requestedExtension) {
        if (effectiveBackend != CameraBackend.CAMERA2) {
            onDispose { }
        } else {
            if (cameraCovered) returnFrame = null
            if (cameraPaused && resumeZoom == null) resumeZoom = cameraZoomRatio
            boundCamera = null
            imageCapture = null
            videoCapture = null
            pinchingCamera = false
            focusPoint = null
            focusRegionSupported = false
            exposureDragging = false
            exposureIndex = 0
            exposureRange = null
            hasFlash = false
            if (resumeZoom == null) {
                cameraZoomRatio = 1f
                zoomLimits = null
            }
            cameraError = null
            extensionActive = false
            boundVideoSession = false
            boundVideoHdr = false
            videoStreamReady = false
            if (!hasCameraPermission || cameraPaused) {
                onDispose { }
            } else {
                var active = true
                val engine = Camera2Engine(
                    context = context,
                    frontCamera = frontCamera,
                    stabilization = cameraPreferences.stabilization,
                    highQualityStill = requestedHighQuality,
                    requestedExtension = requestedExtension,
                    onReady = { caps ->
                        if (active) {
                            hasFlash = caps.hasFlash
                            extensionActive = caps.extensionActive
                            if (caps.extensionActive) flashMode = ImageCapture.FLASH_MODE_OFF
                            exposureRange = caps.exposureRange
                            exposureIndex = 0
                            focusRegionSupported = caps.focusSupported
                            zoomLimits = camera2ZoomState(1f, caps.minZoom, caps.maxZoom)
                            cameraZoomRatio = resumeZoom?.coerceIn(caps.minZoom, caps.maxZoom) ?: 1f
                            if (cameraZoomRatio != 1f) camera2Engine?.setZoom(cameraZoomRatio)
                            resumeZoom = null
                            videoStreamReady = true
                            boundVideoSession = videoSession
                            cameraError = null
                            returnFrame = null
                        }
                    },
                    onFailure = { failure, message ->
                        if (active) {
                            videoStreamReady = false
                            returnFrame = null
                            if (requestedExtension != ExtensionMode.NONE && failure == CameraOpenFailure.SESSION_CONFIGURATION) {
                                nativeExtensionFailures.value = nativeExtensionFailures.value + (frontCamera to requestedExtension)
                                resumeZoom = cameraZoomRatio
                            } else cameraError = message
                            camera2Engine?.let { failed ->
                                CameraReleaseGate.native = failed.close()
                            }
                        }
                    }
                )
                camera2Engine = engine
                var opened = false
                val opening = scope.launch {
                    val previous = listOfNotNull(CameraReleaseGate.cameraX, CameraReleaseGate.native)
                    val released = withTimeoutOrNull(8_500L) { previous.all { it.await() } } == true
                    if (!active) return@launch
                    if (!released) {
                        returnFrame = null
                        cameraError = "Camera trước chưa giải phóng, hãy mở lại ứng dụng"
                        return@launch
                    }
                    opened = true
                    engine.open()
                    delay(5_000L)
                    if (active && !engine.isReady && cameraError == null) {
                        returnFrame = null
                        if (requestedExtension != ExtensionMode.NONE) {
                            nativeExtensionFailures.value = nativeExtensionFailures.value + (frontCamera to requestedExtension)
                            resumeZoom = cameraZoomRatio
                        } else cameraError = "Camera2 chưa có khung hình, hãy thử đổi camera"
                        CameraReleaseGate.native = engine.close()
                    }
                }
                onDispose {
                    active = false
                    opening.cancel()
                    if (camera2Engine === engine) camera2Engine = null
                    videoStreamReady = false
                    val release = engine.close()
                    if (opened) CameraReleaseGate.native = release
                }
            }
        }
    }

    // CameraX can reuse a Camera across binds. Key pending work to this bind's use case.
    // Camera2 sessions key pending work to the engine instance instead.
    val controlSession: Any? = imageCapture ?: camera2Engine
    val controlUpdates = remember(controlSession) { CameraControlUpdates() }
    // Observe hardware zoom changes; do not overwrite a newer gesture target.
    DisposableEffect(controlSession, lifecycleOwner) {
        val camera = boundCamera
        val observer = androidx.lifecycle.Observer<ZoomState> { state ->
            if (imageCapture === controlSession) {
                val limits = zoomLimits
                if (limits == null || limits.minZoomRatio != state.minZoomRatio || limits.maxZoomRatio != state.maxZoomRatio) {
                    zoomLimits = state
                }
                if (!pinchingCamera && controlUpdates.zoom == null && controlUpdates.zoomRequest == null) {
                    cameraZoomRatio = state.zoomRatio
                }
            }
        }
        camera?.cameraInfo?.zoomState?.observe(lifecycleOwner, observer)
        onDispose { camera?.cameraInfo?.zoomState?.removeObserver(observer) }
    }

    val focusSize = remember { Animatable(1f) }
    val focusAlpha = remember { Animatable(1f) }
    LaunchedEffect(focusSerial, focusPoint, exposureDragging) {
        if (focusPoint == null) return@LaunchedEffect
        focusAlpha.snapTo(1f)
        if (!exposureDragging) {
            launch {
                focusSize.snapTo(1.24f)
                focusSize.animateTo(1f, LocketSprings.PressRelease)
            }
            delay(4700)
            focusAlpha.animateTo(0f, tween(180))
            focusPoint = null
        }
    }

    fun requestZoom(camera: Camera?, ratio: Float) {
        if (effectiveBackend == CameraBackend.CAMERA2) {
            val engine = camera2Engine ?: return
            val limits = zoomLimits ?: return
            val next = ratio.coerceIn(limits.minZoomRatio, limits.maxZoomRatio)
            if (!next.isFinite() || next == cameraZoomRatio) return
            cameraZoomRatio = next
            engine.setZoom(next)
            return
        }
        if (camera == null || camera !== boundCamera || imageCapture !== controlSession) return
        val limits = camera.cameraInfo.zoomState.value ?: return
        val next = ratio.coerceIn(limits.minZoomRatio, limits.maxZoomRatio)
        if (!next.isFinite() || next == cameraZoomRatio) return
        cameraZoomRatio = next
        controlUpdates.zoom = next
        controlUpdates.signal.trySend(Unit)
    }

    fun requestExposure(camera: Camera?, index: Int) {
        val range = exposureRange ?: return
        val next = index.coerceIn(range.first, range.last)
        if (next == exposureIndex) return
        if (effectiveBackend == CameraBackend.CAMERA2) {
            val engine = camera2Engine ?: return
            exposureIndex = next
            engine.setExposure(next)
            return
        }
        if (camera == null || camera !== boundCamera || imageCapture !== controlSession) return
        exposureIndex = next
        controlUpdates.exposure = next
        controlUpdates.signal.trySend(Unit)
    }

    LaunchedEffect(controlSession) {
        val camera = boundCamera ?: return@LaunchedEffect
        while (true) {
            controlUpdates.signal.receive()
            withFrameNanos {
                if (imageCapture !== controlSession) return@withFrameNanos
                controlUpdates.zoom?.let { target ->
                    controlUpdates.zoom = null
                    val future = camera.cameraControl.setZoomRatio(target)
                    controlUpdates.zoomRequest = future
                    future.addListener({
                        if (imageCapture === controlSession && controlUpdates.zoomRequest === future) {
                            controlUpdates.zoomRequest = null
                            if (controlUpdates.zoom == null) {
                                try { future.get() } catch (_: Exception) {
                                    cameraZoomRatio = camera.cameraInfo.zoomState.value?.zoomRatio ?: target
                                }
                            }
                        }
                    }, mainExecutor)
                }
                controlUpdates.exposure?.let { target ->
                    controlUpdates.exposure = null
                    val future = camera.cameraControl.setExposureCompensationIndex(target)
                    controlUpdates.exposureRequest = future
                    future.addListener({
                        if (imageCapture === controlSession && controlUpdates.exposureRequest === future) {
                            controlUpdates.exposureRequest = null
                            if (controlUpdates.exposure == null) {
                                try { future.get() } catch (_: Exception) {
                                    exposureIndex = camera.cameraInfo.exposureState.exposureCompensationIndex
                                }
                            }
                        }
                    }, mainExecutor)
                }
            }
        }
    }

    fun meterAt(camera: Camera?, position: Offset) {
        if (effectiveBackend == CameraBackend.CAMERA2) {
            val engine = camera2Engine ?: return
            val view = engine.textureView
            if (!engine.isReady || view.width <= 0 || view.height <= 0) return
            focusRegionSupported = engine.meterAt(position.x, position.y, view.width, view.height)
            if (focusRegionSupported || exposureRange != null) {
                focusPoint = position
                focusSerial++
            }
            return
        }
        if (camera == null || camera !== boundCamera || previewView.width <= 0 || previewView.height <= 0 ||
            previewView.previewStreamState.value != PreviewView.StreamState.STREAMING) return
        val point = previewView.meteringPointFactory.createPoint(position.x, position.y)
        // Leave CameraX continuous auto focus, AE and AWB defaults intact; tap
        // temporarily selects the supported metering regions before auto cancel.
        val action = FocusMeteringAction.Builder(point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB)
            .disableAutoCancel().build()
        focusRegionSupported = camera.cameraInfo.isFocusMeteringSupported(action)
        if (focusRegionSupported) camera.cameraControl.startFocusAndMetering(action)
        if (focusRegionSupported || exposureRange != null) {
            focusPoint = position
            focusSerial++
        }
    }

    LaunchedEffect(flashMode, hasFlash, imageCapture, frontCamera, cameraPreferences.selfieFlash, extensionActive) {
        val capture = imageCapture ?: return@LaunchedEffect
        capture.flashMode = when {
            frontCamera && !extensionActive && cameraPreferences.selfieFlash && capture.screenFlash != null &&
                flashMode != ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_SCREEN
            !frontCamera && hasFlash -> flashMode
            else -> ImageCapture.FLASH_MODE_OFF
        }
    }
    val lowLightEnabled = cameraPreferences.lowLight && !requestedVideoHdr && flashMode == ImageCapture.FLASH_MODE_OFF
    LaunchedEffect(controlSession, lowLightEnabled, extensionActive) {
        if (effectiveBackend == CameraBackend.CAMERA2) {
            camera2Engine?.setLowLightBoost(lowLightEnabled)
            return@LaunchedEffect
        }
        val camera = boundCamera ?: return@LaunchedEffect
        if (!extensionActive && capabilities[cameraSelector]?.lowLightBoost == true) {
            camera.cameraControl.enableLowLightBoostAsync(lowLightEnabled)
        }
    }
    LaunchedEffect(recordingStartedAt) {
        val startedAt = recordingStartedAt
        if (startedAt == 0L) return@LaunchedEffect
        while (true) {
            // recordingElapsedMs is read only inside the progress ring's
            // draw phase, so per-frame writes invalidate draw, not
            // composition/layout. Throttling to 10 Hz made the ring step.
            withFrameNanos {
                recordingElapsedMs = (SystemClock.elapsedRealtime() - startedAt)
                    .coerceIn(0L, MomentVideoLimits.MAX_DURATION_MS)
            }
            if (recordingElapsedMs >= MomentVideoLimits.MAX_DURATION_MS) break
        }
    }

    // Both preview implementations return the displayed, mirrored front frame.
    fun previewSnapshot(): Bitmap? = if (effectiveBackend == CameraBackend.CAMERA2) {
        camera2Engine?.snapshot()
    } else {
        runCatching { previewView.bitmap }.getOrNull()
    }
    fun previewFlip(): Boolean = frontCamera && !cameraPreferences.mirror
    fun previewStreaming(): Boolean = if (effectiveBackend == CameraBackend.CAMERA2) {
        camera2Engine?.isReady == true && videoStreamReady
    } else {
        previewView.previewStreamState.value == PreviewView.StreamState.STREAMING
    }

    fun takePhoto() {
        val capture = imageCapture
        val camera2 = effectiveBackend == CameraBackend.CAMERA2
        if ((capture == null && !camera2) || (camera2 && camera2Engine?.isReady != true) ||
            holdingShutter || videoSession || isRecording || processingVideo || capturingPhoto || capturedBitmap != null) return
        capturingPhoto = true
        val lookAtCapture = cameraLook
        val captureStarted = SystemClock.elapsedRealtime()
        val lens = if (frontCamera) "Camera trước" else "Camera sau"
        val zoomAtCapture = if (camera2) cameraZoomRatio
            else boundCamera?.cameraInfo?.zoomState?.value?.zoomRatio
        val captureMode = when {
            camera2 && extensionActive -> "Camera2 Extension (${cameraPreferences.extension})"
            camera2 && requestedHighQuality -> "Camera2 ImageReader · Chất lượng cao"
            camera2 -> "Camera2 ImageReader"
            extensionActive -> "CameraX Extension (${cameraPreferences.extension})"
            requestedHighQuality -> "CameraX ImageCapture · Chất lượng cao"
            else -> "CameraX ImageCapture"
        }
        fun details(mode: String): String = buildString {
            append("$lens · $mode")
            zoomAtCapture?.let { append("\nZoom camera: ${String.format(java.util.Locale.US, "%.2f", it)}×") }
            append("\nThời gian chụp/xử lý: ${SystemClock.elapsedRealtime() - captureStarted} ms")
        }

        // Quick photos use the transformed preview. Still capture is opt-in
        // through high quality, flash or a supported OEM extension.
        val wantsStill = (capture?.flashMode ?: ImageCapture.FLASH_MODE_OFF) != ImageCapture.FLASH_MODE_OFF ||
            flashMode != ImageCapture.FLASH_MODE_OFF || extensionActive || requestedHighQuality
        if (!wantsStill) {
            val started = SystemClock.elapsedRealtime()
            val frame = try {
                if (previewStreaming()) previewSnapshot() else null
            } catch (e: Exception) {
                android.util.Log.w("LocketCamera", "Preview capture failed; trying still capture", e)
                null
            }
            if (frame == null || !hasPreviewPixels(frame)) {
                frame?.recycle()
                android.util.Log.d("LocketCamera", "Preview unavailable; falling back to still capture")
                // Keep capture ownership and use the existing still path below.
            } else {
                fun showFrame(result: Bitmap) {
                    if (cameraPreferences.showPhotoInfo) {
                        captureDetails = details(if (camera2) "Camera2 preview" else "PreviewView bitmap")
                        photoCaptureStarted = captureStarted
                    }
                    capturedOriginalJpeg = null
                    capturedUploadOriginal = null
                    capturedBitmap = result
                    android.util.Log.d("LocketCamera", "preview capture ${SystemClock.elapsedRealtime() - started}ms, ${result.width}x${result.height}")
                }

                val flip = previewFlip()
                if (!flip && !lookAtCapture.active) {
                    showFrame(frame)
                    capturingPhoto = false
                } else {
                    // PreviewView exposes the displayed frame on the UI thread.
                    // Only the optional pixel transform runs on the worker.
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        var mirrored: Bitmap? = null
                        try {
                            withContext(Dispatchers.Default) {
                                mirrored = bakeCameraLook(frame,lookAtCapture,flip)
                            }
                            showFrame(checkNotNull(mirrored))
                            mirrored = null
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            android.util.Log.w("LocketCamera", "Preview mirror failed", e)
                            com.locket.app.ui.components.reportFailure("Không thể chụp ảnh, hãy thử lại")
                        } finally {
                            mirrored?.recycle()
                            frame.recycle()
                            capturingPhoto = false
                        }
                    }
                }
                return
            }
        }

        if (camera2) {
            val engine = camera2Engine
            if (engine == null) {
                capturingPhoto = false
                com.locket.app.ui.components.reportFailure("Camera chưa sẵn sàng, hãy thử lại")
                return
            }
            val mirrorPhoto2 = frontCamera && cameraPreferences.mirror
            val screenFlash = frontCamera && !extensionActive && cameraPreferences.selfieFlash &&
                flashMode != ImageCapture.FLASH_MODE_OFF
            scope.launch {
                var photo: Bitmap? = null
                try {
                    if (screenFlash) {
                        screenFlashActive = true
                        delay(350)
                    }
                    val still = engine.captureStill(
                        flashOn = !frontCamera && flashMode == ImageCapture.FLASH_MODE_ON,
                        flashAuto = !frontCamera && flashMode == ImageCapture.FLASH_MODE_AUTO
                    )
                    screenFlashActive = false
                    var originalJpeg: ByteArray? = null
                    var uploadOriginal: ByteArray? = null
                    withContext(Dispatchers.Default) {
                        val rawPhoto = jpegBytesToSquareBitmap(still.bytes, still.rotationDegrees, mirrorPhoto2)
                        photo = rawPhoto
                        if (lookAtCapture.active) {
                            photo = bakeCameraLook(rawPhoto, lookAtCapture)
                            rawPhoto.recycle()
                        } else {
                            originalJpeg = still.bytes
                            if (!mirrorPhoto2 && still.rotationDegrees == 0 &&
                                still.width == still.height &&
                                still.bytes.size < com.locket.app.ui.MOMENT_IMAGE_LIMIT) {
                                uploadOriginal = still.bytes
                            }
                        }
                    }
                    val result = checkNotNull(photo)
                    photo = null
                    capturingPhoto = false
                    if (screenActive) {
                        if (cameraPreferences.showPhotoInfo) {
                            captureDetails = details(captureMode)
                            photoCaptureStarted = captureStarted
                        }
                        capturedOriginalJpeg = originalJpeg
                        capturedUploadOriginal = uploadOriginal
                        capturedBitmap = result
                    } else result.recycle()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    screenFlashActive = false
                    photo?.recycle()
                    capturingPhoto = false
                    throw e
                } catch (e: Exception) {
                    screenFlashActive = false
                    photo?.recycle()
                    capturingPhoto = false
                    if (screenActive) {
                        com.locket.app.ui.components.reportFailure("Lỗi chụp: ${e.message ?: "lỗi không xác định"}")
                    }
                }
            }
            return
        }

        // Snapshot the visible sensor region on the UI thread before starting a still.
        // A square JPEG crop alone does not guarantee the same field of view.
        val previewSensorRegion = visiblePreviewSensorRegion(previewView)
        val mirrorPhoto = frontCamera && cameraPreferences.mirror
        fun captureStillCameraX() {
        checkNotNull(capture).takePicture(Dispatchers.Default.asExecutor(), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                var photo: Bitmap? = null
                var originalJpeg: ByteArray? = null
                var uploadOriginal: ByteArray? = null
                var failure: Exception? = null
                try {
                    val buffer = image.planes[0].buffer.duplicate()
                    val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
                    val crop = stillCropForPreview(image, previewSensorRegion)
                    val rawPhoto = imageProxyToBitmap(image, mirrorPhoto, bytes, crop)
                    photo = rawPhoto
                    if (lookAtCapture.active) {
                        photo = bakeCameraLook(rawPhoto,lookAtCapture)
                        rawPhoto.recycle()
                    } else originalJpeg = bytes
                    // A raw still may differ from the actual preview crop or mirror.
                    // Only pass through when it represents the very same square frame.
                    if (originalJpeg != null && !mirrorPhoto && image.imageInfo.rotationDegrees == 0 &&
                        image.width == image.height && crop.left == 0 && crop.top == 0 &&
                        crop.width() == image.width && crop.height() == image.height &&
                        bytes.size < com.locket.app.ui.MOMENT_IMAGE_LIMIT) uploadOriginal = bytes
                } catch (e: Exception) {
                    failure = e
                } finally {
                    image.close()
                }
                val result = photo
                val sourceJpeg = originalJpeg
                val error = failure
                mainExecutor.execute {
                    capturingPhoto = false
                    if (screenActive && result != null && error == null) {
                        if (cameraPreferences.showPhotoInfo) {
                            captureDetails = details(captureMode)
                            photoCaptureStarted = captureStarted
                        }
                        capturedOriginalJpeg = sourceJpeg
                        capturedUploadOriginal = uploadOriginal
                        capturedBitmap = result
                    } else {
                        result?.recycle()
                        if (screenActive) com.locket.app.ui.components.reportFailure("Không thể đọc ảnh: ${error?.message ?: "lỗi không xác định"}")
                    }
                }
            }
            override fun onError(exception: ImageCaptureException) {
                mainExecutor.execute {
                    capturingPhoto = false
                    if (screenActive) com.locket.app.ui.components.reportFailure("Lỗi chụp: ${exception.message}")
                }
            }
        })
        }
        captureStillCameraX()
    }

    fun restorePhotoSession() {
        if (videoSession) {
            resumeZoom = if (boundCamera != null || camera2Engine?.isReady == true) cameraZoomRatio else resumeZoom
            videoSession = false
        }
    }

    fun processRecordedVideo(file: File, mirrorVideo: Boolean = false, nativeEngine: Camera2Engine? = null) {
        holdingShutter = false
        processingVideo = true
        // Enter the same review composition immediately using a real held
        // frame, but never expose a non-normalized MP4 as a send/save payload.
        val provisional = recordingEndFrame
        if (provisional != null && screenActive) {
            videoReviewPending = true
            capturedBitmap = provisional
        }
        videoPreparationJob = scope.launch {
            var resultFile = file
            try {
                // Both engines use the same actual square upload payload.
                // Already compliant recordings skip export.
                resultFile = prepareSquareMomentVideo(context, file, mirrorVideo)
                val thumbnail = withContext(Dispatchers.IO) {
                    val retriever = MediaMetadataRetriever()
                    try {
                        // prepareSquareMomentVideo already validates dimensions,
                        // duration and byte limit. Here only decode the thumbnail.
                        retriever.setDataSource(resultFile.absolutePath)
                        retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    } finally { retriever.release() }
                }
                if (thumbnail == null || !screenActive) {
                    if (thumbnail == null) nativeEngine?.rejectInvalidSquareRecording()
                    resultFile.delete()
                    file.delete()
                    if (screenActive) {
                        if (videoReviewPending) {
                            videoReviewPending = false
                            capturedBitmap = null
                        }
                        com.locket.app.ui.components.reportFailure("Không đọc được video")
                    }
                } else {
                    if (resultFile != file) file.delete()
                    videoThumbnail = thumbnail
                    capturedVideo = resultFile
                    // Keep the review identity stable (caption, recipients,
                    // and pending send) while swapping to the actual video.
                    if (!videoReviewPending) capturedBitmap = thumbnail
                    videoReviewPending = false
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                resultFile.delete()
                file.delete()
                throw e
            } catch (e: Exception) {
                nativeEngine?.rejectInvalidSquareRecording()
                resultFile.delete()
                file.delete()
                if (screenActive) {
                    if (videoReviewPending) {
                        videoReviewPending = false
                        capturedBitmap = null
                    }
                    com.locket.app.ui.components.reportFailure("Không đọc được video: ${e.message}")
                }
            } finally {
                if (screenActive) restorePhotoSession()
                recordingEndFrame = null
                videoPreparationJob = null
                processingVideo = false
            }
        }
    }

    fun startVideo() {
        if (!holdingShutter || isRecording || processingVideo || capturingPhoto || capturedBitmap != null) return
        if (effectiveBackend == CameraBackend.CAMERA2) {
            val engine = camera2Engine
            if (engine == null || !engine.isReady) {
                holdingShutter = false
                restorePhotoSession()
                com.locket.app.ui.components.reportFailure("Camera này chưa sẵn sàng quay video")
                return
            }
            val file = File.createTempFile("locket-video-", ".mp4", context.cacheDir)
            val mirrorVideo = frontCamera && cameraPreferences.mirror
            discardCamera2Recording = false
            camera2Recording = true
            recordingElapsedMs = 0L
            recordingStartedAt = 0L
            engine.startRecording(
                file = file,
                audioEnabled = hasAudioPermission &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED,
                mirrorVideo = mirrorVideo,
                onStarted = {
                    recordingStartedAt = SystemClock.elapsedRealtime()
                    if (!holdingShutter) engine.stopRecording()
                },
                onFinalize = { error ->
                    recordingStartedAt = 0L
                    camera2Recording = false
                    val discarded = discardCamera2Recording
                    discardCamera2Recording = false
                    if (!screenActive || discarded || error != null) {
                        recordingEndFrame = null
                        file.delete()
                        holdingShutter = false
                        if (videoReviewPending) {
                            videoReviewPending = false
                            capturedBitmap = null
                        }
                        if (screenActive) restorePhotoSession()
                        if (screenActive && !discarded && error != null && error != "cancelled") {
                            com.locket.app.ui.components.reportFailure("Không thể quay video")
                        }
                    } else {
                        processRecordedVideo(file, mirrorVideo, engine)
                    }
                }
            )
            return
        }
        val capture = videoCapture
        if (capture == null) {
            holdingShutter = false
            restorePhotoSession()
            com.locket.app.ui.components.reportFailure("Camera này chưa sẵn sàng quay video")
            return
        }
        val recordingHdr = boundVideoHdr
        val recordingLens = frontCamera
        val file = File.createTempFile("locket-video-", ".mp4", context.cacheDir)
        fun retrySdr(): Boolean {
            if (!recordingHdr || !screenActive || recordingLens in hdrFailedLenses) return false
            hdrFailedLenses = hdrFailedLenses + recordingLens
            // Don't create a new recording after the user has released the shutter.
            if (!holdingShutter) return false
            resumeZoom = cameraZoomRatio
            boundVideoSession = false
            videoStreamReady = false
            Toast.makeText(context, "HDR không tương thích, chuyển sang SDR", Toast.LENGTH_SHORT).show()
            return true
        }
        try {
            val options = FileOutputOptions.Builder(file)
                .setDurationLimitMillis(MomentVideoLimits.MAX_DURATION_MS)
                .setFileSizeLimit(MomentVideoLimits.MAX_BYTES)
                .build()
            var pending = capture.output.prepareRecording(context, options)
            if (hasAudioPermission && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                pending = pending.withAudioEnabled()
            }
            recordingElapsedMs = 0L
            recordingStartedAt = 0L
            recording = pending.start(mainExecutor) { event ->
                if (event is VideoRecordEvent.Start) {
                    recordingStartedAt = SystemClock.elapsedRealtime()
                    if (!holdingShutter) recording?.stop()
                }
                if (event is VideoRecordEvent.Finalize) {
                    recordingStartedAt = 0L
                    recording = null
                    val reachedLimit = event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED ||
                        event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED
                    if (!screenActive || (event.hasError() && !reachedLimit)) {
                        recordingEndFrame = null
                        file.delete()
                        android.util.Log.w("LocketCamera", "Video finalize error=${event.error}, HDR=$recordingHdr", event.cause)
                        val encoderError = event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA ||
                            event.error == VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED ||
                            event.error == VideoRecordEvent.Finalize.ERROR_RECORDER_ERROR ||
                            event.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE
                        if (encoderError && retrySdr()) return@start
                        holdingShutter = false
                        if (screenActive) {
                            restorePhotoSession()
                            val message = if (recordingHdr && encoderError)
                                "HDR không tương thích. Giữ nút quay lần nữa để dùng SDR."
                                else "Không thể quay video (${event.error})"
                            com.locket.app.ui.components.reportFailure(message)
                        }
                    } else {
                        processRecordedVideo(file)
                    }
                }
            }
        } catch (e: Exception) {
            file.delete()
            android.util.Log.w("LocketCamera", "Video start failed; HDR=$recordingHdr", e)
            if (retrySdr()) return
            holdingShutter = false
            restorePhotoSession()
            com.locket.app.ui.components.reportFailure("Lỗi quay video: ${e.message}")
        }
    }

    // A hold can temporarily switch from photo extensions to a normal video
    // session (or HDR video). Never start recording after the finger is lifted.
    LaunchedEffect(holdingShutter, videoSession, boundVideoSession, boundCamera, videoCapture, cameraError, videoStreamReady, effectiveBackend, camera2Engine) {
        if (!holdingShutter || isRecording) return@LaunchedEffect
        if (videoSession && !boundVideoSession && cameraError == null) return@LaunchedEffect
        if (!engineReady && cameraError == null) return@LaunchedEffect
        if (cameraError == null && videoCapture != null && !videoStreamReady) {
            delay(3500)
            if (!holdingShutter || isRecording || videoStreamReady) return@LaunchedEffect
            if (boundVideoHdr && frontCamera !in hdrFailedLenses) {
                hdrFailedLenses = hdrFailedLenses + frontCamera
                resumeZoom = cameraZoomRatio
                boundVideoSession = false
                Toast.makeText(context, "HDR chưa sẵn sàng, chuyển sang SDR", Toast.LENGTH_SHORT).show()
            } else {
                holdingShutter = false
                restorePhotoSession()
                com.locket.app.ui.components.reportFailure("Camera chưa sẵn sàng quay video")
            }
            return@LaunchedEffect
        }
        if (effectiveBackend == CameraBackend.CAMERAX && videoSession && cameraPreferences.videoHdr && !boundVideoHdr) {
            Toast.makeText(context, "Đang quay SDR do HDR không khả dụng", Toast.LENGTH_SHORT).show()
        }
        startVideo()
    }
    val openLatest = {
        if (!creativeBusy && !holdingShutter && !isRecording && !processingVideo && !capturingPhoto && capturedBitmap == null) {
            viewModel.selectFriend(null)
            onNavigate("latest")
        }
    }
    // Creative modes use the same transformed CameraX preview as quick photos.
    // Normal capture keeps the existing still/flash/extension pipeline untouched.
    fun creativeCapture() {
        if (creativeBusy) {
            if (creativeMode == CreativeCaptureMode.BOOTH && creativeTimer == 0) {
                // A tap while a manual booth is waiting takes the next shot.
                // Ignore extra taps during capture, fill animation or export.
                if (engineReady && videoStreamReady && previewStreaming()) {
                    manualBoothShutter?.complete(Unit)
                }
            } else creativeJob?.cancel()
            return
        }
        if (!engineReady || isRecording || holdingShutter || processingVideo ||
            capturingPhoto || capturedBitmap != null || cameraCovered) return
        if (creativeMode == CreativeCaptureMode.NORMAL && creativeTimer == 0) { takePhoto(); return }
        val mode = creativeMode
        val boothLook = cameraLook
        val initialTimer = creativeTimer
        val template = creativeTemplate
        val boothCount = template?.cells?.size ?: 0
        val start = SystemClock.elapsedRealtime()
        creativeBusy = true
        creativeJob = scope.launch {
            val frames = mutableListOf<Bitmap>()
            var composite: Bitmap? = null
            var overlay: Bitmap? = null
            var overlayJob: kotlinx.coroutines.Job? = null
            // Only the current capture owns one full-size overlay; never preload the catalog.
            fun preloadOverlay() {
                if (overlayJob != null) return
                val frame = template ?: return
                overlayJob = launch(Dispatchers.IO) {
                    try { overlay = frame.decode(context) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) {
                        android.util.Log.w("LocketCamera", "Booth overlay preload failed; retry on export", e)
                    }
                }
            }
            suspend fun countdown(seconds: Int) {
                for (remaining in seconds downTo 1) {
                    creativeCountdown = remaining
                    delay(1000)
                }
                creativeCountdown = 0
            }
            suspend fun captureFrame(): Bitmap {
                // A lens switch during the countdown must finish before reading a frame.
                val ready = withTimeoutOrNull(4000L) {
                    while (!engineReady || !videoStreamReady || !previewStreaming()) {
                        if (cameraError != null) error(checkNotNull(cameraError))
                        delay(50)
                    }
                    true
                }
                check(ready == true) { "Camera chưa sẵn sàng" }
                val raw = previewSnapshot() ?: error("Không lấy được khung camera")
                try {
                    check(hasPreviewPixels(raw)) { "Không lấy được khung camera" }
                    val flip = previewFlip()
                    // Own the result before crossing a cancellable dispatcher boundary.
                    var shot: Bitmap? = null
                    try {
                        withContext(Dispatchers.Default) { shot = creativeSquare(raw,1920,flip,boothLook) }
                        return checkNotNull(shot).also { shot = null }
                    } finally { shot?.recycle() }
                } finally { raw.recycle() }
            }
            try {
                if (mode == CreativeCaptureMode.NORMAL) {
                    countdown(initialTimer)
                    takePhoto()
                } else if (mode == CreativeCaptureMode.BOOTH) {
                    boothThumbnails = emptyList()
                    boothFilling = null
                    if (initialTimer > 0) preloadOverlay()
                    repeat(boothCount) { index ->
                        creativeShot = index + 1
                        if (initialTimer > 0) {
                            countdown(initialTimer)
                        } else if (index > 0) {
                            val shutter = CompletableDeferred<Unit>()
                            manualBoothShutter = shutter
                            try { shutter.await() } finally { manualBoothShutter = null }
                        }
                        val shot = captureFrame()
                        frames.add(shot)
                        // With manual shutter, start preload after the first frame is secured.
                        if (index == 0) preloadOverlay()
                        var unpublishedThumb: Bitmap? = null
                        val thumb = try {
                            // Keep the last thumbnail at the original size for DevelopingMediaOverlay.
                            val limit = if (index == boothCount - 1) 480 else 240
                            withContext(Dispatchers.Default) { unpublishedThumb = creativeSquare(shot, limit, false) }
                            boothFill.snapTo(0f)
                            checkNotNull(unpublishedThumb).also {
                                boothFilling = it
                                unpublishedThumb = null
                            }
                        } finally { unpublishedThumb?.recycle() }
                        boothFill.animateTo(1f, tween(durationMillis = 170, easing = LinearEasing))
                        // Commit the thumbnail after its in-place fade completes.
                        boothThumbnails = boothThumbnails + thumb
                        boothFilling = null
                    }
                    processingFrame = boothThumbnails.lastOrNull()
                    creativeCompositing = true
                    overlayJob?.join()
                    val frame = checkNotNull(template)
                    if (overlay == null) withContext(Dispatchers.IO) { overlay = frame.decode(context) }
                    withContext(Dispatchers.Default) {
                        composite = composeBooth(frames,frame,checkNotNull(overlay))
                    }
                }
                if (mode != CreativeCaptureMode.NORMAL) {
                    val result = checkNotNull(composite)
                    if (screenActive) {
                        capturedOriginalJpeg = null
                        capturedUploadOriginal = null
                        photoCaptureStarted = start
                        captureDetails = "Photobooth · ${boothCount} ảnh"
                        capturedBitmap = result
                        composite = null
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                if (screenActive) com.locket.app.ui.components.reportFailure(e.message ?: "Không thể chụp ảnh")
            } finally {
                boothFilling = null
                boothThumbnails = emptyList()
                creativeCompositing = false
                processingFrame = null
                frames.forEach { it.recycle() }
                composite?.recycle()
                // Join before recycling: decode may still be finishing on IO after cancellation.
                withContext(NonCancellable) {
                    overlayJob?.cancelAndJoin()
                    overlay?.recycle()
                    overlay = null
                }
                // Published thumbnails/preview/review frames are intentionally not recycled
                // here: Compose/RenderThread may still reference the last drawn bitmap.
                manualBoothShutter = null
                creativeCountdown = 0
                creativeShot = 0
                creativeBusy = false
            }
        }
    }
    val tapShutter by rememberUpdatedState<() -> Unit>({ creativeCapture() })
    val beginHold by rememberUpdatedState<() -> Unit>({
        if (!creativeBusy && creativeMode == CreativeCaptureMode.NORMAL && !isRecording && !holdingShutter && !processingVideo && !capturingPhoto &&
            capturedBitmap == null && engineReady) {
            if (!hasAudioPermission && !audioPermissionAsked) {
                audioPermissionAsked = true
                audioPermission.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                holdingShutter = true
                if ((effectiveBackend == CameraBackend.CAMERA2 && (extensionActive || requestedHighQuality)) ||
                    (effectiveBackend == CameraBackend.CAMERAX &&
                    (extensionActive || requestedHighQuality || cameraPreferences.videoHdr || videoCapture == null))) {
                    returnFrame = previewSnapshot()?.takeIf { hasPreviewPixels(it) }
                    resumeZoom = cameraZoomRatio
                    boundVideoSession = false
                    videoStreamReady = false
                    videoSession = true
                }
            }
        }
    })
    val endHold by rememberUpdatedState<() -> Unit>({
        holdingShutter = false
        val activeRecording = recording
        if ((activeRecording != null || camera2Recording) && recordingStartedAt != 0L) {
            // One real frame bridges recorder finalization and the review;
            // keep the same geometry and never show a processing overlay.
            recordingEndFrame = previewSnapshot()?.let { frame ->
                if (hasPreviewPixels(frame)) frame else { frame.recycle(); null }
            }
        }
        if (activeRecording != null) activeRecording.stop()
        else if (camera2Recording) {
            camera2Engine?.stopRecording()
            recordingEndFrame?.takeUnless { discardCamera2Recording }?.let { frame ->
                videoReviewPending = true
                capturedBitmap = frame
            }
        } else if (!processingVideo) restorePhotoSession()
    })

    // Import through the system picker. Full library access is only for the
    // recent-photo stack on the gallery button, as in the original app.
    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null && screenActive && !processingVideo && capturedBitmap == null && galleryCrop == null) {
            processingVideo = true
            scope.launch {
                var imported: File? = null
                var uploadOriginal: ByteArray? = null
                var motionStill = false
                try {
                    var bitmap = withContext(Dispatchers.IO) {
                        val mime = context.contentResolver.getType(uri).orEmpty()
                        if (mime.startsWith("video/")) {
                            val file = File.createTempFile("locket-import-", ".mp4", context.cacheDir)
                            imported = file
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                file.outputStream().use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    var total = 0L
                                    while (true) {
                                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        total += count
                                        check(total <= MomentVideoLimits.MAX_BYTES) { "Video quá lớn (tối đa 100 MB)" }
                                        output.write(buffer, 0, count)
                                    }
                                }
                            } ?: error("Không đọc được video")
                            val retriever = MediaMetadataRetriever()
                            try {
                                retriever.setDataSource(file.absolutePath)
                                check(mime == "video/mp4" && retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes") {
                                    "Chỉ hỗ trợ video MP4"
                                }
                                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                                check(duration != null && duration in 1L..MomentVideoLimits.MAX_DURATION_MS) { "Video tối đa 20 giây. Hãy cắt video trước khi chọn." }
                                retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            } finally { retriever.release() }
                        } else {
                            val motion = if (mime == "image/jpeg" || mime == "image/jpg") com.locket.app.ui.MotionPhotoImport.extract(context, uri) else null
                            if (motion != null) {
                                imported = motion.video
                                motionStill = true
                                motion.still
                            } else {
                                // Read only small original files for exact upload; large files
                                // are decoded from a fresh stream, not retained in memory twice.
                                uploadOriginal = context.contentResolver.openInputStream(uri)?.use {
                                    com.locket.app.ui.readSmallMomentOriginal(it)
                                }
                                val bytes = uploadOriginal
                                if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                else context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                            }
                        }
                    } ?: error("Không đọc được ảnh hoặc video")
                    imported?.let { original ->
                        val square = prepareSquareMomentVideo(context, original)
                        imported = square
                        if (square != original) {
                            original.delete()
                            // A motion photo intentionally carries its own still.
                            if (!motionStill) {
                                val preparedThumbnail = withContext(Dispatchers.IO) {
                                    val retriever = MediaMetadataRetriever()
                                    try {
                                        retriever.setDataSource(square.absolutePath)
                                        retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                    } finally { retriever.release() }
                                } ?: error("Không đọc được video đã xử lý")
                                bitmap.recycle()
                                bitmap = preparedThumbnail
                            }
                        }
                    }
                    if (screenActive) {
                        clearCapture()
                        if (imported == null) {
                            galleryCrop = GalleryCropSource(bitmap, uploadOriginal)
                            if (cameraPreferences.showPhotoInfo) captureDetails = "Ảnh từ thư viện"
                            capturedBitmap = bitmap
                        } else {
                            if (cameraPreferences.showPhotoInfo) captureDetails = "Video từ thư viện"
                            capturedVideo = imported
                            imported = null
                            capturedBitmap = bitmap
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (screenActive) com.locket.app.ui.components.reportFailure(e.message ?: "Không đọc được tệp")
                } finally {
                    imported?.delete()
                    processingVideo = false
                }
            }
        }
    }

    // Recent-photo stack on the gallery button, mirroring the original:
    // preload in RAM keyed by uid, refresh on resume/account/permission change.
    val recentPhotoState by RecentPhotoStackStore.state.collectAsStateWithLifecycle()
    val recentPhotos = recentPhotoState?.takeIf { it.first == currentUser.uid }?.second.orEmpty()
    var recentPhotoResumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) recentPhotoResumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(currentUser.uid, recentPhotoResumeTick) {
        RecentPhotoStackStore.refresh(context, currentUser.uid)
    }
    var galleryAfterMediaPermission by remember { mutableStateOf(false) }
    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        context.getSharedPreferences("recent_photo_stack", Context.MODE_PRIVATE)
            .edit().putBoolean("permission_asked", true).apply()
        scope.launch { RecentPhotoStackStore.refresh(context, currentUser.uid) }
        if (galleryAfterMediaPermission) {
            galleryAfterMediaPermission = false
            galleryLauncher.launch(arrayOf("image/*", "video/*"))
        }
    }
    fun openGallery() {
        if (RecentPhotoStackStore.hasFullAccess(context)) {
            galleryLauncher.launch(arrayOf("image/*", "video/*"))
            return
        }
        val asked = context.getSharedPreferences("recent_photo_stack", Context.MODE_PRIVATE)
            .getBoolean("permission_asked", false)
        val rationale = activity?.shouldShowRequestPermissionRationale(
            RecentPhotoStackStore.primaryPermission()
        ) == true
        // Permanently denied and no limited access to upgrade from: requesting
        // again shows nothing, so go straight to the system picker. Limited
        // access can still be upgraded to full, so request again in that case.
        if (asked && !rationale && !RecentPhotoStackStore.hasLimitedAccess(context)) {
            galleryLauncher.launch(arrayOf("image/*", "video/*"))
            return
        }
        galleryAfterMediaPermission = true
        mediaPermissionLauncher.launch(RecentPhotoStackStore.permissionsToRequest())
    }

    val review = capturedBitmap?.let { bitmap ->
        val isPhoto = capturedVideo == null && !videoReviewPending
        val gallerySource = galleryCrop
        val cropState = remember(gallerySource) { gallerySource?.let { GalleryReviewCropState(it.bitmap) } }
        val crop = cropState?.crop
        val adjustingCrop = cropState?.adjusting == true
        var cropResult by remember(gallerySource) { mutableStateOf<Pair<SquareCrop, GalleryCropSource>?>(null) }
        var cropFailed by remember(gallerySource, crop) { mutableStateOf(false) }
        var cropRetry by remember(gallerySource) { mutableIntStateOf(0) }
        LaunchedEffect(gallerySource, crop, adjustingCrop, cropRetry) {
            if (gallerySource == null || crop == null || adjustingCrop || cropResult?.first == crop) return@LaunchedEffect
            var unpublished: Bitmap? = null
            try {
                val source = gallerySource.bitmap
                val unchanged = crop.x == 0 && crop.y == 0 && crop.side == source.width && crop.side == source.height
                val selected = if (unchanged) gallerySource else {
                    withContext(Dispatchers.Default) { unpublished = Bitmap.createBitmap(source, crop.x, crop.y, crop.side, crop.side) }
                    GalleryCropSource(checkNotNull(unpublished), null)
                }
                cropResult = crop to selected
                unpublished = null
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { cropFailed = true }
            finally { unpublished?.recycle() }
        }
        val selection = cropResult?.takeIf { it.first == crop && !adjustingCrop }?.second
        val photoSource = if (gallerySource != null) selection?.bitmap
            else if (!isPhoto) videoThumbnail ?: bitmap else bitmap
        val original = if (gallerySource != null) selection?.original else capturedUploadOriginal
        var prepareAttempt by remember(bitmap) { mutableIntStateOf(0) }
        val encodingStats = remember(photoSource, isPhoto, original, prepareAttempt) {
            java.util.concurrent.atomic.AtomicReference<com.locket.app.ui.PhotoEncodingStats?>(null)
        }
        val prepared = remember(photoSource, isPhoto, original, prepareAttempt) {
            if (isPhoto && photoSource != null) viewModel.prepareMomentThumbnail(
                photoSource, original, if (cameraPreferences.showPhotoInfo) ({ stats -> encodingStats.set(stats) }) else null
            ) else null
        }
        var persistingUpload by remember(bitmap) { mutableStateOf(false) }
        val transferred = remember(bitmap) { booleanArrayOf(false) }
        DisposableEffect(prepared) {
            onDispose { if (!transferred[0]) prepared?.cancel() }
        }
        // The review displays a temporary source frame while preparing bytes.
        // Only the decoded upload payload enables Send. Keep original for export.
        var uploadPreview by remember(prepared) { mutableStateOf<Bitmap?>(null) }
        var captureToPreviewMs by remember(prepared) { mutableStateOf<Long?>(null) }
        var previewFailed by remember(prepared) { mutableStateOf(false) }
        var preparedBytesReady by remember(prepared) { mutableStateOf(false) }
        var decodeAttempt by remember(prepared) { mutableIntStateOf(0) }
        LaunchedEffect(prepared, decodeAttempt) {
            if (prepared == null) return@LaunchedEffect
            try {
                val bytes = prepared.await()
                preparedBytesReady = true
                // A pass-through original was already decoded from these exact bytes.
                uploadPreview = if (bytes === original) photoSource else withContext(Dispatchers.Default) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val displaySide = minOf(context.resources.displayMetrics.widthPixels,
                        context.resources.displayMetrics.heightPixels).coerceAtLeast(1)
                    var sample = 1
                    while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= displaySide) sample *= 2
                    val options = BitmapFactory.Options().apply { inSampleSize = sample }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        ?: error("Không giải mã được ảnh chuẩn bị gửi")
                }
                if (captureToPreviewMs == null) {
                    captureToPreviewMs = photoCaptureStarted?.let { SystemClock.elapsedRealtime() - it }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                previewFailed = true
                android.util.Log.w("LocketCamera", "Upload preview failed", e)
            }
        }
        // Fetch the real personal history once if initial sync has not covered it.
        // Never synthesize a streak when no moment data is available.
        LaunchedEffect(currentUser.uid) {
            if (currentUser.uid.isNotBlank() &&
                viewModel.ownHistoryCoveredThrough.value == null &&
                viewModel.ownHistoryHasMore.value &&
                !viewModel.ownHistoryLoading.value &&
                viewModel.moments.value.none { it.userUid == currentUser.uid }) {
                viewModel.loadOwnHistory(verifyRecent = true)
            }
        }
        val ownStreak = if (showCameraStreak) cameraStreak else 0
        rememberMomentReviewSlots(
            bitmap = bitmap,
            previewBitmap = if (isPhoto) uploadPreview else videoThumbnail ?: bitmap,
            previewFailed = previewFailed || cropFailed,
            galleryCropState = cropState,
            cropReady = gallerySource == null || (selection != null && !adjustingCrop),
            onRetryPreview = {
                if (cropFailed) { cropFailed = false; cropRetry++ }
                else {
                    previewFailed = false
                    if (preparedBytesReady) decodeAttempt++ else prepareAttempt++
                }
            },
            originalJpeg = capturedOriginalJpeg,
            exportBitmap = photoSource ?: bitmap,
            showPhotoInfo = cameraPreferences.showPhotoInfo,
            captureDetails = captureDetails,
            preparedThumbnail = prepared,
            photoEncodingStats = encodingStats,
            captureToPreviewMs = captureToPreviewMs,
            uploadColorSpace = uploadPreview?.colorSpace?.name,
            videoFile = capturedVideo,
            videoPreparing = videoReviewPending,
            friends = friends,
            groups = groups.orEmpty(),
            recipientsReady = groups != null,
            selfUid = currentUser.uid,
            selfAvatarUrl = currentUser.profilePictureUrl,
            selfAvatarName = currentUser.displayName.ifBlank { currentUser.username },
            replyToFriend = replyToFriend,
            streak = ownStreak,
            isPosting = persistingUpload,
            onCancel = {
                clearCapture(if (isPhoto) uploadPreview ?: photoSource ?: bitmap else bitmap)
                viewModel.setReplyToFriend(null)
            },
            onSend = { caption, recipients, overlaysJson, selfOnly, expectedOwner, groupId ->
                if (photoSource != null && !videoReviewPending && !persistingUpload && !previewFailed && !cropFailed &&
                    (cropState == null || (!cropState.adjusting && cropState.crop == crop)) &&
                    (!isPhoto || uploadPreview != null)) {
                    persistingUpload = true
                    val video = capturedVideo
                    scope.launch {
                        try {
                            val outcome = viewModel.enqueueMoment(photoSource, caption, recipients, video, prepared, overlaysJson,
                                selfOnly = selfOnly, expectedOwner = expectedOwner, groupId = groupId, originalPhoto = original)
                            if (outcome != null) {
                                // The first attempt has either been acknowledged or durably queued.
                                transferred[0] = true
                                clearCapture(uploadPreview ?: photoSource)
                                viewModel.setReplyToFriend(null)
                            } else com.locket.app.ui.components.reportFailure("Hàng đợi đầy hoặc chưa đăng nhập")
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) {
                            com.locket.app.ui.components.reportFailure(e.message ?: "Không lưu được hàng đợi")
                        } finally { persistingUpload = false }
                    }
                }
            }
        )
    }

    val captionIme = WindowInsets.ime
    val density = LocalDensity.current
    val imeVisible by remember(captionIme, density) {
        derivedStateOf { captionIme.getBottom(density) > 0 }
    }
    // Keep review chrome hidden until the keyboard has actually finished closing.
    val editingCaption = review?.editingCaption == true || (review != null && imeVisible)
    // Fade through rather than stacking two opaque control sets. The frame
    // and measured slots remain unchanged; animation reads stay in draw layers.
    val reviewChromeProgress by animateFloatAsState(
        targetValue = if (review != null) 1f else 0f,
        animationSpec = LocketSprings.ControlPresence, label = "review chrome"
    )
    val navigationInsets = WindowInsets.navigationBars
    val incomingChrome = { ((reviewChromeProgress - 0.35f) / 0.65f).coerceIn(0f, 1f) }
    // Follow the actual animated IME inset in draw/layout, not a separate
    // visibility transition which finishes before/after the keyboard.
    val configuration = LocalConfiguration.current
    val physicalKeyboard = configuration.keyboard != android.content.res.Configuration.KEYBOARD_NOKEYS &&
        configuration.hardKeyboardHidden == android.content.res.Configuration.HARDKEYBOARDHIDDEN_NO
    val hardwareEditing by animateFloatAsState(
        targetValue = if (physicalKeyboard && review?.editingCaption == true) 1f else 0f,
        animationSpec = tween(LocketMicroMotion.REVIEW_CHROME_MS), label = "hardware caption editing"
    )
    val fadeDistance = with(density) { 112.dp.toPx() }.coerceAtLeast(1f)
    val keyboardMotion = {
        val travel = (captionIme.getBottom(density) - navigationInsets.getBottom(density)).coerceAtLeast(0)
        maxOf((travel / fadeDistance).coerceIn(0f, 1f), hardwareEditing)
    }
    val reviewControlsAlpha = { incomingChrome() * (1f - keyboardMotion()) }
    var cameraLayoutSize by remember { mutableStateOf(IntSize.Zero) }
    val reviewHeaderHeight = sharedHeaderHeight ?: (66.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
    val reviewFooterHeight = sharedFooterHeight ?: (70.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
    PhotoZoomHost(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { cameraLayoutSize = it }
            .then(if (sharedHeaderHeight == null) Modifier.background(AppearancePrefs.cameraBrush(AppearancePrefs.cameraTheme(context))) else Modifier)
    ) {
        // Keep the existing camera background continuous while editing.
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top Bar (Matches 02-camera.jpg with real friend count and user avatar)
            val friendsLabel = "${friends.size} Bạn bè"
            if (sharedHeaderHeight != null || review != null) {
                val height = reviewHeaderHeight
                Box(Modifier.fillMaxWidth().height(height)) {
                    if (review != null) {
                        Box(Modifier.fillMaxSize().graphicsLayer { alpha = incomingChrome() }) {
                            review.header()
                        }
                    }
                }
            } else LocketTopBar(
                title = friendsLabel,
                avatarUrl = currentUser.profilePictureUrl,
                onSpeakerClick = { if (canSwipe && currentUser.uid.isNotBlank()) rollcallOpen = true },
                onTitleClick = onOpenFriends,
                onAvatarClick = onOpenProfile
            )

            Spacer(modifier = Modifier.weight(0.55f))

            // Main Squircle Camera Viewfinder (Matches 02-camera.jpg)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.0f)
                    .then(if (review != null) Modifier.graphicsLayer {
                        // Reserve the normal review geometry even while typing. Only
                        // scale the photo by the amount actually covered by the IME.
                        // Camera and review share one geometry: weights
                        // .55 / 1.25 / 1.05 / .3 and a 40 dp history slot, so
                        // the frame never shifts when review opens.
                        val imeBottom = captionIme.getBottom(density)
                        val root = cameraLayoutSize
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        if (imeBottom == 0 || root == IntSize.Zero) {
                            translationY = 0f
                            scaleX = 1f
                            scaleY = 1f
                        } else {
                            val header = reviewHeaderHeight.roundToPx()
                            val footer = reviewFooterHeight.roundToPx()
                            val controls = 98.dp.roundToPx() + 40.dp.roundToPx()
                            val frameHeight = size.height
                            val free = (root.height - header - footer - controls - frameHeight).coerceAtLeast(0f)
                            val frameTop = header + free * (0.55f / 3.15f)
                            val keyboardTop = root.height - imeBottom
                            val toolbarTop = keyboardTop - 44.dp.toPx()
                            // Keep the top edge anchored; use existing free space first.
                            // Only scale when the IME and toolbar actually overlap the image.
                            val available = (toolbarTop - frameTop - 4.dp.toPx()).coerceAtLeast(1f)
                            val scale = (available / frameHeight.coerceAtLeast(1f)).coerceIn(0f, 1f)
                            translationY = 0f
                            scaleX = scale
                            scaleY = scale
                        }
                    } else Modifier)
                    .zIndex(if (review == null && hasCameraPermission && creativeMode == CreativeCaptureMode.BOOTH) 1f else 0f)
            ) {
                // Keep the camera/review content clipped; the booth guide has its own bounds.
                Box(Modifier.matchParentSize()
                    .clip(RoundedCornerShape(48.dp))
                    .background(Color(0xFF1E1E1E))) {
                if (hasCameraPermission) {
                    if (effectiveBackend == CameraBackend.CAMERA2) {
                        camera2Engine?.let { engine ->
                            key(engine) {
                                AndroidView(
                                    modifier = Modifier.fillMaxSize(),
                                    factory = { context ->
                                        // Apply the look on the parent layer, so
                                        // TextureView readback stays unfiltered.
                                        android.widget.FrameLayout(context).apply {
                                            addView(engine.textureView, android.widget.FrameLayout.LayoutParams(-1, -1))
                                        }
                                    },
                                    update = { container -> setLiveCameraLook(container, previewLook) }
                                )
                            }
                        }
                    } else {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { previewView }
                        )
                    }
                    if (screenFlashActive) {
                        Box(Modifier.matchParentSize().background(Color.White))
                    }
                }
                if (review != null) {
                    review.frame()
                } else {
                // Keep the last review image in place until the live stream has a frame.
                val heldFrame = recordingEndFrame ?: returnFrame ?: lensFlipFrame
                heldFrame?.let { frame ->
                    Image(remember(frame) { frame.asImageBitmap() }, null,
                        Modifier.matchParentSize().graphicsLayer {
                            alpha = if (frame === returnFrame || frame === recordingEndFrame) 1f else lensFlipAlpha.value
                        },
                        contentScale = ContentScale.Crop)
                }
                if (hasCameraPermission && returnFrame == null && previewLook.effect == LiveCameraEffect.VHS) {
                    Canvas(Modifier.matchParentSize()) {
                        drawIntoCanvas { drawCameraEffectOverlay(it.nativeCanvas,size.width,size.height,previewLook.effect) }
                    }
                }
                if (hasCameraPermission) {
                    // This transparent gesture surface is below the controls, so tapping
                    // flash or a quick-zoom button never also meters the camera.
                    Box(Modifier.matchParentSize().pointerInput(boundCamera, controlSession, effectiveBackend) {
                        val camera = boundCamera
                        if (camera == null && effectiveBackend != CameraBackend.CAMERA2) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            var scaling = false
                            var moved = false
                            var requestedZoom = cameraZoomRatio
                            val range = exposureRange
                            val adjusting = range != null && focusPoint != null &&
                                down.position.x >= size.width - 64.dp.toPx() &&
                                abs(down.position.y - size.height / 2f) <= 82.dp.toPx()
                            val initialExposure = exposureIndex
                            if (adjusting) {
                                exposureDragging = true
                                exposureIndex = initialExposure
                                down.consume()
                            }
                            try {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val pointer = event.changes.firstOrNull { it.id == down.id }
                                    if (event.changes.count { it.pressed } >= 2 && !adjusting) {
                                        if (!scaling) {
                                            scaling = true
                                            pinchingCamera = true
                                            focusPoint = null
                                            requestedZoom = cameraZoomRatio
                                        }
                                        val limits = zoomLimits
                                        val factor = event.calculateZoom()
                                        if (limits != null && factor.isFinite() && factor > 0f) {
                                            val next = (requestedZoom * factor).coerceIn(limits.minZoomRatio, limits.maxZoomRatio)
                                            if (abs(next - requestedZoom) > 0.001f) {
                                                requestedZoom = next
                                                requestZoom(camera, next)
                                            }
                                        }
                                        event.changes.forEach { it.consume() }
                                    } else if (scaling) {
                                        event.changes.forEach { it.consume() }
                                    } else if (adjusting && range != null) {
                                        if (pointer != null) {
                                            val delta = (down.position.y - pointer.position.y) / 120.dp.toPx()
                                            val next = (initialExposure + delta * (range.last - range.first)).roundToInt()
                                            requestExposure(camera, next)
                                        }
                                        event.changes.forEach { it.consume() }
                                    } else if (pointer != null) {
                                        if ((pointer.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                                        // Do not intercept ordinary one-finger history swipes.
                                        if (!pointer.pressed && !moved && !pointer.isConsumed &&
                                            event.changes.size == 1 &&
                                            event.changes.none { it.id != down.id }) {
                                            meterAt(camera, pointer.position)
                                            pointer.consume()
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                            } finally {
                                pinchingCamera = false
                                exposureDragging = false
                                if (adjusting) focusSerial++
                            }
                        }
                    })

                    val point = focusPoint
                    if (point != null && focusRegionSupported) {
                        Canvas(Modifier.matchParentSize()) {
                            val half = minOf(24.dp.toPx() * focusSize.value, size.minDimension / 2f)
                            val x = point.x.coerceIn(half, (size.width - half).coerceAtLeast(half))
                            val y = point.y.coerceIn(half, (size.height - half).coerceAtLeast(half))
                            drawRoundRect(
                                color = LocketYellow.copy(alpha = focusAlpha.value),
                                topLeft = Offset(x - half, y - half),
                                size = Size(half * 2, half * 2),
                                cornerRadius = CornerRadius(5.dp.toPx()),
                                style = Stroke(1.5.dp.toPx())
                            )
                        }
                    }
                    val range = exposureRange
                    if (point != null && range != null) {
                        Column(
                            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 10.dp)
                                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(Icons.Default.WbSunny, contentDescription = "Vuốt lên xuống để chỉnh sáng",
                                tint = LocketYellow, modifier = Modifier.size(18.dp))
                            Canvas(Modifier.width(24.dp).height(96.dp)) {
                                val x = size.width / 2
                                val fraction = ((exposureIndex - range.first).toFloat() /
                                    (range.last - range.first)).coerceIn(0f, 1f)
                                val top = 5.dp.toPx()
                                val bottom = size.height - top
                                drawLine(Color.White.copy(alpha = 0.55f), Offset(x, top), Offset(x, bottom), 1.dp.toPx())
                                drawCircle(LocketYellow, 4.dp.toPx(), Offset(x, bottom - fraction * (bottom - top)))
                            }
                        }
                    }

                    // Keep pinch zoom; do not occupy the viewfinder with a zoom pill.
                    if (pinchingCamera) {
                        Text(formatCameraZoom(cameraZoomRatio), color = Color.White, fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp))
                    }
                    cameraError?.let { error ->
                        com.locket.app.ui.components.FailureDetails(error, color = Color.White, modifier = Modifier.align(Alignment.Center).padding(24.dp))
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(LocketSheetBg),
                        contentAlignment = Alignment.Center
                    ) {
                        val requiresSettings = cameraPermissionDenied && activity != null &&
                            !activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                        Column(
                            Modifier.padding(LocketSpacing.lg),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.CameraAlt,
                                contentDescription = null,
                                tint = LocketYellow,
                                modifier = Modifier.size(56.dp)
                            )
                            Spacer(Modifier.height(LocketSpacing.sm))
                            Text(
                                "Cấp quyền máy ảnh để chụp ảnh hoặc quay video.",
                                color = LocketTextWhite,
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            Spacer(Modifier.height(LocketSpacing.sm))
                            Button(
                                onClick = {
                                    if (requiresSettings) context.openAppPermissionSettings()
                                    else permissionLauncher.launch(Manifest.permission.CAMERA)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = LocketYellow)
                            ) {
                                Text(if (requiresSettings) "Mở Cài đặt" else "Cấp quyền",
                                    color = LocketOnYellow, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Flash Icon Toggle in Top-Left of Viewfinder
                Box(
                    modifier = Modifier
                        .padding(start = 14.dp, top = 14.dp)
                        .size(42.dp)
                        .clip(CircleShape)
                        .clickable(enabled = (hasFlash || (frontCamera && cameraPreferences.selfieFlash && !extensionActive && activity != null)) &&
                            !creativeBusy && !holdingShutter && !isRecording && !capturingPhoto) {
                            flashMode = if (frontCamera && cameraPreferences.selfieFlash) {
                                if (flashMode == ImageCapture.FLASH_MODE_OFF) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
                            } else when (flashMode) {
                                ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
                                ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
                                else -> ImageCapture.FLASH_MODE_OFF
                            }
                        }
                        .align(Alignment.TopStart),
                    contentAlignment = Alignment.Center
                ) {
                    PreviewControlSurface {
                        // Keep the real off/auto state accessible.
                        ReferenceIcon(
                            ReferenceGlyph.Flash,
                            when (flashMode) {
                                ImageCapture.FLASH_MODE_ON -> "Flash bật"
                                ImageCapture.FLASH_MODE_AUTO -> "Flash tự động"
                                else -> "Flash tắt"
                            },
                            if (flashMode == ImageCapture.FLASH_MODE_ON) Color(0xFFFFDD83)
                            else if (flashMode == ImageCapture.FLASH_MODE_AUTO) Color.White else Color.White.copy(alpha = 0.8f),
                            Modifier.size(20.dp)
                        )
                        if (flashMode == ImageCapture.FLASH_MODE_AUTO) {
                            Text("A", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 2.dp, bottom = 2.dp))
                        }
                    }
                }

                if (hasCameraPermission && !isRecording && !holdingShutter) {
                    CreativeToolsButton(
                        active = creativeMode != CreativeCaptureMode.NORMAL || creativeTimer != 0 || cameraLook.active,
                        enabled = !creativeBusy && !capturingPhoto && !processingVideo,
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 14.dp, end = 14.dp),
                        onClick = { creativeMenu = true }
                    )
                }
                if (creativeBusy && !creativeCompositing && manualBoothShutter == null &&
                    (creativeMode == CreativeCaptureMode.NORMAL || creativeCountdown > 0)) {
                    Column(Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = .55f), RoundedCornerShape(18.dp))
                        .padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (creativeShot > 0) Text("${creativeShot}/${creativeTemplate?.cells?.size ?: 0}", color = Color.White)
                        Text(if (creativeCountdown > 0) creativeCountdown.toString() else "Đang chụp…", color = Color.White, fontSize = 32.sp)
                        if (creativeMode != CreativeCaptureMode.BOOTH) {
                            TextButton(onClick = { creativeJob?.cancel() }) { Text("Hủy", color = LocketYellow) }
                        }
                    }
                }
                DevelopingMediaOverlay(
                    active = creativeCompositing,
                    bitmap = processingFrame,
                    modifier = Modifier.matchParentSize(),
                    label = null
                )
                // Visual shutter pulse only; the captured bitmap never includes this overlay.
                if (boothFilling != null) {
                    Box(Modifier.matchParentSize().graphicsLayer {
                        val t = boothFill.value
                        alpha = if (t < .15f) .55f * (t / .15f)
                            else .55f * (1f - (t - .15f) / .50f).coerceIn(0f, 1f)
                    }.background(Color.White))
                }
                // Follow the exact rounded preview edge, starting at twelve o'clock.
                // The recorder owns the duration and size limits; this is visual feedback only.
                if (isRecording || holdingShutter) {
                    Box(Modifier.matchParentSize().recordingPreviewProgress(
                        progress = {
                            if (recordingStartedAt == 0L) 0f
                            else (recordingElapsedMs.toFloat() / MomentVideoLimits.MAX_DURATION_MS).coerceIn(0f, 1f)
                        }
                    ))
                }
                }
                }
                if (review == null && hasCameraPermission && creativeMode == CreativeCaptureMode.BOOTH) {
                    creativeTemplate?.let { frame ->
                        BoothCaptureGuide(frame, boothThumbnails, boothFilling,
                            progress = { boothFill.value }, modifier = Modifier.matchParentSize(),
                            templatePreview = boothTemplatePreview,
                            onPreview = if (!holdingShutter && !isRecording && !videoSession && !cameraCovered) {
                                { boothPreviewOpen = true }
                            } else null)
                    }
                    if (manualBoothShutter != null ||
                        (creativeBusy && !creativeCompositing && creativeCountdown > 0)) {
                        IconButton(
                            onClick = { creativeJob?.cancel() },
                            modifier = Modifier.align(Alignment.BottomEnd)
                                .padding(end = 20.dp, bottom = 20.dp)
                                .size(44.dp)
                                .background(Color.Black.copy(alpha = .45f), CircleShape)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Hủy", tint = LocketYellow,
                                modifier = Modifier.size(24.dp))
                        }
                    }
                }
            }

            // Identical measured slots in both modes; never replace weighted children on IME transitions.
            Box(Modifier.weight(1.25f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                if (review != null) {
                    Box(Modifier.graphicsLayer { alpha = reviewControlsAlpha() }
                        .then(if (editingCaption) Modifier.clearAndSetSemantics {} else Modifier)) {
                        review.indicators()
                    }
                }
            }

            val recordingSideAlpha = animateFloatAsState(
                if (isRecording) 0.3f else 1f,
                LocketSprings.ControlAlpha,
                label = "recording side actions"
            )
            var shutterPressed by remember { mutableStateOf(false) }
            val shutterScale = animateFloatAsState(
                if (shutterPressed && !isRecording) 0.88f else 1f,
                if (shutterPressed && !isRecording) tween(60) else LocketSprings.PressRelease,
                label = "shutter press"
            )
            val shutterShape = animateFloatAsState(if (isRecording) 1f else 0f, tween(120), label = "shutter shape")

            // Shutter and review controls occupy the same 98 dp row and
            // crossfade in place: the camera row stays composed under the
            // review controls while it fades out, inert once review opens.
            Box(Modifier.fillMaxWidth().height(98.dp), contentAlignment = Alignment.Center) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = (1f - reviewChromeProgress / 0.35f).coerceIn(0f, 1f)
                        translationY = chromeOffsetPx() + 2.dp.toPx()
                    }
                    .then(if (review != null) Modifier.clearAndSetSemantics {} else Modifier)
                    .padding(horizontal = 40.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val galleryPress = remember { MutableInteractionSource() }
                val flipPress = remember { MutableInteractionSource() }
                // Left: keep the same measured gallery slot. Restored or failed
                // uploads take precedence without creating a new media copy.
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .locketHeaderTransition(chromeProgress)
                        .graphicsLayer { alpha = recordingSideAlpha.value }
                        .clickable(
                            interactionSource = galleryPress, indication = null,
                            enabled = review == null && chromeReady && !creativeBusy && !holdingShutter && !isRecording && !processingVideo && !capturingPhoto,
                            onClickLabel = if (nextUpload != null) "Ảnh chưa gửi xong" else "Thư viện"
                        ) {
                            if (nextUpload != null) pendingPickerOpen = true
                            else openGallery()
                        }.locketPressScale(galleryPress),
                    contentAlignment = Alignment.Center
                ) {
                    if (nextUpload == null) {
                        RecentPhotoStackButton(recentPhotos)
                    } else {
                        val request = remember(nextUpload.thumbnail) {
                            coil3.request.ImageRequest.Builder(context).data(nextUpload.thumbnail)
                                .diskCachePolicy(coil3.request.CachePolicy.DISABLED)
                                .memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build()
                        }
                        Box(Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF252525))
                            .border(1.5.dp, Color.White, RoundedCornerShape(10.dp))) {
                            coil3.compose.AsyncImage(model = request, contentDescription = "Ảnh chưa gửi xong",
                                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            Box(Modifier.align(Alignment.BottomEnd).padding(3.dp).size(17.dp)
                                .background(Color.Black.copy(alpha = .75f), CircleShape), contentAlignment = Alignment.Center) {
                                Icon(when {
                                    nextUpload.mayHavePosted -> Icons.Default.HelpOutline
                                    nextUpload.status == LocketViewModel.UploadPreviewStatus.FAILED -> Icons.Default.Schedule
                                    else -> Icons.Default.CloudUpload
                                }, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                            }
                        }
                    }
                }
                if (pendingPickerOpen && unfinishedUploads.isNotEmpty()) {
                    AlertDialog(
                        onDismissRequest = { pendingPickerOpen = false },
                        title = {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Hàng đợi · ${unfinishedUploads.size}", modifier = Modifier.weight(1f))
                                IconButton(onClick = { pendingPickerOpen = false }) {
                                    Icon(Icons.Default.Close, contentDescription = "Đóng hàng đợi")
                                }
                            }
                        },
                        text = {
                            PendingMomentPreviews(unfinishedUploads, viewModel, animate = true,
                                tileSize = 112.dp, contentPadding = PaddingValues(0.dp))
                        },
                        confirmButton = { TextButton(onClick = {
                            pendingPickerOpen = false
                            openGallery()
                        }) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Thư viện")
                        } }
                    )
                }

                // Replace the shutter immediately once the final photo is being
                // captured/processed. Until review is ready the send action is inert.
                if (capturingPhoto || creativeCompositing) {
                    MomentSendButton(
                        enabled = false,
                        normalAppearance = true,
                        modifier = Modifier.locketHeaderTransition(chromeProgress)
                    )
                } else Box(
                    modifier = Modifier
                        .size(98.dp)
                        .locketHeaderTransition(chromeProgress)
                        .semantics {
                            role = Role.Button
                            contentDescription = "Chụp ảnh, giữ để quay video"
                            if (isRecording) stateDescription = "Đang quay"
                            if (review == null && chromeReady && engineReady) {
                                onClick(label = "Chụp ảnh") { tapShutter(); true }
                            } else {
                                disabled()
                            }
                        }
                        .then(if (review == null && chromeReady) Modifier.pointerInput(Unit) {
                            var held = false
                            detectTapGestures(
                                onPress = {
                                    held = false
                                    shutterPressed = true
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        shutterPressed = false
                                        if (held) endHold()
                                    }
                                },
                                onLongPress = { held = true; beginHold() },
                                onTap = { tapShutter() }
                            )
                        } else Modifier),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier.size(94.dp)
                            .border(3.5.dp, Brush.linearGradient(if (isRecording || holdingShutter) listOf(LocketRecordingRed, LocketRecordingRed)
                                else listOf(Color(0xFFFFE49B), Color(0xFFFFD66B), Color(0xFFFFB928))), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(Modifier.size(78.dp).graphicsLayer {
                            scaleX = shutterScale.value
                            scaleY = shutterScale.value
                        }) {
                            val progress = shutterShape.value
                            val edge = size.minDimension - 38.dp.toPx() * progress
                            val inset = (size.minDimension - edge) / 2f
                            val corner = size.minDimension / 2f * (1f - progress) + 10.dp.toPx() * progress
                            drawRoundRect(
                                color = if (isRecording || holdingShutter) LocketRecordingRed else Color.White,
                                topLeft = Offset(inset, inset),
                                size = Size(edge, edge),
                                cornerRadius = CornerRadius(corner)
                            )
                        }
                    }
                }

                // Right: Camera Flip Button
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .locketHeaderTransition(chromeProgress)
                        .graphicsLayer { alpha = recordingSideAlpha.value }
                        .clickable(interactionSource = flipPress, indication = null, enabled = review == null && chromeReady &&
                            (!creativeBusy || creativeMode == CreativeCaptureMode.BOOTH) &&
                            !holdingShutter && !isRecording && !processingVideo && !capturingPhoto) {
                            // Booth capture reads and snapshots the bitmap and lens on the main
                            // thread before background processing. Switching during processing
                            // or fill is safe; the next shot waits for the new preview.
                            // Keep one last displayed frame until the new stream is ready;
                            // never queue repeated flips while either backend is opening.
                            if (!videoStreamReady && cameraError == null) return@clickable
                            returnFrame = if (videoStreamReady) previewSnapshot()?.let { frame ->
                                if (hasPreviewPixels(frame)) frame else { frame.recycle(); null }
                            } else null
                            lensFlipFrame = returnFrame
                            resumeZoom = null
                            videoStreamReady = false
                            frontCamera = !frontCamera
                            flashMode = ImageCapture.FLASH_MODE_OFF
                        }.locketPressScale(flipPress),
                    contentAlignment = Alignment.Center
                ) {
                    ReferenceIcon(ReferenceGlyph.Flip, "Đổi camera", Color.White, Modifier.size(38.dp))
                }
            }
            if (review != null) {
                Box(Modifier.fillMaxWidth().graphicsLayer { alpha = reviewControlsAlpha() }
                    .then(if (editingCaption) Modifier.clearAndSetSemantics {} else Modifier),
                    contentAlignment = Alignment.Center) {
                    review.controls()
                }
            }
            }

            Spacer(modifier = Modifier.weight(1.05f))
            Box(Modifier.fillMaxWidth().height(40.dp), contentAlignment = Alignment.Center) {
                val historyPress = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier.graphicsLayer {
                            alpha = (1f - reviewChromeProgress / 0.35f).coerceIn(0f, 1f)
                            translationY = chromeOffsetPx()
                        }
                        .locketHeaderTransition(chromeProgress)
                        .then(if (review != null) Modifier.clearAndSetSemantics {} else Modifier)
                        .clickable(interactionSource = historyPress, indication = null, enabled = review == null && chromeReady) { openLatest() }.locketPressScale(historyPress).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    if (newMoments > 0) {
                        Box(Modifier.size(30.dp).background(Color(0xFFFFD77C), RoundedCornerShape(9.dp))
                            .semantics { contentDescription = "$newMoments khoảnh khắc chưa xem" }, contentAlignment = Alignment.Center) {
                            Text(if (newMoments > 99) "99+" else newMoments.toString(), color = Color(0xFF21190A), fontSize = 16.sp, fontWeight = FontWeight.Bold,
                                autoSize = compactLabelSize(16.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    Text("Lịch sử", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                        autoSize = compactLabelSize(19.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Icon(Icons.Default.KeyboardArrowDown, null, tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(modifier = Modifier.weight(0.3f))

            // Bottom Navigation Bar
            if (sharedFooterHeight != null || review != null) {
                Spacer(Modifier.height(reviewFooterHeight))
            } else LocketBottomBar(
                currentScreen = "camera",
                onNavigate = onNavigate
            )
        }

        // A modal belongs to the screen, not the clipped viewfinder.
        if (boothPreviewOpen && review == null) {
            activeBoothTemplate?.let { frame ->
                BoothPreviewDialog(frame, boothThumbnails, boothFilling, boothTemplatePreview,
                    onDismiss = { boothPreviewOpen = false })
            }
        }
        if (creativeMenu && review == null) {
            CreativeCaptureDialog(creativeTimer, cameraLook, creativeTemplate,
                onLookChange = { cameraLook = it },
                onTimerChange = { creativeTimer = it },
                onTemplateChange = { creativeTemplate = it },
                onDismiss = { creativeMenu = false })
        }
        if (review != null) {
            if (editingCaption) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().offset {
                    IntOffset(0, -maxOf(captionIme.getBottom(density), navigationInsets.getBottom(density)))
                }.graphicsLayer {
                    alpha = ((keyboardMotion() - 0.35f) / 0.65f).coerceIn(0f, 1f)
                }.then(if (!review.editingCaption) Modifier.clearAndSetSemantics {} else Modifier)
                    .zIndex(2f)) {
                    review.editorActions()
                }
            }
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = 54.dp)) {
                Box(Modifier.fillMaxWidth().graphicsLayer {
                    val fraction = incomingChrome()
                    alpha = reviewControlsAlpha()
                    translationY = 8.dp.toPx() * (1f - fraction)
                }.then(if (editingCaption) Modifier.clearAndSetSemantics {} else Modifier)) {
                    review.recipients()
                }
            }
        }
    }
}

private class CameraCapabilities(info: CameraInfo) {
    val hasFlash by lazy(LazyThreadSafetyMode.NONE) { info.hasFlashUnit() }
    val lowLightBoost by lazy(LazyThreadSafetyMode.NONE) { info.isLowLightBoostSupported }
    val stabilization by lazy(LazyThreadSafetyMode.NONE) { Preview.getPreviewCapabilities(info).isStabilizationSupported }
    val videoCapabilities by lazy(LazyThreadSafetyMode.NONE) { Recorder.getVideoCapabilities(info) }
    val hlgVideo by lazy(LazyThreadSafetyMode.NONE) {
        DynamicRange.HLG_10_BIT in videoCapabilities.supportedDynamicRanges
    }
}

private class CameraControlUpdates {
    val signal = Channel<Unit>(Channel.CONFLATED)
    var zoom: Float? = null
    var exposure: Int? = null
    var zoomRequest: ListenableFuture<Void>? = null
    var exposureRequest: ListenableFuture<Int>? = null
}

/** Cached rounded-square perimeter; progress reads state in the draw phase only. */
private fun Modifier.recordingPreviewProgress(progress: () -> Float): Modifier = drawWithCache {
    val strokeWidth = 4.dp.toPx()
    val inset = strokeWidth / 2f
    val left = inset
    val top = inset
    val right = size.width - inset
    val bottom = size.height - inset
    val radius = (48.dp.toPx() - inset).coerceAtLeast(0f)
        .coerceAtMost(minOf(right - left, bottom - top).coerceAtLeast(0f) / 2f)
    val centerX = size.width / 2f
    val perimeter = Path().apply {
        moveTo(centerX, top)
        lineTo(right - radius, top)
        arcTo(Rect(right - 2 * radius, top, right, top + 2 * radius), -90f, 90f, false)
        lineTo(right, bottom - radius)
        arcTo(Rect(right - 2 * radius, bottom - 2 * radius, right, bottom), 0f, 90f, false)
        lineTo(left + radius, bottom)
        arcTo(Rect(left, bottom - 2 * radius, left + 2 * radius, bottom), 90f, 90f, false)
        lineTo(left, top + radius)
        arcTo(Rect(left, top, left + 2 * radius, top + 2 * radius), 180f, 90f, false)
        lineTo(centerX, top)
        close()
    }
    val measure = PathMeasure().apply { setPath(perimeter, false) }
    val segment = Path()
    val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
    onDrawBehind {
        val fraction = progress().coerceIn(0f, 1f)
        if (fraction >= 1f) {
            drawPath(perimeter, color = LocketYellow, style = stroke)
        } else if (fraction > 0f) {
            segment.reset()
            if (measure.getSegment(0f, measure.length * fraction, segment, true)) {
                drawPath(segment, color = LocketYellow, style = stroke)
            }
        }
    }
}

// Ratios are hardware-reported zoom bounds, not a claim of optical lens availability.
private fun cameraQuickZoomRatios(min: Float, max: Float): List<Float> {
    val values = mutableListOf<Float>()
    if (min < 0.99f) values += min
    values += listOf(1f, 2f, 3f, 5f).filter { it in min..max }
    if (values.isEmpty()) values += min
    if (max > values.last() + 0.1f && values.size < 5) values += max
    return values.distinct()
}

private fun formatCameraZoom(ratio: Float): String =
    String.format(java.util.Locale.US, "%.1f", ratio).removeSuffix(".0") + "×"

// CameraX transforms are expressed in sensor coordinates and unrotated image
// buffer coordinates. Save only geometry, never a second preview bitmap.
private fun visiblePreviewSensorRegion(view: PreviewView): RectF? {
    if (view.width <= 0 || view.height <= 0 ||
        view.previewStreamState.value != PreviewView.StreamState.STREAMING) return null
    val sensorToView = view.sensorToViewTransform ?: return null
    val viewToSensor = Matrix()
    if (!sensorToView.invert(viewToSensor)) return null
    val region = RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
    if (!viewToSensor.mapRect(region) || region.isEmpty ||
        !region.left.isFinite() || !region.top.isFinite() ||
        !region.right.isFinite() || !region.bottom.isFinite()) return null
    return region
}

private fun stillCropForPreview(image: ImageProxy, previewSensorRegion: RectF?): AndroidRect {
    val fallback = AndroidRect(image.cropRect)
    if (previewSensorRegion == null) return fallback
    val mapped = RectF(previewSensorRegion)
    if (!image.imageInfo.sensorToBufferTransformMatrix.mapRect(mapped) ||
        mapped.isEmpty || !mapped.left.isFinite() || !mapped.top.isFinite() ||
        !mapped.right.isFinite() || !mapped.bottom.isFinite()) return fallback

    // Metadata may be unavailable/inconsistent on OEM extension sessions.
    // Do not invent a zoom or crop a small sliver if the regions do not agree.
    val expectedArea = mapped.width() * mapped.height()
    if (!expectedArea.isFinite() || expectedArea <= 0f ||
        !mapped.intersect(RectF(fallback)) ||
        mapped.width() * mapped.height() < expectedArea * 0.98f) return fallback

    val crop = AndroidRect(
        mapped.left.roundToInt(), mapped.top.roundToInt(),
        mapped.right.roundToInt(), mapped.bottom.roundToInt()
    )
    if (crop.isEmpty) return fallback
    android.util.Log.d("LocketCamera", "still viewport crop: $fallback -> $crop")
    return crop
}

private fun imageProxyToBitmap(
    image: ImageProxy, mirror: Boolean, bytes: ByteArray, rect: AndroidRect
): Bitmap {
    val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: error("Không giải mã được ảnh JPEG")

    // The effective crop is expressed in the unrotated buffer coordinates.
    val scaleX = source.width.toFloat() / image.width
    val scaleY = source.height.toFloat() / image.height
    val left = (rect.left * scaleX).toInt().coerceIn(0, source.width - 1)
    val top = (rect.top * scaleY).toInt().coerceIn(0, source.height - 1)
    val right = (rect.right * scaleX).toInt().coerceIn(left + 1, source.width)
    val bottom = (rect.bottom * scaleY).toInt().coerceIn(top + 1, source.height)
    // Center-crop in sensor coordinates first (square is rotation invariant).
    // Combine rotation and optional horizontal mirror in one bitmap operation.
    val side = minOf(right - left, bottom - top)
    val x = left + (right - left - side) / 2
    val y = top + (bottom - top - side) / 2
    val transform = Matrix().apply {
        postRotate(image.imageInfo.rotationDegrees.toFloat())
        if (mirror) postScale(-1f, 1f)
    }
    return try {
        Bitmap.createBitmap(source, x, y, side, side, transform, true).also {
            if (it !== source) source.recycle()
        }
    } catch (e: Exception) {
        source.recycle()
        throw e
    }
}


private fun cameraPhotoResolutionSelector(highQuality: Boolean): ResolutionSelector =
    ResolutionSelector.Builder()
        .setResolutionStrategy(
            if (highQuality) {
                // Prefer a typical 12 MP 4:3 sensor output (about 3072 px square).
                // Prefer a nearby smaller size rather than a very large sensor mode.
                ResolutionStrategy(AndroidSize(4096, 3072), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
            } else {
                ResolutionStrategy(AndroidSize(960, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
            }
        )
        .build()

// CameraX may return an empty transparent bitmap when the surface copy fails.
// Opaque black is a valid camera frame, e.g. in a dark room.
private fun hasPreviewPixels(bitmap: Bitmap): Boolean =
    bitmap.width > 0 && bitmap.height > 0 &&
        (bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) ushr 24 != 0 ||
            bitmap.getPixel(bitmap.width / 4, bitmap.height / 4) ushr 24 != 0 ||
            bitmap.getPixel(bitmap.width * 3 / 4, bitmap.height * 3 / 4) ushr 24 != 0)

// Main-thread-only release handles, retained across CameraScreen instances.
// Never retain a CameraDevice, View, Activity or media in this gate.
private object CameraReleaseGate {
    var native: CompletableDeferred<Boolean>? = null
    var cameraX: CompletableDeferred<Boolean>? = null
}

private class CameraSessionConfigurationException(cause: IllegalArgumentException) : Exception(cause.message, cause)

/** Observe hardware closure on the main thread; unbind alone is not proof. */
private fun awaitCameraXRelease(info: CameraInfo?, unbind: () -> Unit): CompletableDeferred<Boolean> {
    val released = CompletableDeferred<Boolean>()
    val state = info?.cameraState
    if (state == null) {
        unbind()
        released.complete(false)
        return released
    }
    val handler = android.os.Handler(android.os.Looper.getMainLooper())
    lateinit var observer: androidx.lifecycle.Observer<androidx.camera.core.CameraState>
    val timeout = Runnable {
        state.removeObserver(observer)
        released.complete(false)
    }
    observer = androidx.lifecycle.Observer { value ->
        if (value.type == androidx.camera.core.CameraState.Type.CLOSED) {
            state.removeObserver(observer)
            handler.removeCallbacks(timeout)
            released.complete(true)
        }
    }
    unbind()
    handler.postDelayed(timeout, 8_000L)
    state.observeForever(observer)
    return released
}

private fun camera2ZoomState(ratio: Float, min: Float, max: Float): ZoomState = object : ZoomState {
    override fun getZoomRatio(): Float = ratio
    override fun getMinZoomRatio(): Float = min
    override fun getMaxZoomRatio(): Float = max
    override fun getLinearZoom(): Float =
        if (max > min) ((ratio - min) / (max - min)).coerceIn(0f, 1f) else 0f
}

/** Decode a Camera2 still JPEG to the same center-square review bitmap the
 * CameraX still path produces, applying rotation and optional mirror once. */
private fun jpegBytesToSquareBitmap(bytes: ByteArray, rotationDegrees: Int, mirror: Boolean): Bitmap {
    val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: error("Không giải mã được ảnh JPEG")
    val side = minOf(source.width, source.height)
    val x = (source.width - side) / 2
    val y = (source.height - side) / 2
    val transform = Matrix().apply {
        postRotate(rotationDegrees.toFloat())
        if (mirror) postScale(-1f, 1f)
    }
    return try {
        Bitmap.createBitmap(source, x, y, side, side, transform, true).also {
            if (it !== source) source.recycle()
        }
    } catch (e: Exception) {
        source.recycle()
        throw e
    }
}


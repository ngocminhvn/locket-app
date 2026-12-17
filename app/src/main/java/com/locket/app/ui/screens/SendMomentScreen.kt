package com.locket.app.ui.screens

import com.locket.app.ui.components.locketPressScale

import com.locket.app.ui.components.rememberLocketSelection
import com.locket.app.ui.components.locketSelectionScale
import com.locket.app.ui.components.locketSelectionBorder
import com.locket.app.ui.components.rememberLocketStateColor
import com.locket.app.ui.theme.*

import android.graphics.BitmapFactory
import android.Manifest
import android.graphics.Bitmap
import android.widget.Toast
import android.graphics.Matrix
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import com.locket.app.ui.components.LocketMicroMotion
import com.locket.app.ui.components.locketCaptionPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import android.net.Uri
import coil3.request.ImageRequest
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.locket.app.ui.components.AvatarAsyncImage
import com.locket.app.ui.components.GroupAvatar
import com.locket.app.model.Friend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import kotlinx.coroutines.flow.first
import java.util.Date
import java.util.Locale

/**
 * The outer camera/review slot owns the square geometry. TextureView fills
 * that slot and respects its rounded clipping; only the decoded image is
 * center-cropped. The local MP4 stays unchanged for saving and uploading.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun ReviewVideoFrame(file: File, thumbnail: Bitmap, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var foreground by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Box(modifier.clip(RoundedCornerShape(0.dp))) {
        // Hold the real, cropped thumbnail until the first correctly sized
        // frame is ready, including after a background/foreground transition.
        Image(
            remember(thumbnail) { BitmapPainter(thumbnail.asImageBitmap()) },
            contentDescription = null,
            modifier = Modifier.matchParentSize(),
            contentScale = ContentScale.Crop
        )
        if (foreground) key(file.absolutePath) {
            val player = remember { ExoPlayer.Builder(context.applicationContext).build() }
            var rendered by remember { mutableStateOf(false) }
            var videoSize by remember { mutableStateOf(VideoSize.UNKNOWN) }
            var frameSize by remember { mutableStateOf(IntSize.Zero) }
            DisposableEffect(player) {
                val listener = object : Player.Listener {
                    override fun onVideoSizeChanged(size: VideoSize) { videoSize = size }
                    override fun onRenderedFirstFrame() { rendered = true }
                    override fun onPlayerError(error: PlaybackException) {
                        rendered = false
                        com.locket.app.ui.components.reportFailure("Không phát được video")
                    }
                }
                player.addListener(listener)
                player.repeatMode = Player.REPEAT_MODE_ONE
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                player.playWhenReady = true
                player.prepare()
                onDispose {
                    player.removeListener(listener)
                    player.release()
                }
            }
            AndroidView(
                modifier = Modifier.matchParentSize().onSizeChanged { frameSize = it },
                factory = { ctx ->
                    TextureView(ctx).apply {
                        alpha = 0f
                        player.setVideoTextureView(this)
                    }
                },
                update = { view ->
                    val width = frameSize.width.toFloat()
                    val height = frameSize.height.toFloat()
                    // Media3 reports display-oriented dimensions (including
                    // rotation) and pixel aspect ratio, not just encoded size.
                    val vw = videoSize.width * videoSize.pixelWidthHeightRatio
                    val vh = videoSize.height.toFloat()
                    val valid = width > 0f && height > 0f && vw > 0f && vh > 0f
                    if (valid) {
                        val ratio = (vw / vh) / (width / height)
                        view.setTransform(Matrix().apply {
                            setScale(maxOf(1f, ratio), maxOf(1f, 1f / ratio), width / 2f, height / 2f)
                        })
                    }
                    view.alpha = if (rendered && valid) 1f else 0f
                }
            )
        }
    }
}

internal data class MomentRecipientGroup(
    val id: String, val name: String, val imageUrl: String?, val memberUids: List<String>,
    val memberProfiles: Map<String, Friend> = emptyMap()
)

internal class MomentReviewSlots(
    val editingCaption: Boolean,
    val header: @Composable () -> Unit,
    val frame: @Composable () -> Unit,
    val indicators: @Composable () -> Unit,
    val controls: @Composable () -> Unit,
    val recipients: @Composable () -> Unit,
    val editorActions: @Composable () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun rememberMomentReviewSlots(
    bitmap: Bitmap,
    previewBitmap: Bitmap? = bitmap,
    previewFailed: Boolean = false,
    galleryCropState: GalleryReviewCropState? = null,
    cropReady: Boolean = true,
    onRetryPreview: () -> Unit = {},
    originalJpeg: ByteArray? = null,
    exportBitmap: Bitmap = bitmap,
    onEditPhoto: (() -> Unit)? = null,
    showPhotoInfo: Boolean = false,
    captureDetails: String? = null,
    preparedThumbnail: Deferred<ByteArray>? = null,
    photoEncodingStats: java.util.concurrent.atomic.AtomicReference<com.locket.app.ui.PhotoEncodingStats?>? = null,
    captureToPreviewMs: Long? = null,
    uploadColorSpace: String? = null,
    videoFile: File?,
    videoPreparing: Boolean = false,
    friends: List<Friend>,
    groups: List<MomentRecipientGroup>,
    recipientsReady: Boolean,
    selfUid: String,
    selfAvatarUrl: String,
    selfAvatarName: String,
    replyToFriend: Friend?,
    streak: Int,
    isPosting: Boolean,
    streakRecovery: Boolean = false,
    onCancel: () -> Unit,
    onSend: (String, List<String>, String, Boolean, String, String?) -> Unit
): MomentReviewSlots {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recipientFriends = remember(friends, replyToFriend, selfUid) {
        (listOfNotNull(replyToFriend) + friends).filter { it.uid.isNotBlank() && it.uid != selfUid }.distinctBy { it.uid }
    }
    var sendAll by remember(bitmap, selfUid, streakRecovery) { mutableStateOf(!streakRecovery && replyToFriend == null) }
    var selfOnly by remember(bitmap, selfUid, streakRecovery) { mutableStateOf(streakRecovery) }
    var selectedGroupId by remember(bitmap, selfUid) { mutableStateOf<String?>(null) }
    var selected by remember(bitmap, selfUid) { mutableStateOf(listOfNotNull(replyToFriend?.uid).filter { it != selfUid }.toSet()) }
    var text by remember(bitmap) { mutableStateOf("") }
    var location by remember(bitmap) { mutableStateOf("") }
    var fetchingCaption by remember(bitmap) { mutableStateOf<CaptionKind?>(null) }
    var permissionTarget by remember(bitmap) { mutableStateOf<CaptionKind?>(null) }
    var rating by remember(bitmap) { mutableFloatStateOf(0f) }
    var reviewComment by remember(bitmap) { mutableStateOf("") }
    var reviewCommentOpen by remember(bitmap) { mutableStateOf(false) }
    var pollQuestion by remember(bitmap) { mutableStateOf("") }
    var pollLeft by remember(bitmap) { mutableStateOf("👍") }
    var pollRight by remember(bitmap) { mutableStateOf("👎") }
    var pollEditor by remember(bitmap) { mutableStateOf(false) }
    var zodiacOpen by remember(bitmap) { mutableStateOf(false) }
    var music by remember(bitmap) { mutableStateOf<CaptionMusic?>(null) }
    var musicPicker by remember(bitmap) { mutableStateOf(false) }
    var locationPicker by remember(bitmap) { mutableStateOf(false) }
    var locationPickerFix by remember(bitmap) { mutableStateOf<android.location.Location?>(null) }
    var locationFix by remember(bitmap) { mutableStateOf<android.location.Location?>(null) }
    var weatherData by remember(bitmap, selfUid) { mutableStateOf<CaptionWeather?>(null) }
    val weatherOverlay = remember(weatherData) { weatherData?.overlay() }
    var sheet by remember { mutableStateOf(false) }
    var customOpen by remember { mutableStateOf(false) }
    var pickedPreset by remember(bitmap, selfUid) { mutableStateOf<DecorativePreset?>(null) }
    var pickedCustom by remember(bitmap, selfUid) { mutableStateOf<CustomCaption?>(null) }
    var editingText by remember(bitmap) { mutableStateOf(false) }
    var keyboardWasVisible by remember(bitmap) { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val captionIme = WindowInsets.ime
    val captionDensity = LocalDensity.current
    val imeVisible by remember(captionIme, captionDensity) {
        derivedStateOf { captionIme.getBottom(captionDensity) > 0 }
    }

    val reviewActionsEnabled = !editingText && !imeVisible

    fun finishTextEditing() {
        editingText = false
        keyboardWasVisible = false
        focusManager.clearFocus()
        keyboard?.hide()
    }

    LaunchedEffect(editingText, imeVisible) {
        if (editingText) {
            if (imeVisible) keyboardWasVisible = true
            else if (keyboardWasVisible) finishTextEditing()
        }
    }
    var saving by remember { mutableStateOf(false) }
    var infoOpen by remember(bitmap) { mutableStateOf(false) }
    var cropMode by remember(galleryCropState) { mutableStateOf(galleryCropState != null) }
    val photoZoom = rememberPhotoZoom(bitmap, galleryCropState == null && videoFile == null && !videoPreparing && !editingText && !isPosting)
    val zoomActive = photoZoom.active
    // Decode the exact payload at full resolution only when the user zooms in.
    // Drop the extra bitmap on zoom-out; never recycle a bitmap still used by a painter.
    var detailedPreview by remember(preparedThumbnail, previewBitmap) { mutableStateOf<Bitmap?>(null) }
    val needsDetail = videoFile == null && !videoPreparing && previewBitmap != null && zoomActive
    LaunchedEffect(needsDetail, preparedThumbnail, previewBitmap) {
        if (!needsDetail) {
            detailedPreview = null
            return@LaunchedEffect
        }
        val thumbnail = preparedThumbnail ?: return@LaunchedEffect
        val displayed = previewBitmap ?: return@LaunchedEffect
        try {
            val bytes = thumbnail.await()
            detailedPreview = withContext(Dispatchers.Default) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth > displayed.width || bounds.outHeight > displayed.height)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("LocketCamera", "Full-resolution preview unavailable", e)
        }
    }
    val captureDate = remember(bitmap) { Date() }
    val time = remember(captureDate) { SimpleDateFormat("HH:mm", Locale.getDefault()).format(captureDate) }
    val hour = remember(captureDate) { java.util.Calendar.getInstance().apply { this.time = captureDate }.let { it.get(java.util.Calendar.HOUR_OF_DAY) + it.get(java.util.Calendar.MINUTE) / 60f } }
    val hasSelection = pickedPreset != null || pickedCustom != null
    val isPalettePhoto = videoFile == null && !videoPreparing
    val paletteSource = previewBitmap.takeIf { isPalettePhoto && cropReady }
    var paletteColors by remember(paletteSource) { mutableStateOf<List<String>?>(null) }
    var paletteRetry by remember(paletteSource) { mutableIntStateOf(0) }
    val general = remember(streak, hour, isPalettePhoto) {
        buildList {
            addAll(listOf(CaptionKind.TEXT, CaptionKind.REVIEW, CaptionKind.LOCATION, CaptionKind.WEATHER, CaptionKind.TIME, CaptionKind.MUSIC))
            if (isPalettePhoto) add(CaptionKind.COLOR_PALETTE)
            add(CaptionKind.POLL)
            if (streak > 0) add(CaptionKind.STREAK)
            add(CaptionKind.PARTY)
            if (hour >= 5f && hour < 10f) add(CaptionKind.MORNING)
            if (hour >= 19.5f) add(CaptionKind.NIGHT)
            addAll(listOf(CaptionKind.OOTD, CaptionKind.MISS))
        }
    }
    val pages = remember(general, hasSelection) {
        if (hasSelection) general + CaptionKind.LIBRARY_SELECTION else general
    }
    val pager = rememberPagerState(pageCount = { pages.size })
    val kind = pages[pager.currentPage.coerceIn(pages.indices)]
    LaunchedEffect(kind, paletteSource, paletteRetry) {
        val source = paletteSource ?: return@LaunchedEffect
        if (kind != CaptionKind.COLOR_PALETTE || paletteColors != null) return@LaunchedEffect
        paletteColors = withContext(Dispatchers.Default) { extractCaptionColors(source) }
    }

    fun value(k: CaptionKind): String = when (k) {
        CaptionKind.TEXT -> text.trim()
        CaptionKind.REVIEW -> if (rating == 0f) "" else "★${formatReviewRating(rating)}" +
            reviewComment.trim().takeIf { it.isNotEmpty() }?.let { " - $it" }.orEmpty()
        CaptionKind.LOCATION -> location.trim().let { if (it.isBlank()) "" else "📍 $it" }
        CaptionKind.WEATHER -> weatherData?.label.orEmpty()
        CaptionKind.TIME -> time
        CaptionKind.MUSIC -> music?.label.orEmpty()
        CaptionKind.COLOR_PALETTE -> paletteColors?.getOrNull(2).orEmpty()
        CaptionKind.POLL -> pollQuestion.ifBlank { "$pollLeft $pollRight" }
        CaptionKind.STREAK -> if (streak > 0) "🔥 $streak" else ""
        CaptionKind.PARTY -> "🪩 Party Time!"
        CaptionKind.OOTD -> "🕶 OOTD"
        CaptionKind.MISS -> "🥰 Miss you"
        CaptionKind.MORNING -> "☀️ Good morning"
        CaptionKind.NIGHT -> "🌙 Goodnight"
        CaptionKind.LIBRARY_SELECTION -> pickedPreset?.label ?: pickedCustom?.text.orEmpty()
    }

    fun buildOverlay(k: CaptionKind): com.google.gson.JsonObject? {
        val label = value(k)
        if (label.isBlank()) return null
        fun preset(id: String, text: String, emoji: String, colors: List<String>, color: String) =
            com.locket.app.model.CaptionOverlays.make("static_content", text, id, colors = colors,
                textColor = color, blur = null, icon = com.locket.app.model.CaptionOverlays.icon("emoji", emoji))
        val o = com.locket.app.model.CaptionOverlays
        return when (k) {
            CaptionKind.TEXT -> o.make("standard", text.trim(), blur = "ultra_thin", maxLines = 4)
            CaptionKind.REVIEW -> o.make("review", label,
                maxLines = if (reviewComment.isBlank()) 1 else 2,
                payload = com.google.gson.JsonObject().apply {
                    addProperty("rating", rating)
                    addProperty("comment", reviewComment.trim())
                })
            CaptionKind.LOCATION -> locationFix?.let { fix ->
                o.make("location", location, payload = com.google.gson.JsonObject().apply {
                    addProperty("location_name", location)
                    add("location_coords", com.google.gson.JsonArray().apply { add(fix.latitude); add(fix.longitude) })
                })
            }
            CaptionKind.WEATHER -> weatherOverlay
            CaptionKind.MUSIC -> music?.overlay()
            CaptionKind.POLL -> o.makePoll(pollQuestion, pollLeft, pollRight)
            CaptionKind.COLOR_PALETTE -> paletteColors?.takeIf { it.size == 5 }?.let { colors ->
                o.make("color_palette", colors[2], id = "caption:color_palette", maxLines = 1,
                    payload = com.google.gson.JsonObject().apply {
                        add("colors", com.google.gson.JsonArray().apply { colors.forEach { add(it) } })
                    })
            }
            CaptionKind.TIME -> o.make("time", time, icon = o.icon("sf_symbol", "clock.fill", "#FFFFFFCC"),
                payload = com.google.gson.JsonObject().apply { addProperty("date", captureDate.time / 1000) })
            CaptionKind.STREAK -> o.make("streak", streak.toString(), colors = listOf(LOCKET_STREAK_HEX, LOCKET_STREAK_HEX),
                textColor = "#1C1B1FFF", blur = null, icon = o.icon("sf_symbol", "flame.fill", "#1C1B1FFF"))
            CaptionKind.PARTY -> preset("caption:party_time", "Party Time!", "🪩", listOf("#5EFFF5", "#FCFF57"), "#000000E6")
            CaptionKind.OOTD -> preset("caption:ootd", "OOTD", "🕶", listOf("#FFFFFF", "#DBDBDB"), "#101010E6")
            CaptionKind.MISS -> preset("caption:miss_you", "Miss you", "🥰", listOf("#EC0C00", "#FF493F"), "#FFFFFFDB")
            CaptionKind.MORNING -> preset("caption:good_morning", "Good morning", "☀️", listOf("#EF7402", "#EABF0F"), "#FFFFFFE5")
            CaptionKind.NIGHT -> preset("caption:goodnight", "Goodnight", "🌙", listOf("#370C6F", "#575CD4"), "#FFFFFFE6")
            CaptionKind.LIBRARY_SELECTION -> pickedPreset?.overlay() ?: pickedCustom?.overlay()
        }
    }

    val snapshotTEXT = remember(text) { CaptionSnapshot(buildOverlay(CaptionKind.TEXT)) }
    val snapshotREVIEW = remember(rating, reviewComment) { CaptionSnapshot(buildOverlay(CaptionKind.REVIEW)) }
    val snapshotLOCATION = remember(location, locationFix) { CaptionSnapshot(buildOverlay(CaptionKind.LOCATION)) }
    val snapshotWEATHER = remember(weatherOverlay) { CaptionSnapshot(buildOverlay(CaptionKind.WEATHER)) }
    val snapshotMUSIC = remember(music) { CaptionSnapshot(buildOverlay(CaptionKind.MUSIC)) }
    val snapshotTIME = remember(time, captureDate) { CaptionSnapshot(buildOverlay(CaptionKind.TIME)) }
    val snapshotCOLOR_PALETTE = remember(paletteColors) { CaptionSnapshot(buildOverlay(CaptionKind.COLOR_PALETTE)) }
    val snapshotPOLL = remember(pollQuestion, pollLeft, pollRight) { CaptionSnapshot(buildOverlay(CaptionKind.POLL)) }
    val snapshotSTREAK = remember(streak) { CaptionSnapshot(buildOverlay(CaptionKind.STREAK)) }
    val snapshotLIBRARY_SELECTION = remember(pickedPreset, pickedCustom) { CaptionSnapshot(buildOverlay(CaptionKind.LIBRARY_SELECTION)) }
    val decorativeSnapshots = remember {
        listOf(CaptionKind.PARTY, CaptionKind.OOTD, CaptionKind.MISS, CaptionKind.MORNING, CaptionKind.NIGHT)
            .associateWith { CaptionSnapshot(buildOverlay(it)) }
    }
    fun snapshot(k: CaptionKind): CaptionSnapshot = when (k) {
        CaptionKind.TEXT -> snapshotTEXT
        CaptionKind.REVIEW -> snapshotREVIEW
        CaptionKind.LOCATION -> snapshotLOCATION
        CaptionKind.WEATHER -> snapshotWEATHER
        CaptionKind.MUSIC -> snapshotMUSIC
        CaptionKind.TIME -> snapshotTIME
        CaptionKind.COLOR_PALETTE -> snapshotCOLOR_PALETTE
        CaptionKind.POLL -> snapshotPOLL
        CaptionKind.STREAK -> snapshotSTREAK
        CaptionKind.LIBRARY_SELECTION -> snapshotLIBRARY_SELECTION
        else -> decorativeSnapshots.getValue(k)
    }

    fun showSelectedCaption() {
        finishTextEditing()
        scope.launch {
            val selectionPage = general.size
            snapshotFlow { pager.pageCount }.first { it > selectionPage }
            pager.scrollToPage(selectionPage)
        }
    }

    fun refreshCaption(k: CaptionKind) {
        if (fetchingCaption != null) return
        fetchingCaption = k
        if (k == CaptionKind.WEATHER) weatherData = null
        scope.launch {
            try {
                val fix = CaptionLocationData.currentLocation(context)
                when (k) {
                    CaptionKind.LOCATION -> {
                        location = CaptionLocationData.placeName(context, fix)
                        locationFix = fix
                    }
                    CaptionKind.WEATHER -> {
                        weatherData = CaptionLocationData.weather(fix, selfUid)
                    }
                    else -> Unit
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                com.locket.app.ui.components.reportFailure(e.message ?: "Không lấy được dữ liệu. Hãy bấm lại.")
            } finally {
                fetchingCaption = null
            }
        }
    }

    fun openLocationPicker() {
        if (fetchingCaption != null) return
        fetchingCaption = CaptionKind.LOCATION
        scope.launch {
            try {
                locationPickerFix = CaptionLocationData.currentLocation(context)
                locationPicker = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                com.locket.app.ui.components.reportFailure(e.message ?: "Không lấy được vị trí. Hãy bấm lại.")
            } finally {
                fetchingCaption = null
            }
        }
    }

    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val target = permissionTarget
        permissionTarget = null
        if (target != null) {
            if (CaptionLocationData.hasPermission(context)) {
                if (target == CaptionKind.LOCATION) openLocationPicker() else refreshCaption(target)
            }
            else com.locket.app.ui.components.reportFailure(
                "Cấp quyền vị trí để thêm địa danh hoặc thời tiết vào khoảnh khắc.",
                title = "Chưa cấp quyền vị trí",
                retryLabel = "Mở Cài đặt"
            ) { context.openAppPermissionSettings() }
        }
    }

    fun requestCaption(k: CaptionKind) {
        if (fetchingCaption != null || permissionTarget != null) return
        if (CaptionLocationData.hasPermission(context)) {
            if (k == CaptionKind.LOCATION) openLocationPicker() else refreshCaption(k)
        }
        else {
            if (k == CaptionKind.WEATHER) weatherData = null
            permissionTarget = k
            locationPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        }
    }

    // Swiping to the weather page is an explicit selection too. Do not fetch for
    // precomposed neighbor pages or automatically prompt for location permission.
    LaunchedEffect(pager.settledPage, selfUid) {
        if (pages.getOrNull(pager.settledPage) == CaptionKind.WEATHER &&
            weatherData == null && CaptionLocationData.hasPermission(context)) {
            requestCaption(CaptionKind.WEATHER)
        }
    }

    fun choose(k: CaptionKind) {
        sheet = false
        if (k == CaptionKind.TEXT) {
            scope.launch {
                pager.scrollToPage(general.indexOf(k))
                editingText = true
            }
            return
        }
        if (k in general) scope.launch { pager.scrollToPage(general.indexOf(k)) }
        when (k) {
            CaptionKind.TEXT -> Unit
            CaptionKind.LOCATION, CaptionKind.WEATHER -> requestCaption(k)
            CaptionKind.MUSIC -> musicPicker = true
            CaptionKind.POLL -> pollEditor = true
            else -> Unit
        }
    }

    // Export the capture source, never the preview JPEG or upload thumbnail.
    // PreviewView produces a bitmap, so PNG is the lossless source export.
    val saveMime = if (videoFile != null || videoPreparing) "video/mp4" else if (originalJpeg != null) "image/jpeg" else "image/png"
    val saveExtension = if (videoFile != null || videoPreparing) "mp4" else if (originalJpeg != null) "jpg" else "png"
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(saveMime)
    ) { uri ->
        if (uri != null) {
            saving = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            if (videoFile != null) videoFile.inputStream().use { it.copyTo(out) }
                            else if (originalJpeg != null) out.write(originalJpeg)
                            else check(exportBitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                        } ?: error("Không mở được tệp")
                    }
                    Toast.makeText(context, "Đã lưu", Toast.LENGTH_SHORT).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    com.locket.app.ui.components.reportFailure("Lỗi lưu: ${e.message}")
                } finally { saving = false }
            }
        }
    }

    BackHandler(enabled = true) {
        when {
            zoomActive -> photoZoom.release()
            pollEditor -> pollEditor = false
            reviewCommentOpen -> reviewCommentOpen = false
            zodiacOpen -> zodiacOpen = false
            locationPicker -> locationPicker = false
            musicPicker -> musicPicker = false
            infoOpen -> infoOpen = false
            editingText -> finishTextEditing()
            sheet -> sheet = false
            !isPosting && !saving -> onCancel()
        }
    }

    val paletteReady = kind != CaptionKind.COLOR_PALETTE || (paletteColors?.size ?: 0) == 5
    val selectedCaption = snapshot(kind)
    val captionReady = (kind == CaptionKind.TEXT || selectedCaption.overlay != null) &&
        fetchingCaption != kind && permissionTarget != kind
    val audienceReady = selfUid.isNotBlank() && when {
        streakRecovery || selfOnly || sendAll -> true
        selectedGroupId != null -> groups.any { it.id == selectedGroupId }
        else -> selected.isNotEmpty() && selected.all { uid -> recipientFriends.any { it.uid == uid } }
    }
    val canConfirm = captionReady && paletteReady && recipientsReady && audienceReady &&
        !previewFailed && !isPosting && !saving && !pager.isScrollInProgress &&
        galleryCropState?.adjusting != true && !editingText && !imeVisible &&
        !sheet && !customOpen && !zodiacOpen && !musicPicker && !locationPicker &&
        !pollEditor && !reviewCommentOpen && permissionTarget == null
    val canSend = canConfirm && !videoPreparing && cropReady && (videoFile != null || previewBitmap != null)
    val preparingMedia = (videoPreparing || (videoFile == null && previewBitmap == null)) && !previewFailed
    // Freeze the reviewed content and audience at the tap, not at media completion.
    val reviewedSend = ReviewedMomentSend(
        kind = kind,
        caption = if (kind == CaptionKind.TEXT) text.trim() else "",
        recipients = if (streakRecovery || selfOnly || selectedGroupId != null || sendAll) emptyList() else selected.sorted(),
        overlaysJson = selectedCaption.wireJson,
        selfOnly = selfOnly,
        owner = selfUid,
        groupId = if (streakRecovery) null else selectedGroupId,
        sendAll = sendAll,
        streakRecovery = streakRecovery,
        crop = galleryCropState?.crop
    )
    var pendingSend by remember(bitmap, selfUid, streakRecovery) { mutableStateOf<ReviewedMomentSend?>(null) }
    fun performSend(reviewed: ReviewedMomentSend) {
        if (!canSend || reviewed != reviewedSend) return
        onSend(reviewed.caption, reviewed.recipients, reviewed.overlaysJson,
            reviewed.selfOnly, reviewed.owner, reviewed.groupId)
    }
    LaunchedEffect(pendingSend, reviewedSend, canConfirm, canSend) {
        val pending = pendingSend ?: return@LaunchedEffect
        if (pending != reviewedSend || !canConfirm) {
            pendingSend = null
        } else if (canSend) {
            pendingSend = null
            performSend(pending)
        }
    }

    // Review owns content and interactions; CameraScreen owns geometry.
    val slots = MomentReviewSlots(
        editingCaption = editingText,
        editorActions = {
            Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("${text.length}/200", color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp)
                TextButton(onClick = { finishTextEditing() }, enabled = editingText) {
                    Text("Xong", color = LocketYellow, fontWeight = FontWeight.Bold)
                }
            }
        },
        header = {
            Box(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 18.dp)) {
                Text(if (streakRecovery) "Khôi phục chuỗi" else "Gửi đến...", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold,
                    autoSize = compactLabelSize(23.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 48.dp))
                IconButton(
                    onClick = { saveLauncher.launch("Locket_${System.currentTimeMillis()}.$saveExtension") },
                    enabled = !videoPreparing && !editingText && !imeVisible && !isPosting && !saving && cropReady,
                    modifier = Modifier.align(Alignment.CenterEnd)
                ) {
                    ReviewActionIcon(ReviewIcon.DOWNLOAD, "Lưu ảnh hoặc video", Color(0xFFE6E6E6), Modifier.size(32.dp))
                }
        }
        },
        frame = {
            val gestureModifier = if (galleryCropState != null) galleryCropState.gestures(cropMode && !editingText && !isPosting && !saving)
                else photoZoom.gestureModifier(videoFile == null && !videoPreparing && !editingText && !isPosting, maxScale = 5f)
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(0.dp)).background(Color.Black).then(gestureModifier)) {
                if (videoFile != null) {
                    ReviewVideoFrame(videoFile, previewBitmap ?: bitmap, Modifier.matchParentSize())
                } else if (videoPreparing) {
                    Image(remember(bitmap) { BitmapPainter(bitmap.asImageBitmap()) }, null,
                        Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else if (galleryCropState != null) {
                    GalleryReviewCropFrame(galleryCropState, previewBitmap.takeIf { cropReady }, Modifier.fillMaxSize())
                } else {
                    // Never leave an empty viewfinder while encoding/decoding.
                    // The exact upload preview still replaces the source when ready.
                    val displayed = detailedPreview ?: previewBitmap ?: exportBitmap
                    val painter = remember(displayed) { BitmapPainter(displayed.asImageBitmap()) }
                    Image(painter, "Ảnh chuẩn bị gửi", Modifier.fillMaxSize().then(photoZoom.imageModifier()), contentScale = ContentScale.Crop)
                }

                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxSize(),
                    userScrollEnabled = !editingText && !isPosting && !zoomActive && !cropMode
                ) { page ->
                    val item = pages[page]
                    Box(Modifier.fillMaxSize().then(
                        if (editingText && item == CaptionKind.TEXT) Modifier.clickable(
                            interactionSource = null, indication = null, onClick = { finishTextEditing() }
                        ) else Modifier
                    ), contentAlignment = Alignment.BottomCenter) {
                        val label = if (fetchingCaption == item) "Đang cập nhật…" else value(item).ifBlank {
                            when (item) {
                                CaptionKind.LOCATION -> "Lấy vị trí"
                                CaptionKind.WEATHER -> "Lấy thời tiết"
                                CaptionKind.REVIEW -> "Chọn đánh giá"
                                CaptionKind.MUSIC -> "Chọn bài hát"
                                CaptionKind.COLOR_PALETTE -> if (paletteColors == null) "Đang lấy màu…" else "Không đủ màu · Thử lại"
                                else -> "Thêm một tin nhắn"
                            }
                        }
                        if (item == CaptionKind.POLL) {
                            PollCaptionContent(pollQuestion, pollLeft to pollRight, null,
                                Modifier.padding(start = 20.dp, end = 20.dp, bottom = 36.dp)
                                    .clickable(enabled = !isPosting, indication = null, interactionSource = null) { pollEditor = true })
                        } else if (item == CaptionKind.REVIEW) {
                            ReviewCaptionEditor(
                                rating = rating,
                                comment = reviewComment,
                                enabled = reviewActionsEnabled && !isPosting && !zoomActive,
                                onRatingChange = { rating = it },
                                onWriteComment = { reviewCommentOpen = true },
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                            )
                        } else if (item == CaptionKind.TEXT && editingText) {
                            InlineCaptionEditor(
                                text = text,
                                onTextChange = { text = it.take(200) },
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                            )
                        } else {
                            val data = snapshot(item).preview
                            val tap: () -> Unit = {
                                when (item) {
                                    CaptionKind.TEXT, CaptionKind.LOCATION, CaptionKind.WEATHER, CaptionKind.MUSIC -> choose(item)
                                    CaptionKind.COLOR_PALETTE -> {
                                        if (paletteColors?.size?.let { it < 5 } == true) { paletteColors = null; paletteRetry++ }
                                        else sheet = true
                                    }
                                    CaptionKind.LIBRARY_SELECTION -> customOpen = true
                                    else -> sheet = true
                                }
                            }
                            val press = remember { MutableInteractionSource() }
                            val preserveMusicStyle = item == CaptionKind.MUSIC
                            val captionPosition = if (preserveMusicStyle || item == CaptionKind.COLOR_PALETTE)
                                Modifier.padding(start = 20.dp, end = 20.dp, bottom = 36.dp)
                            else Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                            MomentOverlayPill(data, label, captionPosition
                                .locketCaptionPress(press)
                                .clickable(interactionSource = press, indication = null,
                                    enabled = !isPosting, onClick = tap), preserveMusicStyle = preserveMusicStyle)
                        }
                    }
                }
                if (onEditPhoto != null && !editingText) {
                    CreativeToolsButton(active = false, enabled = !isPosting && !saving,
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 14.dp, end = 14.dp),
                        onClick = onEditPhoto)
                }
                if (galleryCropState != null && !editingText && !isPosting) {
                    IconButton(onClick = { cropMode = !cropMode }, modifier = Modifier.align(Alignment.TopStart).padding(10.dp).size(40.dp)) {
                        Icon(Icons.Default.Crop, if (cropMode) "Chọn chú thích bằng vuốt" else "Chọn vùng ảnh", tint = if (cropMode) LocketYellow else Color.White,
                            modifier = Modifier.size(24.dp).clip(CircleShape).background(Color(0x99000000)))
                    }
                }
                // Keep the captured image sharp and unobstructed while encoding.
                // The same painter slot swaps to the decoded upload bytes when ready.
                if (videoFile == null && !videoPreparing && previewFailed) {
                    Column(Modifier.align(Alignment.Center).background(Color.Black, RoundedCornerShape(16.dp)).padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Không xử lý được ảnh", color = Color.White)
                        TextButton(onClick = onRetryPreview, enabled = !isPosting) { Text("Thử lại") }
                    }
                }
                if (videoFile == null && !videoPreparing && showPhotoInfo) {
                    IconButton(onClick = { infoOpen = true }, enabled = reviewActionsEnabled,
                        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).size(40.dp)) {
                        Icon(Icons.Default.ErrorOutline, "Thông tin ảnh", tint = Color.White,
                            modifier = Modifier.size(24.dp).clip(CircleShape).background(Color(0x99000000)))
                    }
                }
        }
        },
        indicators = {
            val progress = pager.currentPage + pager.currentPageOffsetFraction
            val center = progress.coerceIn(minOf(2f, (pages.size - 1) / 2f), maxOf(pages.size - 3f, (pages.size - 1) / 2f))
            Box(Modifier.width((minOf(5, pages.size) * 19).dp).height(20.dp).clip(RoundedCornerShape(1.dp)), contentAlignment = Alignment.Center) {
                pages.forEachIndexed { index, _ ->
                    val distance = kotlin.math.abs(index - center)
                    val active = (1f - kotlin.math.abs(progress - index)).coerceIn(0f, 1f)
                    val visible = (3f - distance).coerceIn(0f, 1f)
                    Box(Modifier.offset(x = ((index - center) * 19f).dp)
                        .size((6f + 2f * active).dp).clip(CircleShape)
                        .background(Color.White.copy(alpha = (0.30f + 0.70f * active) * visible))
                        .clickable(enabled = reviewActionsEnabled && !isPosting && visible > 0f) { scope.launch { pager.animateScrollToPage(index) } })
                }
            }

        },
        controls = {
            Row(Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCancel, enabled = !editingText && !imeVisible && !isPosting && !saving, modifier = Modifier.size(56.dp)) {
                    ReviewActionIcon(ReviewIcon.CLOSE, "Hủy", Color.White, Modifier.size(34.dp))
                }
                MomentSendButton(
                    enabled = pendingSend == null && (canSend || (preparingMedia && canConfirm)),
                    normalAppearance = canSend || (preparingMedia && canConfirm) || isPosting,
                    posting = isPosting || pendingSend != null,
                    description = if (streakRecovery) "Gửi và khôi phục chuỗi" else "Gửi",
                    onClick = {
                        if (pendingSend == null && canConfirm) {
                            if (preparingMedia) pendingSend = reviewedSend else performSend(reviewedSend)
                        }
                    }
                )
                IconButton(onClick = { sheet = true }, enabled = !editingText && !imeVisible && !isPosting, modifier = Modifier.size(56.dp)) {
                    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                        ReviewActionIcon(ReviewIcon.CAPTION, "Chú thích", Color(0xFFE6E6E6), Modifier.fillMaxSize())
                        Text("Aa", color = Color(0xFFE6E6E6), fontSize = 16.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.offset(x = (-2).dp, y = 2.dp))
                    }
                }
        }
        },
        recipients = {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val itemWidth = maxWidth * 0.208f
                // Keep the recipient row visible while its data synchronizes.
                LazyRow(
                    modifier = if (streakRecovery) Modifier.fillMaxWidth()
                        else Modifier.fillMaxWidth().padding(start = maxWidth * 0.118f, end = maxWidth * 0.05f),
                    horizontalArrangement = if (streakRecovery) Arrangement.Center else Arrangement.Start,
                    contentPadding = PaddingValues(vertical = 8.dp),
                    userScrollEnabled = reviewActionsEnabled
                ) {
                item(key = "all-recipients") {
                    RecipientAvatar("Tất cả", "", sendAll, true, (reviewActionsEnabled && !isPosting && recipientsReady), itemWidth) {
                        sendAll = true
                        selfOnly = false
                        selectedGroupId = null
                        selected = emptySet()
                    }
                }
                if (selfUid.isNotBlank()) item(key = "self-recipient") {
                    RecipientAvatar("Tôi", selfAvatarUrl, selfOnly, false, (reviewActionsEnabled && !isPosting && recipientsReady), itemWidth, avatarName = selfAvatarName, uid = selfUid) {
                        sendAll = false
                        selfOnly = true
                        selectedGroupId = null
                        selected = emptySet()
                    }
                }
                items(if (streakRecovery) emptyList() else groups, key = { "group:${it.id}" }) { group ->
                    RecipientAvatar(group.name, "", selectedGroupId == group.id, false, (reviewActionsEnabled && !isPosting && recipientsReady), itemWidth,
                        groupContent = {
                            GroupAvatar(group.imageUrl, group.memberUids, group.memberProfiles, selfUid, Modifier.fillMaxSize())
                        }) {
                        val next = if (selectedGroupId == group.id) null else group.id
                        sendAll = false
                        selfOnly = false
                        selected = emptySet()
                        selectedGroupId = next
                    }
                }
                items(if (streakRecovery) emptyList() else recipientFriends, key = { it.uid }) { friend ->
                    RecipientAvatar(friend.displayName.ifBlank { friend.username.ifBlank { friend.uid } },
                        friend.avatarUrl, !sendAll && !selfOnly && friend.uid in selected, false, (reviewActionsEnabled && !isPosting && recipientsReady), itemWidth, uid = friend.uid) {
                        if (sendAll || selfOnly || selectedGroupId != null) {
                            sendAll = false
                            selfOnly = false
                            selectedGroupId = null
                            selected = setOf(friend.uid)
                        } else selected = if (friend.uid in selected) selected - friend.uid else selected + friend.uid
                    }
                }
                }
            }
        }
    )

    if (infoOpen && showPhotoInfo && videoFile == null && !videoPreparing) {
        PhotoInfoDialog(bitmap, preparedThumbnail, captureDetails, photoEncodingStats, captureToPreviewMs, uploadColorSpace) { infoOpen = false }
    }
    if (sheet) {
        CaptionPickerSheet(onDismiss = { sheet = false }, compact = true) { close ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                Text("Chú thích", Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp, bottom = 12.dp),
                    color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text("General", color = Color.White.copy(alpha = 0.45f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 2) {
                        CaptionChip("Aa Văn bản") { close { choose(CaptionKind.TEXT) } }
                        CaptionChip("Review", icon = Icons.Default.Star, iconTint = LocketYellow) { close { choose(CaptionKind.REVIEW) } }
                        CaptionChip("Location", icon = Icons.Default.LocationOn) { close { choose(CaptionKind.LOCATION) } }
                        CaptionChip("Weather", weatherIcon = true) { close { choose(CaptionKind.WEATHER) } }
                        CaptionChip(time, clockIcon = true) { close { choose(CaptionKind.TIME) } }
                        if (streak > 0) CaptionChip(
                            streak.toString(), foreground = Color(0xFF1C1B1F),
                            icon = Icons.Default.LocalFireDepartment, iconTint = Color(0xFF1C1B1F),
                            gradient = Brush.verticalGradient(listOf(LocketStreakYellow, LocketStreakYellow))
                        ) { close { choose(CaptionKind.STREAK) } }
                    }
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 2) {
                        CaptionChip("Music", icon = Icons.Default.MusicNote, iconTint = Color(0xFF1ED760)) { close { choose(CaptionKind.MUSIC) } }
                        if (isPalettePhoto) CaptionChip("Màu sắc") { close { choose(CaptionKind.COLOR_PALETTE) } }
                        CaptionChip("Bình chọn") { close { choose(CaptionKind.POLL) } }
                        CaptionChip("Tùy chỉnh") { close { sheet = false; customOpen = true } }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Decorative", color = Color.White.copy(alpha = 0.45f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 2) {
                        CaptionChip("Cung hoàng đạo") { close { sheet = false; zodiacOpen = true } }
                        CaptionChip("🪩 Party Time!", foreground = Color.Black,
                            gradient = Brush.verticalGradient(listOf(Color(0xFF65F6E0), Color(0xFFEFFF72)))) { close { choose(CaptionKind.PARTY) } }
                        if (CaptionKind.NIGHT in general) {
                            CaptionChip("🌙 Goodnight", gradient = Brush.verticalGradient(listOf(Color(0xFF370C6F), Color(0xFF575CD4)))) { close { choose(CaptionKind.NIGHT) } }
                        }
                        if (CaptionKind.MORNING in general) {
                            CaptionChip("☀️ Good morning", gradient = Brush.verticalGradient(listOf(Color(0xFFEF7402), Color(0xFFEABF0F)))) { close { choose(CaptionKind.MORNING) } }
                        }
                        CaptionChip("🕶 OOTD", foreground = Color(0xFF222222),
                            gradient = Brush.verticalGradient(listOf(Color.White, Color(0xFFDDDDDD)))) { close { choose(CaptionKind.OOTD) } }
                        CaptionChip("🥰 Miss you", gradient = Brush.verticalGradient(
                            listOf(Color(0xFFFF1308), Color(0xFFFF4848)))) { close { choose(CaptionKind.MISS) } }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }

    if (pollEditor) {
        var question by remember { mutableStateOf(pollQuestion) }
        var left by remember { mutableStateOf(pollLeft) }
        var right by remember { mutableStateOf(pollRight) }
        CaptionPickerSheet(onDismiss = { pollEditor = false }, compact = true) { close ->
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp)) {
                Text("Bình chọn", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(question, { question = it.take(200) }, label = { Text("Đặt câu hỏi…") },
                    modifier = Modifier.fillMaxWidth(), maxLines = 2)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(left, { left = it.take(64) }, label = { Text("Emoji trái") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(right, { right = it.take(64) }, label = { Text("Emoji phải") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { close { pollEditor = false } }) { Text("Hủy") }
                    TextButton(enabled = left.isNotBlank() && right.isNotBlank() && left.trim() != right.trim(),
                        onClick = { close { pollQuestion = question.trim(); pollLeft = left.trim(); pollRight = right.trim(); pollEditor = false } }) { Text("Lưu") }
                }
            }
        }
    }

    if (reviewCommentOpen) {
        var draft by remember { mutableStateOf(reviewComment) }
        CaptionPickerSheet(onDismiss = { reviewCommentOpen = false }, compact = true) { close ->
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp)) {
                Text("Nhận xét", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = draft, onValueChange = { input ->
                    val value = input.replace('\n', ' ').replace('\r', ' ')
                    if (value.codePointCount(0, value.length) <= 36) draft = value
                }, label = { Text("Nhận xét (không bắt buộc)") },
                    supportingText = { Text("${draft.codePointCount(0, draft.length)}/36") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { close { reviewCommentOpen = false } }) { Text("Hủy") }
                    TextButton(onClick = { val saved = draft.trim(); close { reviewComment = saved; reviewCommentOpen = false } }) { Text("Lưu") }
                }
            }
        }
    }

    // The native star_sign payload has not been verified. Use the existing,
    // supported static-content contract rather than inventing server fields.
    if (zodiacOpen) CaptionPickerSheet(onDismiss = { zodiacOpen = false }, compact = true) { close ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            Text("Cung hoàng đạo", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        Triple("aries", "Bạch Dương", "♈"), Triple("taurus", "Kim Ngưu", "♉"),
                        Triple("gemini", "Song Tử", "♊"), Triple("cancer", "Cự Giải", "♋"),
                        Triple("leo", "Sư Tử", "♌"), Triple("virgo", "Xử Nữ", "♍"),
                        Triple("libra", "Thiên Bình", "♎"), Triple("scorpio", "Bọ Cạp", "♏"),
                        Triple("sagittarius", "Nhân Mã", "♐"), Triple("capricorn", "Ma Kết", "♑"),
                        Triple("aquarius", "Bảo Bình", "♒"), Triple("pisces", "Song Ngư", "♓")
                    ).forEach { (id, name, emoji) ->
                        val (start, end, foreground) = when (id) {
                            "aries" -> Triple("#FF2400", "#FF5733", "#FFFFFF")
                            "taurus" -> Triple("#55BE55", "#228B22", "#FFFFFF")
                            "gemini" -> Triple("#FFFF00", "#FFED01", "#875F02")
                            "cancer" -> Triple("#C0D0E5", "#B0C4DE", "#0A274C")
                            "leo" -> Triple("#FFD700", "#FFF01A", "#392B03")
                            "virgo" -> Triple("#808000", "#9E9E1E", "#FFFFFF")
                            "libra" -> Triple("#FFB6C1", "#FFDDEA", "#A02D42")
                            "scorpio" -> Triple("#800000", "#B33333", "#FFFFFF")
                            "sagittarius" -> Triple("#800080", "#B030B0", "#FFFFFF")
                            "capricorn" -> Triple("#36454F", "#697881", "#FFFFFF")
                            "aquarius" -> Triple("#00BFFF", "#1FDDFF", "#003477")
                            "pisces" -> Triple("#AFEEEE", "#C8FFFF", "#036B61")
                            else -> error("Unknown zodiac preset")
                        }
                        CaptionChip("$emoji $name") { close {
                            pickedPreset = DecorativePreset("caption:zodiac_$id", name, emoji,
                                listOf(start, end), foreground)
                            pickedCustom = null
                            zodiacOpen = false
                            showSelectedCaption()
                        } }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }


    if (customOpen) CustomCaptionSheet(selfUid, pickedCustom, onDismiss = { customOpen = false }) {
        pickedCustom = it
        pickedPreset = null
        customOpen = false
        showSelectedCaption()
    }

    if (musicPicker) MusicCaptionDialog(initial = music, onDismiss = { musicPicker = false }, onSelect = { music = it; musicPicker = false })



    if (locationPicker) {
        locationPickerFix?.let { fix ->
            LocationCaptionDialog(
                currentLocation = fix,
                onDismiss = { locationPicker = false },
                onSelect = { place ->
                    location = place.name
                    locationFix = place.toLocation()
                    locationPicker = false
                }
            )
        }
    }

    return slots
}

@Composable
private fun InlineCaptionEditor(text: String, onTextChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // Match the inactive MomentOverlayPill so focus does not change its
    // color, typography or size merely because the keyboard opens.
    val style = LocalTextStyle.current.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold,
        color = Color.White, textAlign = TextAlign.Center)
    BasicTextField(
        value = text,
        onValueChange = onTextChange,
        modifier = modifier.widthIn(max = 315.dp).clip(RoundedCornerShape(18.dp))
            .background(captionMaterialBackground(if (text.isBlank()) null else "ultra_thin"))
            .heightIn(min = CaptionPillHeight)
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .focusRequester(requester),
        textStyle = style,
        cursorBrush = SolidColor(Color.White),
        maxLines = 4,
        decorationBox = { inner ->
            Box(Modifier.heightIn(min = CaptionPillHeight - 10.dp), contentAlignment = Alignment.Center) {
                if (text.isEmpty()) Text("Thêm một tin nhắn",
                    style = style)
                inner()
            }
        }
    )
    LaunchedEffect(Unit) {
        requester.requestFocus()
        keyboard?.show()
    }
}

private fun formatReviewRating(rating: Float): String =
    if (rating % 1f == 0f) rating.toInt().toString() else rating.toString()

/** A compact star pill expands upward inside the photo, never moving the review frame.
 * Keep the horizontal rating track identical in both states so a drag can cross
 * zero without changing its coordinate mapping. */
@Composable
private fun ReviewCaptionEditor(
    rating: Float,
    comment: String,
    enabled: Boolean,
    onRatingChange: (Float) -> Unit,
    onWriteComment: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier.width(158.dp).clip(RoundedCornerShape(20.dp))
            .background(CaptionReviewBackground),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ReviewRatingSelector(rating, enabled, onRatingChange)
        AnimatedVisibility(
            visible = rating > 0f,
            enter = expandVertically(
                animationSpec = tween(LocketMicroMotion.PLACEMENT_MS),
                expandFrom = Alignment.Bottom
            ) + fadeIn(tween(LocketMicroMotion.ENTER_MS)),
            exit = shrinkVertically(
                animationSpec = tween(LocketMicroMotion.PLACEMENT_MS),
                shrinkTowards = Alignment.Bottom
            ) + fadeOut(tween(LocketMicroMotion.STATE_MS))
        ) {
            Row(
                Modifier.fillMaxWidth().clickable(
                    enabled = enabled && rating > 0f,
                    onClickLabel = "Viết đánh giá",
                    onClick = onWriteComment
                ).padding(start = 9.dp, end = 9.dp, bottom = 7.dp)
                    .heightIn(min = 23.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Text("“", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(
                    comment.ifBlank { "Viết đánh giá..." },
                    color = if (comment.isBlank()) Color.White.copy(alpha = .55f) else Color.White,
                    fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text("”", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** Capture only gestures that begin on the star row; the rest of the photo still pages normally. */
@Composable
private fun ReviewRatingSelector(rating: Float, enabled: Boolean, onRatingChange: (Float) -> Unit) {
    val update by rememberUpdatedState(onRatingChange)
    val gesture = if (enabled) Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            fun updateAt(x: Float) {
                val inset = CaptionReviewHorizontalPadding.toPx()
                val fraction = ((x - inset) / (size.width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
                update((fraction * 10f).roundToInt() / 2f)
            }
            down.consume()
            updateAt(down.position.x)
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.isConsumed || event.changes.count { it.pressed } > 1) break
                updateAt(change.position.x)
                change.consume()
                if (!change.pressed) break
            }
        }
    } else Modifier
    Row(Modifier.width(CaptionReviewStarSize * 5 + CaptionReviewHorizontalPadding * 2).semantics {
        contentDescription = "Đánh giá sao"
        progressBarRangeInfo = ProgressBarRangeInfo(rating, 0f..5f, 9)
        if (enabled) setProgress { value ->
            update((value.coerceIn(0f, 5f) * 2f).roundToInt() / 2f)
            true
        }
    }.then(gesture).height(CaptionPillHeight).padding(horizontal = CaptionReviewHorizontalPadding),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        repeat(5) { index ->
            OverlayReviewStar((rating - index).coerceIn(0f, 1f), Modifier.size(CaptionReviewStarSize))
        }
    }
}

@Composable
private fun RecipientAvatar(
    name: String, avatar: String, selected: Boolean, all: Boolean, enabled: Boolean,
    itemWidth: androidx.compose.ui.unit.Dp, avatarName: String = name, uid: String = "",
    groupContent: (@Composable () -> Unit)? = null, onClick: () -> Unit
) {
    val shortName = if (all || groupContent != null) name else name.trim().substringBefore(' ')
    // Warm, pale selection highlight and neutral translucent surfaces like the reference.
    val selectionColor = Color(0xFFFFDF8B)
    val progress = rememberLocketSelection(selected)
    val labelColor by rememberLocketStateColor(if (selected) selectionColor else Color.White.copy(alpha = 0.44f))
    val surfaceColor by rememberLocketStateColor(Color.White.copy(alpha = if (selected) 0.25f else 0.12f))
    val press = remember { MutableInteractionSource() }
    Column(Modifier.width(itemWidth).semantics { contentDescription = name }.clickable(enabled = enabled, interactionSource = press, indication = null, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(46.dp).locketPressScale(press), contentAlignment = Alignment.Center) {
            Box(Modifier.size(44.dp)
                .locketSelectionScale(progress, 35f / 44f, 1f)
                .locketSelectionBorder(selected, CircleShape, selectionColor,
                    Color.White.copy(alpha = 0.20f), 2.5.dp, 1.9.dp)
                .padding(4.dp)
                .clip(CircleShape).background(surfaceColor), contentAlignment = Alignment.Center) {
                if (groupContent != null) groupContent()
                else if (!all) AvatarAsyncImage(avatar, null, Modifier.fillMaxSize(), name = avatarName, uid = uid)
                else Icon(Icons.Default.People, null, tint = Color.White,
                    modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(shortName, color = labelColor, fontSize = 16.sp,
            autoSize = if (all || name == "Tôi") compactLabelSize(16.sp) else null,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
private fun CaptionChip(
    label: String,
    background: Color = Color(0xFF2E2E2E),
    foreground: Color = Color.White,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    iconTint: Color = Color.White.copy(alpha = 0.80f),
    gradient: Brush? = null,
    clockIcon: Boolean = false,
    weatherIcon: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.clip(CircleShape)
            .then(if (gradient != null) Modifier.background(gradient) else Modifier.background(background))
            .clickable(onClick = onClick)
            .height(CaptionPillHeight).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (clockIcon) CaptionClockIcon(label, 23.sp)
        else if (weatherIcon) CaptionWeatherIcon(com.locket.app.model.CaptionWeatherSymbol.CLOUD, 23.dp)
        else if (icon != null) Icon(icon, null, tint = iconTint, modifier = Modifier.size(23.dp))
        Text(label, color = foreground, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            autoSize = compactLabelSize(17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}


@Composable
private fun PhotoInfoDialog(
    bitmap: Bitmap, prepared: Deferred<ByteArray>?,
    captureDetails: String?,
    encodingStats: java.util.concurrent.atomic.AtomicReference<com.locket.app.ui.PhotoEncodingStats?>?,
    captureToPreviewMs: Long?,
    uploadColorSpace: String?,
    onClose: () -> Unit
) {
    val webp by produceState<String>("Đang xử lý…", prepared, encodingStats) {
        value = try {
            if (prepared == null) "Không có dữ liệu" else {
                val bytes = prepared.await()
                withContext(Dispatchers.Default) {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    val md5 = java.security.MessageDigest.getInstance("MD5").digest(bytes)
                        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    val dimensions = if (options.outWidth > 0 && options.outHeight > 0)
                        "${options.outWidth} × ${options.outHeight} px" else "Không đọc được kích thước"
                    buildString {
                        append("$dimensions\n${options.outMimeType ?: "Không rõ MIME"} · ${photoByteSize(bytes.size.toLong())}\nMD5: $md5")
                        encodingStats?.get()?.let { stats ->
                            append("\nChế độ: ${stats.mode}")
                            append("\nQuality: ${stats.quality?.let { "$it/100" } ?: "Không áp dụng"}")
                            append("\nSố lần mã hóa: ${stats.attempts}")
                            append("\nThời gian xử lý file: ${stats.elapsedMs} ms")
                        } ?: append("\nThông số mã hóa: Không có dữ liệu")
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { "Không đọc được ảnh đã mã hóa" }
    }
    AlertDialog(onDismissRequest = onClose, title = { Text("Thông tin ảnh") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Ảnh nguồn trước khi mã hóa", fontWeight = FontWeight.Bold)
                Text("${bitmap.width} × ${bitmap.height} px · ${bitmap.width.toLong() * bitmap.height} pixel")
                Text("Bitmap: ${bitmap.config ?: "Không rõ"}\nBộ nhớ: ${photoByteSize(bitmap.byteCount.toLong())}\nAlpha: ${if (bitmap.hasAlpha()) "Có" else "Không"}")
                if (android.os.Build.VERSION.SDK_INT >= 26) Text("Không gian màu: ${bitmap.colorSpace?.name ?: "Không rõ"}")
                captureDetails?.let { Text(it) }
                HorizontalDivider()
                Text("Ảnh xem trước và gửi", fontWeight = FontWeight.Bold)
                Text(webp)
                Text("Không gian màu sau giải mã: ${uploadColorSpace ?: "Chưa xác định"}")
                captureToPreviewMs?.let { Text("Chụp → preview sẵn sàng: $it ms") }
            }
        }, confirmButton = { TextButton(onClick = onClose) { Text("Đóng") } })
}

private fun photoByteSize(bytes: Long): String =
    String.format(Locale.US, "%,d byte (%.2f KiB)", bytes, bytes / 1024.0)


/** Fixed-size send control: only its contents crossfade while an actual send is pending. */
@Composable
internal fun MomentSendButton(
    enabled: Boolean,
    normalAppearance: Boolean,
    posting: Boolean = false,
    description: String = "Gửi",
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {}
) {
    val press = remember { MutableInteractionSource() }
    Box(
        modifier.size(98.dp).clip(CircleShape)
            .background(Color.White.copy(alpha = if (normalAppearance) 0.29f else 0.16f))
            .clickable(enabled = enabled && !posting, interactionSource = press, indication = null, onClick = onClick)
            .locketPressScale(press),
        contentAlignment = Alignment.Center
    ) {
        androidx.compose.animation.Crossfade(targetState = posting, animationSpec = tween(120),
            modifier = Modifier.size(44.dp), label = "moment-send") { sending ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (sending) CircularProgressIndicator(color = Color.White, modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                else ReviewActionIcon(ReviewIcon.SEND, description,
                    if (normalAppearance) Color.White else Color.White.copy(alpha = 0.42f), Modifier.size(44.dp))
            }
        }
    }
}

private enum class ReviewIcon { DOWNLOAD, CLOSE, SEND, CAPTION }

@Composable
private fun ReviewActionIcon(kind: ReviewIcon, description: String, tint: Color, modifier: Modifier) {
    Canvas(modifier.semantics { contentDescription = description }) {
        scale(size.width / 48f, size.height / 48f, pivot = Offset.Zero) {
            val stroke = Stroke(width = 3.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float = 3.8f) {
                drawLine(tint, Offset(x1, y1), Offset(x2, y2), strokeWidth = width, cap = StrokeCap.Round)
            }
            fun sparkle(x: Float, y: Float, r: Float) {
                val p = Path().apply {
                    moveTo(x, y - r)
                    quadraticTo(x + r * 0.22f, y - r * 0.22f, x + r, y)
                    quadraticTo(x + r * 0.22f, y + r * 0.22f, x, y + r)
                    quadraticTo(x - r * 0.22f, y + r * 0.22f, x - r, y)
                    quadraticTo(x - r * 0.22f, y - r * 0.22f, x, y - r)
                    close()
                }
                drawPath(p, tint)
            }
            when (kind) {
                ReviewIcon.DOWNLOAD -> {
                    val tray = Path().apply {
                        moveTo(7f, 25f); lineTo(7f, 31f)
                        quadraticTo(7f, 42f, 18f, 42f)
                        lineTo(30f, 42f); quadraticTo(41f, 42f, 41f, 31f)
                        lineTo(41f, 25f)
                    }
                    drawPath(tray, tint, style = stroke)
                    line(24f, 7f, 24f, 29f, 5f)
                    line(17f, 21f, 24f, 30f, 5f)
                    line(31f, 21f, 24f, 30f, 5f)
                }
                ReviewIcon.CLOSE -> {
                    line(10f, 10f, 38f, 38f, 4.5f)
                    line(38f, 10f, 10f, 38f, 4.5f)
                }
                ReviewIcon.SEND -> {
                    val plane = Path().apply {
                        moveTo(4f, 19f); lineTo(44f, 4f); lineTo(29f, 44f)
                        lineTo(19f, 31f); close()
                    }
                    drawPath(plane, tint, style = stroke)
                    line(19f, 31f, 44f, 4f, 3.2f)
                }
                ReviewIcon.CAPTION -> {
                    val ring = Path().apply {
                        moveTo(27f, 8f)
                        cubicTo(7f, 3f, 1f, 22f, 6f, 34f)
                        cubicTo(11f, 47f, 36f, 46f, 41f, 30f)
                    }
                    drawPath(ring, tint, style = stroke)
                    sparkle(37f, 8f, 3.7f)
                    sparkle(43f, 18f, 5f)
                }
            }
        }
    }
}

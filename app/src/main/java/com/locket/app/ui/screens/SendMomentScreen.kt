package com.locket.app.ui.screens

import com.locket.app.ui.theme.*

import android.graphics.BitmapFactory
import android.Manifest
import android.graphics.Bitmap
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import coil.request.ImageRequest
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.locket.app.ui.components.SkeletonAsyncImage
import com.locket.app.ui.components.AvatarAsyncImage
import com.locket.app.ui.components.GroupAvatar
import com.locket.app.model.Friend
import com.locket.app.model.LinkCaption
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
    val recipients: @Composable () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun rememberMomentReviewSlots(
    bitmap: Bitmap,
    previewBitmap: Bitmap? = bitmap,
    previewFailed: Boolean = false,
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
    var weather by remember(bitmap) { mutableStateOf(CaptionLocationData.recentWeather()?.label.orEmpty()) }
    var fetchingCaption by remember(bitmap) { mutableStateOf<CaptionKind?>(null) }
    var permissionTarget by remember(bitmap) { mutableStateOf<CaptionKind?>(null) }
    var rating by remember(bitmap) { mutableFloatStateOf(0f) }
    var reviewComment by remember(bitmap) { mutableStateOf("") }
    var reviewCommentOpen by remember(bitmap) { mutableStateOf(false) }
    var zodiacOpen by remember(bitmap) { mutableStateOf(false) }
    var music by remember(bitmap) { mutableStateOf<CaptionMusic?>(null) }
    var musicPicker by remember(bitmap) { mutableStateOf(false) }
    var link by remember(bitmap) { mutableStateOf<LinkCaption?>(null) }
    var linkPicker by remember(bitmap) { mutableStateOf(false) }
    var locationPicker by remember(bitmap) { mutableStateOf(false) }
    var locationPickerFix by remember(bitmap) { mutableStateOf<android.location.Location?>(null) }
    var locationFix by remember(bitmap) { mutableStateOf<android.location.Location?>(null) }
    var weatherData by remember(bitmap) { mutableStateOf<CaptionWeather?>(CaptionLocationData.recentWeather()) }
    var sheet by remember { mutableStateOf(false) }
    var libraryOpen by remember { mutableStateOf(false) }
    var customOpen by remember { mutableStateOf(false) }
    var pickedPreset by remember(bitmap, selfUid) { mutableStateOf<DecorativePreset?>(null) }
    var pickedCustom by remember(bitmap, selfUid) { mutableStateOf<CustomCaption?>(null) }
    var editingText by remember(bitmap) { mutableStateOf(false) }
    var keyboardWasVisible by remember(bitmap) { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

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
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    var transforming by remember(bitmap) { mutableStateOf(false) }
    // Decode the exact payload at full resolution only when the user zooms in.
    // Drop the extra bitmap on zoom-out; never recycle a bitmap still used by a painter.
    var detailedPreview by remember(preparedThumbnail, previewBitmap) { mutableStateOf<Bitmap?>(null) }
    val needsDetail = videoFile == null && previewBitmap != null && zoom > 1f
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
    val imageTransform = Modifier.graphicsLayer {
        scaleX = zoom
        scaleY = zoom
        translationX = offset.x
        translationY = offset.y
    }
    val captureDate = remember(bitmap) { Date() }
    val time = remember(captureDate) { SimpleDateFormat("HH:mm", Locale.getDefault()).format(captureDate) }
    val hour = remember(captureDate) { java.util.Calendar.getInstance().apply { this.time = captureDate }.let { it.get(java.util.Calendar.HOUR_OF_DAY) + it.get(java.util.Calendar.MINUTE) / 60f } }
    val hasSelection = pickedPreset != null || pickedCustom != null
    val general = remember(streak, hour) {
        buildList {
            addAll(listOf(CaptionKind.TEXT, CaptionKind.REVIEW, CaptionKind.LOCATION, CaptionKind.WEATHER, CaptionKind.TIME, CaptionKind.MUSIC, CaptionKind.LINK))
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

    fun value(k: CaptionKind): String = when (k) {
        CaptionKind.TEXT -> text.trim()
        CaptionKind.REVIEW -> if (rating == 0f) "" else "★${formatReviewRating(rating)}" +
            reviewComment.trim().takeIf { it.isNotEmpty() }?.let { " - $it" }.orEmpty()
        CaptionKind.LOCATION -> location.trim().let { if (it.isBlank()) "" else "📍 $it" }
        CaptionKind.WEATHER -> weather.trim()
        CaptionKind.TIME -> time
        CaptionKind.MUSIC -> music?.label.orEmpty()
        CaptionKind.LINK -> link?.title.orEmpty()
        CaptionKind.STREAK -> if (streak > 0) "🔥 $streak" else ""
        CaptionKind.PARTY -> "🪩 Party Time!"
        CaptionKind.OOTD -> "🕶 OOTD"
        CaptionKind.MISS -> "🥰 Miss you"
        CaptionKind.MORNING -> "☀️ Good morning"
        CaptionKind.NIGHT -> "🌙 Goodnight"
        CaptionKind.LIBRARY_SELECTION -> pickedPreset?.label ?: pickedCustom?.text.orEmpty()
    }

    fun overlay(k: CaptionKind): com.google.gson.JsonObject? {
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
            CaptionKind.WEATHER -> weatherData?.overlay()
            CaptionKind.MUSIC -> music?.overlay()
            CaptionKind.LINK -> link?.overlay()
            CaptionKind.TIME -> o.make("time", time, icon = o.icon("sf_symbol", "clock.fill", "#FFFFFFCC"),
                payload = com.google.gson.JsonObject().apply { addProperty("date", captureDate.time / 1000) })
            CaptionKind.STREAK -> o.make("streak", streak.toString(), colors = listOf("#FFE38B", "#FFB900"),
                textColor = "#191919FF", blur = null, icon = o.icon("sf_symbol", "flame.fill", "#191919FF"))
            CaptionKind.PARTY -> preset("caption:party_time", "Party Time!", "🪩", listOf("#5EFFF5", "#FCFF57"), "#000000E6")
            CaptionKind.OOTD -> preset("caption:ootd", "OOTD", "🕶", listOf("#FFFFFF", "#DBDBDB"), "#101010E6")
            CaptionKind.MISS -> preset("caption:miss_you", "Miss you", "🥰", listOf("#EC0C00", "#FF493F"), "#FFFFFFDB")
            CaptionKind.MORNING -> preset("caption:good_morning", "Good morning", "☀️", listOf("#EF7402", "#EABF0F"), "#FFFFFFE5")
            CaptionKind.NIGHT -> preset("caption:goodnight", "Goodnight", "🌙", listOf("#370C6F", "#575CD4"), "#FFFFFFE6")
            CaptionKind.LIBRARY_SELECTION -> pickedPreset?.overlay() ?: pickedCustom?.overlay()
        }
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
        scope.launch {
            try {
                val fix = CaptionLocationData.currentLocation(context)
                when (k) {
                    CaptionKind.LOCATION -> {
                        location = CaptionLocationData.placeName(context, fix)
                        locationFix = fix
                    }
                    CaptionKind.WEATHER -> {
                        val data = CaptionLocationData.weather(fix)
                        weatherData = data
                        weather = data.label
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
            else Toast.makeText(context, "Cần quyền vị trí để lấy địa danh hoặc thời tiết. Có thể cấp trong Cài đặt.", Toast.LENGTH_LONG).show()
        }
    }

    fun requestCaption(k: CaptionKind) {
        if (fetchingCaption != null || permissionTarget != null) return
        if (CaptionLocationData.hasPermission(context)) {
            if (k == CaptionKind.LOCATION) openLocationPicker() else refreshCaption(k)
        }
        else {
            permissionTarget = k
            locationPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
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
            CaptionKind.LINK -> linkPicker = true
            else -> Unit
        }
    }

    // Export the capture source, never the preview JPEG or upload thumbnail.
    // PreviewView produces a bitmap, so PNG is the lossless source export.
    val saveMime = if (videoFile != null) "video/mp4" else if (originalJpeg != null) "image/jpeg" else "image/png"
    val saveExtension = if (videoFile != null) "mp4" else if (originalJpeg != null) "jpg" else "png"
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
            reviewCommentOpen -> reviewCommentOpen = false
            zodiacOpen -> zodiacOpen = false
            locationPicker -> locationPicker = false
            musicPicker -> musicPicker = false
            linkPicker -> linkPicker = false
            infoOpen -> infoOpen = false
            editingText -> finishTextEditing()
            sheet -> sheet = false
            !isPosting && !saving -> onCancel()
        }
    }

    // Review owns content and interactions; CameraScreen owns geometry.
    val slots = MomentReviewSlots(
        editingCaption = editingText,
        header = {
            Box(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 18.dp)) {
                Text(if (streakRecovery) "Khôi phục chuỗi" else "Gửi đến...", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold,
                    autoSize = compactLabelSize(23.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 48.dp))
                if (onEditPhoto != null) {
                    TextButton(onClick = onEditPhoto, enabled = !isPosting && !saving && !editingText,
                        modifier = Modifier.align(Alignment.CenterStart)) {
                        Text("Sửa ảnh", color = Color.White)
                    }
                }
                IconButton(
                    onClick = { saveLauncher.launch("Locket_${System.currentTimeMillis()}.$saveExtension") },
                    enabled = !isPosting && !saving,
                    modifier = Modifier.align(Alignment.CenterEnd)
                ) {
                    ReviewActionIcon(ReviewIcon.DOWNLOAD, "Lưu ảnh hoặc video", Color(0xFFE6E6E6), Modifier.size(32.dp))
                }
        }
        },
        frame = {
            val gestureModifier = if (videoFile != null || editingText) Modifier else Modifier.pointerInput(bitmap) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var drag = Offset.Zero
                    var ownsGesture = false
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val fingers = event.changes.count { it.pressed }
                            val pan = event.calculatePan()
                            drag += pan
                            if (fingers >= 2 || (zoom > 1f && drag.getDistance() > viewConfiguration.touchSlop)) {
                                ownsGesture = true
                                transforming = true
                            }
                            if (ownsGesture && fingers > 0) {
                                val next = (zoom * event.calculateZoom()).coerceIn(1f, 5f)
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val focal = event.calculateCentroid(useCurrent = false)
                                val ratio = next / zoom
                                val moved = if (focal.x.isFinite() && focal.y.isFinite())
                                    (offset - (focal - center)) * ratio + (focal - center) + pan else offset
                                val maxX = size.width * (next - 1f) / 2f
                                val maxY = size.height * (next - 1f) / 2f
                                zoom = next
                                offset = Offset(moved.x.coerceIn(-maxX, maxX), moved.y.coerceIn(-maxY, maxY))
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    } finally { transforming = false }
                }
            }
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(0.dp)).background(Color.Black).then(gestureModifier)) {
                if (videoFile != null) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx -> VideoView(ctx).apply {
                            setVideoPath(videoFile.absolutePath)
                            setOnPreparedListener { player -> player.isLooping = true; start() }
                            setOnErrorListener { _, _, _ ->
                                com.locket.app.ui.components.reportFailure("Không phát được video")
                                true
                            }
                        } },
                        onRelease = { it.stopPlayback() }
                    )
                } else {
                    val displayed = detailedPreview ?: previewBitmap
                    if (displayed != null) {
                        val painter = remember(displayed) { BitmapPainter(displayed.asImageBitmap()) }
                        Image(painter, "Ảnh chuẩn bị gửi", Modifier.fillMaxSize().then(imageTransform), contentScale = ContentScale.Crop)
                    }
                }

                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxSize(),
                    userScrollEnabled = !editingText && !isPosting && !transforming && zoom <= 1f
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
                                CaptionKind.LINK -> "Thêm liên kết"
                                else -> "Thêm một tin nhắn"
                            }
                        }
                        if (item == CaptionKind.REVIEW) {
                            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                                .clip(CircleShape).background(CaptionReviewBackground),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                ReviewRatingSelector(rating, enabled = !isPosting && !transforming && zoom <= 1f,
                                    onRatingChange = { rating = it })
                                if (rating > 0f) {
                                    TextButton(onClick = { reviewCommentOpen = true },
                                        enabled = !isPosting && !transforming && zoom <= 1f) {
                                        Text(reviewComment.ifBlank { "Thêm nhận xét" }, color = Color.White,
                                            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        } else if (item == CaptionKind.TEXT && editingText) {
                            InlineCaptionEditor(
                                text = text,
                                onTextChange = { text = it.take(200) },
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                            )
                        } else {
                            val data = com.locket.app.model.CaptionOverlays.decode(overlay(item))
                            val tap = {
                                when (item) {
                                    CaptionKind.TEXT, CaptionKind.LOCATION, CaptionKind.WEATHER, CaptionKind.MUSIC, CaptionKind.LINK -> choose(item)
                                    CaptionKind.LIBRARY_SELECTION -> if (pickedCustom != null) customOpen = true else libraryOpen = true
                                    else -> sheet = true
                                }
                            }
                            MomentOverlayPill(data, label, Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                                .clickable(enabled = !isPosting, onClick = tap))
                        }
                    }
                }
                if (videoFile == null && previewBitmap == null && !previewFailed) {
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp))
                        Text("Đang xử lý ảnh…", color = Color.White, fontSize = 13.sp)
                    }
                }
                if (videoFile == null && previewFailed) {
                    Column(Modifier.align(Alignment.Center).background(Color.Black, RoundedCornerShape(16.dp)).padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Không xử lý được ảnh", color = Color.White)
                        TextButton(onClick = onRetryPreview, enabled = !isPosting) { Text("Thử lại") }
                    }
                }
                if (!editingText && videoFile == null && zoom > 1f) {
                    Text(String.format(Locale.US, "%.1f×", zoom), color = Color.White, fontSize = 12.sp,
                        modifier = Modifier.align(Alignment.TopStart).padding(16.dp).clip(CircleShape)
                            .background(Color(0x99000000)).clickable { zoom = 1f; offset = Offset.Zero }
                            .padding(horizontal = 10.dp, vertical = 6.dp))
                }
                if (!editingText && videoFile == null && showPhotoInfo) {
                    IconButton(onClick = { infoOpen = true }, modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).size(40.dp)) {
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
                        .clickable(enabled = !isPosting && visible > 0f) { scope.launch { pager.animateScrollToPage(index) } })
                }
            }

        },
        controls = {
            Row(Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCancel, enabled = !isPosting && !saving, modifier = Modifier.size(56.dp)) {
                    ReviewActionIcon(ReviewIcon.CLOSE, "Hủy", Color.White, Modifier.size(34.dp))
                }
                val canSend = recipientsReady && (videoFile != null || previewBitmap != null) && !previewFailed && !isPosting && !saving && !pager.isScrollInProgress && fetchingCaption != kind && permissionTarget != kind && (selfUid.isNotBlank() && (sendAll || selfOnly || selected.isNotEmpty() || groups.any { it.id == selectedGroupId }))
                Box(Modifier.size(98.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = if (canSend || isPosting) 0.29f else 0.16f))
                    .clickable(enabled = canSend) {
                        val recipients = when {
                            streakRecovery -> emptyList()
                            selfOnly || selectedGroupId != null -> emptyList()
                            sendAll -> emptyList()
                            else -> selected.toList()
                        }
                        onSend(if (kind == CaptionKind.TEXT) text.trim() else "", recipients,
                            com.google.gson.JsonArray().apply { overlay(kind)?.let { add(it) } }.toString(), selfOnly, selfUid, if (streakRecovery) null else selectedGroupId)
                    },
                    contentAlignment = Alignment.Center) {
                    if (isPosting) CircularProgressIndicator(color = Color.White, modifier = Modifier.size(32.dp))
                    else ReviewActionIcon(ReviewIcon.SEND, if (streakRecovery) "Gửi và khôi phục chuỗi" else "Gửi", if (canSend || isPosting) Color.White else Color.White.copy(alpha = 0.42f), Modifier.size(44.dp))
                }
                IconButton(onClick = { sheet = true }, enabled = !isPosting, modifier = Modifier.size(56.dp)) {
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
                if (!recipientsReady) {
                    Box(Modifier.fillMaxWidth().height(72.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), color = Color.White)
                    }
                } else {
                LazyRow(
                    modifier = if (streakRecovery) Modifier.fillMaxWidth()
                        else Modifier.fillMaxWidth().padding(start = maxWidth * 0.118f, end = maxWidth * 0.05f),
                    horizontalArrangement = if (streakRecovery) Arrangement.Center else Arrangement.Start,
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                item(key = "all-recipients") {
                    RecipientAvatar("Tất cả", "", sendAll, true, !isPosting, itemWidth) {
                        sendAll = true
                        selfOnly = false
                        selectedGroupId = null
                        selected = emptySet()
                    }
                }
                if (selfUid.isNotBlank()) item(key = "self-recipient") {
                    RecipientAvatar("Tôi", selfAvatarUrl, selfOnly, false, !isPosting, itemWidth, avatarName = selfAvatarName, uid = selfUid) {
                        sendAll = false
                        selfOnly = true
                        selectedGroupId = null
                        selected = emptySet()
                    }
                }
                items(if (streakRecovery) emptyList() else groups, key = { "group:${it.id}" }) { group ->
                    RecipientAvatar(group.name, "", selectedGroupId == group.id, false, !isPosting, itemWidth,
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
                        friend.avatarUrl, !sendAll && !selfOnly && friend.uid in selected, false, !isPosting, itemWidth, uid = friend.uid) {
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
        }
    )

    if (infoOpen && showPhotoInfo && videoFile == null) {
        PhotoInfoDialog(bitmap, preparedThumbnail, captureDetails, photoEncodingStats, captureToPreviewMs, uploadColorSpace) { infoOpen = false }
    }
    if (sheet) {
        CaptionPickerSheet(onDismiss = { sheet = false }, compact = true) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                Text("Chú thích", Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp, bottom = 12.dp),
                    color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text("General", color = Color.White.copy(alpha = 0.45f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 2) {
                        CaptionChip("Aa Văn bản") { choose(CaptionKind.TEXT) }
                        CaptionChip("Review", icon = Icons.Default.Star, iconTint = LocketYellow) { choose(CaptionKind.REVIEW) }
                        CaptionChip("Location", icon = Icons.Default.LocationOn) { choose(CaptionKind.LOCATION) }
                        CaptionChip("Weather", icon = Icons.Default.Cloud) { choose(CaptionKind.WEATHER) }
                        CaptionChip(time, icon = Icons.Default.AccessTime) { choose(CaptionKind.TIME) }
                        if (streak > 0) CaptionChip(
                            streak.toString(), foreground = Color(0xFF191919),
                            icon = Icons.Default.LocalFireDepartment, iconTint = Color(0xFF191919),
                            gradient = Brush.verticalGradient(listOf(Color(0xFFFFE38B), Color(0xFFFFB900)))
                        ) { choose(CaptionKind.STREAK) }
                    }
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 2) {
                        CaptionChip("Music", icon = Icons.Default.MusicNote, iconTint = Color(0xFF1ED760)) { choose(CaptionKind.MUSIC) }
                        CaptionChip("Link", icon = Icons.Default.Link) { choose(CaptionKind.LINK) }
                        CaptionChip("Tùy chỉnh") { sheet = false; customOpen = true }
                        CaptionChip("Kho mẫu") { sheet = false; libraryOpen = true }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Decorative", color = Color.White.copy(alpha = 0.45f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 2) {
                        CaptionChip("Cung hoàng đạo") { sheet = false; zodiacOpen = true }
                        CaptionChip("🪩 Party Time!", foreground = Color.Black,
                            gradient = Brush.verticalGradient(listOf(Color(0xFF65F6E0), Color(0xFFEFFF72)))) { choose(CaptionKind.PARTY) }
                        if (CaptionKind.NIGHT in general) {
                            CaptionChip("🌙 Goodnight", gradient = Brush.verticalGradient(listOf(Color(0xFF370C6F), Color(0xFF575CD4)))) { choose(CaptionKind.NIGHT) }
                        }
                        if (CaptionKind.MORNING in general) {
                            CaptionChip("☀️ Good morning", gradient = Brush.verticalGradient(listOf(Color(0xFFEF7402), Color(0xFFEABF0F)))) { choose(CaptionKind.MORNING) }
                        }
                        CaptionChip("🕶 OOTD", foreground = Color(0xFF222222),
                            gradient = Brush.verticalGradient(listOf(Color.White, Color(0xFFDDDDDD)))) { choose(CaptionKind.OOTD) }
                        CaptionChip("🥰 Miss you", gradient = Brush.verticalGradient(
                            listOf(Color(0xFFFF1308), Color(0xFFFF4848)))) { choose(CaptionKind.MISS) }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Thời tiết: Open-Meteo · Địa điểm: OpenStreetMap / Photon. Tọa độ được gửi khi mở Location.",
                        color = Color.White.copy(alpha = 0.46f), fontSize = 11.sp)
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }

    if (reviewCommentOpen) {
        var draft by remember { mutableStateOf(reviewComment) }
        CaptionPickerSheet(onDismiss = { reviewCommentOpen = false }, compact = true) {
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
                    TextButton(onClick = { reviewCommentOpen = false }) { Text("Hủy") }
                    TextButton(onClick = { reviewComment = draft.trim(); reviewCommentOpen = false }) { Text("Lưu") }
                }
            }
        }
    }

    // The native star_sign payload has not been verified. Use the existing,
    // supported static-content contract rather than inventing server fields.
    if (zodiacOpen) CaptionPickerSheet(onDismiss = { zodiacOpen = false }, compact = true) {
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
                        CaptionChip("$emoji $name") {
                            pickedPreset = DecorativePreset("caption:zodiac_$id", name, emoji,
                                listOf(start, end), foreground)
                            pickedCustom = null
                            zodiacOpen = false
                            showSelectedCaption()
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    if (libraryOpen) CaptionLibrary(selfUid, onDismiss = { libraryOpen = false }) {
        pickedPreset = it
        pickedCustom = null
        libraryOpen = false
        showSelectedCaption()
    }
    if (customOpen) CustomCaptionSheet(selfUid, pickedCustom, onDismiss = { customOpen = false }) {
        pickedCustom = it
        pickedPreset = null
        customOpen = false
        showSelectedCaption()
    }

    if (musicPicker) MusicCaptionDialog(initial = music, onDismiss = { musicPicker = false }, onSelect = { music = it; musicPicker = false })

    if (linkPicker) {
        var title by remember { mutableStateOf(link?.title.orEmpty()) }
        var url by remember { mutableStateOf(link?.url.orEmpty()) }
        val valid = LinkCaption.create(title, url)
        val invalidUrl = url.isNotBlank() && LinkCaption.validUrl(url.trim()) == null
        CaptionPickerSheet(onDismiss = { linkPicker = false }, compact = true) {
            Column(
                Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Thêm liên kết", fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.CenterHorizontally))
                val fieldColors = TextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFF363636),
                    unfocusedContainerColor = Color(0xFF363636),
                    errorContainerColor = Color(0xFF363636),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    errorTextColor = Color.White,
                    focusedPlaceholderColor = Color.White.copy(alpha = 0.50f),
                    unfocusedPlaceholderColor = Color.White.copy(alpha = 0.50f),
                    cursorColor = LocketYellow,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    errorIndicatorColor = Color.Transparent
                )
                TextField(
                    value = title, onValueChange = { title = it.take(200) },
                    placeholder = { Text("Tên liên kết") },
                    leadingIcon = { Icon(Icons.Default.Edit, null, tint = Color.White.copy(alpha = 0.65f)) },
                    shape = RoundedCornerShape(28.dp), colors = fieldColors,
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                TextField(
                    value = url, onValueChange = { url = it.take(4096) },
                    placeholder = { Text("https://…") },
                    leadingIcon = { Icon(Icons.Default.Link, null, tint = Color.White.copy(alpha = 0.65f)) },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
                        autoCorrectEnabled = false
                    ),
                    shape = RoundedCornerShape(28.dp), colors = fieldColors,
                    isError = invalidUrl, singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                if (invalidUrl) Text("Liên kết không hợp lệ", color = Color(0xFFFF8080),
                    fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { linkPicker = false }, modifier = Modifier.weight(1f)) {
                        Text("Hủy", color = Color.White)
                    }
                    Button(
                        onClick = { link = valid; linkPicker = false },
                        enabled = valid != null, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LocketYellow, contentColor = Color(0xFF191919),
                            disabledContainerColor = Color.White.copy(alpha = 0.10f),
                            disabledContentColor = Color.White.copy(alpha = 0.35f)
                        ),
                        shape = CircleShape
                    ) { Text("Xong", fontWeight = FontWeight.Bold) }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }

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
    val style = profileTextStyle(18.sp, 22.sp, FontWeight.Bold).copy(color = Color.White, textAlign = TextAlign.Center)
    BasicTextField(
        value = text,
        onValueChange = onTextChange,
        modifier = modifier.clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.40f))
            .heightIn(min = CaptionPillHeight)
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .focusRequester(requester),
        textStyle = style,
        cursorBrush = SolidColor(Color.White),
        maxLines = 4,
        decorationBox = { inner ->
            Box(Modifier.heightIn(min = CaptionPillHeight - 10.dp), contentAlignment = Alignment.Center) {
                if (text.isEmpty()) Text("Thêm một tin nhắn",
                    style = style.copy(color = Color.White.copy(alpha = 0.55f)))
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
    Row(Modifier.semantics {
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
    Column(Modifier.width(itemWidth).semantics { contentDescription = name }.clickable(enabled = enabled, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(46.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(if (selected) 44.dp else 35.dp)
                .border(if (selected) 2.5.dp else 1.5.dp,
                    if (selected) selectionColor else Color.White.copy(alpha = 0.20f), CircleShape)
                .padding(if (selected) 4.dp else 3.dp)
                .clip(CircleShape).background(Color.White.copy(alpha = if (selected) 0.25f else 0.12f)), contentAlignment = Alignment.Center) {
                if (groupContent != null) groupContent()
                else if (!all) AvatarAsyncImage(avatar, null, Modifier.fillMaxSize(), name = avatarName, uid = uid)
                else Icon(Icons.Default.People, null, tint = Color.White,
                    modifier = Modifier.size(if (selected) 18.dp else 16.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(shortName, color = if (selected) selectionColor else Color.White.copy(alpha = 0.44f), fontSize = 16.sp,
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
        if (icon != null) Icon(icon, null, tint = iconTint, modifier = Modifier.size(23.dp))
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

package com.locket.app.feature.capture



import android.graphics.BitmapFactory
import android.Manifest
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.locket.app.core.media.PhotoEncodingStats
import com.locket.app.core.model.Friend
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.locketXCaptionPress
import com.locket.app.designsystem.theme.LOCKET_STREAK_HEX
import com.locket.app.designsystem.theme.LocketXStreakYellow
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.compactLabelSize
import com.locket.app.feature.camera.CameraScreen
import com.locket.app.feature.caption.CaptionKind
import com.locket.app.feature.caption.CaptionLocationData
import com.locket.app.feature.caption.CaptionMusic
import com.locket.app.core.model.CaptionOverlays
import com.locket.app.feature.caption.CaptionPickerSheet
import com.locket.app.feature.caption.CaptionSnapshot
import com.locket.app.feature.caption.CaptionWeather
import com.locket.app.feature.caption.CustomCaption
import com.locket.app.feature.caption.CustomCaptionSheet
import com.locket.app.feature.caption.DecorativePreset
import com.locket.app.feature.caption.LocationCaptionDialog
import com.locket.app.feature.caption.MusicCaptionDialog
import com.locket.app.feature.caption.extractCaptionColors
import com.locket.app.feature.caption.overlay
import com.locket.app.feature.chat.GroupAvatar
import com.locket.app.feature.moment.MomentOverlayPill
import com.locket.app.feature.moment.PollCaptionContent
import com.locket.app.feature.moment.gestureModifier
import com.locket.app.feature.moment.imageModifier
import com.locket.app.feature.moment.rememberPhotoZoom
import com.locket.app.feature.settings.openAppPermissionSettings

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
    photoEncodingStats: java.util.concurrent.atomic.AtomicReference<com.locket.app.core.media.PhotoEncodingStats?>? = null,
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
            android.util.Log.w("LocketXCamera", "Full-resolution preview unavailable", e)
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
            com.locket.app.core.model.CaptionOverlays.make("static_content", text, id, colors = colors,
                textColor = color, blur = null, icon = com.locket.app.core.model.CaptionOverlays.icon("emoji", emoji))
        val o = com.locket.app.core.model.CaptionOverlays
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
                com.locket.app.designsystem.components.reportFailure(e.message ?: "Không lấy được dữ liệu. Hãy bấm lại.")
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
                com.locket.app.designsystem.components.reportFailure(e.message ?: "Không lấy được vị trí. Hãy bấm lại.")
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
            else com.locket.app.designsystem.components.reportFailure(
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
                    com.locket.app.designsystem.components.reportFailure("Lỗi lưu: ${e.message}")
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
                    Text("Xong", color = LocketXYellow, fontWeight = FontWeight.Bold)
                }
            }
        },
        header = {
            Box(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 18.dp)) {
                Text(if (streakRecovery) "Khôi phục chuỗi" else "Gửi đến...", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold,
                    autoSize = compactLabelSize(23.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 48.dp))
                IconButton(
                    onClick = { saveLauncher.launch("LocketX_${System.currentTimeMillis()}.$saveExtension") },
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
                    Image(painter, "Ảnh chuẩn bị gửi", Modifier.fillMaxSize().then(photoZoom.imageModifier(cornerRadius = 0.dp)), contentScale = ContentScale.Crop)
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
                                .locketXCaptionPress(press)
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
                        Icon(Icons.Default.Crop, if (cropMode) "Chọn chú thích bằng vuốt" else "Chọn vùng ảnh", tint = if (cropMode) LocketXYellow else Color.White,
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
                        CaptionChip("Review", icon = Icons.Default.Star, iconTint = LocketXYellow) { close { choose(CaptionKind.REVIEW) } }
                        CaptionChip("Location", icon = Icons.Default.LocationOn) { close { choose(CaptionKind.LOCATION) } }
                        CaptionChip("Weather", weatherIcon = true) { close { choose(CaptionKind.WEATHER) } }
                        CaptionChip(time, clockIcon = true) { close { choose(CaptionKind.TIME) } }
                        if (streak > 0) CaptionChip(
                            streak.toString(), foreground = Color(0xFF1C1B1F),
                            icon = Icons.Default.LocalFireDepartment, iconTint = Color(0xFF1C1B1F),
                            gradient = Brush.verticalGradient(listOf(LocketXStreakYellow, LocketXStreakYellow))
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

package com.locket.app.feature.capture

import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.core.model.CaptionOverlay
import com.locket.app.designsystem.motion.locketXCaptionPress
import com.locket.app.feature.caption.starSignDecoration
import com.locket.app.designsystem.components.DialogAction

import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.Matrix
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.flow.first
import java.util.Locale
import com.locket.app.core.media.PhotoEncodingStats
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.LocketXMicroMotion
import com.locket.app.designsystem.motion.locketXPressScale
import com.locket.app.designsystem.motion.locketXSelectionBorder
import com.locket.app.designsystem.motion.locketXSelectionScale
import com.locket.app.designsystem.motion.rememberLocketXSelection
import com.locket.app.designsystem.motion.rememberLocketXStateColor
import com.locket.app.designsystem.theme.compactLabelSize
import com.locket.app.core.model.CaptionWeatherSymbol
import com.locket.app.feature.moment.CaptionClockIcon
import com.locket.app.feature.moment.CaptionIconSize
import com.locket.app.feature.moment.CaptionPillHeight
import com.locket.app.feature.moment.CaptionReviewBackground
import com.locket.app.feature.moment.CaptionReviewHorizontalPadding
import com.locket.app.feature.moment.CaptionReviewStarSize
import com.locket.app.feature.moment.CaptionWeatherIcon
import com.locket.app.feature.moment.MomentOverlayPill
import com.locket.app.feature.moment.OverlayReviewStar
import com.locket.app.feature.moment.captionMaterialBackground

/**
 * The outer camera/review slot owns the square geometry. TextureView fills
 * that slot and respects its rounded clipping; only the decoded image is
 * center-cropped. The local MP4 stays unchanged for saving and uploading.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun ReviewVideoFrame(file: File, thumbnail: Bitmap, modifier: Modifier = Modifier) {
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
                        com.locket.app.designsystem.components.reportFailure("Không phát được video")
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

@Composable
internal fun InlineCaptionEditor(text: String, onTextChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // Match the inactive MomentOverlayPill so focus does not change its
    // color, typography or size merely because the keyboard opens.
    val style = LocalTextStyle.current.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold,
        color = Color.White, textAlign = TextAlign.Center)
    BasicTextField(
        value = text,
        onValueChange = onTextChange,
        modifier = modifier.widthIn(max = 315.dp).clip(RoundedCornerShape(21.dp))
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

internal fun formatReviewRating(rating: Float): String =
    if (rating % 1f == 0f) rating.toInt().toString() else rating.toString()

/** A compact star pill expands upward inside the photo, never moving the review frame.
 * Keep the horizontal rating track identical in both states so a drag can cross
 * zero without changing its coordinate mapping. */
@Composable
internal fun ReviewCaptionEditor(
    rating: Float,
    comment: String,
    enabled: Boolean,
    onRatingChange: (Float) -> Unit,
    onWriteComment: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier.width(CaptionReviewStarSize * 5 + CaptionReviewHorizontalPadding * 2 + 8.dp).clip(RoundedCornerShape(20.dp))
            .background(CaptionReviewBackground),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ReviewRatingSelector(rating, enabled, onRatingChange)
        AnimatedVisibility(
            visible = rating > 0f,
            enter = expandVertically(
                animationSpec = tween(LocketXMicroMotion.PLACEMENT_MS),
                expandFrom = Alignment.Bottom
            ) + fadeIn(tween(LocketXMicroMotion.ENTER_MS)),
            exit = shrinkVertically(
                animationSpec = tween(LocketXMicroMotion.PLACEMENT_MS),
                shrinkTowards = Alignment.Bottom
            ) + fadeOut(tween(LocketXMicroMotion.STATE_MS))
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
internal fun ReviewRatingSelector(rating: Float, enabled: Boolean, onRatingChange: (Float) -> Unit) {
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
internal fun RecipientAvatar(
    name: String, avatar: String, selected: Boolean, all: Boolean, enabled: Boolean,
    itemWidth: androidx.compose.ui.unit.Dp, avatarName: String = name, uid: String = "",
    groupContent: (@Composable () -> Unit)? = null, onClick: () -> Unit
) {
    val shortName = if (all || groupContent != null) name else name.trim().substringBefore(' ')
    // Warm, pale selection highlight and neutral translucent surfaces like the reference.
    val selectionColor = Color(0xFFFFDF8B)
    val progress = rememberLocketXSelection(selected)
    val labelColor by rememberLocketXStateColor(if (selected) selectionColor else Color.White.copy(alpha = 0.44f))
    val surfaceColor by rememberLocketXStateColor(Color.White.copy(alpha = if (selected) 0.25f else 0.12f))
    val press = remember { MutableInteractionSource() }
    Column(Modifier.width(itemWidth).semantics { contentDescription = name }.clickable(enabled = enabled, interactionSource = press, indication = null, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(46.dp).locketXPressScale(press), contentAlignment = Alignment.Center) {
            Box(Modifier.size(44.dp)
                .locketXSelectionScale(progress, 35f / 44f, 1f)
                .locketXSelectionBorder(selected, CircleShape, selectionColor,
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
internal fun CaptionChip(
    label: String,
    background: Color = Color(0xFF2E2E2E),
    foreground: Color = Color.White,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    iconTint: Color = Color.White.copy(alpha = 0.80f),
    gradient: Brush? = null,
    clockIcon: Boolean = false,
    weatherIcon: Boolean = false,
    palette: List<Int>? = null,
    style: CaptionOverlay? = null,
    onClick: () -> Unit
) {
    val press = remember { MutableInteractionSource() }
    val brush = remember(style, gradient) {
        style?.colors?.takeIf { it.size >= 2 }?.let { stops ->
            Brush.verticalGradient(stops.map { Color(it) })
        } ?: gradient
    }
    Row(
        modifier = Modifier.locketXCaptionPress(press).clip(CircleShape)
            .then(if (brush != null) Modifier.background(brush) else Modifier.background(background))
            .starSignDecoration(style?.kind == "star_sign")
            .clickable(interactionSource = press, indication = null, onClick = onClick)
            .height(CaptionPillHeight).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (clockIcon) CaptionClockIcon(label, 23.sp)
        else if (weatherIcon) CaptionWeatherIcon(style?.weatherSymbol ?: CaptionWeatherSymbol.CLOUD, CaptionIconSize)
        else if (palette != null) Canvas(Modifier.size(CaptionIconSize)) {
            val radius = size.minDimension * 0.22f
            fun dot(index: Int, fallback: Color, x: Float, y: Float) {
                drawCircle(palette.getOrNull(index)?.let { Color(it) } ?: fallback, radius,
                    Offset(size.width * x, size.height * y))
            }
            dot(0, Color(0xFFFF647C), 0.5f, 0.25f)
            dot(2, Color(0xFFFFD25F), 0.26f, 0.72f)
            dot(4, Color(0xFF6BDCFF), 0.74f, 0.72f)
        }
        else if (icon != null) Icon(icon, null, tint = iconTint, modifier = Modifier.size(CaptionIconSize))
        Text(label, color = style?.let { Color(it.foreground) } ?: foreground, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            autoSize = compactLabelSize(17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun PhotoInfoDialog(
    bitmap: Bitmap, prepared: Deferred<ByteArray>?,
    captureDetails: String?,
    encodingStats: java.util.concurrent.atomic.AtomicReference<com.locket.app.core.media.PhotoEncodingStats?>?,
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
    LocketXDialog(onDismissRequest = onClose, title = { Text("Thông tin ảnh") },
        text = {
            Column(Modifier.fillMaxWidth(),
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
        }, confirmButton = { DialogAction(onClick = onClose) { Text("Đóng") } })
}

internal fun photoByteSize(bytes: Long): String =
    String.format(Locale.US, "%,d byte (%.2f KiB)", bytes, bytes / 1024.0)

/** Fixed-size send control: only its contents crossfade while an actual send is pending. */
@Composable
internal fun MomentSendButton(
    enabled: Boolean,
    posting: Boolean = false,
    description: String = "Gửi",
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {}
) {
    val press = remember { MutableInteractionSource() }
    Box(
        modifier.size(98.dp).clip(CircleShape)
            .background(Color.White.copy(alpha = 0.29f))
            .clickable(enabled = enabled && !posting, interactionSource = press, indication = null, onClick = onClick)
            .locketXPressScale(press),
        contentAlignment = Alignment.Center
    ) {
        androidx.compose.animation.Crossfade(targetState = posting, animationSpec = tween(120),
            modifier = Modifier.size(44.dp), label = "moment-send") { sending ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (sending) CircularProgressIndicator(color = Color.White, modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                else ReviewActionIcon(ReviewIcon.SEND, description,
                    Color.White, Modifier.size(44.dp))
            }
        }
    }
}

internal enum class ReviewIcon { DOWNLOAD, CLOSE, SEND, CAPTION }

@Composable
internal fun ReviewActionIcon(kind: ReviewIcon, description: String, tint: Color, modifier: Modifier) {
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

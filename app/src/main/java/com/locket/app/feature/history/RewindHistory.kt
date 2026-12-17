package com.locket.app.feature.history

import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Download
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.*
import com.locket.app.app.LocketXViewModel
import com.locket.app.feature.moment.MomentVideo
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.motion.LocketXAnimatedScreenDialog
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.compactLabelSize
import com.locket.app.feature.feed.momentPrefetchWindow
import com.locket.app.feature.feed.prefetchMomentWindow
import com.locket.app.core.media.PhotoRequestPurpose
import com.locket.app.core.media.photoRequest
import com.locket.app.feature.moment.MomentActionsSheet
import com.locket.app.feature.moment.MomentCaption
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
internal fun RewindCard(monthTitle: String, enabled: Boolean, onPlay: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(102.dp)
            .clip(RoundedCornerShape(30.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF222222), Color(0xFF51421C))))
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stars = listOf(.13f to .08f, .47f to .15f, .69f to .04f, .93f to .12f,
                .02f to .38f, .50f to .55f, .34f to .83f, .63f to .98f, .88f to .93f)
            stars.forEachIndexed { i, (x, y) ->
                val cx = x * size.width
                val cy = y * size.height
                val r = (if (i % 3 == 0) 10.dp else 6.dp).toPx()
                val star = Path().apply {
                    moveTo(cx, cy - r)
                    quadraticBezierTo(cx + r * .18f, cy - r * .18f, cx + r, cy)
                    quadraticBezierTo(cx + r * .18f, cy + r * .18f, cx, cy + r)
                    quadraticBezierTo(cx - r * .18f, cy + r * .18f, cx - r, cy)
                    quadraticBezierTo(cx - r * .18f, cy - r * .18f, cx, cy - r)
                    close()
                }
                drawPath(star, Color.White.copy(alpha = .10f))
            }
        }
        Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Rewind", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(monthTitle, color = Color.LightGray, fontSize = 13.sp)
            }
            Button(onClick = onPlay, enabled = enabled, shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow, contentColor = Color.Black),
                contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.height(44.dp)) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(22.dp))
                Spacer(Modifier.width(4.dp))
                Text("PLAY", fontSize = 17.sp, fontWeight = FontWeight.ExtraBold,
                        autoSize = compactLabelSize(17.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}

internal data class RewindOptions(
    val ownOnly: Boolean = false,
    val imageDurationMs: Long = 900L,
    val videoSpeed: Float = 1f
)

@Composable
internal fun RewindOptionsDialog(
    month: java.time.YearMonth,
    owner: String,
    loading: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onPlay: (RewindOptions) -> Unit
) {
    var options by remember(month, owner) { mutableStateOf(RewindOptions()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Tháng ${month.monthValue}/${month.year}", modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.Bold)
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, "Đóng")
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Nội dung", modifier = Modifier.weight(1f))
                    FilterChip(selected = !options.ownOnly, enabled = !loading,
                        onClick = { options = options.copy(ownOnly = false) }, label = { Text("Tất cả") })
                    FilterChip(selected = options.ownOnly, enabled = !loading,
                        onClick = { options = options.copy(ownOnly = true) }, label = { Text("Chỉ mình") })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Ảnh", modifier = Modifier.weight(1f))
                    Text((options.imageDurationMs / 1000f).toString().replace('.', ',') + "s",
                        color = LocketXYellow, fontWeight = FontWeight.Bold)
                }
                Slider(value = options.imageDurationMs / 100f, enabled = !loading,
                    onValueChange = { options = options.copy(imageDurationMs = kotlin.math.round(it).toLong().coerceIn(3L, 20L) * 100L) },
                    valueRange = 3f..20f, steps = 16,
                    colors = SliderDefaults.colors(thumbColor = LocketXYellow, activeTrackColor = LocketXYellow))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Video", modifier = Modifier.weight(1f))
                    Text(options.videoSpeed.toString().replace('.', ',') + "×",
                        color = LocketXYellow, fontWeight = FontWeight.Bold)
                }
                Slider(value = options.videoSpeed * 10f, enabled = !loading,
                    onValueChange = { options = options.copy(videoSpeed = kotlin.math.round(it).coerceIn(5f, 20f) / 10f) },
                    valueRange = 5f..20f, steps = 14,
                    colors = SliderDefaults.colors(thumbColor = LocketXYellow, activeTrackColor = LocketXYellow))
                if (error != null) com.locket.app.designsystem.components.FailureDetails(error,
                    color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(
                onClick = { onPlay(options) },
                enabled = !loading,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow, contentColor = Color.Black)
            ) {
                if (loading) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                } else {
                    Icon(Icons.Default.PlayArrow, null)
                    Spacer(Modifier.width(6.dp))
                }
                Text("Play")
            }
        }
    )
}

@Composable
internal fun RewindPlayer(allMoments: List<Moment>, month: java.time.YearMonth, owner: String,
    zone: java.time.ZoneId, options: RewindOptions, viewModel: LocketXViewModel, onDismiss: () -> Unit) {
    val playlist = allMoments
    val speed = options.videoSpeed
    var exportOpen by remember { mutableStateOf(false) }
    var actionsMoment by remember { mutableStateOf<Moment?>(null) }
    var page by remember(playlist) { mutableIntStateOf(0) }
    var playing by remember(playlist) { mutableStateOf(true) }
    val active = playlist[page]
    var ready by remember(active.id, playlist) { mutableStateOf(active.thumbnailUrl.isBlank()) }
    var failed by remember(active.id, playlist) { mutableStateOf(false) }
    var finished by remember(playlist) { mutableStateOf(false) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    var countdown by remember(playlist) { mutableIntStateOf(3) }
    LaunchedEffect(playlist, foreground) {
        if (foreground) {
            while (countdown > 0) {
                delay(1000L)
                countdown--
            }
        }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(playlist, page, foreground, countdown == 0, finished) {
        if (foreground && countdown == 0 && !finished && page > 0) {
            viewModel.prefetchMomentWindow(
                momentPrefetchWindow(playlist, page, (page + 1).coerceAtMost(playlist.lastIndex), true),
                context.resources.displayMetrics.widthPixels.coerceAtLeast(1))
        }
    }
    val video = active.videoUrl?.takeIf { it.isNotBlank() }
    fun next() {
        if (page < playlist.lastIndex) page++ else { finished = true; playing = false }
    }
    LaunchedEffect(active.id, ready, failed, playing, foreground, finished, speed, countdown == 0) {
        if (countdown > 0 || !playing || !foreground || finished) return@LaunchedEffect
        if (video == null && (ready || failed)) {
            delay(if (failed) 1500L else options.imageDurationMs)
            next()
        }
    }
    val showControls = !playing || finished
    fun togglePlayback() {
        if (finished) { page = 0; finished = false; playing = true }
        else if (failed && video != null) { playing = true; next() }
        else playing = !playing
    }
    val dateLabel = remember(active.timestampSeconds, zone) {
        val date = java.time.Instant.ofEpochSecond(active.timestampSeconds).atZone(zone).toLocalDate()
        val weekday = if (date.dayOfWeek.value == 7) "CHỦ NHẬT" else "THỨ ${date.dayOfWeek.value + 1}"
        "$weekday, THÁNG ${date.monthValue} ${date.dayOfMonth}"
    }
    LocketXAnimatedScreenDialog(onDismiss = onDismiss, vertical = false) { close, _ ->
        if (countdown > 0) {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                Text(countdown.toString(), color = Color.White, fontSize = 80.sp, fontWeight = FontWeight.Bold)
            }
        } else Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
                contentAlignment = Alignment.Center) {
                val side = minOf(maxWidth, maxHeight)
                Box(Modifier.size(side).clip(RoundedCornerShape(32.dp)).background(Color(0xFF202020))) {
                    key(active.id) {
                        if (active.thumbnailUrl.isNotBlank()) {
                            val context = androidx.compose.ui.platform.LocalContext.current
                            val size = context.resources.displayMetrics.widthPixels
                            val request = remember(context, active.thumbnailUrl, size) {
                                photoRequest(context, active.thumbnailUrl, size, PhotoRequestPurpose.Ui).build()
                            }
                            MediaAsyncImage(request, active.caption, Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                                onLoading = { ready = false; failed = false },
                                onSuccess = { ready = true; failed = false },
                                onError = { failed = true })
                        }
                        if (video != null && !finished) {
                            MomentVideo(video, Modifier.fillMaxSize(), autoPlay = playing && foreground, playbackSpeed = speed,
                                onFinished = { if (playing && foreground) next() },
                                onFailure = { failed = true; playing = false }, captionBlur = active.overlay?.blur)
                        }
                        if (failed) Text("Không tải được nội dung", color = Color.White, modifier = Modifier.align(Alignment.Center))
                        if (active.overlay != null || active.caption.isNotBlank())
                            MomentCaption(active, Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 42.dp))
                    }
                    Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .42f))))
                        .padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(dateLabel, color = Color.White.copy(alpha = .8f), fontSize = 12.sp,
                            fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Box(Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(Color.White.copy(alpha = .8f)),
                            contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Favorite, null, tint = Color.Black.copy(alpha = .75f), modifier = Modifier.size(13.dp))
                        }
                    }
                    // A Compose overlay receives taps even over the video TextureView.
                    Box(Modifier.matchParentSize().clickable(
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null,
                        onClickLabel = if (playing) "Tạm dừng Rewind" else "Tiếp tục Rewind",
                        onClick = { togglePlayback() }
                    ), contentAlignment = Alignment.Center) {
                        if (showControls) Box(Modifier.size(64.dp).clip(CircleShape)
                            .background(Color.Black.copy(alpha = .55f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(40.dp))
                        }
                    }
                }
            }
            if (showControls) {
                Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding()
                    .background(Color.Black.copy(alpha = .72f)).padding(horizontal = 18.dp, vertical = 8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Rewind", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            Text("Tháng ${month.monthValue}/${month.year}", color = Color.LightGray, fontSize = 13.sp)
                        }
                        IconButton(onClick = { playing = false; exportOpen = true }, enabled = playlist.size >= 2) {
                            Icon(Icons.Default.Share, "Xuất video", tint = Color.White)
                        }
                        IconButton(onClick = close) { Icon(Icons.Default.Close, "Đóng", tint = Color.White) }
                    }
                    Slider(value = page.toFloat(), onValueChange = {
                        val target = it.toInt().coerceIn(0, playlist.lastIndex)
                        if (page != target) { page = target; finished = false }
                    }, valueRange = 0f..playlist.lastIndex.coerceAtLeast(1).toFloat(),
                        enabled = playlist.size > 1, modifier = Modifier.fillMaxWidth(),
                        colors = SliderDefaults.colors(thumbColor = LocketXYellow, activeTrackColor = LocketXYellow))
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                    .background(Color.Black.copy(alpha = .72f)).padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${page + 1} / ${playlist.size}", color = Color.LightGray, fontSize = 13.sp)
                    Row(Modifier.padding(top = 12.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        IconButton(onClick = { if (page > 0) { page--; finished = false } }, enabled = page > 0) {
                            Icon(Icons.Default.SkipPrevious, "Trước", tint = Color.White)
                        }
                        FilledIconButton(onClick = { togglePlayback() }, colors = IconButtonDefaults.filledIconButtonColors(containerColor = LocketXYellow, contentColor = Color.Black)) {
                            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Tạm dừng" else "Phát")
                        }
                        IconButton(onClick = { next() }, enabled = page < playlist.lastIndex) {
                            Icon(Icons.Default.SkipNext, "Tiếp", tint = Color.White)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(onClick = { actionsMoment = active }) {
                            Icon(Icons.Default.Download, null, tint = Color.White)
                            Spacer(Modifier.width(6.dp))
                            Text(if (video == null) "Lưu / chia sẻ ảnh" else "Lưu / chia sẻ video", color = Color.White)
                        }
                        TextButton(onClick = { exportOpen = true }, enabled = playlist.size >= 2) {
                            Icon(Icons.Default.Share, null, tint = Color.White)
                            Spacer(Modifier.width(6.dp))
                            Text("Xuất Rewind", color = Color.White)
                        }
                    }
                }
            }
        }
    }
    if (exportOpen) RewindExportDialog(playlist, month, speed, options.imageDurationMs, onDismiss = { exportOpen = false })
    actionsMoment?.let { moment ->
        MomentActionsSheet(moment, own = moment.userUid == owner, onDismiss = { actionsMoment = null },
            onAction = {}, shareOnly = true, compact = true)
    }
}

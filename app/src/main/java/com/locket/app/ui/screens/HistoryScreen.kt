package com.locket.app.ui.screens

import com.locket.app.ui.components.photoRequest
import com.locket.app.ui.components.LocalTabMediaActive
import com.locket.app.ui.momentPrefetchWindow
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Download
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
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
import androidx.compose.material.icons.filled.AccessTime
import coil.request.ImageRequest
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.locket.app.ui.components.MediaAsyncImage
import com.locket.app.model.Moment
import com.locket.app.model.decodeBirthday
import kotlinx.coroutines.delay
import com.locket.app.ui.LocketViewModel
import com.locket.app.ui.MomentVideo
import com.locket.app.ui.components.liquidGlassEffect
import com.locket.app.ui.components.LocketProfileAvatar
import com.locket.app.ui.theme.*
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun HistoryScreen(
    viewModel: LocketViewModel,
    onNavigate: (String) -> Unit,
    onOpenProfile: () -> Unit,
    sharedProfileAvatar: Boolean = false,
    tabActive: Boolean = true
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val canLoad = tabActive && LocalTabMediaActive.current
    val sharedIndex by viewModel.momentIndex.collectAsState()
    val currentUser by viewModel.currentUser.collectAsState()
    val friends by viewModel.friends.collectAsState()
    val birthdayIds = remember(friends) { friends.map { it.uid }.distinct().sorted() }
    var sharedBirthdays by remember(currentUser.uid, birthdayIds) {
        mutableStateOf(viewModel.cachedCalendarBirthdays(currentUser.uid, birthdayIds))
    }
    LaunchedEffect(currentUser.uid, birthdayIds, canLoad) {
        if (!canLoad || currentUser.uid.isBlank() || birthdayIds.isEmpty()) return@LaunchedEffect
        while (true) {
            val snapshot = viewModel.calendarBirthdays(currentUser.uid, birthdayIds)
            sharedBirthdays = snapshot.values
            delay((snapshot.expiresAt - System.currentTimeMillis()).coerceAtLeast(1000L))
        }
    }
    val birthdays = remember(currentUser, friends, sharedBirthdays) {
        buildList {
            decodeBirthday(currentUser.birthdayMdd)?.let {
                add(CalendarBirthday("Bạn", currentUser.profilePictureUrl, it, true))
            }
            friends.distinctBy { it.uid }.forEach { friend ->
                decodeBirthday(sharedBirthdays[friend.uid])?.let {
                    add(CalendarBirthday(friend.displayName.ifBlank { friend.username }, friend.avatarUrl, it, uid = friend.uid))
                }
            }
        }.groupBy { it.date.monthValue }
    }
    val todayAndZone = rememberHistoryDate(tabActive)
    val (today, zone) = todayAndZone
    LaunchedEffect(zone, tabActive) { if (tabActive) viewModel.updateMomentIndexZone(zone) }
    val index = remember(sharedIndex, currentUser.uid) { HistoryIndex(sharedIndex, currentUser.uid) }
    val moments = index.moments
    val uploadPreviews by viewModel.uploadPreviews.collectAsState()
    val visibleUploads = remember(uploadPreviews, index, currentUser.uid) {
        uploadPreviews.filter { row -> row.owner == currentUser.uid &&
            (row.status == LocketViewModel.UploadPreviewStatus.FAILED || moments.none(row::matches)) }
    }
    val historyLoading by viewModel.ownHistoryLoading.collectAsState()
    val historyHasMore by viewModel.ownHistoryHasMore.collectAsState()
    val historyError by viewModel.ownHistoryError.collectAsState()
    val coveredThrough by viewModel.displayOwnCoveredThrough.collectAsState()
    var viewingMoment by remember(currentUser.uid) { mutableStateOf<Moment?>(null) }
    var rewindMonth by remember(currentUser.uid) { mutableStateOf<java.time.YearMonth?>(null) }
    var rewindMoments by remember(currentUser.uid, rewindMonth) { mutableStateOf<List<Moment>?>(null) }
    var rewindError by remember(currentUser.uid, rewindMonth) { mutableStateOf<String?>(null) }
    var rewindAttempt by remember(currentUser.uid, rewindMonth) { mutableIntStateOf(0) }
    var rewindOptions by remember(currentUser.uid, rewindMonth) { mutableStateOf<RewindOptions?>(null) }
    LaunchedEffect(currentUser.uid, rewindMonth, zone, rewindAttempt, tabActive, canLoad) {
        val month = rewindMonth ?: return@LaunchedEffect
        if (!tabActive) { rewindMonth = null; return@LaunchedEffect }
        if (!canLoad) return@LaunchedEffect
        rewindMoments = null
        rewindError = null
        try {
            rewindMoments = viewModel.loadMonthlyRewind(currentUser.uid, month, zone, refresh = rewindAttempt > 0)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { rewindError = e.message ?: "Không tải được Rewind" }
    }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()

    val currentMonth = java.time.YearMonth.from(today)
    val oldestOwnMonth = index.oldestMonth
    val defaultStart = currentMonth.minusMonths(14)
    val firstMonth = minOf(defaultStart, oldestOwnMonth ?: defaultStart)
    val calendarMonths = remember(firstMonth, currentMonth) {
        val months = mutableListOf<CalendarMonthData>()
        var month = firstMonth
        while (month <= currentMonth) {
            months.add(CalendarMonthData(month.year, month.monthValue,
                "Tháng ${month.monthValue} ${month.year}", month.lengthOfMonth()))
            month = month.plusMonths(1)
        }
        months
    }
    // Old -> new, open at the current month and stats, just like the reference.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = calendarMonths.lastIndex)
    val totalCount by remember(viewModel, currentUser.uid) {
        viewModel.observeOwnMomentCount(currentUser.uid)
    }.collectAsState(initial = null)
    val serverHasMore by viewModel.serverOwnHistoryHasMore.collectAsState()
    // Complete the server cursor without materializing old rows into the UI index.
    LaunchedEffect(tabActive, lifecycleState, currentUser.uid, serverHasMore, historyLoading, historyError) {
        if (tabActive && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) &&
            currentUser.uid.isNotBlank() && serverHasMore && !historyLoading && historyError == null) {
            delay(350)
            viewModel.loadOwnHistory(countOnly = true)
        }
    }
    val streakState by remember(viewModel, currentUser.uid, today, zone) {
        viewModel.observeOwnStreak(currentUser.uid, today, zone)
    }.collectAsState(LocketViewModel.OwnStreakDisplay(0, false))
    val streak = streakState.count
    val serverCoverage by viewModel.ownHistoryCoveredThrough.collectAsState()
    val visibleOldest = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String
    val oldestVisibleMonth = visibleOldest?.let { key -> calendarMonths.firstOrNull { "${it.year}-${it.month}" == key } }
        ?: calendarMonths.last()
    // The Memories reference uses a consistent warm journal palette, even for empty months.
    // Keep it local to History; the feed and full-screen photo viewer retain their ambient tint.
    val ambient = AmbientPalette(Color(0xFF251E16), Color(0xFF2D251A), Color(0xFF251D14))
    val cellPx = (context.resources.displayMetrics.widthPixels / 8).coerceAtLeast(1)
    LaunchedEffect(oldestVisibleMonth, index, cellPx, canLoad) {
        if (!canLoad) return@LaunchedEffect
        val monthIndex = calendarMonths.indexOf(oldestVisibleMonth)
        val months = calendarMonths.subList((monthIndex - 1).coerceAtLeast(0), (monthIndex + 2).coerceAtMost(calendarMonths.size))
        val urls = months.asReversed().asSequence().flatMap { month ->
            (1..month.daysCount).mapNotNull { day -> index.moment(month.year, month.month, day)?.thumbnailUrl }
        }
        viewModel.prefetchThumbnailWindow(urls.distinct().take(7).toList(), cellPx)
    }
    val neededTs = remember(oldestVisibleMonth, zone) { monthStart(oldestVisibleMonth, zone) }
    val needsMore = tabActive && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && viewModel.isLoggedIn && historyHasMore && historyError == null &&
        (coveredThrough == null || coveredThrough!! >= neededTs)
    LaunchedEffect(needsMore, historyLoading, historyError, coveredThrough) {
        if (needsMore && !historyLoading) viewModel.loadOwnHistory()
    }


    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ambient.brush())
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(top = ScrollUnderTabHeaderTopPadding, bottom = 88.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
        ) {
            // Month Cards
            items(calendarMonths, key = { "${it.year}-${it.month}" }) { monthData ->
                val monthLoading = historyHasMore && historyError == null &&
                    (coveredThrough == null || coveredThrough!! >= monthStart(monthData, zone))
                val month = java.time.YearMonth.of(monthData.year, monthData.month)
                val playRewind: () -> Unit = { rewindMonth = month }
                MonthCardDynamic(
                    monthData = monthData,
                    historyIndex = index,
                    birthdays = birthdays[monthData.month].orEmpty().groupBy { it.date.dayOfMonth },
                    today = today,
                    isLoading = monthLoading,
                    onMomentClick = { viewingMoment = it },
                    onTodayAddClick = { onNavigate("camera") },
                    onRewindPlay = if (month < currentMonth) playRewind else null,
                    rewindEnabled = currentUser.uid.isNotBlank()
                )
                MemoryConnector()
                if (month == currentMonth) {
                    if (visibleUploads.isNotEmpty()) {
                        PendingMomentPreviews(visibleUploads, viewModel, tabActive && lifecycleState.isAtLeast(Lifecycle.State.RESUMED))
                        MemoryConnector()
                    }
                    RewindCard(monthData.monthTitle, enabled = currentUser.uid.isNotBlank(), onPlay = playRewind)
                    MemoryConnector()
                }
            }
            if (historyError != null) {
                item(key = "history-error") {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        com.locket.app.ui.components.FailureDetails(historyError.orEmpty(), color = LocketRed, fontSize = 13.sp, onRetry = { viewModel.loadOwnHistory() })
                    }
                }
            }

            // Stats Pill: "💛 {totalCount} Locket | 🔥 {streak} ngày chuỗi"
            item {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF372D23))
                        .padding(horizontal = 14.dp, vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Default.Favorite, contentDescription = null, tint = Color(0xFFFFDE83), modifier = Modifier.size(21.dp))
                    Text(
                        text = totalCount?.let { if (serverHasMore) "$it+ Locket" else "$it Locket" } ?: "— Locket",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Box(Modifier.width(1.dp).height(18.dp).background(Color.White.copy(alpha = 0.15f)))
                    Icon(Icons.Default.LocalFireDepartment, contentDescription = null, tint = Color(0xFFFFDE83), modifier = Modifier.size(21.dp))
                    Text(
                        text = if (!streakState.authoritative && serverHasMore && (serverCoverage == null || serverCoverage!! >= today.minusDays(streak.toLong() + 1).atStartOfDay(zone).toEpochSecond())) "Đang tải" else "$streak ngày chuỗi",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        ScrollUnderTabHeader("Kỷ niệm", ambient.top, currentUser.profilePictureUrl, onOpenProfile, sharedProfileAvatar)

        rewindMonth?.let { month ->
            val playlist = rewindMoments
            val dismiss = { rewindMonth = null }
            val options = rewindOptions
            if (options != null && !playlist.isNullOrEmpty()) {
                val selected = remember(playlist, options, currentUser.uid) {
                    if (options.ownOnly) playlist.filter { it.userUid == currentUser.uid } else playlist
                }
                if (selected.isNotEmpty()) RewindPlayer(selected, month, currentUser.uid, zone, options, onDismiss = dismiss)
                else RewindOptionsDialog(month, playlist, currentUser.uid, rewindError, { rewindAttempt++ }, dismiss) { rewindOptions = it }
            } else {
                RewindOptionsDialog(month, playlist, currentUser.uid, rewindError, { rewindAttempt++ }, dismiss) { rewindOptions = it }
            }
        }

        // Memory Full-Screen Viewer Dialog
        viewingMoment?.takeIf { tabActive }?.let { moment ->
            MemoryDetailDialog(
                viewModel = viewModel,
                moment = moment,
                onDismiss = { viewingMoment = null },
                onReact = { emoji ->
                    viewModel.reactToMoment(moment.id, moment.userUid, emoji)
                },
                historyMoments = moments,
                hasMore = historyHasMore,
                loadingOlder = historyLoading,
                historyError = historyError,
                onLoadOlder = { viewModel.loadOwnHistory() },
                onDelete = { target, globally, done ->
                    viewModel.deleteMoment(target, globally, onSuccess = {
                        done()
                        viewingMoment = null
                    }, onError = { error ->
                        done()
                        com.locket.app.ui.components.reportFailure(error)
                    })
                }
            )
        }
    }
}


@Composable
internal fun PendingMomentPreviews(
    uploads: List<LocketViewModel.UploadPreview>, viewModel: LocketViewModel, animate: Boolean
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var discardId by remember { mutableStateOf<Long?>(null) }
    val failures by viewModel.momentUploadFailures.collectAsState()
    androidx.compose.foundation.lazy.LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(uploads, key = { it.id }) { row ->
            val failed = row.status == LocketViewModel.UploadPreviewStatus.FAILED
            val confirmed = row.status == LocketViewModel.UploadPreviewStatus.CONFIRMED
            Column(Modifier.width(144.dp).clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF372D23)).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val image = if (confirmed) row.remoteUrl else row.thumbnail
                val request = remember(image) { ImageRequest.Builder(context).data(image)
                    .diskCachePolicy(coil.request.CachePolicy.DISABLED)
                    .memoryCachePolicy(coil.request.CachePolicy.DISABLED).build() }
                MediaAsyncImage(model = request, contentDescription = row.caption.ifBlank { "Ảnh đang gửi" },
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(Color(0xFF251E16)),
                    contentScale = ContentScale.Crop)
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically) {
                    if (!failed && !confirmed && animate) {
                        CircularProgressIndicator(Modifier.size(13.dp), color = Color.White, strokeWidth = 2.dp)
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(if (failed) "Chưa gửi" else if (confirmed) "Đã gửi" else "Đang gửi…",
                        color = if (failed) Color(0xFFFF9999) else Color.White, fontSize = 13.sp,
                        maxLines = 1, autoSize = compactLabelSize(13.sp))
                }
                if (row.caption.isNotBlank()) Text(row.caption, color = Color.White, fontSize = 12.sp,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (failed) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(onClick = { viewModel.retryMomentUpload(row.id) }, contentPadding = PaddingValues(0.dp)) {
                            Text(if (row.mayHavePosted) "Kiểm tra" else "Gửi tiếp", color = Color(0xFFFFDE83), fontSize = 12.sp, maxLines = 1, autoSize = compactLabelSize(12.sp))
                        }
                        TextButton(onClick = { discardId = row.id }, contentPadding = PaddingValues(0.dp)) {
                            Text("Xóa", color = Color(0xFFFF9999), fontSize = 12.sp)
                        }
                    }
                    failures.firstOrNull { it.id == row.id }?.let { failure ->
                        if (failure.mayHavePosted) Text("Chưa xác nhận", fontSize = 11.sp, color = Color.LightGray, maxLines = 1)
                    }
                }
            }
        }
    }
    discardId?.let { id ->
        AlertDialog(onDismissRequest = { discardId = null }, title = { Text("Xóa ảnh tạm?") },
            text = { Text("Chỉ xóa ảnh trên máy và yêu cầu gửi đang lưu. Ảnh đã đăng lên máy chủ (nếu có) không bị xóa.") },
            confirmButton = { TextButton(onClick = { discardId = null; viewModel.discardMomentUpload(id) }) { Text("Xóa") } },
            dismissButton = { TextButton(onClick = { discardId = null }) { Text("Hủy") } })
    }
}

@Composable
private fun RewindCard(monthTitle: String, enabled: Boolean, onPlay: () -> Unit) {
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
                colors = ButtonDefaults.buttonColors(containerColor = LocketYellow, contentColor = Color.Black),
                contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.height(44.dp)) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(22.dp))
                Spacer(Modifier.width(4.dp))
                Text("PLAY", fontSize = 17.sp, fontWeight = FontWeight.ExtraBold,
                        autoSize = compactLabelSize(17.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}

private data class RewindOptions(
    val ownOnly: Boolean = false,
    val imageDurationMs: Long = 900L,
    val videoSpeed: Float = 1f
)

@Composable
private fun RewindOptionsDialog(
    month: java.time.YearMonth,
    moments: List<Moment>?,
    owner: String,
    error: String?,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onPlay: (RewindOptions) -> Unit
) {
    var options by remember(month, owner) { mutableStateOf(RewindOptions()) }
    val ownCount = moments?.count { it.userUid == owner }
    val count = if (options.ownOnly) ownCount else moments?.size
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Rewind · Tháng ${month.monthValue}/${month.year}") },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Nội dung", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !options.ownOnly, onClick = { options = options.copy(ownOnly = false) },
                        label = { Text("Tất cả") })
                    FilterChip(selected = options.ownOnly, onClick = { options = options.copy(ownOnly = true) },
                        enabled = ownCount == null || ownCount > 0, label = { Text("Chỉ mình") })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Thời gian mỗi ảnh", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text((options.imageDurationMs / 1000f).toString().replace('.', ',') + "s", color = LocketYellow, fontWeight = FontWeight.Bold)
                }
                Slider(value = options.imageDurationMs / 100f,
                    onValueChange = { options = options.copy(imageDurationMs = kotlin.math.round(it).toLong().coerceIn(3L, 20L) * 100L) },
                    valueRange = 3f..20f, steps = 16,
                    colors = SliderDefaults.colors(thumbColor = LocketYellow, activeTrackColor = LocketYellow))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("0,3s", style = MaterialTheme.typography.labelSmall)
                    Text("2,0s", style = MaterialTheme.typography.labelSmall)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Tốc độ video", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text(options.videoSpeed.toString().replace('.', ',') + "×", color = LocketYellow, fontWeight = FontWeight.Bold)
                }
                Slider(value = options.videoSpeed * 10f,
                    onValueChange = { options = options.copy(videoSpeed = kotlin.math.round(it).coerceIn(5f, 20f) / 10f) },
                    valueRange = 5f..20f, steps = 14,
                    colors = SliderDefaults.colors(thumbColor = LocketYellow, activeTrackColor = LocketYellow))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("0,5×", style = MaterialTheme.typography.labelSmall)
                    Text("2,0×", style = MaterialTheme.typography.labelSmall)
                }
                when {
                    error != null -> com.locket.app.ui.components.FailureDetails(error, color = MaterialTheme.colorScheme.error, onRetry = onRetry)
                    moments == null -> Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(22.dp))
                        Text("Đang lấy kỷ niệm…")
                    }
                    count == 0 -> Text("Không có Locket phù hợp trong tháng này.")
                    else -> Text("$count Locket", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (error == null && moments?.isEmpty() == true) TextButton(onClick = onRetry) { Text("Thử lại") }
            }
        },
        confirmButton = {
            Button(onClick = { onPlay(options) }, enabled = (count ?: 0) > 0 && error == null,
                colors = ButtonDefaults.buttonColors(containerColor = LocketYellow, contentColor = Color.Black)) {
                Icon(Icons.Default.PlayArrow, null)
                Text("Phát Rewind")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy") } })
}

@Composable
private fun RewindPlayer(allMoments: List<Moment>, month: java.time.YearMonth, owner: String,
    zone: java.time.ZoneId, options: RewindOptions, onDismiss: () -> Unit) {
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
    val video = active.videoUrl?.takeIf { it.isNotBlank() }
    fun next() {
        if (page < playlist.lastIndex) page++ else { finished = true; playing = false }
    }
    LaunchedEffect(active.id, ready, failed, playing, foreground, finished, speed) {
        if (!playing || !foreground || finished) return@LaunchedEffect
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
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
                contentAlignment = Alignment.Center) {
                val side = minOf(maxWidth, maxHeight)
                Box(Modifier.size(side).clip(RoundedCornerShape(32.dp)).background(Color(0xFF202020))) {
                    key(active.id) {
                        if (active.thumbnailUrl.isNotBlank()) {
                            val context = androidx.compose.ui.platform.LocalContext.current
                            val size = context.resources.displayMetrics.widthPixels
                            val request = remember(context, active.thumbnailUrl, size) {
                                photoRequest(context, active.thumbnailUrl, size).build()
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
                        IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Đóng", tint = Color.White) }
                    }
                    Slider(value = page.toFloat(), onValueChange = {
                        val target = it.toInt().coerceIn(0, playlist.lastIndex)
                        if (page != target) { page = target; finished = false }
                    }, valueRange = 0f..playlist.lastIndex.coerceAtLeast(1).toFloat(),
                        enabled = playlist.size > 1, modifier = Modifier.fillMaxWidth(),
                        colors = SliderDefaults.colors(thumbColor = LocketYellow, activeTrackColor = LocketYellow))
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
                        FilledIconButton(onClick = { togglePlayback() }, colors = IconButtonDefaults.filledIconButtonColors(containerColor = LocketYellow, contentColor = Color.Black)) {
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


data class CalendarMonthData(
    val year: Int,
    val month: Int,
    val monthTitle: String,
    val daysCount: Int
)

@Composable
private fun MonthCardDynamic(
    monthData: CalendarMonthData,
    historyIndex: HistoryIndex,
    birthdays: Map<Int, List<CalendarBirthday>>,
    today: java.time.LocalDate,
    isLoading: Boolean = false,
    onMomentClick: (Moment) -> Unit,
    onTodayAddClick: () -> Unit,
    onRewindPlay: (() -> Unit)? = null,
    rewindEnabled: Boolean = true
) {
    val cardColor = Color(0xFF372E27)
    val headerColor = Color(0xFF473E35)
    val dayColor = Color(0xFF4B423B)
    val dotColor = Color(0xFF4B423B)
    val todayColor = Color(0xFFFFDE83)
    val isCurrentMonth = today.year == monthData.year && today.monthValue == monthData.month
    val todayDay = today.dayOfMonth

    val firstDate = java.time.LocalDate.of(monthData.year, monthData.month, 1)
    // Sunday-first calendar, as in the reference (Sunday = 0, Saturday = 6).
    val offset = firstDate.dayOfWeek.value % 7
    val rows = (offset + monthData.daysCount + 6) / 7
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp)
            .clip(RoundedCornerShape(24.dp)).background(cardColor)
    ) {
        Row(Modifier.fillMaxWidth().background(headerColor).heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(monthData.monthTitle, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f))
            if (onRewindPlay != null) {
                FilledIconButton(onClick = onRewindPlay, enabled = rewindEnabled,
                    modifier = Modifier.size(36.dp), shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = LocketYellow, contentColor = Color.Black)) {
                    Icon(Icons.Default.PlayArrow, "Phát Rewind ${monthData.monthTitle}", modifier = Modifier.size(22.dp))
                }
            }
        }
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(rows) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(7) { col ->
                        val day = row * 7 + col - offset + 1
                        val valid = day in 1..monthData.daysCount
                        val ownMoment = if (valid) historyIndex.moment(monthData.year, monthData.month, day) else null
                        val isToday = isCurrentMonth && day == todayDay
                        val future = isCurrentMonth && day > todayDay
                        val holiday = when {
                            monthData.month == 10 && day == 31 -> "🎃"
                            monthData.month == 12 && day == 25 -> "🎁"
                            monthData.month == 1 && day == 1 -> "🎆"
                            else -> null
                        }
                        Box(Modifier.weight(1f).aspectRatio(1f), contentAlignment = Alignment.Center) {
                            when {
                                !valid -> Unit
                                ownMoment != null -> MediaAsyncImage(rememberCalendarPhotoRequest(ownMoment.thumbnailUrl), null,
                                    Modifier.fillMaxSize().clip(RoundedCornerShape(11.dp)).background(dayColor)
                                        .clickable { onMomentClick(ownMoment) }, contentScale = ContentScale.Crop)
                                isToday -> Box(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF5A4A30)).border(3.dp, todayColor, RoundedCornerShape(10.dp))
                                    .clickable(onClick = onTodayAddClick), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Add, "Thêm khoảnh khắc", tint = todayColor, modifier = Modifier.size(24.dp))
                                }
                                isLoading || future -> Box(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(dayColor))
                                holiday != null -> Text(holiday, fontSize = 20.sp)
                                else -> Box(Modifier.size(12.dp).background(dotColor, CircleShape))
                            }
                            val dayBirthdays = if (valid) birthdays[day].orEmpty() else emptyList()
                            if (dayBirthdays.isNotEmpty()) {
                                val hasOtherContent = ownMoment != null || isToday || holiday != null
                                if (!hasOtherContent) Box(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(dayColor))
                                CalendarBirthdayBadge(
                                    dayBirthdays, compact = hasOtherContent,
                                    modifier = Modifier.align(if (hasOtherContent) Alignment.BottomEnd else Alignment.Center)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class CalendarBirthday(
    val name: String, val avatar: String, val date: java.time.MonthDay, val own: Boolean = false, val uid: String = ""
)

private val birthdayBadgeShape = androidx.compose.foundation.shape.GenericShape { size, _ ->
    for (i in 0..96) {
        val angle = i * 2.0 * Math.PI / 96.0
        val radius = (0.44 + 0.045 * kotlin.math.cos(angle * 8)) * minOf(size.width, size.height)
        val x = size.width / 2 + (radius * kotlin.math.cos(angle)).toFloat()
        val y = size.height / 2 + (radius * kotlin.math.sin(angle)).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

@Composable
private fun CalendarBirthdayBadge(people: List<CalendarBirthday>, compact: Boolean, modifier: Modifier = Modifier) {
    var expanded by remember(people) { mutableStateOf(false) }
    val first = people.first()
    Box(modifier) {
        Box(Modifier.size(if (compact) 22.dp else 34.dp)
            .clip(birthdayBadgeShape).background(Color(0xFF6B5744))
            .border(1.5.dp, Color(0xFFFFDE83), birthdayBadgeShape)
            .clickable(onClickLabel = "Xem sinh nhật") { expanded = true }, contentAlignment = Alignment.Center) {
            if (first.own) Text("🎂", fontSize = if (compact) 12.sp else 20.sp)
            else com.locket.app.ui.components.AvatarAsyncImage(
                first.avatar, "Sinh nhật của ${first.name}",
                Modifier.fillMaxSize().padding(2.dp).clip(birthdayBadgeShape), name = first.name, uid = first.uid
            )
        }
        if (people.size > 1) Text("+${people.size - 1}", color = Color(0xFF251E16), fontSize = 9.sp,
            fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.BottomEnd)
                .background(Color(0xFFFFDE83), RoundedCornerShape(6.dp)).padding(horizontal = 2.dp))
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            people.forEach { person ->
                DropdownMenuItem(
                    text = { Text(if (person.own) "Sinh nhật của bạn!" else "Sinh nhật của ${person.name}!") },
                    leadingIcon = {
                        if (!person.own) com.locket.app.ui.components.AvatarAsyncImage(
                            person.avatar, null, Modifier.size(28.dp).clip(CircleShape),
                            name = person.name, uid = person.uid
                        ) else Text("🎂")
                    },
                    onClick = { expanded = false }
                )
            }
        }
    }
}

private fun monthStart(month: CalendarMonthData, zone: java.time.ZoneId): Long =
    java.time.LocalDate.of(month.year, month.month, 1).atStartOfDay(zone).toEpochSecond()

@Composable
internal fun rememberHistoryDate(active: Boolean = true): Pair<java.time.LocalDate, java.time.ZoneId> {
    val context = androidx.compose.ui.platform.LocalContext.current
    fun currentDate(): Pair<java.time.LocalDate, java.time.ZoneId> {
        val zone = java.time.ZoneId.systemDefault()
        return java.time.LocalDate.now(zone) to zone
    }
    var date by remember { mutableStateOf(currentDate()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    if (active) androidx.compose.runtime.DisposableEffect(context, lifecycle) {
        date = currentDate()
        val lifecycleObserver = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) date = currentDate()
        }
        lifecycle.addObserver(lifecycleObserver)
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                date = currentDate()
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_DATE_CHANGED)
            addAction(android.content.Intent.ACTION_TIMEZONE_CHANGED)
            addAction(android.content.Intent.ACTION_TIME_CHANGED)
        }
        androidx.core.content.ContextCompat.registerReceiver(
            context, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose {
            lifecycle.removeObserver(lifecycleObserver)
            context.unregisterReceiver(receiver)
        }
    }
    return date
}

@Composable
private fun MemoryConnector() {
    val connectorColor = Color(0xFF595046)
    Canvas(Modifier.padding(vertical = 8.dp).size(width = 46.dp, height = 16.dp)) {
        val line = Path().apply {
            moveTo(0f, size.height * 0.15f)
            cubicTo(size.width * 0.25f, size.height, size.width * 0.75f, 0f, size.width, size.height * 0.85f)
        }
        drawPath(line, connectorColor, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()))))
    }
}

@Composable
fun MemoryDetailDialog(
    viewModel: LocketViewModel,
    moment: Moment,
    onDismiss: () -> Unit,
    onReact: (String) -> Unit,
    historyMoments: List<Moment> = emptyList(),
    hasMore: Boolean = false,
    loadingOlder: Boolean = false,
    historyError: String? = null,
    onLoadOlder: () -> Unit = {},
    onDelete: ((Moment, Boolean, () -> Unit) -> Unit)? = null
) {
    val photos = remember(moment, historyMoments) { historyPhotos(historyMoments, moment) }
    val initialPage = remember(photos, moment.id) { photos.indexOfFirst { it.id == moment.id }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = initialPage) { photos.size }
    val scope = rememberCoroutineScope()
    val active = photos[pager.settledPage.coerceIn(0, photos.lastIndex)]
    val showViewCount by viewModel.showViewCount.collectAsState()
    val currentUser by viewModel.currentUser.collectAsState()
    val canShowActivity = showViewCount && currentUser.uid.isNotBlank() && active.userUid == currentUser.uid
    // Request just the settled moment; the existing Home activity component
    // reuses the same per-moment viewer cache and refreshes on opening.
    val mediaActive = LocalTabMediaActive.current
    LaunchedEffect(active.id, canShowActivity, mediaActive) {
        if (mediaActive && canShowActivity && viewModel.momentViewers.value[active.id] == null) {
            viewModel.refreshMomentViews(active)
        }
    }
    val date = remember(active.timestampSeconds) {
        Calendar.getInstance().apply { timeInMillis = active.timestampSeconds * 1000 }
    }
    val time = remember(active.timestampSeconds) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(active.timestampSeconds * 1000))
    }
    var share by remember(active.id) { mutableStateOf(false) }
    var delete by remember(active.id) { mutableStateOf(false) }
    var deleting by remember(active.id) { mutableStateOf(false) }
    var zoom by remember(active.id) { mutableFloatStateOf(1f) }
    var pan by remember(active.id) { mutableStateOf(Offset.Zero) }
    var thumbDragging by remember { mutableStateOf(false) }
    val moving = pager.isScrollInProgress || thumbDragging || kotlin.math.abs(pager.currentPageOffsetFraction) > 0.001f
    LaunchedEffect(active.id) {
        zoom = 1f
        pan = Offset.Zero
    }
    LaunchedEffect(pager.currentPage, photos.size, hasMore, loadingOlder, historyError, mediaActive) {
        if (mediaActive && hasMore && !loadingOlder && historyError == null && pager.currentPage >= (photos.size - 5).coerceAtLeast(0)) onLoadOlder()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds()) {
            if (active.thumbnailUrl.isNotBlank()) MemoryBackdrop(active.thumbnailUrl)
            BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                val viewportWidth = maxWidth
                // Reserve space for the activity chip above the filmstrip on compact displays.
                val activityLimit = if (canShowActivity) (maxHeight - 320.dp).coerceAtLeast(1.dp) else maxHeight
                val photoSize = minOf(viewportWidth - 48.dp, maxHeight * 0.48f, activityLimit).coerceAtLeast(1.dp)
                val imagePx = with(androidx.compose.ui.platform.LocalDensity.current) { photoSize.roundToPx().coerceAtLeast(1) }
                val thumbnailPx = with(androidx.compose.ui.platform.LocalDensity.current) { 60.dp.roundToPx() }
                val imageContext = androidx.compose.ui.platform.LocalContext.current
                var previousPage by remember(pager) { mutableIntStateOf(pager.currentPage) }
                var forward by remember(pager) { mutableStateOf(true) }
                val current = pager.currentPage
                val target = pager.targetPage
                val direction = if (target != current) target - current else current - previousPage
                val window = momentPrefetchWindow(photos, current, target, if (direction == 0) forward else direction > 0)
                SideEffect {
                    if (direction != 0) forward = direction > 0
                    previousPage = current
                }
                LaunchedEffect(window, imagePx, mediaActive) {
                    if (mediaActive) viewModel.prefetchMomentWindow(window, imagePx)
                }
                Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp).height(58.dp)) {
                    IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterStart).size(44.dp)) {
                        Icon(Icons.Default.Close, "Đóng", tint = Color.White, modifier = Modifier.size(32.dp))
                    }
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(date.get(Calendar.YEAR).toString(), color = Color.White.copy(alpha = 0.60f),
                            fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text("${date.get(Calendar.DAY_OF_MONTH)} tháng ${date.get(Calendar.MONTH) + 1}",
                            color = Color.White.copy(alpha = 0.90f), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    }
                    IconButton(onClick = { share = true }, enabled = !moving, modifier = Modifier.align(Alignment.CenterEnd).size(44.dp)) {
                        Icon(Icons.Default.Share, "Chia sẻ", tint = Color.White.copy(alpha = 0.90f), modifier = Modifier.size(26.dp))
                    }
                }

                Column(Modifier.align(Alignment.Center).offset(y = (if (canShowActivity) -3 else -31).dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth().height(photoSize),
                        pageSize = PageSize.Fixed(photoSize),
                        contentPadding = PaddingValues(horizontal = (viewportWidth - photoSize) / 2),
                        pageSpacing = 16.dp,
                        beyondViewportPageCount = 1,
                        key = { photos[it].id },
                        userScrollEnabled = zoom <= 1f && !share && !delete && !thumbDragging) { page ->
                        val photo = photos[page]
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(photoSize).graphicsLayer {
                                val distance = kotlin.math.abs((pager.currentPage - page) + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                                scaleY = 1f - 0.28f * distance
                            }.clip(RoundedCornerShape(46.dp))
                                .background(Color(0xFF1E1E20))) {
                                val selected = page == pager.settledPage
                                var posterLoading by remember(photo.thumbnailUrl) { mutableStateOf(true) }
                                MediaAsyncImage(remember(photo.thumbnailUrl, imagePx) { photoRequest(imageContext, photo.thumbnailUrl, imagePx).build() }, photo.caption,
                                    Modifier.fillMaxSize()
                                        .then(if (selected && photo.videoUrl.isNullOrBlank()) Modifier.pointerInput(photo.id) {
                                            awaitEachGesture {
                                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                                var ownsGesture = false
                                                do {
                                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                                    val fingers = event.changes.count { it.pressed }
                                                    if (fingers >= 2 || zoom > 1f) ownsGesture = true
                                                    if (ownsGesture && fingers > 0) {
                                                        val next = (zoom * event.calculateZoom()).coerceIn(1f, 4f)
                                                        val limitX = size.width * (next - 1f) / 2f
                                                        val limitY = size.height * (next - 1f) / 2f
                                                        val moved = pan + event.calculatePan()
                                                        pan = Offset(moved.x.coerceIn(-limitX, limitX), moved.y.coerceIn(-limitY, limitY))
                                                        zoom = next
                                                        event.changes.forEach { it.consume() }
                                                    }
                                                } while (event.changes.any { it.pressed })
                                            }
                                        }.graphicsLayer {
                                            scaleX = zoom; scaleY = zoom
                                            translationX = pan.x; translationY = pan.y
                                        } else Modifier),
                                    contentScale = ContentScale.Crop,
                                    onLoading = { posterLoading = true },
                                    onSuccess = { posterLoading = false },
                                    onError = { posterLoading = false })
                                if (selected && !moving && !posterLoading && !photo.videoUrl.isNullOrBlank()) {
                                    MomentVideo(photo.videoUrl, Modifier.fillMaxSize(), captionBlur = photo.overlay?.blur)
                                }
                                if (!moving && (zoom <= 1f || !selected)) {
                                    val photoTime = remember(photo.timestampSeconds) {
                                        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(photo.timestampSeconds * 1000))
                                    }
                                    if (photo.overlay != null || photo.caption.isNotBlank()) {
                                        MomentCaption(photo, Modifier.align(Alignment.BottomCenter).padding(horizontal = 20.dp, vertical = 20.dp))
                                    } else {
                                        Row(Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp, vertical = 24.dp)
                                            .background(Color.Black.copy(alpha = 0.44f), CircleShape)
                                            .padding(horizontal = 13.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Icon(Icons.Default.AccessTime, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(18.dp))
                                            Text(photoTime, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                                if (selected && zoom > 1f) {
                                    Text("1×", color = Color.White, modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.5f))
                                        .clickable { zoom = 1f; pan = Offset.Zero }.padding(8.dp))
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(time, color = Color.White.copy(alpha = 0.38f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    if (canShowActivity) {
                        // Keep the slot fixed during swipes and zooms; never show another photo's viewers.
                        if (!moving && zoom <= 1f && !share && !delete) {
                            key(active.id) { OwnMomentActivityBar(viewModel, active) }
                        } else Spacer(Modifier.height(56.dp))
                    }
                }

                if (historyError != null && pager.currentPage >= (photos.size - 3).coerceAtLeast(0)) {
                    TextButton(onClick = onLoadOlder, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 86.dp)) { Text("Thử tải ảnh cũ", color = Color.White) }
                }
                // One scroll position drives both carousels. The outline is
                // a stationary overlay, not a border attached to a moving item.
                val slotWidth = viewportWidth / 5
                val dragRatio = (photoSize + 16.dp) / slotWidth
                val dragState = rememberDraggableState { delta ->
                    pager.dispatchRawDelta(-delta * dragRatio)
                }
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 23.dp)
                    .height(60.dp).clipToBounds()
                    .draggable(
                        state = dragState,
                        orientation = Orientation.Horizontal,
                        enabled = photos.size > 1 && zoom <= 1f && !share && !delete,
                        onDragStarted = {
                            pager.stopScroll()
                            thumbDragging = true
                        },
                        onDragStopped = { velocity ->
                            try {
                                val direction = when {
                                    velocity < -600f -> 1
                                    velocity > 600f -> -1
                                    else -> 0
                                }
                                val target = (pager.currentPage + direction).coerceIn(0, photos.lastIndex)
                                pager.animateScrollToPage(target)
                            } finally {
                                thumbDragging = false
                            }
                        }
                    ), contentAlignment = Alignment.Center) {
                    val first = (pager.currentPage - 3).coerceAtLeast(0)
                    val last = (pager.currentPage + 3).coerceAtMost(photos.lastIndex)
                    for (index in first..last) {
                        val photo = photos[index]
                        key(photo.id) {
                            val position = index - pager.currentPage - pager.currentPageOffsetFraction
                            val distance = kotlin.math.abs(position)
                            val thumbSize = when {
                                distance < 1f -> (50f - 9f * distance).dp
                                distance < 2f -> (41f - 9f * (distance - 1f)).dp
                                else -> 32.dp
                            }
                            Box(Modifier.offset(x = slotWidth * position).size(60.dp),
                                contentAlignment = Alignment.Center) {
                                MediaAsyncImage(remember(photo.thumbnailUrl, thumbnailPx) { photoRequest(imageContext, photo.thumbnailUrl, thumbnailPx).build() }, "Ảnh kỷ niệm",
                                    Modifier.size(thumbSize).clip(RoundedCornerShape(if (distance < 0.5f) 12.dp else 9.dp))
                                        .clickable(enabled = !share && !delete) {
                                            zoom = 1f; pan = Offset.Zero
                                            scope.launch { pager.animateScrollToPage(index) }
                                        }, contentScale = ContentScale.Crop)
                            }
                        }
                    }
                    Box(Modifier.size(60.dp)
                        .border(3.dp, Color.White.copy(alpha = 0.90f), RoundedCornerShape(18.dp)))
                }
            }
        }

        if (share) {
            MomentActionsSheet(active, own = true, onDismiss = { share = false },
                onAction = { action -> share = false; if (action == "delete") delete = true },
                shareOnly = onDelete == null, compact = true)
        }
        if (delete && onDelete != null) {
            DeleteMomentDialog(
                title = if (active.videoUrl.isNullOrBlank()) "Xóa ảnh?" else "Xóa video?",
                busy = deleting,
                onDismiss = { delete = false }
            ) { globally ->
                deleting = true
                onDelete(active, globally) { deleting = false; delete = false }
            }
        }
    }
}


@Composable
private fun MemoryBackdrop(url: String) {
    AmbientBackground(url, AmbientMode.MEMORY)
}

@Composable
private fun rememberCalendarPhotoRequest(url: String): ImageRequest {
    val context = androidx.compose.ui.platform.LocalContext.current
    val size = (context.resources.displayMetrics.widthPixels / 8).coerceAtLeast(1)
    return remember(context, url, size) { photoRequest(context, url, size).build() }
}

/** The original Memories scroll-under header geometry, also used by Conversations. */
internal val ScrollUnderTabHeaderTopPadding = 96.dp

@Composable
internal fun BoxScope.ScrollUnderTabHeader(
    title: String,
    topRampColor: Color,
    avatarUrl: String,
    onOpenProfile: () -> Unit,
    sharedProfileAvatar: Boolean
) {
    // Always draw the page-local ramp; the persistent scaffold draws the
    // shared title and avatar above it when running inside the main pager.
    Box(Modifier.fillMaxWidth().align(Alignment.TopCenter)
        .background(Brush.verticalGradient(listOf(topRampColor, topRampColor.copy(alpha = 0.88f), Color.Transparent)))
        .statusBarsPadding().padding(horizontal = 24.dp, vertical = 10.dp).height(46.dp)) {
        if (!sharedProfileAvatar) {
            Text(title, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold,
                autoSize = compactLabelSize(21.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 48.dp))
            LocketProfileAvatar(avatarUrl, onOpenProfile, Modifier.align(Alignment.CenterEnd))
        }
    }
}

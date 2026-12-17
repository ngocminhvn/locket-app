package com.locket.app.ui.screens

import com.locket.app.ui.components.LocketMicroMotion
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawWithCache
import com.locket.app.ui.components.LocketAnimatedScreenDialog
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import com.locket.app.ui.components.locketSmallEntrance

import com.locket.app.ui.components.photoRequest
import com.locket.app.ui.components.PhotoRequestPurpose
import com.locket.app.ui.components.LocalTabMediaActive
import com.locket.app.ui.momentPrefetchWindow
import com.locket.app.ui.MomentPrefetchWindow
import coil3.imageLoader
import coil3.request.SuccessResult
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.locket.app.ui.components.locketPressScale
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
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.first
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import coil3.request.ImageRequest
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.PopupPositionProvider
import com.locket.app.ui.components.MediaAsyncImage
import com.locket.app.model.Moment
import com.locket.app.model.decodeBirthday
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import com.locket.app.ui.LocketViewModel
import com.locket.app.ui.MomentVideo
import com.locket.app.ui.components.liquidGlassEffect
import com.locket.app.ui.components.LocketProfileAvatar
import com.locket.app.ui.theme.*
import java.text.SimpleDateFormat
import java.util.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun HistoryScreen(
    viewModel: LocketViewModel,
    onNavigate: (String) -> Unit,
    onOpenProfile: () -> Unit,
    sharedProfileAvatar: Boolean = false,
    tabActive: Boolean = true
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val rootView = androidx.compose.ui.platform.LocalView.current
    val canLoad = tabActive && LocalTabMediaActive.current
    val sharedIndex by viewModel.momentIndex.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val friends by viewModel.friends.collectAsStateWithLifecycle()
    val birthdayIds = remember(friends) { friends.map { it.uid }.distinct().sorted() }
    var sharedBirthdays by remember(currentUser.uid, birthdayIds) {
        mutableStateOf(viewModel.cachedCalendarBirthdays(currentUser.uid, birthdayIds))
    }
    LaunchedEffect(currentUser.uid, canLoad) {
        if (canLoad && currentUser.uid.isNotBlank()) viewModel.ensureCalendarOwnBirthday(currentUser.uid)
    }
    LaunchedEffect(currentUser.uid, birthdayIds, canLoad) {
        if (!canLoad || currentUser.uid.isBlank() || birthdayIds.isEmpty()) return@LaunchedEffect
        // Refresh on opening the calendar or a friend-list change; no repeating timer.
        sharedBirthdays = viewModel.calendarBirthdays(currentUser.uid, birthdayIds).values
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
    val uploadPreviews by viewModel.uploadPreviews.collectAsStateWithLifecycle()
    val visibleUploads = remember(uploadPreviews, index, currentUser.uid) {
        uploadPreviews.filter { row -> row.owner == currentUser.uid &&
            (row.status == LocketViewModel.UploadPreviewStatus.FAILED || moments.none(row::matches)) }
    }
    val historyLoading by viewModel.ownHistoryLoading.collectAsStateWithLifecycle()
    val historyHasMore by viewModel.ownHistoryHasMore.collectAsStateWithLifecycle()
    val historyError by viewModel.ownHistoryError.collectAsStateWithLifecycle()
    var historyLoadTimedOut by remember(historyError, historyHasMore) { mutableStateOf(false) }
    val coveredThrough by viewModel.displayOwnCoveredThrough.collectAsStateWithLifecycle()
    // One timeout for the visible history, rather than a timer/animation for every cell.
    LaunchedEffect(canLoad, currentUser.uid, historyHasMore, historyError, coveredThrough, historyLoadTimedOut) {
        if (canLoad && currentUser.uid.isNotBlank() && historyHasMore && historyError == null && !historyLoadTimedOut) {
            kotlinx.coroutines.delay(8_000L)
            historyLoadTimedOut = true
        }
    }
    var viewingMoment by remember(currentUser.uid) { mutableStateOf<Moment?>(null) }
    var viewingOrigin by remember(currentUser.uid) { mutableStateOf<Rect?>(null) }
    var rewindMonth by remember(currentUser.uid) { mutableStateOf<java.time.YearMonth?>(null) }
    var rewindMoments by remember(currentUser.uid, rewindMonth) { mutableStateOf<List<Moment>?>(null) }
    var rewindError by remember(currentUser.uid, rewindMonth) { mutableStateOf<String?>(null) }
    var rewindAttempt by remember(currentUser.uid, rewindMonth) { mutableIntStateOf(0) }
    var rewindOptions by remember(currentUser.uid, rewindMonth) { mutableStateOf<RewindOptions?>(null) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val rewindForeground = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val rewindReady = rewindMoments != null
    LaunchedEffect(currentUser.uid, rewindMonth, zone, rewindAttempt, rewindOptions, tabActive, canLoad, rewindForeground) {
        val month = rewindMonth ?: return@LaunchedEffect
        if (!tabActive) { rewindMonth = null; return@LaunchedEffect }
        val options = rewindOptions ?: return@LaunchedEffect
        if (!canLoad || !rewindForeground || rewindReady) return@LaunchedEffect
        rewindError = null
        try {
            val all = viewModel.loadMonthlyRewind(currentUser.uid, month, zone, refresh = rewindAttempt > 1)
            val selected = if (options.ownOnly) all.filter { it.userUid == currentUser.uid } else all
            check(selected.isNotEmpty()) { "Không có Locket phù hợp trong tháng này." }
            val sizePx = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val first = selected.first()
            // Confirm the first still is actually decodable, then warm a bounded startup window.
            if (first.videoUrl.isNullOrBlank()) {
                check(first.thumbnailUrl.isNotBlank()) { "Không tải được ảnh đầu tiên" }
                check(context.imageLoader.execute(photoRequest(context, first.thumbnailUrl, sizePx, PhotoRequestPurpose.Ui).build()) is SuccessResult) {
                    "Không tải được ảnh đầu tiên"
                }
            }
            val startup = selected.take(5)
            viewModel.prefetchMomentWindow(MomentPrefetchWindow(
                photos = startup.drop(1).take(2).map { it.thumbnailUrl }.filter(String::isNotBlank).distinct(),
                video = startup.firstNotNullOfOrNull { it.videoUrl?.takeIf(String::isNotBlank) },
                diskPhotos = startup.drop(3).map { it.thumbnailUrl }.filter(String::isNotBlank).distinct()
            ), sizePx)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            rewindMoments = selected
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            rewindError = e.message ?: "Không tải được Rewind"
            rewindOptions = null
        }
    }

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
    // Older months prepend as history loads back to the first moment; keep
    // the month on screen anchored instead of jumping by the prepended count.
    var previousFirstMonth by remember(currentUser.uid) { mutableStateOf<java.time.YearMonth?>(null) }
    LaunchedEffect(firstMonth) {
        val previous = previousFirstMonth
        previousFirstMonth = firstMonth
        if (previous != null && firstMonth < previous) {
            val delta = java.time.temporal.ChronoUnit.MONTHS.between(firstMonth, previous).toInt()
            if (delta > 0) listState.scrollToItem(
                listState.firstVisibleItemIndex + delta, listState.firstVisibleItemScrollOffset)
        }
    }
    val totalCount by remember(viewModel, currentUser.uid) {
        viewModel.observeOwnMomentCount(currentUser.uid)
    }.collectAsStateWithLifecycle(initialValue = null)
    val serverHasMore by viewModel.serverOwnHistoryHasMore.collectAsStateWithLifecycle()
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
    }.collectAsStateWithLifecycle(LocketViewModel.OwnStreakDisplay(0, false))
    val streak = streakState.count
    val serverCoverage by viewModel.ownHistoryCoveredThrough.collectAsStateWithLifecycle()
    val visibleOldest = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String
    val oldestVisibleMonth = visibleOldest?.let { key -> calendarMonths.firstOrNull { "${it.year}-${it.month}" == key } }
        ?: calendarMonths.last()
    val sharedAmbient = LocalMainAmbient.current
    val ambient = sharedAmbient ?: AmbientPalette(Color(0xFF251E16), Color(0xFF2D251A), Color(0xFF251D14))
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
    // Load own history all the way back to the first moment, like the
    // original: the calendar extends as older months arrive instead of
    // stopping at the default 15-month window.
    val needsMore = tabActive && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && viewModel.isLoggedIn && historyHasMore && historyError == null
    LaunchedEffect(needsMore, historyLoading, historyError) {
        if (needsMore && !historyLoading) viewModel.loadOwnHistory()
    }
    // One retry per tab entry after a failed page, instead of staying capped
    // behind an error item at the far end of the list.
    LaunchedEffect(tabActive, currentUser.uid) {
        if (tabActive && historyError != null && historyHasMore && !historyLoading) {
            viewModel.loadOwnHistory()
        }
    }


    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (sharedAmbient == null) Modifier.ambientBackground { ambient } else Modifier)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(top = ScrollUnderTabHeaderTopPadding, bottom = 88.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
        ) {
            if (historyError != null || historyLoadTimedOut) {
                item(key = "history-error") {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        com.locket.app.ui.components.FailureDetails(
                            historyError ?: "Tải lịch sử quá lâu",
                            color = LocketRed,
                            fontSize = 13.sp,
                            onRetry = {
                                historyLoadTimedOut = false
                                viewModel.loadOwnHistory()
                            }
                        )
                    }
                }
            }
            // Month Cards
            items(calendarMonths, key = { "${it.year}-${it.month}" }) { monthData ->
                val monthLoading = historyHasMore &&
                    (coveredThrough == null || coveredThrough!! >= monthStart(monthData, zone))
                val month = java.time.YearMonth.of(monthData.year, monthData.month)
                val playRewind: () -> Unit = { rewindMonth = month }
                MonthCardDynamic(
                    monthData = monthData,
                    historyIndex = index,
                    birthdays = birthdays[monthData.month].orEmpty().groupBy { it.date.dayOfMonth },
                    today = today,
                    isLoading = monthLoading,
                    onMomentClick = { moment, origin -> viewingOrigin = origin; viewingMoment = moment },
                    onTodayAddClick = { onNavigate("camera") },
                    onRewindPlay = if (month < currentMonth) playRewind else null,
                    rewindEnabled = currentUser.uid.isNotBlank(),
                    ambientBase = ambient.middle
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
            // Stats Pill: "💛 {totalCount} Locket | 🔥 {streak} ngày chuỗi"
            item {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White.copy(alpha = 0.07f))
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
                        text = if (!streakState.authoritative && serverHasMore && (serverCoverage == null || serverCoverage!! >= today.minusDays(streak.toLong() + 1).atStartOfDay(zone).toEpochSecond())) "— ngày chuỗi" else "$streak ngày chuỗi",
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
                RewindPlayer(playlist, month, currentUser.uid, zone, options, viewModel, onDismiss = dismiss)
            } else {
                RewindOptionsDialog(month, currentUser.uid, loading = options != null,
                    error = rewindError, onDismiss = dismiss) {
                    if (rewindOptions == null) {
                        rewindError = null
                        rewindAttempt++
                        rewindOptions = it
                    }
                }
            }
        }

        // Memory Full-Screen Viewer Dialog
        viewingMoment?.takeIf { tabActive }?.let { moment ->
            MemoryDetailDialog(
                viewModel = viewModel,
                moment = moment,
                sourceBounds = viewingOrigin,
                onDismiss = { viewingMoment = null; viewingOrigin = null },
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
    uploads: List<LocketViewModel.UploadPreview>, viewModel: LocketViewModel, animate: Boolean,
    tileSize: Dp = 136.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 24.dp)
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var discardId by remember { mutableStateOf<Long?>(null) }
    androidx.compose.foundation.lazy.LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(uploads, key = { it.id }) { row ->
            val failed = row.status == LocketViewModel.UploadPreviewStatus.FAILED
            val confirmed = row.status == LocketViewModel.UploadPreviewStatus.CONFIRMED
            val uncertain = failed && row.mayHavePosted
            val label = when {
                uncertain -> "Chưa rõ"
                failed -> "Chờ gửi"
                confirmed -> "Đã gửi"
                else -> "Đang gửi"
            }
            val description = if (uncertain) "Chưa xác nhận lần đăng trước" else label
            val image = if (confirmed) row.remoteUrl else row.thumbnail
            val request = remember(image) { ImageRequest.Builder(context).data(image)
                .diskCachePolicy(coil3.request.CachePolicy.DISABLED)
                .memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build() }
            Box(Modifier.size(tileSize).clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF251E16))) {
                MediaAsyncImage(model = request, contentDescription = row.caption.ifBlank { "Moment" },
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Row(Modifier.align(Alignment.TopStart).padding(5.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.82f))
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .clearAndSetSemantics { contentDescription = description },
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val tint = if (failed) LocketYellow else Color.White
                    if (!failed && !confirmed && animate) {
                        CircularProgressIndicator(Modifier.size(12.dp), color = tint, strokeWidth = 1.5.dp)
                    } else {
                        Icon(when {
                            uncertain -> Icons.Default.HelpOutline
                            failed -> Icons.Default.Schedule
                            confirmed -> Icons.Default.Check
                            else -> Icons.Default.CloudUpload
                        }, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
                    }
                    Text(label, color = tint, fontSize = 11.sp, maxLines = 1,
                        autoSize = compactLabelSize(11.sp))
                }
                if (failed) {
                    Row(Modifier.align(Alignment.BottomEnd).padding(2.dp)) {
                        PendingMomentAction(
                            if (uncertain) Icons.Default.Search else Icons.Default.Refresh,
                            if (uncertain) "Kiểm tra lần đăng trước" else "Gửi tiếp",
                            LocketYellow
                        ) { viewModel.retryMomentUpload(row.id) }
                        PendingMomentAction(Icons.Default.DeleteOutline, "Xóa khỏi hàng đợi", Color.White) {
                            discardId = row.id
                        }
                    }
                }
            }
        }
    }
    discardId?.takeIf { id -> uploads.any { it.id == id && it.status == LocketViewModel.UploadPreviewStatus.FAILED } }?.let { id ->
        AlertDialog(onDismissRequest = { discardId = null }, title = { Text("Xóa khỏi hàng đợi?") },
            text = { Text("Không xóa Moment đã đăng.") },
            confirmButton = { TextButton(onClick = { discardId = null; viewModel.discardMomentUpload(id) }) { Text("Xóa") } },
            dismissButton = { TextButton(onClick = { discardId = null }) { Text("Hủy") } })
    }
}

@Composable
private fun PendingMomentAction(
    icon: ImageVector, label: String, tint: Color, onClick: () -> Unit
) {
    val press = remember { MutableInteractionSource() }
    Box(Modifier.size(48.dp).clickable(interactionSource = press, indication = null,
        role = Role.Button, onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(34.dp).locketPressScale(press).clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.82f)), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(19.dp))
        }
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
                        color = LocketYellow, fontWeight = FontWeight.Bold)
                }
                Slider(value = options.imageDurationMs / 100f, enabled = !loading,
                    onValueChange = { options = options.copy(imageDurationMs = kotlin.math.round(it).toLong().coerceIn(3L, 20L) * 100L) },
                    valueRange = 3f..20f, steps = 16,
                    colors = SliderDefaults.colors(thumbColor = LocketYellow, activeTrackColor = LocketYellow))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Video", modifier = Modifier.weight(1f))
                    Text(options.videoSpeed.toString().replace('.', ',') + "×",
                        color = LocketYellow, fontWeight = FontWeight.Bold)
                }
                Slider(value = options.videoSpeed * 10f, enabled = !loading,
                    onValueChange = { options = options.copy(videoSpeed = kotlin.math.round(it).coerceIn(5f, 20f) / 10f) },
                    valueRange = 5f..20f, steps = 14,
                    colors = SliderDefaults.colors(thumbColor = LocketYellow, activeTrackColor = LocketYellow))
                if (error != null) com.locket.app.ui.components.FailureDetails(error,
                    color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(
                onClick = { onPlay(options) },
                enabled = !loading,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = LocketYellow, contentColor = Color.Black)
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
private fun RewindPlayer(allMoments: List<Moment>, month: java.time.YearMonth, owner: String,
    zone: java.time.ZoneId, options: RewindOptions, viewModel: LocketViewModel, onDismiss: () -> Unit) {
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
    LocketAnimatedScreenDialog(onDismiss = onDismiss, vertical = false) { close, _ ->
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
    onMomentClick: (Moment, Rect?) -> Unit,
    onTodayAddClick: () -> Unit,
    onRewindPlay: (() -> Unit)? = null,
    rewindEnabled: Boolean = true,
    ambientBase: Color
) {
    val cardColor = Color.White.copy(alpha = 0.07f)
    val headerColor = Color.White.copy(alpha = 0.08f)
    val dayColor = Color.White.copy(alpha = 0.09f)
    val dotColor = dayColor
    val todayColor = Color(0xFFFFDE83)
    val isCurrentMonth = today.year == monthData.year && today.monthValue == monthData.month
    val todayDay = today.dayOfMonth

    val firstDate = java.time.LocalDate.of(monthData.year, monthData.month, 1)
    // Sunday-first calendar, as in the reference (Sunday = 0, Saturday = 6).
    val offset = firstDate.dayOfWeek.value % 7
    val rows = (offset + monthData.daysCount + 6) / 7
    val holidays = remember(firstDate) { MemoryCalendarHolidays.forMonth(firstDate) }
    var selectedEvent by remember(firstDate) { mutableStateOf<CalendarEventInfo?>(null) }
    var eventClosing by remember(firstDate) { mutableStateOf(false) }
    val eventAlpha = remember(firstDate) { Animatable(0f) }
    LaunchedEffect(selectedEvent, eventClosing) {
        if (selectedEvent == null) {
            eventAlpha.snapTo(0f)
        } else if (eventClosing) {
            eventAlpha.animateTo(0f, tween(LocketMicroMotion.POPUP_EXIT_MS))
            selectedEvent = null
            eventClosing = false
        } else {
            eventAlpha.animateTo(1f, tween(LocketMicroMotion.ENTER_MS))
            delay(2600L - LocketMicroMotion.ENTER_MS)
            eventClosing = true
        }
    }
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
        BoxWithConstraints(Modifier.padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 16.dp).fillMaxWidth()) {
            val gridWidthPx = constraints.maxWidth
            val gridDensity = LocalDensity.current
            val gapPx = with(gridDensity) { 6.dp.roundToPx() }
            // Match Row's equal-weight pixel distribution, including its rounding remainder.
            val cellSpace = (gridWidthPx - gapPx * 6).coerceAtLeast(7)
            val roundedCell = (cellSpace / 7f).roundToInt()
            val remainder = cellSpace - roundedCell * 7
            val cellWidths = remember(cellSpace) {
                List(7) { index ->
                    roundedCell + if (index < kotlin.math.abs(remainder)) remainder.compareTo(0) else 0
                }
            }
            val cellHeightPx = cellWidths.maxOrNull() ?: roundedCell
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(rows) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(7) { col ->
                        val day = row * 7 + col - offset + 1
                        val valid = day in 1..monthData.daysCount
                        val ownMoment = if (valid) historyIndex.moment(monthData.year, monthData.month, day) else null
                        val isToday = isCurrentMonth && day == todayDay
                        val future = isCurrentMonth && day > todayDay
                        val holiday = if (valid) holidays[day] else null
                        val dayBirthdays = if (valid) birthdays[day].orEmpty() else emptyList()
                        val birthday = dayBirthdays.isNotEmpty()
                        val ownBirthday = dayBirthdays.any { it.own }
                        val primaryEmoji = if (birthday) "🎂" else holiday?.emoji
                        val birthdayTitle = dayBirthdays.takeIf { it.isNotEmpty() }?.joinToString {
                            if (it.own) "Sinh nhật của bạn" else "Sinh nhật của ${it.name}"
                        }
                        val eventTitle = listOfNotNull(birthdayTitle, holiday?.name).joinToString(" · ")
                        val eventEmoji = if (birthday) "🎂" else holiday?.emoji
                        val eventInfo = eventEmoji?.let { emoji ->
                            CalendarEventInfo(emoji, eventTitle, monthData.monthTitle + " · ngày $day")
                        }
                        val eventDescription = eventTitle
                        Box(
                            Modifier.weight(1f).aspectRatio(1f)
                                .zIndex(if (eventInfo != null && selectedEvent == eventInfo) 2f else 0f),
                            contentAlignment = Alignment.Center
                        ) {
                            val shape = RoundedCornerShape(11.dp)
                            when {
                                !valid -> Unit
                                ownMoment != null -> {
                                    val bounds = remember(ownMoment.id) { arrayOfNulls<Rect>(1) }
                                    MediaAsyncImage(rememberCalendarPhotoRequest(ownMoment.thumbnailUrl),
                                        eventDescription.takeIf { it.isNotBlank() },
                                        Modifier.fillMaxSize().clip(shape).background(dayColor)
                                            .onGloballyPositioned { coordinates ->
                                                val origin = coordinates.localToScreen(Offset.Zero)
                                                bounds[0] = if (origin.x.isFinite() && origin.y.isFinite())
                                                    Rect(origin.x, origin.y, origin.x + coordinates.size.width,
                                                        origin.y + coordinates.size.height) else null
                                            }
                                            .clickable { onMomentClick(ownMoment, bounds[0]) }, contentScale = ContentScale.Crop)
                                }
                                isToday -> Box(Modifier.fillMaxSize().clip(shape)
                                    .background(todayColor.copy(alpha = 0.12f)).border(3.dp, todayColor, shape)
                                    .clickable(
                                        onClickLabel = if (eventInfo != null) "Xem sự kiện: $eventTitle" else "Thêm khoảnh khắc",
                                        onClick = { if (eventInfo != null) selectedEvent = eventInfo else onTodayAddClick() }
                                    ),
                                    contentAlignment = Alignment.Center) {
                                    if (primaryEmoji != null) {
                                        CalendarEventEmoji(primaryEmoji, eventDescription, compact = false)
                                    } else Icon(Icons.Default.Add, "Thêm khoảnh khắc", tint = todayColor, modifier = Modifier.size(24.dp))
                                }
                                primaryEmoji != null -> Box(
                                    Modifier.fillMaxSize().clip(shape).then(
                                        if (ownBirthday) Modifier.background(todayColor.copy(alpha = 0.10f))
                                            .border(1.dp, todayColor.copy(alpha = 0.65f), shape)
                                        else Modifier
                                    ).clickable { eventInfo?.let { selectedEvent = it } }, contentAlignment = Alignment.Center
                                ) {
                                    CalendarEventEmoji(primaryEmoji, eventDescription, compact = false)
                                }
                                future -> Box(Modifier.fillMaxSize().clip(shape).background(dayColor))
                                isLoading -> Box(Modifier.fillMaxSize().clip(shape).background(Color.White.copy(alpha = 0.08f)))
                                else -> Box(Modifier.size(12.dp).background(dotColor, CircleShape))
                            }
                            // Decoration only: never intercept the Moment or capture tap.
                            if (ownMoment != null && primaryEmoji != null) {
                                CalendarEventEmoji(primaryEmoji, null, compact = true,
                                    modifier = Modifier.align(Alignment.TopEnd).offset(x = 2.dp, y = (-2).dp)
                                        .clickable { eventInfo?.let { selectedEvent = it } })
                            }
                            // Snap to the previous calendar row rather than floating at an arbitrary offset.
                            val activeEvent = selectedEvent?.takeIf { eventInfo != null && it.subtitle == eventInfo.subtitle }
                            if (activeEvent != null) {
                                val density = LocalDensity.current
                                val direction = LocalLayoutDirection.current
                                val measurer = rememberTextMeasurer()
                                val textStyle = LocalTextStyle.current.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                val emojiStyle = LocalTextStyle.current.copy(fontSize = 19.sp)
                                val titleWidth = measurer.measure(AnnotatedString(activeEvent.title),
                                    style = textStyle, maxLines = 1, softWrap = false).size.width
                                val emojiWidth = measurer.measure(AnnotatedString(activeEvent.emoji),
                                    style = emojiStyle, maxLines = 1, softWrap = false).size.width
                                val requiredWidth = titleWidth + emojiWidth + with(density) { 17.dp.roundToPx() }
                                fun spanWidth(first: Int, count: Int): Int =
                                    (first until first + count).sumOf { cellWidths[it] } + gapPx * (count - 1)
                                // Find the smallest contiguous span that actually fits. Prefer its
                                // center over the event, then slide within the seven-column grid.
                                val placement = (1..7).firstNotNullOfOrNull { count ->
                                    val starts = (0..7 - count).filter { first ->
                                        col in first until first + count && spanWidth(first, count) >= requiredWidth
                                    }
                                    starts.minByOrNull { first -> kotlin.math.abs(first + (count - 1) / 2f - col) }
                                        ?.let { first -> first to count }
                                } ?: (0 to 7)
                                val first = placement.first
                                val count = placement.second
                                val bodyWidthPx = spanWidth(first, count)
                                val bodyWidth = with(density) { bodyWidthPx.toDp() }
                                val bodyHeight = with(density) { cellHeightPx.toDp() }
                                val arrowHeight = with(density) { gapPx.toDp() }
                                val fromStart = (first until col).sumOf { cellWidths[it] + gapPx }
                                val cellCenter = fromStart + cellWidths[col] / 2f
                                val arrowCenter = if (direction == LayoutDirection.Ltr) cellCenter else bodyWidthPx - cellCenter
                                // The first calendar row has no row above it; use the next row instead.
                                val below = row == 0
                                val positionProvider = remember(first, col, bodyWidthPx, cellHeightPx, gapPx, direction, below, cellWidths) {
                                    object : PopupPositionProvider {
                                        override fun calculatePosition(
                                            anchorBounds: IntRect,
                                            windowSize: IntSize,
                                            layoutDirection: LayoutDirection,
                                            popupContentSize: IntSize
                                        ): IntOffset {
                                            val x = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.left - fromStart
                                                else anchorBounds.right + fromStart - bodyWidthPx
                                            val y = if (below) anchorBounds.top + cellHeightPx
                                                else anchorBounds.top - cellHeightPx - gapPx
                                            return IntOffset(x, y)
                                        }
                                    }
                                }
                                Popup(
                                    popupPositionProvider = positionProvider,
                                    onDismissRequest = { eventClosing = true },
                                    properties = PopupProperties(focusable = true, dismissOnClickOutside = true,
                                        usePlatformDefaultWidth = false)
                                ) {
                                    val popupBackground = ambientOverlayColor(ambientBase, LocketSheetBg, 0.10f)
                                    val arrow: @Composable () -> Unit = {
                                        Box(Modifier.fillMaxWidth().height(arrowHeight).drawWithCache {
                                            val half = 6.dp.toPx().coerceAtMost(size.width / 2f)
                                            val center = arrowCenter.coerceIn(half, (size.width - half).coerceAtLeast(half))
                                            val baseY = if (below) size.height else 0f
                                            val tipY = if (below) 0f else size.height
                                            val path = Path().apply {
                                                moveTo(center - half, baseY)
                                                lineTo(center + half, baseY)
                                                lineTo(center, tipY)
                                                close()
                                            }
                                            onDrawBehind { drawPath(path, popupBackground) }
                                        })
                                    }
                                    Column(Modifier.width(bodyWidth).graphicsLayer { alpha = eventAlpha.value },
                                        horizontalAlignment = Alignment.CenterHorizontally) {
                                        if (below) arrow()
                                        Row(
                                            Modifier.fillMaxWidth().height(bodyHeight)
                                                .clip(RoundedCornerShape(11.dp))
                                                .background(popupBackground)
                                                .clickable(enabled = !eventClosing) { eventClosing = true }
                                                .padding(horizontal = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)
                                        ) {
                                            Text(activeEvent.emoji, style = emojiStyle, maxLines = 1, softWrap = false)
                                            Text(activeEvent.title, color = Color.White, style = textStyle,
                                                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        }
                                        if (!below) arrow()
                                    }
                                }
                            }
                            // Keep the holiday visible even when a birthday falls on the same day.
                            if (birthday && holiday != null) {
                                CalendarEventEmoji(holiday.emoji, null, compact = true,
                                    modifier = Modifier.align(Alignment.BottomEnd)
                                        .clickable { eventInfo?.let { selectedEvent = it.copy(emoji = holiday.emoji, title = holiday.name) } })
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

private data class CalendarEventInfo(val emoji: String, val title: String, val subtitle: String)

private data class CalendarBirthday(
    val name: String, val avatar: String, val date: java.time.MonthDay, val own: Boolean = false, val uid: String = ""
)

@Composable
private fun CalendarEventEmoji(
    emoji: String,
    description: String?,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    val accessibility = if (description.isNullOrBlank()) {
        Modifier.clearAndSetSemantics { }
    } else {
        Modifier.clearAndSetSemantics { contentDescription = description }
    }
    Box(
        modifier.then(accessibility).then(
            if (compact) Modifier.size(21.dp).background(Color(0xFF242424), CircleShape)
                .border(1.dp, Color.White.copy(alpha = 0.85f), CircleShape)
            else Modifier
        ), contentAlignment = Alignment.Center
    ) {
        Text(emoji, fontSize = if (compact) 14.sp else 21.sp,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Default,
            maxLines = 1, softWrap = false)
    }
}

/** Local calendar decorations, independent of network, Moment cache and device locale. */
private object MemoryCalendarHolidays {
    data class Holiday(val emoji: String, val name: String)

    private val fixed = mapOf(
        java.time.MonthDay.of(1, 1) to Holiday("🎆", "Tết Dương lịch"),
        java.time.MonthDay.of(2, 14) to Holiday("💝", "Valentine"),
        java.time.MonthDay.of(3, 8) to Holiday("💐", "Quốc tế Phụ nữ"),
        java.time.MonthDay.of(4, 1) to Holiday("🤡", "Cá tháng Tư"),
        java.time.MonthDay.of(4, 22) to Holiday("🌍", "Ngày Trái Đất"),
        java.time.MonthDay.of(4, 30) to Holiday("🇻🇳", "Ngày Giải phóng miền Nam"),
        java.time.MonthDay.of(5, 1) to Holiday("🛠️", "Quốc tế Lao động"),
        java.time.MonthDay.of(5, 19) to Holiday("🌻", "Sinh nhật Chủ tịch Hồ Chí Minh"),
        java.time.MonthDay.of(6, 1) to Holiday("🎈", "Quốc tế Thiếu nhi"),
        java.time.MonthDay.of(6, 28) to Holiday("🏡", "Ngày Gia đình Việt Nam"),
        java.time.MonthDay.of(7, 27) to Holiday("🕯️", "Ngày Thương binh Liệt sĩ"),
        java.time.MonthDay.of(9, 2) to Holiday("🇻🇳", "Quốc khánh Việt Nam"),
        java.time.MonthDay.of(10, 20) to Holiday("💐", "Ngày Phụ nữ Việt Nam"),
        java.time.MonthDay.of(10, 31) to Holiday("🎃", "Halloween"),
        java.time.MonthDay.of(11, 20) to Holiday("📚", "Ngày Nhà giáo Việt Nam"),
        java.time.MonthDay.of(12, 22) to Holiday("🎖️", "Ngày thành lập Quân đội nhân dân Việt Nam"),
        java.time.MonthDay.of(12, 24) to Holiday("🎄", "Đêm Giáng sinh"),
        java.time.MonthDay.of(12, 25) to Holiday("🎁", "Giáng sinh"),
        java.time.MonthDay.of(12, 31) to Holiday("🎇", "Giao thừa Dương lịch")
    )

    fun forMonth(first: java.time.LocalDate): Map<Int, Holiday> = buildMap {
        val easter = easter(first.year)
        for (day in 1..first.lengthOfMonth()) {
            val date = first.withDayOfMonth(day)
            val holiday = lunarHoliday(date) ?: fixed[java.time.MonthDay.from(date)] ?: when {
                date == easter -> Holiday("🐣", "Lễ Phục sinh")
                date.monthValue == 5 && date.dayOfWeek == java.time.DayOfWeek.SUNDAY && day in 8..14 ->
                    Holiday("💗", "Ngày của Mẹ")
                date.monthValue == 6 && date.dayOfWeek == java.time.DayOfWeek.SUNDAY && day in 15..21 ->
                    Holiday("💙", "Ngày của Cha")
                date.monthValue == 11 && date.dayOfWeek == java.time.DayOfWeek.THURSDAY && day in 22..28 ->
                    Holiday("🦃", "Lễ Tạ ơn")
                else -> null
            }
            if (holiday != null) put(day, holiday)
        }
    }

    private fun easter(year: Int): java.time.LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val n = h + l - 7 * m + 114
        return java.time.LocalDate.of(year, n / 31, n % 31 + 1)
    }

    private fun lunarHoliday(date: java.time.LocalDate): Holiday? {
        val lunar = vietnameseLunar(date)
        if (lunar.leap) return null
        return when {
            lunar.month == 1 && lunar.day in 1..3 -> Holiday("🧧", "Tết Nguyên đán")
            lunar.month == 1 && lunar.day == 15 -> Holiday("🏮", "Tết Nguyên tiêu")
            lunar.month == 3 && lunar.day == 10 -> Holiday("🇻🇳", "Giỗ Tổ Hùng Vương")
            lunar.month == 4 && lunar.day == 15 -> Holiday("🪷", "Lễ Phật đản")
            lunar.month == 5 && lunar.day == 5 -> Holiday("🍉", "Tết Đoan ngọ")
            lunar.month == 7 && lunar.day == 15 -> Holiday("🪷", "Lễ Vu lan")
            lunar.month == 8 && lunar.day == 15 -> Holiday("🏮", "Tết Trung thu")
            lunar.month == 12 && lunar.day == 23 -> Holiday("🐟", "Ông Công Ông Táo")
            lunar.month == 12 && lunar.day >= 29 && vietnameseLunar(date.plusDays(1)).let {
                !it.leap && it.month == 1 && it.day == 1
            } -> Holiday("🎆", "Giao thừa Âm lịch")
            else -> null
        }
    }

    private data class Lunar(val day: Int, val month: Int, val leap: Boolean)
    private const val SYNODIC_MONTH = 29.530588853
    private const val EPOCH = 2415021.076998695
    private const val VN_ZONE = 7.0 / 24.0
    private fun intFloor(n: Double) = kotlin.math.floor(n).toInt()
    private fun sinDeg(n: Double) = kotlin.math.sin(Math.toRadians(n))
    private fun julianDay(date: java.time.LocalDate) = date.toEpochDay().toInt() + 2440588

    // Astronomical Vietnamese lunar calendar rules (Hồ Ngọc Đức; UTC+7).
    // https://www.informatik.uni-leipzig.de/~duc/amlich/calrules.html
    private fun newMoon(k: Int): Int {
        val t = k / 1236.85
        val t2 = t * t
        val t3 = t2 * t
        val mean = 2415020.75933 + SYNODIC_MONTH * k + 0.0001178 * t2 - 0.000000155 * t3 +
            0.00033 * sinDeg(166.56 + 132.87 * t - 0.009173 * t2)
        val sun = 359.2242 + 29.10535608 * k - 0.0000333 * t2 - 0.00000347 * t3
        val moon = 306.0253 + 385.81691806 * k + 0.0107306 * t2 + 0.00001236 * t3
        val latitude = 21.2964 + 390.67050646 * k - 0.0016528 * t2 - 0.00000239 * t3
        val correction = (0.1734 - 0.000393 * t) * sinDeg(sun) + 0.0021 * sinDeg(2 * sun) -
            0.4068 * sinDeg(moon) + 0.0161 * sinDeg(2 * moon) - 0.0004 * sinDeg(3 * moon) +
            0.0104 * sinDeg(2 * latitude) - 0.0051 * sinDeg(sun + moon) -
            0.0074 * sinDeg(sun - moon) + 0.0004 * sinDeg(2 * latitude + sun) -
            0.0004 * sinDeg(2 * latitude - sun) - 0.0006 * sinDeg(2 * latitude + moon) +
            0.0010 * sinDeg(2 * latitude - moon) + 0.0005 * sinDeg(2 * moon + sun)
        val deltaT = if (t < -11) 0.001 + 0.000839 * t + 0.0002261 * t2 -
            0.00000845 * t3 - 0.000000081 * t * t3
        else -0.000278 + 0.000265 * t + 0.000262 * t2
        return intFloor(mean + correction - deltaT + 0.5 + VN_ZONE)
    }

    private fun solarSector(day: Int): Int {
        val t = (day - 2451545.5 - VN_ZONE) / 36525.0
        val t2 = t * t
        val m = 357.52910 + 35999.05030 * t - 0.0001559 * t2 - 0.00000048 * t * t2
        val mean = 280.46645 + 36000.76983 * t + 0.0003032 * t2
        val longitude = mean + (1.914600 - 0.004817 * t - 0.000014 * t2) * sinDeg(m) +
            (0.019993 - 0.000101 * t) * sinDeg(2 * m) + 0.000290 * sinDeg(3 * m)
        return intFloor(((longitude % 360 + 360) % 360) / 30.0)
    }

    private fun monthEleven(year: Int): Int {
        val k = intFloor((julianDay(java.time.LocalDate.of(year, 12, 31)) - 2415021) / SYNODIC_MONTH)
        val start = newMoon(k)
        return if (solarSector(start) >= 9) newMoon(k - 1) else start
    }

    private fun leapOffset(anchor: Int): Int {
        val k = intFloor((anchor - EPOCH) / SYNODIC_MONTH + 0.5)
        var previous = solarSector(newMoon(k + 1))
        for (i in 2..14) {
            val sector = solarSector(newMoon(k + i))
            if (sector == previous) return i - 1
            previous = sector
        }
        return 13
    }

    private fun vietnameseLunar(date: java.time.LocalDate): Lunar {
        val day = julianDay(date)
        val k = intFloor((day - EPOCH) / SYNODIC_MONTH)
        val next = newMoon(k + 1)
        val start = if (next <= day) next else newMoon(k)
        val anchor = monthEleven(date.year)
        val a = if (anchor >= start) monthEleven(date.year - 1) else anchor
        val b = if (anchor >= start) anchor else monthEleven(date.year + 1)
        val diff = (start - a) / 29
        val leapAt = if (b - a > 365) leapOffset(a) else Int.MAX_VALUE
        val month = diff + if (diff >= leapAt) 10 else 11
        return Lunar(day - start + 1, (month - 1) % 12 + 1, diff == leapAt)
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
    onDelete: ((Moment, Boolean, () -> Unit) -> Unit)? = null,
    sourceBounds: Rect? = null
) {
    val photos = remember(moment, historyMoments) { historyPhotos(historyMoments, moment) }
    val initialPage = remember(photos, moment.id) { photos.indexOfFirst { it.id == moment.id }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = initialPage) { photos.size }
    val scope = rememberCoroutineScope()
    val active = photos[pager.settledPage.coerceIn(0, photos.lastIndex)]
    val showViewCount by viewModel.showViewCount.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    // Reserve geometry for the whole viewer, not for the currently settled photo.
    val reserveActivitySlot = showViewCount && currentUser.uid.isNotBlank()
    val canShowActivity = reserveActivitySlot && active.userUid == currentUser.uid
    // The settled card owns live data; neighbouring cards use bounded snapshots.
    val mediaActive = LocalTabMediaActive.current
    LaunchedEffect(active.id, canShowActivity, mediaActive) {
        if (mediaActive && canShowActivity && viewModel.momentViewers.value[active.id] == null) {
            // A cancelled neighbour prefetch may still be releasing its in-flight flag.
            viewModel.momentViewsLoading.first { active.id !in it }
            if (viewModel.momentViewers.value[active.id] == null) viewModel.refreshMomentViews(active)
        }
    }
    val settledIndex = pager.settledPage.coerceIn(0, photos.lastIndex)
    val activityNeighbours = remember(photos, settledIndex) {
        listOfNotNull(photos.getOrNull(settledIndex + 1), photos.getOrNull(settledIndex - 1))
    }
    val avatarPx = com.locket.app.storage.AvatarImages.bucketPx(32f, androidx.compose.ui.platform.LocalDensity.current.density)
    LaunchedEffect(activityNeighbours, currentUser.uid, reserveActivitySlot, mediaActive, avatarPx) {
        if (mediaActive && reserveActivitySlot) viewModel.prefetchHistoryActivity(activityNeighbours, avatarPx)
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
    val photoZoom = rememberPhotoZoom(active.id, mediaActive)
    val zoomActive = photoZoom.active
    var thumbDragging by remember { mutableStateOf(false) }
    val moving = pager.isScrollInProgress || thumbDragging || kotlin.math.abs(pager.currentPageOffsetFraction) > 0.001f
    LaunchedEffect(pager.currentPage, photos.size, hasMore, loadingOlder, historyError, mediaActive) {
        if (mediaActive && hasMore && !loadingOlder && historyError == null && pager.currentPage >= (photos.size - 5).coerceAtLeast(0)) onLoadOlder()
    }

    LocketAnimatedScreenDialog(
        onDismiss = onDismiss,
        vertical = false,
        interceptDismiss = { if (zoomActive) { photoZoom.release(); true } else false }
    ) { close, transition ->
        val motionSettled by remember(transition) { derivedStateOf { transition.value >= 1f } }
        PhotoZoomHost(Modifier.fillMaxSize().background(Color.Black).clipToBounds()) {
            val momentPalette = rememberAmbientPaletteTarget(active.thumbnailUrl, AmbientMode.MEMORY)
            val movingPalette = rememberAnimatedAmbientPalette(momentPalette, AmbientMode.MEMORY)
            if (active.thumbnailUrl.isNotBlank()) {
                Box(Modifier.fillMaxSize().ambientBackground { movingPalette.value })
            }
            BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                val viewportWidth = maxWidth
                // Reserve space for the activity chip above the filmstrip on compact displays.
                val activityLimit = if (reserveActivitySlot) (maxHeight - 320.dp).coerceAtLeast(1.dp) else maxHeight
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
                    IconButton(onClick = close, modifier = Modifier.align(Alignment.CenterStart).size(44.dp)) {
                        Icon(Icons.Default.Close, "Đóng", tint = Color.White, modifier = Modifier.size(32.dp))
                    }
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(date.get(Calendar.YEAR).toString(),
                            color = Color.White.copy(alpha = 0.60f),
                            fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text("${date.get(Calendar.DAY_OF_MONTH)} tháng ${date.get(Calendar.MONTH) + 1}",
                            color = Color.White.copy(alpha = 0.90f), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    }
                    IconButton(onClick = { share = true }, enabled = !moving, modifier = Modifier.align(Alignment.CenterEnd).size(44.dp)) {
                        Icon(Icons.Default.Share, "Chia sẻ", tint = Color.White.copy(alpha = 0.90f), modifier = Modifier.size(26.dp))
                    }
                }

                Column(Modifier.align(Alignment.Center).offset(y = (if (reserveActivitySlot) -3 else -31).dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    var destinationBounds by remember { mutableStateOf<Rect?>(null) }
                    Box(Modifier.fillMaxWidth().height(photoSize).onGloballyPositioned { coordinates ->
                        val origin = coordinates.localToScreen(Offset.Zero)
                        if (origin.x.isFinite() && origin.y.isFinite()) {
                            destinationBounds = Rect(origin.x, origin.y,
                                origin.x + coordinates.size.width, origin.y + coordinates.size.height)
                        }
                    }) {
                    HorizontalPager(state = pager, modifier = Modifier.fillMaxSize().graphicsLayer {
                        val fraction = transition.value
                        val source = sourceBounds
                        val destination = destinationBounds
                        if (fraction < 1f && active.id == moment.id && source != null &&
                            destination != null && destination.height > 0f && source.width > 0f) {
                            val initialScale = (source.width / destination.height).coerceIn(0.05f, 1f)
                            scaleX = initialScale + (1f - initialScale) * fraction
                            scaleY = scaleX
                            translationX = (source.center.x - destination.center.x) * (1f - fraction)
                            translationY = (source.center.y - destination.center.y) * (1f - fraction)
                        }
                    },
                        pageSize = PageSize.Fixed(photoSize),
                        reverseLayout = true,
                        contentPadding = PaddingValues(horizontal = (viewportWidth - photoSize) / 2),
                        pageSpacing = 16.dp,
                        beyondViewportPageCount = 1,
                        key = { photos[it].id },
                        userScrollEnabled = motionSettled && !zoomActive && !share && !delete && !thumbDragging) { page ->
                        val photo = photos[page]
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(photoSize).graphicsLayer {
                                val distance = kotlin.math.abs((pager.currentPage - page) + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                                scaleY = 1f - 0.28f * distance
                                if (active.id == moment.id && sourceBounds != null && page != pager.settledPage) alpha = transition.value
                            }.clip(RoundedCornerShape(46.dp))
                                .background(Color(0xFF1E1E20))) {
                                val selected = page == pager.settledPage
                                var posterLoading by remember(photo.thumbnailUrl) { mutableStateOf(true) }
                                MediaAsyncImage(remember(photo.thumbnailUrl, imagePx) { photoRequest(imageContext, photo.thumbnailUrl, imagePx, PhotoRequestPurpose.Ui).build() }, photo.caption,
                                    Modifier.fillMaxSize()
                                        .then(photoZoom.gestureModifier(selected && mediaActive && photo.videoUrl.isNullOrBlank()))
                                        .then(if (selected && mediaActive && photo.videoUrl.isNullOrBlank()) photoZoom.imageModifier() else Modifier),
                                    contentScale = ContentScale.Crop,
                                    onLoading = { posterLoading = true },
                                    onSuccess = { posterLoading = false },
                                    onError = { posterLoading = false })
                                if (selected && motionSettled && !moving && !posterLoading && !photo.videoUrl.isNullOrBlank()) {
                                    MomentVideo(photo.videoUrl, Modifier.fillMaxSize(), captionBlur = photo.overlay?.blur,
                                        zoom = if (mediaActive) photoZoom else null)
                                }
                                // Only render captions actually attached to the Moment.
                                // The timestamp below the photo is metadata, not an overlay.
                                if ((!zoomActive || !selected) &&
                                    (photo.overlay != null || photo.caption.isNotBlank())) {
                                    MomentCaption(photo, Modifier.align(Alignment.BottomCenter).padding(horizontal = 20.dp, vertical = 20.dp),
                                        pollViewModel = viewModel, pollEnabled = selected && mediaActive && !moving)
                                }
                            }
                        }
                    }
                    }
                    Spacer(Modifier.height(16.dp))
                    // History uses the same capture-time row for every Moment audience.
                    // Group identity and music attribution belong to Feed, not this viewer.
                    Text(time, color = Color.White.copy(alpha = 0.38f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    if (reserveActivitySlot) {
                        // Do not remove the bar or change its height during a swipe.
                        // Keep the old chip visible until settledPage changes, then
                        // use the new card's own cached snapshot. Never flash it out on drag.
                        Box(Modifier.fillMaxWidth().height(MomentActivityBarHeight),
                            contentAlignment = Alignment.Center) {
                            if (canShowActivity) {
                                OwnMomentActivityBar(viewModel, active, momentPalette,
                                    visible = !zoomActive && !share && !delete,
                                    interactionEnabled = !moving && !zoomActive && !share && !delete)
                            }
                        }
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
                    pager.dispatchRawDelta(delta * dragRatio)
                }
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 23.dp)
                    .height(60.dp).clipToBounds()
                    .draggable(
                        state = dragState,
                        orientation = Orientation.Horizontal,
                        enabled = photos.size > 1 && !zoomActive && !share && !delete,
                        onDragStarted = {
                            pager.stopScroll()
                            thumbDragging = true
                        },
                        onDragStopped = { velocity ->
                            try {
                                val direction = when {
                                    velocity < -600f -> -1
                                    velocity > 600f -> 1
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
                            Box(Modifier.offset(x = -slotWidth * position).size(60.dp),
                                contentAlignment = Alignment.Center) {
                                MediaAsyncImage(remember(photo.thumbnailUrl, thumbnailPx) { photoRequest(imageContext, photo.thumbnailUrl, thumbnailPx, PhotoRequestPurpose.Ui).build() }, "Ảnh kỷ niệm",
                                    Modifier.size(thumbSize).clip(RoundedCornerShape(if (distance < 0.5f) 12.dp else 9.dp))
                                        .clickable(enabled = !share && !delete) {
                                            photoZoom.reset()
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
    return remember(context, url, size) { photoRequest(context, url, size, PhotoRequestPurpose.Ui).build() }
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

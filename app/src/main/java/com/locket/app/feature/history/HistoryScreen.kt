package com.locket.app.feature.history

import androidx.compose.ui.geometry.Rect

import coil3.imageLoader
import coil3.request.SuccessResult
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Refresh
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.first
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.util.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.model.Moment
import com.locket.app.core.model.decodeBirthday
import com.locket.app.designsystem.ambient.AmbientPalette
import com.locket.app.designsystem.ambient.LocalMainAmbient
import com.locket.app.designsystem.ambient.ambientBackground
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.components.LocalTabMediaActive
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXRed
import com.locket.app.feature.feed.MomentPrefetchWindow
import com.locket.app.feature.feed.loadMonthlyRewind
import com.locket.app.feature.feed.loadOwnHistory
import com.locket.app.feature.feed.observeOwnMomentCount
import com.locket.app.feature.feed.prefetchMomentWindow
import com.locket.app.feature.feed.prefetchThumbnailWindow
import com.locket.app.feature.feed.updateMomentIndexZone
import com.locket.app.core.media.PhotoRequestPurpose
import com.locket.app.core.media.photoRequest
import com.locket.app.feature.profile.cachedCalendarBirthdays
import com.locket.app.feature.profile.calendarBirthdays
import com.locket.app.feature.profile.ensureCalendarOwnBirthday
import com.locket.app.feature.streak.observeOwnStreak
import com.locket.app.feature.upload.UploadPreviewStatus
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.locket.app.feature.moment.deleteMoment
import com.locket.app.feature.moment.reactToMoment

@Composable
fun HistoryScreen(
    viewModel: LocketXViewModel,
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
            (row.status == UploadPreviewStatus.FAILED || moments.none(row::matches)) }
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
    val streakState by key(viewModel, currentUser.uid, today, zone) {
        remember { viewModel.observeOwnStreak(currentUser.uid, today, zone) }
            .collectAsStateWithLifecycle(LocketXViewModel.OwnStreakDisplay(0, false))
    }
    val streak = streakState.count
    val serverCoverage by viewModel.ownHistoryCoveredThrough.collectAsStateWithLifecycle()
    val streakIncomplete = !streakState.authoritative && serverHasMore &&
        (serverCoverage == null || serverCoverage!! >= today.minusDays(streak.toLong() + 1).atStartOfDay(zone).toEpochSecond())
    val calendarStreak = streakState.takeUnless { streakIncomplete }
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
                        com.locket.app.designsystem.components.FailureDetails(
                            historyError ?: "Tải lịch sử quá lâu",
                            color = LocketXRed,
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
                    streak = calendarStreak,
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
                        text = if (streakIncomplete) "— ngày chuỗi" else "$streak ngày chuỗi",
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
                        com.locket.app.designsystem.components.reportFailure(error)
                    })
                }
            )
        }
    }
}

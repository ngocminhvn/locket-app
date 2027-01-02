package com.locket.app.app.navigation
import com.locket.app.feature.feed.prefetchVisibleAvatars


import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment
import com.locket.app.core.network.markMomentAsViewed
import com.locket.app.designsystem.ambient.AmbientMode
import com.locket.app.designsystem.ambient.AmbientPalette
import com.locket.app.designsystem.ambient.HomeChromeMotion
import com.locket.app.designsystem.ambient.ambientBackground
import com.locket.app.designsystem.ambient.rememberAmbientPaletteTarget
import com.locket.app.designsystem.ambient.rememberAnimatedAmbientPalette
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.components.LocketXTopBar
import com.locket.app.designsystem.components.locketXHeaderTransition
import com.locket.app.designsystem.motion.TouchAxis
import com.locket.app.designsystem.motion.animateLocketXPage
import com.locket.app.designsystem.motion.locketXPagerFling
import com.locket.app.designsystem.motion.resolveTouchAxis
import com.locket.app.designsystem.theme.LocketXJournalDayBg
import com.locket.app.feature.camera.CameraScreen
import com.locket.app.feature.camera.RecentPhotoStackStore
import com.locket.app.feature.chat.selectFriend
import com.locket.app.feature.chat.setReplyToFriend
import com.locket.app.feature.feed.EmptyFriendPhotos
import com.locket.app.feature.feed.loadOlderMoments
import com.locket.app.feature.feed.loadOwnHistory
import com.locket.app.feature.feed.momentPrefetchWindow
import com.locket.app.feature.feed.prefetchMomentWindow
import com.locket.app.feature.feed.refreshFeed
import com.locket.app.feature.moment.FeedFriendPopup
import com.locket.app.feature.moment.HomeMomentScreen
import com.locket.app.feature.moment.MomentDeletion
import com.locket.app.feature.moment.MomentReactionBar
import com.locket.app.feature.moment.OwnMomentActivityBar
import com.locket.app.feature.moment.PhotoZoomHost
import com.locket.app.feature.moment.markMomentViewed
import com.locket.app.feature.rollcall.RollcallBrowseDialog
import com.locket.app.feature.settings.AppearancePrefs
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal class HomePagerBookmark {
    var momentId: String? = null
    var offsetFraction = 0f
}

/**
 * One continuous vertical home: camera, newest moment, then older moments.
 * Native pager scrolling follows the finger, rather than replacing destinations.
 * The calendar is a separate destination accessed by its navigation button.
 */
@Composable
internal fun HomePagerScreen(
    viewModel: LocketXViewModel,
    startOnCamera: Boolean = false,
    initialMomentIndex: Int = 0,
    bookmark: HomePagerBookmark? = null,
    onNavigate: (String) -> Unit,
    onOpenFriends: () -> Unit,
    onOpenProfile: () -> Unit,
    onTabSwipeEnabledChange: (Boolean) -> Unit = {},
    tabActive: Boolean = true,
    tabVisible: Boolean = tabActive,
    onNavigationState: (Boolean, Boolean) -> Unit = { _, _ -> },
    cameraRequest: Int = 0,
    shareRequest: Int = 0,
    sharedProfileAvatar: Boolean = false,
    sharedFriendFilterOpen: Boolean? = null,
    onSharedFriendFilterChange: (Boolean) -> Unit = {},
    tabTransitionProgress: () -> Float = { 1f },
    sharedChromeMotion: HomeChromeMotion? = null,
    onSettledMoment: (String) -> Unit = {},
    initialMomentId: String? = null,
    pauseCamera: Boolean = false,
    onAmbientChange: ((AmbientPalette) -> Unit)? = null,
    newMoments: Int = 0
) {
    val allMoments by viewModel.moments.collectAsStateWithLifecycle()
    val selectedFriend by viewModel.selectedFriend.collectAsStateWithLifecycle()
    val friends by viewModel.friends.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    // Preload the gallery button's recent-photo stack before the camera page
    // needs it, as the original does from its app root.
    val homeContext = LocalContext.current
    LaunchedEffect(currentUser.uid) {
        RecentPhotoStackStore.refresh(homeContext, currentUser.uid)
    }
    var rollcallOpen by remember(currentUser.uid) { mutableStateOf(false) }
    val feedLoading by viewModel.feedLoading.collectAsStateWithLifecycle()
    val historyLoading by viewModel.historyLoading.collectAsStateWithLifecycle()
    val latestError by viewModel.feedError.collectAsStateWithLifecycle()
    val feedHasMore by viewModel.historyHasMore.collectAsStateWithLifecycle()
    val feedError by viewModel.historyError.collectAsStateWithLifecycle()
    val ownLoading by viewModel.ownHistoryLoading.collectAsStateWithLifecycle()
    val ownHasMore by viewModel.ownHistoryHasMore.collectAsStateWithLifecycle()
    val ownError by viewModel.ownHistoryError.collectAsStateWithLifecycle()
    val ownSelected = currentUser.uid.isNotBlank() && selectedFriend?.uid == currentUser.uid
    val loading = if (ownSelected) ownLoading || (allMoments.none { it.userUid == currentUser.uid } && feedLoading) else historyLoading || feedLoading
    val exhausted by viewModel.friendHistoryExhausted.collectAsStateWithLifecycle()
    val friend = selectedFriend?.takeUnless { ownSelected }
    val hasMore = when {
        ownSelected -> ownHasMore
        friend != null -> friend.uid !in exhausted
        else -> feedHasMore
    }
    val error = if (ownSelected) ownError else if (friend == null && allMoments.isEmpty()) latestError ?: feedError else feedError
    val filterFriends = remember(friends, currentUser) {
        val own = currentUser.takeIf { it.uid.isNotBlank() }?.let {
            Friend(uid = it.uid, username = it.username, displayName = "Bạn", avatarUrl = it.profilePictureUrl)
        }
        listOfNotNull(own) + friends.filter { it.uid != currentUser.uid }.distinctBy { it.uid }
    }
    fun loadFilteredHistory() {
        if (ownSelected) viewModel.loadOwnHistory() else viewModel.loadOlderMoments()
    }
    val liveMoments by viewModel.filteredMoments.collectAsStateWithLifecycle()
    val deletion = remember(currentUser.uid, selectedFriend?.uid) { MomentDeletion() }
    val moments = deletion.pages(liveMoments)
    // Keep an honest empty-feed page while the real cache/network is loading.
    val initialIndex = initialMomentId?.let { id -> moments.indexOfFirst { it.id == id }.takeIf { it >= 0 } } ?: initialMomentIndex
    val initialPage = if (startOnCamera) 0 else initialIndex.coerceIn(0, (moments.size - 1).coerceAtLeast(0)) + 1
    val initialOffset = bookmark?.takeIf { bookmark ->
        initialPage > 0 && initialMomentId != null && initialMomentId == bookmark.momentId &&
            moments.getOrNull(initialPage - 1)?.id == initialMomentId
    }?.offsetFraction ?: 0f
    val pagerState = rememberPagerState(
        initialPage = initialPage,
        initialPageOffsetFraction = initialOffset,
        pageCount = { 1 + moments.size + if (hasMore || moments.isEmpty()) 1 else 0 }
    )
    deletion.FollowDeletion(pagerState, liveMoments, offset = 1)
    DisposableEffect(pagerState, bookmark) {
        onDispose {
            val page = pagerState.currentPage
            bookmark?.momentId = pagerState.layoutInfo.visiblePagesInfo
                .firstOrNull { it.index == page && page > 0 }?.key as? String
            bookmark?.offsetFraction = pagerState.currentPageOffsetFraction
        }
    }
    val scope = rememberCoroutineScope()
    var cameraSwipeEnabled by remember { mutableStateOf(true) }
    var previousFilter by remember { mutableStateOf(selectedFriend?.uid) }
    var cameraReviewVisible by remember { mutableStateOf(false) }
    var localFriendFilter by remember { mutableStateOf(false) }
    val showFriendFilter = sharedFriendFilterOpen ?: localFriendFilter
    fun setFriendFilter(open: Boolean) {
        if (sharedFriendFilterOpen != null) onSharedFriendFilterChange(open) else localFriendFilter = open
    }
    var showShare by remember { mutableStateOf(false) }
    var zoomLocked by remember { mutableStateOf(false) }
    var reactionEvent by remember { mutableStateOf<Pair<String, String>?>(null) }
    var reactionSerial by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val statusPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var measuredHeader by remember { mutableStateOf(0.dp) }
    var measuredFeedControls by remember { mutableStateOf(0.dp) }
    val headerHeight = measuredHeader.takeIf { it > 0.dp } ?: (statusPadding + 66.dp)
    // Shared root nav: 54 dp bar + 11 dp padding on each edge + system inset.
    val cameraFooterHeight = navPadding + 76.dp
    val feedFooterHeight = cameraFooterHeight + (measuredFeedControls.takeIf { it > 0.dp } ?: 84.dp)
    // Switch controls at the same midpoint as their fade reaches zero.
    // Keep the settled page as the source for playback and Moment actions.
    val cameraSelected = pagerState.settledPage == 0
    val cameraChrome = pagerState.currentPage == 0
    val feedProgress by remember(pagerState) { derivedStateOf { (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f) } }
    val verticalChromeProgress by remember { derivedStateOf { kotlin.math.abs(2f * feedProgress - 1f).coerceIn(0f, 1f) } }
    val cameraControlProgress by remember { derivedStateOf { (1f - 2f * feedProgress).coerceIn(0f, 1f) } }
    val feedControlProgress by remember { derivedStateOf { (2f * feedProgress - 1f).coerceIn(0f, 1f) } }
    // Pager keeps the visible page by key across live inserts and reorders.
    // Looking up the new list by the old numeric page can temporarily target
    // another person's moment while the actual photo has not changed.
    val measuredSettledKey by remember(pagerState) {
        derivedStateOf {
            pagerState.layoutInfo.visiblePagesInfo
                .firstOrNull { it.index == pagerState.settledPage }?.key as? String
        }
    }
    var lastSettledKey by remember(pagerState) { mutableStateOf<String?>(null) }
    SideEffect {
        if (!pagerState.isScrollInProgress && measuredSettledKey != null) {
            lastSettledKey = measuredSettledKey
        }
    }
    val activeKey = if (pagerState.isScrollInProgress) lastSettledKey
        else measuredSettledKey ?: lastSettledKey
    // Never fall back to a different index, including empty/loading pages.
    val activeMoment = remember(moments, activeKey) {
        moments.firstOrNull { it.id == activeKey }
    }
    LaunchedEffect(activeMoment?.id, tabActive, pagerState.isScrollInProgress, cameraChrome) {
        if (!tabActive || cameraChrome || pagerState.isScrollInProgress || reactionEvent?.first != activeMoment?.id) {
            reactionEvent = null
        }
    }
    val ambientKey by remember(pagerState) {
        derivedStateOf {
            val page = pagerState.currentPage.coerceAtLeast(1)
            pagerState.layoutInfo.visiblePagesInfo.firstOrNull { it.index == page }?.key as? String
        }
    }
    val ambientMoment = remember(moments, ambientKey) { moments.firstOrNull { it.id == ambientKey } }
    val ambientTarget = rememberAmbientPaletteTarget(
        (ambientMoment ?: activeMoment ?: moments.firstOrNull())?.thumbnailUrl, AmbientMode.HOME
    )
    val palette = rememberAnimatedAmbientPalette(ambientTarget, AmbientMode.HOME)
    val context = LocalContext.current
    val cameraTheme = AppearancePrefs.cameraTheme(context)
    val cameraPalette = remember(cameraTheme) {
        val colors = AppearancePrefs.cameraColors(cameraTheme)
        AmbientPalette(colors.first(), androidx.compose.ui.graphics.lerp(colors.first(), colors.last(), 0.48f), colors.last())
    }
    // Blend one stationary gradient, shared by the background and both scrims.
    // At either endpoint this is exactly the existing camera/feed theme.
    fun mix(a: Color, b: Color, t: Float): Color = Color(
        red = a.red + (b.red - a.red) * t,
        green = a.green + (b.green - a.green) * t,
        blue = a.blue + (b.blue - a.blue) * t
    )
    val backgroundPalette by remember(cameraPalette, palette, pagerState) {
        derivedStateOf {
            val fraction = feedProgress
            if (fraction <= 0f) cameraPalette else {
                val target = palette.value
                AmbientPalette(
                    mix(cameraPalette.top, target.top, fraction),
                    mix(cameraPalette.middle, target.middle, fraction),
                    mix(cameraPalette.bottom, target.bottom, fraction)
                )
            }
        }
    }
    val chromePalette = if (cameraChrome) cameraPalette else ambientTarget
    val settledPalette = if (cameraSelected) cameraPalette else ambientTarget
    SideEffect {
        if (tabActive && !pagerState.isScrollInProgress) onAmbientChange?.invoke(settledPalette)
    }
    // Draw and graphics layers share the same pager state without relaying
    // per-frame progress or color values through the activity composition.
    DisposableEffect(sharedChromeMotion, tabActive, cameraPalette, palette, pagerState) {
        val motion = sharedChromeMotion.takeIf { tabActive }
        val ambientReader = { backgroundPalette }
        val chromeReader = { verticalChromeProgress }
        if (motion != null) {
            motion.palette = ambientReader
            motion.progress = chromeReader
            motion.feedFraction = { feedProgress }
        }
        onDispose {
            if (motion != null && motion.palette === ambientReader) {
                motion.palette = null
                motion.progress = null
                motion.feedFraction = null
            }
        }
    }
    if (tabActive && rollcallOpen) RollcallBrowseDialog(viewModel, currentUser.uid, friends,
        ambientBase = chromePalette.middle) { rollcallOpen = false }
    fun backgroundAt(position: Float): Color {
        val y = position.coerceIn(0f, 1f)
        return if (y <= 0.48f) mix(backgroundPalette.top, backgroundPalette.middle, y / 0.48f)
        else mix(backgroundPalette.middle, backgroundPalette.bottom, (y - 0.48f) / 0.52f)
    }
    val showChrome = !(cameraSelected && cameraReviewVisible) && !zoomLocked
    var handledCameraRequest by remember { mutableIntStateOf(cameraRequest) }
    var handledShareRequest by remember { mutableIntStateOf(shareRequest) }
    LaunchedEffect(cameraRequest, tabActive) {
        if (tabActive && cameraRequest != handledCameraRequest) {
            handledCameraRequest = cameraRequest
            if (showChrome && !cameraReviewVisible) {
                viewModel.setReplyToFriend(null)
                if (pagerState.currentPage != 0) pagerState.animateLocketXPage(0)
            }
        }
    }
    LaunchedEffect(shareRequest) {
        if (shareRequest != handledShareRequest) {
            handledShareRequest = shareRequest
            if (showChrome && activeMoment != null && !pagerState.isScrollInProgress) showShare = true
        }
    }
    LaunchedEffect(pagerState.settledPage) { zoomLocked = false; showShare = false }
    BackHandler(enabled = tabActive && showFriendFilter) { setFriendFilter(false) }
    SideEffect {
        if (tabActive) {
            // The filter is a modal overlay, not a route or a camera review.
            // Keep the glass navigation mounted under its scrim.
            onNavigationState(showChrome, !cameraChrome)
            if (!pagerState.isScrollInProgress && !cameraChrome) {
                activeMoment?.let { onSettledMoment(it.id) }
            }
        }
        onTabSwipeEnabledChange(!showFriendFilter && !showShare && !zoomLocked && !pagerState.isScrollInProgress &&
            (!cameraSelected || (cameraSwipeEnabled && !cameraReviewVisible)))
    }

    LaunchedEffect(selectedFriend?.uid) {
        val uid = selectedFriend?.uid
        if (previousFilter != uid) {
            previousFilter = uid
            if (pagerState.currentPage != 0) pagerState.scrollToPage(1)
        }
    }

    // Page 0 = camera, page 1..moments.size = moment. Khi settled sang 1
    // moment thi danh dau da xem (markMomentAsViewed, goc dedupe theo
    // viewedMomentUids — xem LocketXViewModel.markMomentViewed). Them moments
    // vao key de van danh dau khi feed ve sau luc page da settled (vd mo app
    // luc cache trong); dedupe ben ViewModel nen goi lai cung khong gui trung.
    LaunchedEffect(tabActive, pagerState.isScrollInProgress, pagerState.settledPage, activeMoment?.id, currentUser.uid) {
        if (!tabActive || pagerState.isScrollInProgress) return@LaunchedEffect
        if (pagerState.settledPage == 0) viewModel.selectFriend(null)
        else activeMoment?.takeIf { currentUser.uid.isNotBlank() && it.userUid.isNotBlank() && it.userUid != currentUser.uid }
            ?.let { viewModel.markMomentViewed(it.id) }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestMoments by rememberUpdatedState(moments)
    val photoWidth = com.locket.app.designsystem.components.mediaDecodeWidth()
    // Follow the settled page only, avoiding a new request on every drag frame.
    val avatarPx = com.locket.app.core.media.AvatarImages.bucketPx(64f, density.density)
    LaunchedEffect(tabActive, tabVisible, lifecycle, pagerState, avatarPx) {
        if (!tabActive || !tabVisible) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow {
                val start = (pagerState.settledPage - 1).coerceAtLeast(0)
                val rows = latestMoments
                listOfNotNull(rows.getOrNull(start), rows.getOrNull(start + 1), rows.getOrNull(start - 1))
                    .distinctBy { it.userUid }.map { Friend(uid = it.userUid, username = "", displayName = it.userName, avatarUrl = it.userAvatarUrl) }
            }.collectLatest { near ->
                kotlinx.coroutines.delay(120)
                viewModel.prefetchVisibleAvatars(near, avatarPx)
            }
        }
    }
    LaunchedEffect(tabActive, tabVisible, lifecycle, pagerState, photoWidth) {
        if (!tabActive || !tabVisible) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var previous = pagerState.currentPage
            var forward = true
            snapshotFlow { Triple(pagerState.currentPage, pagerState.targetPage, latestMoments) }
                .map { (current, target, currentMoments) ->
                    val direction = if (target != current) target - current else current - previous
                    if (direction != 0) forward = direction > 0
                    previous = current
                    momentPrefetchWindow(currentMoments, current - 1, target - 1, forward)
                }
                .distinctUntilChanged()
                .collectLatest { viewModel.prefetchMomentWindow(it, photoWidth) }
        }
    }

    // Prefetch before the last cached image; a dedicated trailing page stays
    // available if the server is still loading or a filtered page has no match.
    LaunchedEffect(tabActive, pagerState.currentPage, moments.size, loading, hasMore, error, ownSelected, friend?.uid) {
        if (tabActive && pagerState.currentPage > 0 && pagerState.currentPage >= (moments.size - 7).coerceAtLeast(1) &&
            hasMore && !loading && error == null) {
            loadFilteredHistory()
        }
    }

    fun openLatest() {
        if (pagerState.currentPage == 0 && !cameraSwipeEnabled) return
        viewModel.selectFriend(null)
        scope.launch { pagerState.animateLocketXPage(1) }
    }

    val latestAction by rememberUpdatedState<() -> Unit>({ openLatest() })
    val allowDownGesture by rememberUpdatedState(
        pagerState.currentPage == 0 && pagerState.settledPage == 0 && cameraSwipeEnabled
    )

    BackHandler(enabled = tabActive && pagerState.currentPage != 0) {
        viewModel.setReplyToFriend(null)
        scope.launch { pagerState.animateLocketXPage(0) }
    }

    val feedPool = remember(currentUser.uid) { com.locket.app.feature.moment.FeedVideoPool() }
    val videoLifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(feedPool, videoLifecycle, tabActive, tabVisible) {
        fun syncVideoPool() {
            feedPool.setActive(tabActive && tabVisible &&
                videoLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ -> syncVideoPool() }
        videoLifecycle.addObserver(observer)
        syncVideoPool()
        onDispose {
            videoLifecycle.removeObserver(observer)
            feedPool.setActive(false)
        }
    }

    // One stationary background for both pages. Blend only at the camera boundary;
    // the camera's own theme and the feed palette stay unchanged at rest.
    PhotoZoomHost(Modifier.fillMaxSize().then(
        if (sharedChromeMotion == null) Modifier.ambientBackground { backgroundPalette } else Modifier
    ).clipToBounds()) {
    VerticalPager(
        state = pagerState,
        beyondViewportPageCount = 1,
        flingBehavior = locketXPagerFling(pagerState),
        overscrollEffect = null,
        // The placeholder belongs to its current position, not the moving end.
        // When a page arrives, its key disappears and the pager keeps the index.
        key = { page -> if (page == 0) "camera" else moments.getOrNull(page - 1)?.id ?: "loading-tail-$page" },
        userScrollEnabled = !deletion.busy && !zoomLocked && !showFriendFilter && (pagerState.settledPage != 0 || cameraSwipeEnabled),
        modifier = Modifier.fillMaxSize().pointerInput(Unit) {
            // Native upward swipe reveals the next page. Also accept pulling
            // downward at the camera's top boundary, as requested, without
            // stealing taps or the pager's own upward drag.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val fromCamera = allowDownGesture
                var delta = androidx.compose.ui.geometry.Offset.Zero
                var multiTouch = false
                var axis = TouchAxis.Undecided
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } >= 2 || event.changes.any { it.id != down.id }) multiTouch = true
                    val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                    delta = pointer.position - down.position
                    if (axis == TouchAxis.Undecided) axis = resolveTouchAxis(delta.x, delta.y, viewConfiguration.touchSlop)
                    if (!pointer.pressed) {
                        if (!multiTouch && axis == TouchAxis.Vertical && fromCamera && allowDownGesture &&
                            delta.y > 52.dp.toPx() && delta.y > abs(delta.x) * 1.3f) {
                            latestAction()
                        }
                        break
                    }
                } while (true)
            }
        }
    ) { page ->
        if (page == 0) {
            // Pager can compose camera as an offscreen page. Don't bind
            // CameraX until the camera page is visible or approaching.
            val cameraOnScreen = pagerState.currentPage == 0 || pagerState.targetPage == 0 ||
                (pagerState.settledPage == 0 && pagerState.isScrollInProgress)
            if (tabVisible && (pagerState.currentPage <= 1 || pagerState.targetPage == 0 || !cameraSwipeEnabled)) CameraScreen(
                viewModel = viewModel,
                onNavigate = { destination ->
                    when (destination) {
                        "latest" -> openLatest()
                        "feed" -> {
                            viewModel.selectFriend(null)
                            scope.launch { pagerState.animateLocketXPage(1) }
                        }
                        "camera" -> Unit
                        else -> onNavigate(destination)
                    }
                },
                onOpenFriends = onOpenFriends,
                onOpenProfile = onOpenProfile,
                onSwipeEnabledChange = { cameraSwipeEnabled = it },
                sharedHeaderHeight = headerHeight,
                sharedFooterHeight = cameraFooterHeight,
                onReviewVisibleChange = { cameraReviewVisible = it },
                pauseCamera = pauseCamera || rollcallOpen || !cameraOnScreen,
                chromeProgress = { cameraControlProgress },
                chromeOffsetPx = { if (cameraControlProgress > 0f) feedProgress * pagerState.layoutInfo.pageSize else 0f },
                newMoments = newMoments
            )
        } else if (friend != null && moments.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when {
                    error != null -> FailureDetails(error, color = Color.White, onRetry = { loadFilteredHistory() })
                    !loading && !hasMore -> EmptyFriendPhotos(friend)
                }
            }
        } else if (page > moments.size) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (loading) {
                        if (moments.isEmpty()) {
                            // Keep the familiar square moment geometry on a cold start.
                            // No fabricated thumbnail; replace the placeholder with real Room/network data.
                            Box(Modifier.fillMaxWidth().aspectRatio(1f)
                                .background(LocketXJournalDayBg, RoundedCornerShape(44.dp)))
                        }
                    } else if (error != null) com.locket.app.designsystem.components.FailureDetails(error, color = Color.White, onRetry = { if (moments.isEmpty() && !ownSelected) viewModel.refreshFeed() else loadFilteredHistory() })
                else Text(if (hasMore) "Vuốt để tải ảnh cũ" else "Chưa có khoảnh khắc nào", color = Color.White)
                    if (moments.isNotEmpty()) TextButton(onClick = { scope.launch { pagerState.scrollToPage(1) } }) { Text("Về ảnh mới nhất") }
                    TextButton(onClick = { scope.launch { pagerState.scrollToPage(0) } }) { Text("Về camera") }
                }
            }
        } else {
            val pageMoment = moments.getOrNull(page - 1)
            val selected = pageMoment != null && pageMoment.id == activeMoment?.id &&
                pagerState.settledPage == page && !pagerState.isScrollInProgress && tabActive && tabVisible
            HomeMomentScreen(
                viewModel = viewModel,
                currentMoment = pageMoment,
                deletion = deletion,
                pages = moments,
                onNavigate = { destination ->
                    if (destination == "camera") {
                        scope.launch { pagerState.animateLocketXPage(0) }
                    } else onNavigate(destination)
                },
                onOpenFriends = onOpenFriends,
                onOpenProfile = onOpenProfile,
                headerHeight = headerHeight,
                footerHeight = feedFooterHeight,
                feedPool = feedPool,
                isActive = selected,
                onZoomChange = { if (pageMoment?.id == activeMoment?.id && pagerState.settledPage == page) zoomLocked = it },
                openActionsRequested = showShare && selected,
                onActionsRequestConsumed = { showShare = false },
                ambientBase = chromePalette.middle
            )
        }
    }

    // Sample the exact shared theme under the translucent chrome. Keep the
    // scrims mounted at rest so finishing a gesture cannot flash a black strip.
    if (showChrome) {
        Canvas(Modifier.matchParentSize()) {
            if (size.height <= 0f) return@Canvas
            val top = headerHeight.toPx().coerceAtMost(size.height)
            val footer = (cameraFooterHeight.toPx() + (feedFooterHeight - cameraFooterHeight).toPx() * feedControlProgress)
                .coerceAtMost(size.height)
            // Both stationary navigation areas remain translucent while photos
            // travel underneath. No hard clipping or opaque background masks.
            val fadeHeight = (top + 38.dp.toPx()).coerceAtMost(size.height)
            fun topTint(stop: Float, alpha: Float) =
                backgroundAt(fadeHeight * stop / size.height).copy(alpha = alpha)
            drawRect(
                brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                    0f to topTint(0f, 0.90f),
                    0.42f to topTint(0.42f, 0.65f),
                    0.72f to topTint(0.72f, 0.30f),
                    1f to topTint(1f, 0f),
                    endY = fadeHeight
                ),
                size = androidx.compose.ui.geometry.Size(size.width, fadeHeight)
            )
            val bottomFadeHeight = (footer + 24.dp.toPx()).coerceAtMost(size.height)
            val bottomStart = size.height - bottomFadeHeight
            fun bottomTint(stop: Float, alpha: Float) =
                backgroundAt((bottomStart + bottomFadeHeight * stop) / size.height).copy(alpha = alpha)
            drawRect(
                brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                    0f to bottomTint(0f, 0f),
                    0.30f to bottomTint(0.30f, 0.18f),
                    0.65f to bottomTint(0.65f, 0.48f),
                    1f to bottomTint(1f, 0.86f),
                    startY = bottomStart,
                    endY = size.height
                ),
                topLeft = androidx.compose.ui.geometry.Offset(0f, bottomStart),
                size = androidx.compose.ui.geometry.Size(size.width, bottomFadeHeight)
            )
        }
    }

    // One header and one footer for the entire pager, never duplicated.
    if (showChrome) {
        if (!sharedProfileAvatar) Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .onSizeChanged { measuredHeader = with(density) { it.height.toDp() } }
        ) {
            LocketXTopBar(
                title = if (cameraChrome) "${friends.size} Bạn bè"
                    else if (selectedFriend?.uid == currentUser.uid) "Bạn"
                    else selectedFriend?.displayName?.trim()?.ifBlank { "Tất cả bạn bè" } ?: "Tất cả bạn bè",
                showDropdownArrow = !cameraChrome,
                showLeadingAction = true,
                avatarUrl = currentUser.profilePictureUrl,
                onSpeakerClick = {
                    if (tabActive && !zoomLocked && !showFriendFilter && !showShare &&
                        (!cameraSelected || (cameraSwipeEnabled && !cameraReviewVisible)) &&
                        !pagerState.isScrollInProgress && currentUser.uid.isNotBlank()) rollcallOpen = true
                },
                onTitleClick = { if (cameraChrome) onOpenFriends() else setFriendFilter(!showFriendFilter) },
                dropdownExpanded = showFriendFilter,
                adaptiveBackground = !cameraChrome,
                ambientBase = chromePalette.top,
                onAvatarClick = onOpenProfile,
                showAvatar = !sharedProfileAvatar,
                transitionProgress = { 1f },
                titleContentProgress = { 0.65f + 0.35f * verticalChromeProgress },
                homeFeedFraction = { feedProgress },
                homeAmbientColor = { backgroundPalette.top },
                leadingContainerProgress = { 1f },
                leadingIconProgress = { 1f }
            )
        }

        if (!cameraChrome && activeMoment != null) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(bottom = cameraFooterHeight)
                    .locketXHeaderTransition { tabTransitionProgress() * feedControlProgress }
                    .onSizeChanged { measuredFeedControls = with(density) { it.height.toDp() } },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                key(activeMoment.id) {
                    when {
                        currentUser.uid.isBlank() || activeMoment.userUid.isBlank() -> Spacer(Modifier.height(58.dp))
                        activeMoment.userUid == currentUser.uid -> OwnMomentActivityBar(viewModel, activeMoment, chromePalette)
                        else -> MomentReactionBar(viewModel, activeMoment, chromePalette.bottom) { emoji ->
                            reactionEvent = activeMoment.id to emoji
                            reactionSerial++
                        }
                    }
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }
    // One overlay above the feed chrome, not clipped to the square photo.
    val burst = reactionEvent
    if (burst != null && tabActive && !cameraChrome && !pagerState.isScrollInProgress && burst.first == activeMoment?.id) {
        key(reactionSerial) {
            val serial = reactionSerial
            ReactionBurst(burst.second, cameraFooterHeight, Modifier.matchParentSize()) {
                if (reactionSerial == serial) reactionEvent = null
            }
        }
    }
    if (sharedFriendFilterOpen == null) {
        FeedFriendPopup(
            modifier = Modifier.align(Alignment.TopCenter).padding(top = headerHeight + 8.dp),
            friends = filterFriends,
            selectedFriend = selectedFriend,
            visible = showFriendFilter,
            onSelectFriend = { viewModel.selectFriend(it); setFriendFilter(false) },
            onDismiss = { setFriendFilter(false) },
            ambientBase = chromePalette.middle
        )
    }
    }
}

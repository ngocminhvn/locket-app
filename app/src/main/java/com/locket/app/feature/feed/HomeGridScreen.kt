package com.locket.app.feature.feed
import com.locket.app.designsystem.components.mediaDescription
import com.locket.app.designsystem.components.gridColumns

import com.locket.app.designsystem.components.LocketXEmptyState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import com.locket.app.designsystem.components.skeleton


import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.locket.app.core.model.Friend
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.designsystem.ambient.LocalMainAmbient
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.components.LocalTabMediaActive
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.motion.LocalMomentGridTransition
import com.locket.app.designsystem.motion.MomentSurface
import com.locket.app.designsystem.motion.momentTransitionModifier
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.LocketXJournalDayBg
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.core.media.PhotoRequestPurpose
import com.locket.app.core.media.photoRequest
import com.locket.app.feature.history.ScrollUnderTabHeader
import androidx.compose.runtime.getValue

@Composable
fun HomeGridScreen(
    viewModel: LocketXViewModel,
    onMomentClick: (Int, String) -> Unit,
    gridState: LazyGridState = rememberLazyGridState()
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val gridWidth = minOf(maxWidth, 840.dp)
        val columns = gridColumns(gridWidth.value)
        val cellPx = with(androidx.compose.ui.platform.LocalDensity.current) {
            ((gridWidth - 4.dp * columns) / columns).roundToPx().coerceAtLeast(1)
        }
        GridContent(viewModel, onMomentClick, gridState, columns, cellPx)
    }
}

@Composable
private fun GridContent(
    viewModel: LocketXViewModel,
    onMomentClick: (Int, String) -> Unit,
    gridState: LazyGridState,
    columns: Int,
    cellPx: Int
) {
    val moments by viewModel.filteredMoments.collectAsStateWithLifecycle()
    val transition = LocalMomentGridTransition.current
    val flight = transition?.flight
    LaunchedEffect(flight, moments, gridState) {
        if (flight?.destination != MomentSurface.Grid) return@LaunchedEffect
        val index = moments.indexOfFirst { it.id == flight.id }
        if (index < 0) return@LaunchedEffect
        val layout = gridState.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.key == flight.id }
        if (item == null || item.offset.y < layout.viewportStartOffset ||
            item.offset.y + item.size.height > layout.viewportEndOffset) {
            gridState.scrollToItem(index)
        }
    }
    val historyLoading by viewModel.historyLoading.collectAsStateWithLifecycle()
    val historyHasMore by viewModel.historyHasMore.collectAsStateWithLifecycle()
    val historyError by viewModel.historyError.collectAsStateWithLifecycle()
    val selectedFriend by viewModel.selectedFriend.collectAsStateWithLifecycle()
    val friendHistoryExhausted by viewModel.friendHistoryExhausted.collectAsStateWithLifecycle()
    // A selected friend pages their own filtered history, which can still
    // have rows after the shared feed is exhausted (and vice versa).
    val friendHasMore = selectedFriend?.let { it.uid !in friendHistoryExhausted } ?: false
    val canLoadMore = if (selectedFriend == null) historyHasMore else friendHasMore
    val mediaActive = com.locket.app.designsystem.components.LocalTabMediaActive.current && transition?.expanding != true
    LaunchedEffect(gridState, moments, cellPx, mediaActive) {
        if (!mediaActive) return@LaunchedEffect
        var previous = gridState.firstVisibleItemIndex
        var forward = true
        snapshotFlow {
            val items = gridState.layoutInfo.visibleItemsInfo
            (items.firstOrNull()?.index ?: 0) to (items.lastOrNull()?.index ?: -1)
        }.collectLatest { (first, last) ->
            if (last < 0) return@collectLatest
            if (first != previous) forward = first > previous
            previous = first
            val aheadCount = if (forward) 4 else 3
            val behindCount = if (forward) 3 else 4
            val ahead = (last + 1)..(last + aheadCount)
            val behind = (first - 1) downTo (first - behindCount)
            val order = if (forward) ahead + behind else behind + ahead
            viewModel.prefetchThumbnailWindow(order.mapNotNull { moments.getOrNull(it)?.thumbnailUrl }, cellPx)
        }
    }

    // Tai them lich su khi cuon gan het luoi (con ~9 anh = 3 hang cuoi).
    // Chi goi khi chua het, khong dang tai, khong loi; ViewModel tu chan
    // goi trung (loadOlderMoments return ngay khi dang tai).
    val nearEnd by remember(moments.size, selectedFriend?.uid, friendHasMore, columns) {
        derivedStateOf {
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            // An empty filtered grid must still load: requiring a first item
            // left friends with nothing cached on a permanently blank grid.
            (moments.isNotEmpty() && lastVisible >= (moments.size - 3 * columns).coerceAtLeast(0)) ||
                (moments.isEmpty() && friendHasMore)
        }
    }
    LaunchedEffect(selectedFriend?.uid, nearEnd, historyLoading, canLoadMore, historyError, mediaActive) {
        if (mediaActive && nearEnd && canLoadMore && !historyLoading && historyError == null) {
            viewModel.loadOlderMoments()
        }
    }

    val feedLoading by viewModel.feedLoading.collectAsStateWithLifecycle()
    val feedError by viewModel.feedError.collectAsStateWithLifecycle()
    val shimmer = com.locket.app.designsystem.components.rememberShimmer(mediaActive && moments.isEmpty() &&
        (historyLoading || feedLoading) && historyError == null)
    val sharedAmbient = LocalMainAmbient.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (sharedAmbient == null) Modifier.background(LocketXBlack) else Modifier)
    ) {
        // Match Memories and Conversations: content scrolls behind the stationary header.
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            contentPadding = PaddingValues(
                start = 2.dp, end = 2.dp,
                top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 84.dp,
                bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 76.dp
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.align(Alignment.TopCenter).widthIn(max = 840.dp).fillMaxSize()
        ) {
            if (shimmer != null) items(columns * 3, key = { "placeholder-$it" }) {
                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(18.dp)).skeleton(shimmer))
            }
            itemsIndexed(moments, key = { _, moment -> moment.id }) { index, moment ->
                val imageContext = androidx.compose.ui.platform.LocalContext.current
                val imageRequest = remember(imageContext, moment.thumbnailUrl, cellPx) {
                    photoRequest(imageContext, moment.thumbnailUrl, cellPx, PhotoRequestPurpose.Ui).build()
                }
                Box(
                    modifier = Modifier
                        .aspectRatio(1.0f)
                        .then(momentTransitionModifier(MomentSurface.Grid, moment.id))
                        .clip(RoundedCornerShape(18.dp))
                        .background(LocketXJournalDayBg)
                        .clickable { onMomentClick(index, moment.id) }
                ) {
                    MediaAsyncImage(
                        model = imageRequest,
                        contentDescription = remember(moment) { moment.mediaDescription() },
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        onSuccess = { transition?.painter(MomentSurface.Grid, moment.id, it.painter) }
                    )
                }
            }

            // Fetch older moments silently; only expose a retry after a failure.
            if (!historyLoading && historyError != null) {
                // 'item' khong co trong foundation 1.7 (BOM 2024.09.02) nen
                // dung items(count = 1) thay the.
                items(1, key = { "history-loading-footer" }, span = { GridItemSpan(columns) }) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            com.locket.app.designsystem.components.FailureDetails(historyError ?: "Không tải được ảnh cũ",
                                color = LocketXTextDim, fontSize = 14.sp, onRetry = { viewModel.loadOlderMoments() })
                        }
                    }
                }
            }
        }

        // Only a confirmed end of the friend's filtered history may claim
        // the grid is empty; while loading or after a failure it stays blank
        // or shows the retry footer above instead.
        if (moments.isEmpty() && selectedFriend != null && !friendHasMore && !feedLoading &&
            !historyLoading && historyError == null) {
            selectedFriend?.let { friend ->
                if (friend.uid == viewModel.currentUser.value.uid) {
                    LocketXEmptyState(Icons.Default.PhotoLibrary, "Chưa có ảnh nào",
                        modifier = Modifier.align(Alignment.Center))
                } else {
                    EmptyFriendPhotos(friend)
                }
            }
        }

        if (moments.isEmpty() && selectedFriend == null && !canLoadMore && !historyLoading &&
            !feedLoading && feedError == null && historyError == null) {
            LocketXEmptyState(Icons.Default.PhotoLibrary, "Chưa có ảnh nào", modifier = Modifier.align(Alignment.Center))
        }
        ScrollUnderTabHeader(
            title = "",
            topRampColor = sharedAmbient?.top ?: LocketXBlack,
            avatarUrl = "",
            onOpenProfile = {},
            sharedProfileAvatar = true
        )
    }
}

@Composable
internal fun EmptyFriendPhotos(friend: Friend) {
    val name = friend.displayName.trim().substringAfterLast(' ').ifBlank {
        friend.username.ifBlank { "Người này" }
    }
    val ink = Color(0xFFBDBDBD)
    Column(
        Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 96.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Canvas(Modifier.size(100.dp, 84.dp)) {
            val u = size.width / 100f
            val radius = CornerRadius(8f * u)
            val outline = Stroke(6f * u)
            clipRect(left = 25f * u, top = 26f * u, clipOp = ClipOp.Difference) {
                rotate(-10f, Offset(40f * u, 34f * u)) {
                    drawRoundRect(ink, Offset(6f * u, 7f * u), Size(70f * u, 54f * u), radius, outline)
                }
            }
            drawRoundRect(ink, Offset(25f * u, 26f * u), Size(71f * u, 54f * u), radius, outline)
            drawCircle(ink, 8f * u, Offset(49f * u, 44f * u))
            drawPath(Path().apply {
                moveTo(25f * u, 70f * u)
                lineTo(41f * u, 56f * u)
                lineTo(53f * u, 66f * u)
                lineTo(73f * u, 48f * u)
                lineTo(96f * u, 68f * u)
                lineTo(93f * u, 78f * u)
                lineTo(28f * u, 78f * u)
                close()
            }, ink)
        }
        Spacer(Modifier.height(22.dp))
        Text("Chưa gửi ảnh nào", color = ink, fontWeight = FontWeight.Bold, fontSize = 22.sp,
            textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text("$name chưa gửi ảnh nào.\nHãy thử gửi cho họ một Locket.",
            color = Color(0xFF929292), fontSize = 19.sp, lineHeight = 29.sp,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

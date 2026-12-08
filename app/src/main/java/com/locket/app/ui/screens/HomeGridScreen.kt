package com.locket.app.ui.screens

import com.locket.app.ui.components.photoRequest
import com.locket.app.ui.theme.*

import androidx.compose.foundation.background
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.ui.components.MediaAsyncImage
import com.locket.app.ui.LocketViewModel

@Composable
fun HomeGridScreen(
    viewModel: LocketViewModel,
    onMomentClick: (Int, String) -> Unit,
    gridState: LazyGridState = rememberLazyGridState()
) {
    val moments by viewModel.filteredMoments.collectAsState()
    val historyLoading by viewModel.historyLoading.collectAsState()
    val historyHasMore by viewModel.historyHasMore.collectAsState()
    val historyError by viewModel.historyError.collectAsState()
    val cellPx = ((androidx.compose.ui.platform.LocalContext.current.resources.displayMetrics.widthPixels - 12 * androidx.compose.ui.platform.LocalDensity.current.density) / 3).toInt().coerceAtLeast(1)
    val mediaActive = com.locket.app.ui.components.LocalTabMediaActive.current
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
    val nearEnd by remember(moments.size) {
        derivedStateOf {
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            moments.isNotEmpty() && lastVisible >= (moments.size - 9).coerceAtLeast(0)
        }
    }
    LaunchedEffect(nearEnd, historyLoading, historyHasMore, historyError, mediaActive) {
        if (mediaActive && nearEnd && historyHasMore && !historyLoading && historyError == null) {
            viewModel.loadOlderMoments()
        }
    }

    val sharedAmbient = LocalMainAmbient.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (sharedAmbient == null) Modifier.background(LocketBlack) else Modifier)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Space reserved for LocketScaffold's stationary top bar.
            Spacer(Modifier.statusBarsPadding().height(66.dp))

            // 3-Column Moments Grid with Live Moments
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                state = gridState,
                contentPadding = PaddingValues(
                    start = 2.dp, end = 2.dp, top = 26.dp,
                    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 76.dp
                ),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                itemsIndexed(moments, key = { _, moment -> moment.id }) { index, moment ->
                    val imageContext = androidx.compose.ui.platform.LocalContext.current
                    val imageRequest = remember(imageContext, moment.thumbnailUrl, cellPx) {
                        photoRequest(imageContext, moment.thumbnailUrl, cellPx).build()
                    }
                    Box(
                        modifier = Modifier
                            .aspectRatio(1.0f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(LocketJournalDayBg)
                            .clickable { onMomentClick(index, moment.id) }
                    ) {
                        MediaAsyncImage(
                            model = imageRequest,
                            contentDescription = moment.caption,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    }
                }

                // Item cuoi luoi: dang tai thi xoay vong, loi thi nut thu lai.
                // Het lich su (hasMore == false) thi khong hien gi them.
                if (historyLoading || historyError != null) {
                    // 'item' khong co trong foundation 1.7 (BOM 2024.09.02) nen
                    // dung items(count = 1) thay the.
                    items(1, key = { "history-loading-footer" }, span = { GridItemSpan(3) }) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (historyLoading) {
                                CircularProgressIndicator(
                                    color = LocketYellow,
                                    modifier = Modifier.size(28.dp)
                                )
                            } else {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    com.locket.app.ui.components.FailureDetails(historyError ?: "Không tải được ảnh cũ",
                                        color = LocketTextDim, fontSize = 14.sp, onRetry = { viewModel.loadOlderMoments() })
                                }
                            }
                        }
                    }
                }
            }

        }

    }
}

package com.locket.app.feature.history

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.motion.LocketXSprings
import com.locket.app.feature.feed.loadOwnHistory
import java.time.YearMonth
import java.time.ZoneId

internal sealed interface HistoryViewer {
    data class Photo(val moment: Moment, val origin: Rect?) : HistoryViewer
    data class Rewind(val playlist: List<Moment>, val month: YearMonth, val zone: ZoneId,
        val options: RewindOptions) : HistoryViewer
}

@Composable
internal fun HistoryViewerContent(viewer: HistoryViewer, owner: String,
    viewModel: LocketXViewModel, onDismiss: () -> Unit) {
    when (viewer) {
        is HistoryViewer.Photo -> {
            val index by viewModel.momentIndex.collectAsStateWithLifecycle()
            val hasMore by viewModel.ownHistoryHasMore.collectAsStateWithLifecycle()
            val loading by viewModel.ownHistoryLoading.collectAsStateWithLifecycle()
            val error by viewModel.ownHistoryError.collectAsStateWithLifecycle()
            MemoryDetailDialog(
                viewModel = viewModel, moment = viewer.moment, sourceBounds = viewer.origin,
                onDismiss = onDismiss, historyMoments = remember(index, owner) { index.byOwner(owner) },
                hasMore = hasMore, loadingOlder = loading, historyError = error,
                onLoadOlder = { viewModel.loadOwnHistory() }
            )
        }
        is HistoryViewer.Rewind -> RewindPlayer(viewer.playlist, viewer.month, owner,
            viewer.zone, viewer.options, viewModel, onDismiss)
    }
}

// Draw above the entire scaffold in the same window. The calendar, header and navigation
// remain one intact backdrop throughout the transition, including its last frame.
@Composable
internal fun HistoryViewerLayer(
    onDismiss: () -> Unit,
    interceptDismiss: () -> Boolean = { false },
    content: @Composable (close: () -> Unit, progress: State<Float>) -> Unit
) {
    val progress = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = { if (!closing && !interceptDismiss()) closing = true }
    BackHandler(onBack = close)
    LaunchedEffect(closing) {
        progress.animateTo(if (closing) 0f else 1f, LocketXSprings.RouteSettle)
        if (closing) dismiss()
    }
    Box(Modifier.fillMaxSize().semantics { dialog() }
        // Win hit testing against the scaffold without consuming pager or pinch events.
        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
        .graphicsLayer { alpha = progress.value.coerceIn(0f, 1f) }) {
        content(close, progress.asState())
    }
}

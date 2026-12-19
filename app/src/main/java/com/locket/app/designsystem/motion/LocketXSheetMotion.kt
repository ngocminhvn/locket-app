package com.locket.app.designsystem.motion

import androidx.compose.ui.graphics.Shape
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.ExperimentalMaterial3Api
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import androidx.compose.material3.SheetState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.Composable

/** Keep the native Material drag/settle/scrim animation for action-driven exits too.
 * Call the navigation/selection callback only after the sheet is hidden. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberLocketXSheetExit(sheetState: SheetState): (() -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    return remember(sheetState, scope) {
        var closing = false
        val exit: (() -> Unit) -> Unit = { action ->
            if (!closing) {
                closing = true
                scope.launch {
                    try {
                        sheetState.hide()
                        if (!sheetState.isVisible) action()
                    } finally {
                        closing = false
                    }
                }
            }
        }
        exit
    }
}

/** Edge-to-edge modal with a bounded entrance and exit. Content owns its normal Back behavior. */
@Composable
internal fun LocketXAnimatedScreenDialog(
    onDismiss: () -> Unit,
    vertical: Boolean = true,
    interceptDismiss: () -> Boolean = { false },
    content: @Composable (close: () -> Unit, progress: State<Float>) -> Unit
) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val latestDismiss by rememberUpdatedState(onDismiss)
    val latestIntercept by rememberUpdatedState(interceptDismiss)
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(progress) {
        progress.animateTo(1f, LocketXSprings.RouteSettle)
    }
    val close: () -> Unit = {
        if (!closing && !latestIntercept()) {
            closing = true
            scope.launch {
                progress.animateTo(0f, LocketXSprings.RouteSettle)
                latestDismiss()
            }
        }
    }
    Dialog(onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setDimAmount(0f)
            window?.setWindowAnimations(0)
        }
        Box(Modifier.fillMaxSize().graphicsLayer {
            val fraction = progress.value
            if (vertical) translationY = size.height * (1f - fraction)
            else alpha = fraction
        }) {
            content(close, progress.asState())
        }
    }
}

/** Keep the Material sheet's native vertical drag, settle, IME and scrim,
 * but replace its predictive-back scaling with vertical-only motion.
 * A cancelled back gesture restores the same full-width sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocketXVerticalModalBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    contentColor: Color = contentColorFor(containerColor),
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.windowInsets },
    showHandle: Boolean = true,
    handleColor: Color = Color.White.copy(alpha = 0.32f),
    content: @Composable ColumnScope.() -> Unit
) {
    val progress = remember(sheetState) { Animatable(0f) }
    val dismiss by rememberUpdatedState(onDismissRequest)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = Modifier.graphicsLayer {
            translationY = size.height * 0.32f * progress.value
        },
        sheetState = sheetState,
        containerColor = containerColor,
        shape = shape,
        contentColor = contentColor,
        scrimColor = scrimColor,
        contentWindowInsets = contentWindowInsets,
        dragHandle = if (showHandle) ({ BottomSheetDefaults.DragHandle(color = handleColor) }) else null,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false)
    ) {
        PredictiveBackHandler(enabled = sheetState.isVisible) { events ->
            try {
                events.collect { event -> progress.snapTo(event.progress.coerceIn(0f, 1f)) }
                sheetState.hide()
                if (!sheetState.isVisible) dismiss()
                else progress.animateTo(0f, LocketXSprings.SheetSettle)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    progress.animateTo(0f, LocketXSprings.SheetSettle)
                }
                throw cancelled
            }
        }
        content()
    }
}

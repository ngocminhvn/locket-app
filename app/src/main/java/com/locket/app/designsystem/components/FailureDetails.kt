package com.locket.app.designsystem.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.core.common.safeMomentDiagnostic
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.compactLabelSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

private data class UiFailure(
    val title: String,
    val message: String,
    val retry: (() -> Unit)?,
    val retryLabel: String,
    val occurrence: Any = Any()
)
private val pendingFailures = MutableStateFlow<List<UiFailure>>(emptyList())

// Each modal window needs its own popup anchor. Only the top registered host renders.
private class FailureHostRegistration(val priority: Int)
private val failureHosts = mutableStateListOf<FailureHostRegistration>()
internal object FailureTopPosition : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset = IntOffset((windowSize.width - popupContentSize.width) / 2, 0)
}

internal fun reportFailure(
    message: String,
    title: String = "Thao tác thất bại",
    retryLabel: String = "Thử lại",
    onRetry: (() -> Unit)? = null
) {
    val failure = UiFailure(title, safeMomentDiagnostic(message.ifBlank { "Không có thông tin chi tiết" }), onRetry, retryLabel)
    pendingFailures.update { rows ->
        val index = rows.indexOfFirst { it.title == failure.title && it.message == failure.message }
        when {
            index >= 0 -> rows.toMutableList().apply {
                this[index] = if (failure.retry != null) failure else failure.copy(
                    retry = rows[index].retry,
                    retryLabel = rows[index].retryLabel
                )
            }
            rows.size >= 5 -> rows
            else -> rows + failure
        }
    }
}

internal fun clearReportedFailures() {
    pendingFailures.value = emptyList()
    clearNotices()
}

private fun copyFailure(context: Context, detail: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText("Chi tiết lỗi LocketX", safeMomentDiagnostic(detail))
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
    }
    clipboard.setPrimaryClip(clip)
}

@Composable
private fun FailureExpandButton(expanded: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Box(Modifier.size(width = 28.dp, height = 22.dp)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .08f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center) {
            Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "Thu gọn lỗi" else "Mở rộng chi tiết lỗi",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun FailureActions(
    detail: String,
    onRetry: (() -> Unit)?,
    retryLabel: String = "Thử lại",
    showDisabledRetry: Boolean = false,
    actionColor: Color = LocketXYellow
) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (onRetry != null || showDisabledRetry) {
            TextButton(onClick = { onRetry?.invoke() }, enabled = onRetry != null,
                modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = actionColor)) {
                Text(retryLabel, fontSize = 12.sp, autoSize = compactLabelSize(12.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else Spacer(Modifier.weight(1f))
        TextButton(onClick = { copyFailure(context, detail) },
            modifier = Modifier.weight(1f).heightIn(min = 40.dp),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = actionColor)) {
            Text("Copy mã lỗi", fontSize = 12.sp, autoSize = compactLabelSize(12.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun FailureDetails(
    message: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.error,
    fontSize: TextUnit = 13.sp,
    onRetry: (() -> Unit)? = null
) {
    val detail = remember(message) { safeMomentDiagnostic(message) }
    var expanded by remember(message) { mutableStateOf(false) }
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Box(Modifier.weight(1f).padding(top = 6.dp)) {
                if (expanded) {
                    SelectionContainer {
                        Text(detail, modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()), color = color, fontSize = fontSize)
                    }
                } else {
                    Text(detail, color = color, fontSize = fontSize, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            FailureExpandButton(expanded) { expanded = !expanded }
        }
        FailureActions(detail, onRetry)
    }
}

/** Non-modal heads-up card. Swiping up dismisses the notification, not the failed upload. */
@Composable
internal fun FailureBanner(
    title: String,
    message: String,
    onDismiss: () -> Unit,
    onRetry: (() -> Unit)? = null,
    warning: String? = null,
    retryLabel: String = "Thử lại",
    modifier: Modifier = Modifier,
    onDiscard: (() -> Unit)? = null,
    occurrence: Any? = null
) {
    val detail = remember(message) { safeMomentDiagnostic(message) }
    var expanded by remember(title, message) { mutableStateOf(false) }
    var dragY by remember(title, message) { mutableFloatStateOf(0f) }
    val dismissBanner by rememberUpdatedState(onDismiss)
    val autoDismiss = !expanded && onRetry == null && onDiscard == null
    LaunchedEffect(title, message, occurrence, autoDismiss) {
        if (autoDismiss) {
            kotlinx.coroutines.delay(5_000L)
            // Keep this occurrence's callback: a stale timer must not dismiss a new error.
            onDismiss()
        }
    }
    val swipe = Modifier.pointerInput(title, message, expanded) {
        val threshold = 48.dp.toPx()
        detectVerticalDragGestures(
            onDragStart = { dragY = 0f },
            onVerticalDrag = { change, amount ->
                change.consume()
                dragY = (dragY + amount).coerceAtMost(0f)
            },
            onDragCancel = { dragY = 0f },
            onDragEnd = {
                val shouldDismiss = dragY <= -threshold
                dragY = 0f
                if (shouldDismiss) dismissBanner()
            }
        )
    }
    // Keep the surface and its foreground paired; an alpha-adjusted surface can
    // miss Material3's contentColorFor lookup and inherit a black foreground.
    val colors = MaterialTheme.colorScheme
    val background = colors.surface.copy(alpha = 1f)
    val foreground = colors.onSurface
    val actionColor = listOf(colors.primary, Color(0xFF805500), foreground).first { candidate ->
        candidate == foreground || run {
            val a = candidate.luminance()
            val b = background.luminance()
            (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f) >= 4.5f
        }
    }
    Surface(modifier = modifier.fillMaxWidth()
        .graphicsLayer { translationY = dragY }
        .semantics { dismiss { dismissBanner(); true } }
        .then(if (expanded) Modifier else swipe),
        shape = RoundedCornerShape(24.dp),
        color = background,
        contentColor = foreground,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .35f)),
        shadowElevation = 8.dp) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth().then(if (expanded) swipe else Modifier),
                verticalAlignment = Alignment.CenterVertically) {
                Text(title, modifier = Modifier.weight(1f), color = foreground,
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                FailureExpandButton(expanded) { expanded = !expanded }
            }
            if (expanded) {
                SelectionContainer {
                    Text(detail, modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()), color = foreground, fontSize = 12.sp)
                }
            } else {
                Text(detail, modifier = Modifier.fillMaxWidth(), color = foreground, fontSize = 13.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (warning != null) Text(warning, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FailureActions(detail, onRetry, retryLabel, showDisabledRetry = true, actionColor = actionColor)
            if (expanded && onDiscard != null) {
                TextButton(onClick = onDiscard, modifier = Modifier.align(Alignment.End),
                    colors = ButtonDefaults.textButtonColors(contentColor = actionColor)) {
                    Text("Bỏ lần gửi", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
internal fun FailureHost(priority: Int = 0) {
    val registration = remember(priority) { FailureHostRegistration(priority) }
    DisposableEffect(registration) {
        failureHosts.add(registration)
        onDispose { failureHosts.remove(registration) }
    }
    val active = failureHosts.lastOrNull { candidate ->
        candidate.priority == failureHosts.maxOfOrNull { it.priority }
    }
    if (active !== registration) return
    val failures by pendingFailures.collectAsStateWithLifecycle()
    NoticeHost(blocked = failures.isNotEmpty())
    failures.firstOrNull()?.let { failure ->
        val dismiss: () -> Unit = { pendingFailures.update { rows -> rows.filterNot { it === failure } } }
        Popup(popupPositionProvider = FailureTopPosition, onDismissRequest = dismiss,
            properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false)) {
            FailureBanner(title = failure.title, message = failure.message, onDismiss = dismiss,
                onRetry = failure.retry?.let { retry -> { dismiss(); retry() } },
                retryLabel = failure.retryLabel,
                occurrence = failure.occurrence,
                modifier = Modifier.statusBarsPadding().padding(horizontal = 14.dp, vertical = 8.dp))
        }
    }
}

package com.locket.app.designsystem.components

import android.os.SystemClock
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.designsystem.theme.LocketXYellow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

private data class Notice(val text: String, val warning: Boolean, val expires: Long)
private val notice = MutableStateFlow<Notice?>(null)
private val offline = MutableStateFlow(false)

internal fun showNotice(text: String, warning: Boolean = false) {
    if (text.isBlank()) return
    val now = SystemClock.elapsedRealtime()
    notice.update { previous ->
        if (previous != null && previous.expires > now &&
            (previous.text == text || (previous.warning && !warning))) previous
        else Notice(text, warning, now + if (warning) 3000L else 1600L)
    }
}

internal fun clearNotices() { notice.value = null }
internal fun setOfflineIndicator(visible: Boolean) { offline.value = visible }

// The active failure host owns the window. A retry banner always takes precedence.
@Composable
internal fun NoticeHost(blocked: Boolean) {
    val current by notice.collectAsStateWithLifecycle()
    val disconnected by offline.collectAsStateWithLifecycle()
    val item = current
    LaunchedEffect(item) {
        if (item == null) return@LaunchedEffect
        delay((item.expires - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        notice.compareAndSet(item, null)
    }
    if (blocked) return
    val live = item?.takeIf { it.expires > SystemClock.elapsedRealtime() }
    val label = live?.text ?: if (disconnected) "Ngoại tuyến" else return
    val warning = live?.warning == true || live == null
    Popup(popupPositionProvider = FailureTopPosition,
        properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false)) {
        var entered by remember(label) { mutableStateOf(false) }
        LaunchedEffect(label) { entered = true }
        AnimatedVisibility(entered, enter = fadeIn(tween(140)) + scaleIn(tween(160), initialScale = .88f)) {
            Row(Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)
                .widthIn(max = 340.dp).background(Color(0xF029292B), CircleShape)
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(when {
                    live == null -> Icons.Default.WifiOff
                    warning -> Icons.Default.Warning
                    else -> Icons.Default.Check
                }, null, Modifier.size(18.dp), tint = if (warning) LocketXYellow else Color.White)
                Text(label, fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.SemiBold,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

package com.locket.app.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.locket.app.designsystem.motion.locketXPressScale
import com.locket.app.designsystem.motion.rememberLocketXPopupEntrance
import com.locket.app.designsystem.theme.LocketXYellow

internal val DialogPanel = Color(0xFF303134)
internal val DialogDanger = Color(0xFFFF777A)
private val Secondary = Color(0xFF393A3D)
private val Ink = Color(0xFF141517)
private val Muted = Color(0xFFB8B9BF)
internal val LocalInLocketXDialog = staticCompositionLocalOf { false }

@Composable
private fun DialogFrame(onDismissRequest: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val dismiss by rememberUpdatedState(onDismissRequest)
        Box(Modifier.fillMaxSize()) {
            // The window fills the screen. Only taps behind the Surface should dismiss it.
            Box(Modifier.matchParentSize().pointerInput(Unit) {
                detectTapGestures { dismiss() }
            })

            // Keep the panel centered even if system bar insets arrive after the first frame.
            val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
            val padding = bars.asPaddingValues()
            val clearance = maxOf(padding.calculateTopPadding(), padding.calculateBottomPadding())
            val vertical = PaddingValues(vertical = clearance)
            Box(
                modifier = Modifier.fillMaxSize()
                    .windowInsetsPadding(bars.only(WindowInsetsSides.Horizontal))
                    .padding(vertical)
                    .consumeWindowInsets(vertical)
                    .imePadding(),
                contentAlignment = Alignment.Center
            ) { content() }
        }
    }
}

@Composable
internal fun LocketXDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)? = null,
    confirmButton: (@Composable () -> Unit)? = null,
    dismissButton: (@Composable () -> Unit)? = null,
    extraButton: (@Composable () -> Unit)? = null,
    showClose: Boolean = false,
    stackActions: Boolean = false,
    panelModifier: Modifier = Modifier
) {
    DialogFrame(onDismissRequest) {
        val entry = rememberLocketXPopupEntrance()
        Surface(
            modifier = panelModifier.widthIn(max = 460.dp).fillMaxWidth(0.88f).graphicsLayer {
                alpha = entry.value
                scaleX = 0.95f + 0.05f * entry.value
                scaleY = scaleX
            },
            shape = RoundedCornerShape(30.dp),
            color = Color(0xFF232426),
            contentColor = Color.White
        ) {
            CompositionLocalProvider(LocalInLocketXDialog provides true) {
                val compact = LocalConfiguration.current.screenHeightDp < 480
                val scroll = rememberScrollState()
                Column(Modifier.then(if (compact) Modifier.verticalScroll(scroll) else Modifier).padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            ProvideTextStyle(MaterialTheme.typography.titleLarge.copy(
                                fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold
                            )) { title() }
                        }
                        if (showClose) {
                            val press = remember { MutableInteractionSource() }
                            Box(
                                Modifier.size(48.dp).locketXPressScale(press)
                                    .clickable(press, null, role = Role.Button, onClick = onDismissRequest),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Close, "Đóng",
                                    Modifier.size(32.dp).background(Secondary, CircleShape).padding(7.dp))
                            }
                        }
                    }
                    if (text != null) {
                        val body = if (compact) Modifier else Modifier.weight(1f, fill = false).verticalScroll(scroll)
                        Column(body.fillMaxWidth()) {
                            ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp)) {
                                text()
                            }
                        }
                    }
                    if (extraButton != null) extraButton()
                    if (confirmButton != null) {
                        if (dismissButton == null) confirmButton()
                        else if (stackActions || LocalDensity.current.fontScale > 1.2f || LocalConfiguration.current.screenWidthDp < 350) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                confirmButton()
                                dismissButton()
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) { dismissButton() }
                                Box(Modifier.weight(1f)) { confirmButton() }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DialogAction(
    onClick: () -> Unit,
    enabled: Boolean = true,
    secondary: Boolean = false,
    destructive: Boolean = false,
    dimWhenDisabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    val press = remember { MutableInteractionSource() }
    val fill = when {
        secondary -> Secondary
        destructive -> DialogDanger
        else -> LocketXYellow
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).locketXPressScale(press)
            .graphicsLayer { alpha = if (enabled || !dimWhenDisabled) 1f else 0.52f }
            .clip(CircleShape).background(fill)
            .clickable(press, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides if (secondary) Color.White else Ink) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(
                fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center
            )) { content() }
        }
    }
}

@Composable
internal fun DialogChoice(
    title: String, detail: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit
) {
    val press = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().locketXPressScale(press)
            .selectable(selected, press, null, enabled, Role.RadioButton, onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(detail, fontSize = 13.sp, color = Muted)
        }
        Spacer(Modifier.width(8.dp))
        if (selected) Icon(Icons.Default.Check, null,
            Modifier.size(20.dp).background(DialogDanger, CircleShape).padding(3.dp), tint = Ink)
        else Box(Modifier.size(20.dp).background(Muted, CircleShape).padding(2.dp).background(DialogPanel, CircleShape))
    }
}

@Composable
internal fun DialogSegments(labels: List<String>, selected: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().background(Ink, CircleShape).selectableGroup().padding(4.dp)) {
        labels.forEachIndexed { index, label ->
            val active = index == selected
            val press = remember { MutableInteractionSource() }
            Box(
                Modifier.weight(1f).heightIn(min = 40.dp).locketXPressScale(press)
                    .background(if (active) Color(0xFF414245) else Color.Transparent, CircleShape)
                    .selectable(active, press, null, enabled, Role.RadioButton) { onSelect(index) }
                    .padding(6.dp),
                contentAlignment = Alignment.Center
            ) { Text(label, color = if (active) Color.White else Muted, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DialogSlider(
    label: String, display: String, value: Float, range: ClosedFloatingPointRange<Float>,
    steps: Int, enabled: Boolean, onValueChange: (Float) -> Unit
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            Text(display, color = LocketXYellow, fontWeight = FontWeight.Bold)
        }
        DialogTrack(value, onValueChange, range, enabled, steps)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DialogTrack(
    value: Float, onValueChange: (Float) -> Unit, valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean, steps: Int = 0
) {
    Slider(
        value = value, onValueChange = onValueChange, valueRange = valueRange, steps = steps, enabled = enabled,
        colors = SliderDefaults.colors(
            thumbColor = LocketXYellow,
            activeTrackColor = LocketXYellow,
            inactiveTrackColor = Color(0xFF505155)
        )
    )
}

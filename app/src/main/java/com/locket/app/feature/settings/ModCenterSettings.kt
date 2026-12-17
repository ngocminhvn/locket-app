package com.locket.app.feature.settings


import android.content.Context
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.app.LocketXViewModel
import com.locket.app.designsystem.theme.FontStyle
import com.locket.app.designsystem.theme.FontStylePrefs
import com.locket.app.designsystem.theme.LocalLocketXFontStyle
import com.locket.app.designsystem.theme.LocketXModalBg
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.compactLabelSize
import com.locket.app.designsystem.theme.fontFamilyFor
import com.locket.app.feature.camera.CameraSettingsDialog
import com.locket.app.feature.profile.ProfileSettingsRow
import com.locket.app.feature.profile.profileTextStyle
import com.locket.app.feature.streak.StreakRecoverySetting
import com.locket.app.integration.update.LocalUpdateActions
import com.locket.app.integration.widget.LocketXWidgetUpdater

@Composable
fun ModCenterSettings(viewModel: LocketXViewModel) {
    val context = LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    val updateActions = LocalUpdateActions.current
    var showCameraSettings by remember { mutableStateOf(false) }
    ProfileSettingsRow(
        icon = { Icon(Icons.Default.Info, null, tint = Color.White) },
        title = "Phiên bản ứng dụng",
        subtitle = version,
        enabled = updateActions?.canCheck?.invoke() == true,
        onLongClick = { updateActions?.check?.invoke("dev") },
        onClick = { updateActions?.check?.invoke("release") }
    )
    ProfileSettingsRow(
        icon = { Icon(Icons.Default.CameraAlt, null, tint = Color(0xFFCCCCCC)) },
        title = "Cài đặt Camera",
        trailing = { Icon(Icons.Default.ChevronRight, null, tint = LocketXTextDim) },
        onClick = { showCameraSettings = true }
    )
    if (showCameraSettings) CameraSettingsDialog { showCameraSettings = false }

    var showFontPicker by remember { mutableStateOf(false) }
    val fontStyle = LocalLocketXFontStyle.current
    ProfileSettingsRow(
        icon = { Icon(Icons.Default.TextFields, null, tint = Color(0xFFCCCCCC)) },
        title = "Kiểu chữ",
        subtitle = fontStyle.description,
        trailing = { Icon(Icons.Default.ChevronRight, null, tint = LocketXTextDim) },
        onClick = { showFontPicker = true }
    )
    if (showFontPicker) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showFontPicker = false }) {
            Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp), color = LocketXModalBg) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Kiểu chữ", fontWeight = FontWeight.Bold, fontSize = 22.sp)
                    FontStyle.entries.forEach { style ->
                        val selected = style == fontStyle
                        Card(
                            onClick = {
                                FontStylePrefs.set(context, style)
                                LocketXWidgetUpdater.updateAll(context.applicationContext)
                                showFontPicker = false
                            },
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = if (selected) LocketXYellow.copy(alpha = 0.13f) else Color(0xFF29292B)),
                            border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) LocketXYellow else Color.Transparent)
                        ) {
                            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(style.label + " · " + style.description, style = profileTextStyle(16.sp, 21.sp, FontWeight.Bold).copy(fontFamily = fontFamilyFor(style)),
                                        autoSize = compactLabelSize(16.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    Text("Chào bạn! Khoảnh khắc hôm nay", style = profileTextStyle(14.sp, 18.sp, FontWeight.Medium).copy(fontFamily = fontFamilyFor(style)), color = LocketXTextDim)
                                }
                                RadioButton(selected = selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = LocketXYellow))
                            }
                        }
                    }
                    TextButton(onClick = { showFontPicker = false }, modifier = Modifier.align(Alignment.End)) { Text("Đóng") }
                }
            }
        }
    }

    StreakRecoverySetting(viewModel)

    var showPrivacy by remember { mutableStateOf(false) }
    ProfileSettingsRow(
        icon = { Icon(Icons.Default.VisibilityOff, null, tint = Color(0xFFCCCCCC)) },
        title = "Riêng tư",
        trailing = { Icon(Icons.Default.ChevronRight, null, tint = LocketXTextDim) },
        onClick = { showPrivacy = true }
    )
    if (showPrivacy) ModPrivacyDialog(viewModel) { showPrivacy = false }
}

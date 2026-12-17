package com.locket.app.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.sendsReadReceipts
import com.locket.app.app.session.setSendsReadReceipts
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXModalBg
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.compactLabelSize
import com.locket.app.feature.camera.CameraOption
import com.locket.app.feature.moment.sendsMomentViewReceipts
import com.locket.app.feature.moment.setSendsMomentViewReceipts
import com.locket.app.feature.moment.setShowViewCount
import com.locket.app.feature.profile.profileTextStyle
import com.locket.app.integration.update.LOCKET_DOWNLOAD_URL
import com.locket.app.integration.update.REPO
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
internal fun LocketXAppInfoDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    fun open(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { com.locket.app.designsystem.components.reportFailure("Không mở được liên kết") }
    }
    fun share() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, LOCKET_DOWNLOAD_URL)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Chia sẻ ứng dụng")) }
            .onFailure { com.locket.app.designsystem.components.reportFailure("Không mở được chia sẻ") }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose) {
        Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
            color = LocketXModalBg,
            contentColor = Color.White
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("LocketX App", modifier = Modifier.weight(1f), style = profileTextStyle(22.sp, 28.sp, FontWeight.Bold),
                        autoSize = compactLabelSize(22.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Close, "Đóng", tint = LocketXTextDim)
                    }
                }
                Text("Ứng dụng Android mã nguồn mở để chia sẻ khoảnh khắc với bạn bè qua widget, ảnh, video và tin nhắn. Đây không phải ứng dụng LocketX chính thức.", style = profileTextStyle(16.sp, 23.sp, FontWeight.Medium))
                val actions = listOf(
                    Triple(Icons.Default.Download, "Tải xuống", { open(LOCKET_DOWNLOAD_URL) }),
                    Triple(Icons.Default.Code, "GitHub", { open(REPO) }),
                    Triple(Icons.Default.Share, "Chia sẻ", { share() })
                )
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    val compactStyle = profileTextStyle(12.sp, 16.sp, FontWeight.SemiBold)
                        .copy(fontSize = 10.sp)
                    val widestLabel = actions.maxOf { (_, label, _) ->
                        with(density) {
                            measurer.measure(label, style = compactStyle, maxLines = 1, softWrap = false).size.width.toDp()
                        }
                    }
                    // Fit three equal pills without clipping Vietnamese labels.
                    // Narrow windows or enlarged system fonts use full-width pills.
                    val gap = 6.dp
                    val requiredWidth = (widestLabel + 34.dp) * 3 + gap * 2
                    if (maxWidth >= requiredWidth) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            actions.forEach { (icon, label, action) ->
                                AppInfoAction(icon, label, action, Modifier.weight(1f))
                            }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                            actions.forEach { (icon, label, action) ->
                                AppInfoAction(icon, label, action, Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppInfoAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    action: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = action,
        modifier = modifier.heightIn(min = 48.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(50),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, LocketXYellow.copy(alpha = 0.55f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = androidx.compose.ui.graphics.lerp(LocketXModalBg, LocketXYellow, 0.05f),
            contentColor = LocketXYellow
        )
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            label,
            modifier = Modifier.weight(1f, fill = false),
            style = profileTextStyle(12.sp, 16.sp, FontWeight.SemiBold),
            autoSize = compactLabelSize(12.sp),
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun ModPrivacyDialog(viewModel: LocketXViewModel, onClose: () -> Unit) {
    val user by viewModel.currentUser.collectAsStateWithLifecycle()
    val showViewCount by viewModel.showViewCount.collectAsStateWithLifecycle()
    var momentReceipt by remember(user.uid) { mutableStateOf(viewModel.sendsMomentViewReceipts(user.uid)) }
    var chatReceipt by remember(user.uid) { mutableStateOf(viewModel.sendsReadReceipts(user.uid)) }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = LocketXModalBg,
        title = { Text("Riêng tư", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CameraOption("Hiện lượt xem Moment", "Hiển thị người đã xem Moment của bạn", showViewCount, true) {
                    viewModel.setShowViewCount(it)
                }
                CameraOption("Hiện trạng thái xem Moment", "Báo cho bạn bè khi bạn xem Moment của họ", momentReceipt, user.uid.isNotBlank()) {
                    viewModel.setSendsMomentViewReceipts(user.uid, it)
                    momentReceipt = it
                }
                CameraOption("Hiện trạng thái xem tin nhắn", "Gửi trạng thái đã đọc khi mở cuộc trò chuyện", chatReceipt, user.uid.isNotBlank()) {
                    viewModel.setSendsReadReceipts(user.uid, it)
                    chatReceipt = it
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Xong", color = LocketXYellow) } }
    )
}

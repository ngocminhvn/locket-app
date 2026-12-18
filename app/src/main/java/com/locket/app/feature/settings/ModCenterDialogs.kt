package com.locket.app.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.sendsReadReceipts
import com.locket.app.app.session.setSendsReadReceipts
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.theme.LocketXModalBg
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.feature.camera.CameraOption
import com.locket.app.feature.moment.sendsMomentViewReceipts
import com.locket.app.feature.moment.setSendsMomentViewReceipts
import com.locket.app.feature.moment.setShowViewCount
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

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

package com.locket.app.feature.profile

import androidx.compose.foundation.layout.*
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
import kotlinx.coroutines.launch
import com.locket.app.app.LocketXViewModel
import com.locket.app.designsystem.theme.LocketXModalBg
import com.locket.app.designsystem.theme.LocketXOnYellow
import com.locket.app.designsystem.theme.LocketXRed
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.integration.push.NotificationPreference
import com.locket.app.integration.push.NotificationPreferences

private data class NotificationToggle(
    val preference: NotificationPreference,
    val title: String,
    val subtitle: String
)

private val notificationToggles = listOf(
    NotificationToggle(
        NotificationPreference.NEW_MOMENTS,
        "Locket mới",
        "Khi bạn bè gửi Locket mới"
    ),
    NotificationToggle(
        NotificationPreference.MEMORY_MOMENTS,
        "Kỷ niệm",
        "Nhắc lại khoảnh khắc cũ và Rewind"
    ),
    NotificationToggle(
        NotificationPreference.NEW_ROLLCALL_POSTS,
        "Bài Rollcall mới",
        "Khi có bài Rollcall mới"
    )
)

/**
 * Detailed notification toggles like the original sheet. The local copy
 * filters FCM on-device immediately; the server copy is written through
 * `setUserPreferences` so the sender can stop sending.
 */
@Composable
internal fun NotificationSettingsDialog(
    viewModel: LocketXViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val user by viewModel.currentUser.collectAsStateWithLifecycle()
    val owner = user.uid
    var states by remember(owner) {
        mutableStateOf(notificationToggles.associate {
            it.preference to NotificationPreferences.isEnabled(context, owner, it.preference)
        })
    }
    var syncError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LocketXModalBg,
        title = { Text("Cài đặt thông báo", color = Color.White) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                notificationToggles.forEach { toggle ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(toggle.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text(toggle.subtitle, color = LocketXTextDim, fontSize = 13.sp)
                        }
                        Switch(
                            checked = states[toggle.preference] == true,
                            onCheckedChange = { enabled ->
                                states = states + (toggle.preference to enabled)
                                NotificationPreferences.setEnabled(context, owner, toggle.preference, enabled)
                                syncError = null
                                scope.launch {
                                    viewModel.syncNotificationPreference(toggle.preference, enabled)
                                        .onFailure {
                                            syncError = "Đã lưu trên máy nhưng chưa đồng bộ được với máy chủ."
                                        }
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = LocketXOnYellow,
                                checkedTrackColor = LocketXYellow
                            )
                        )
                    }
                }
                syncError?.let { Text(it, color = LocketXRed, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Xong", color = LocketXYellow) }
        }
    )
}

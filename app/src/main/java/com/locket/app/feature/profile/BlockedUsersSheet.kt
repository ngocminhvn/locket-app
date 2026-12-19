package com.locket.app.feature.profile

import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.model.BlockedUser
import com.locket.app.core.network.fetchBlockedUsers
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.designsystem.theme.LocketXRed
import com.locket.app.designsystem.theme.LocketXSheetBg
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.feature.friends.unblockUser

/**
 * Danh sach that cac tai khoan bi chan (bottom sheet, cung kieu overlay
 * nhu QrShareBottomSheet: nen mo full man hinh + khung duoi bo tron 32dp,
 * nen 0xFF141416).
 * Nguon that: viewModel.blockedUsers — REST Firestore
 * users/{uid}/blocked_users (xem ApiClient.fetchBlockedUsers). Khong co ai
 * thi hien dong "Không có tài khoản bị chặn" dua tren du lieu that, khong
 * phai Toast gia. Moi hang co nut "Bỏ chặn" goi unblockUser that.
 */
@Composable
internal fun BlockedUsersBottomSheet(
    viewModel: LocketXViewModel,
    blockedUsers: List<com.locket.app.core.model.BlockedUser>,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var unblockingUid by remember { mutableStateOf<String?>(null) }
    var confirmUnblock by remember { mutableStateOf<com.locket.app.core.model.BlockedUser?>(null) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC000000))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.7f)
                .clickable(enabled = false) {}
                .clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp))
                .background(LocketXSheetBg)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(width = 40.dp, height = 4.dp)
                    .background(Color(0xFF48484A), RoundedCornerShape(2.dp))
            )

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = "Tài khoản bị chặn",
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(16.dp))

            if (blockedUsers.isEmpty()) {
                Text(
                    text = "Không có tài khoản bị chặn",
                    color = LocketXTextDim,
                    fontSize = 16.sp
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(blockedUsers, key = { it.uid }) { blocked ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(LocketXAvatarBg),
                                contentAlignment = Alignment.Center
                            ) {
                                AvatarAsyncImage(blocked.avatarUrl, null, Modifier.fillMaxSize(), name = blocked.displayName.ifBlank { blocked.username }, uid = blocked.uid)
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = blocked.displayName.ifBlank { blocked.username.ifBlank { blocked.uid } },
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                if (blocked.username.isNotBlank()) {
                                    Text(
                                        text = "@${blocked.username}",
                                        color = LocketXTextDim,
                                        fontSize = 14.sp
                                    )
                                }
                            }

                            TextButton(
                                onClick = { if (unblockingUid == null) confirmUnblock = blocked },
                                enabled = unblockingUid == null
                            ) {
                                Text(
                                    if (unblockingUid == blocked.uid) "Đang bỏ chặn..." else "Bỏ chặn",
                                    color = LocketXRed, fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    confirmUnblock?.let { blocked ->
        LocketXDialog(
            onDismissRequest = { if (unblockingUid == null) confirmUnblock = null },
            title = { Text("Bỏ chặn ${blocked.displayName.ifBlank { blocked.username }}?", color = Color.White, fontWeight = FontWeight.Bold) },
            text = { Text("Người này sẽ có thể gửi Locket và tin nhắn cho bạn trở lại.", color = LocketXTextDim) },
            confirmButton = {
                DialogAction(
                    enabled = unblockingUid == null,
                    onClick = {
                        unblockingUid = blocked.uid
                        viewModel.unblockUser(
                            userUid = blocked.uid,
                            onSuccess = {
                                Toast.makeText(context, "Đã bỏ chặn ${blocked.displayName.ifBlank { blocked.username }}", Toast.LENGTH_SHORT).show()
                                unblockingUid = null
                                confirmUnblock = null
                            },
                            onError = { err ->
                                com.locket.app.designsystem.components.reportFailure("Lỗi: $err")
                                unblockingUid = null
                            }
                        )
                    }
                ) { Text("Bỏ chặn", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                DialogAction(secondary = true, enabled = unblockingUid == null, onClick = { confirmUnblock = null }) {
                    Text("Hủy")
                }
            }
        )
    }
}

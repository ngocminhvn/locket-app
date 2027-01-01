package com.locket.app.feature.profile

import com.locket.app.designsystem.components.LocketXEmptyState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block

import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction

import android.widget.Toast
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import com.locket.app.designsystem.motion.LocketXVerticalModalBottomSheet
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.designsystem.theme.LocketXSheetBg
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.feature.friends.unblockUser

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BlockedUsersBottomSheet(
    viewModel: LocketXViewModel,
    blockedUsers: List<BlockedUser>,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var unblockingUid by remember { mutableStateOf<String?>(null) }
    var confirmUnblock by remember { mutableStateOf<BlockedUser?>(null) }
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    LocketXVerticalModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocketXSheetBg,
        shape = RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = minOf(200.dp, screenHeight * 0.32f), max = screenHeight * 0.56f)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Tài khoản bị chặn",
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(16.dp))

            if (blockedUsers.isEmpty()) {
                LocketXEmptyState(Icons.Default.Block, "Chưa chặn ai", compact = true)
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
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
                                    .size(54.dp)
                                    .clip(CircleShape)
                                    .background(LocketXAvatarBg),
                                contentAlignment = Alignment.Center
                            ) {
                                AvatarAsyncImage(blocked.avatarUrl, null, Modifier.fillMaxSize(), name = blocked.displayName.ifBlank { blocked.username }, uid = blocked.uid, avatarSurface = null)
                            }

                            Spacer(modifier = Modifier.width(14.dp))

                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = blocked.displayName.ifBlank { blocked.username.ifBlank { blocked.uid } },
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (blocked.username.isNotBlank()) {
                                    Text(
                                        text = "@${blocked.username}",
                                        color = LocketXTextDim,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        fontSize = 14.sp
                                    )
                                }
                            }

                            Button(
                                onClick = { if (unblockingUid == null) confirmUnblock = blocked },
                                enabled = unblockingUid == null,
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color.White.copy(alpha = 0.10f),
                                    contentColor = Color.White.copy(alpha = 0.82f)
                                )
                            ) {
                                Text("Bỏ chặn", fontSize = 15.sp, fontWeight = FontWeight.Bold)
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
                                reportFailure("Lỗi: $err")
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

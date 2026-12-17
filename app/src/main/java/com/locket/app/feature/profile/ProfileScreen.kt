package com.locket.app.feature.profile



import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.logout
import com.locket.app.core.network.changeProfileInfo
import com.locket.app.core.network.fetchBlockedUsers
import com.locket.app.core.network.uploadProfilePicture
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.LocketXOnYellow
import com.locket.app.designsystem.theme.LocketXRed
import com.locket.app.designsystem.theme.LocketXSheetSurface
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.feature.friends.refreshBlockedUsers
import com.locket.app.feature.rollcall.RollcallBrowseDialog
import com.locket.app.feature.settings.AppearancePrefs
import com.locket.app.feature.settings.AppearanceSheet
import com.locket.app.feature.settings.LocketXAppInfoDialog
import com.locket.app.feature.settings.ModCenterSettings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
fun ProfileScreen(
    viewModel: LocketXViewModel,
    onBack: () -> Unit,
    onSwitchAccounts: () -> Unit
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()

    var showQrModal by remember { mutableStateOf(false) }
    var showAppInfo by remember { mutableStateOf(false) }
    var showBlockedUsers by remember { mutableStateOf(false) }
    var showEditNameDialog by remember { mutableStateOf(false) }
    var isUploadingAvatar by remember { mutableStateOf(false) }
    var goldBadgeActive by remember { mutableStateOf(AppearancePrefs.badge(context)) }
    var appearanceSheet by remember { mutableStateOf<String?>(null) }

    // Chon anh dai dien tu gallery -> nen ve JPEG -> upload that len
    // Storage users/{uid}/public/profile_pic.jpg (xem ApiClient
    // .uploadProfilePicture, dung duong dan goc da xac minh).
    val avatarPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null || isUploadingAvatar) return@rememberLauncherForActivityResult
        isUploadingAvatar = true
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                try {
                    val bitmap = context.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it)
                    } ?: return@withContext null
                    ByteArrayOutputStream().use { out ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                        out.toByteArray()
                    }
                } catch (e: Exception) {
                    null
                }
            }
            if (bytes == null) {
                isUploadingAvatar = false
                com.locket.app.designsystem.components.reportFailure("Không đọc được ảnh đã chọn")
                return@launch
            }
            viewModel.updateProfilePicture(
                imageBytes = bytes,
                onSuccess = {
                    isUploadingAvatar = false
                    Toast.makeText(context, "Đã đổi ảnh đại diện", Toast.LENGTH_SHORT).show()
                },
                onError = { err ->
                    isUploadingAvatar = false
                    com.locket.app.designsystem.components.reportFailure("Lỗi: $err")
                }
            )
        }
    }

    val user by viewModel.currentUser.collectAsStateWithLifecycle()
    val rollcallFriends by viewModel.friends.collectAsStateWithLifecycle()
    var rollcallOpen by remember(user.uid) { mutableStateOf(false) }
    val isSyncing by viewModel.isSyncing.collectAsStateWithLifecycle()
    val blockedUsers by viewModel.blockedUsers.collectAsStateWithLifecycle()
    LaunchedEffect(user.uid) { if (user.uid.isNotBlank()) viewModel.refreshProfileScreen() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(LocketXBlack)
            .statusBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .verticalScroll(scrollState)
                .padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // The fixed navigation controls overlay the avatar's top edge.
            Box(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Box(
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 16.dp).size(116.dp),
                    contentAlignment = Alignment.BottomEnd
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize().clip(CircleShape)
                            .background(LocketXBlack).border(3.dp, if (goldBadgeActive) LocketXYellow else LocketXAvatarBg, CircleShape)
                            .padding(7.dp).clip(CircleShape).background(LocketXAvatarBg),
                        contentAlignment = Alignment.Center
                    ) {
                        AvatarAsyncImage(user.profilePictureUrl, null, Modifier.fillMaxSize(), name = user.displayName.ifBlank { user.username }, uid = user.uid, displayDp = 102f)
                    }

                    if (goldBadgeActive) Box(
                        modifier = Modifier.size(40.dp)
                            .background(LocketXYellow, CircleShape)
                            .border(3.dp, LocketXBlack, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Favorite, null, tint = LocketXBlack, modifier = Modifier.size(20.dp))
                    }
                }


            }

            Spacer(modifier = Modifier.height(5.dp))

            // Name & Edit photo — "Chỉnh ảnh" mo gallery that (upload
            // Storage + changeProfileInfo), "Đổi tên" mo dialog doi ten that.
            Text(
                text = user.displayName.ifBlank { user.username.ifBlank { "Tài khoản LocketX" } },
                color = Color.White,
                style = profileTextStyle(24.sp, 29.sp, FontWeight.Bold)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isUploadingAvatar) "Đang tải ảnh lên..." else "Chỉnh ảnh",
                    color = LocketXYellow,
                    style = profileTextStyle(14.sp, 18.sp, FontWeight.SemiBold),
                    modifier = Modifier.clickable(enabled = !isUploadingAvatar) {
                        avatarPicker.launch("image/*")
                    }
                )
                Text(
                    text = "Đổi tên",
                    color = LocketXYellow,
                    style = profileTextStyle(14.sp, 18.sp, FontWeight.SemiBold),
                    modifier = Modifier.clickable { showEditNameDialog = true }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Separate rounded cards with the narrow gap from the reference.
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 17.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                        .background(LocketXSheetSurface)
                        .heightIn(min = 84.dp).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(40.dp).clip(CircleShape).clickable { rollcallOpen = true },
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Campaign, "Xem Rollcall", tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Rollcall", color = Color.White, style = profileTextStyle(16.sp, 20.sp, FontWeight.Bold))
                        Text("Xem ảnh của bạn bè", color = LocketXTextDim, style = profileTextStyle(15.sp, 19.sp, FontWeight.Medium))
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(24.dp))
                            .drawBehind {
                                drawRoundRect(
                                    color = LocketXYellow.copy(alpha = 0.32f),
                                    cornerRadius = CornerRadius(24.dp.toPx()),
                                    style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())))
                                )
                            }
                            .clickable { rollcallOpen = true }
                            .size(width = 56.dp, height = 40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("XEM", color = LocketXYellow, style = profileTextStyle(14.sp, 18.sp, FontWeight.Bold))
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp, bottomStart = 24.dp, bottomEnd = 24.dp))
                        .background(LocketXSheetSurface)
                        .heightIn(min = 84.dp).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier.size(40.dp).clip(CircleShape)
                            .background(LocketXBlack).border(2.dp, LocketXYellow, CircleShape)
                            .padding(4.dp).clip(CircleShape).background(LocketXAvatarBg),
                        contentAlignment = Alignment.Center
                    ) {
                        AvatarAsyncImage(user.profilePictureUrl, null, Modifier.fillMaxSize(), name = user.displayName.ifBlank { user.username }, uid = user.uid)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Mời bạn bè tham gia LocketX!", color = Color.White, style = profileTextStyle(16.sp, 20.sp, FontWeight.Bold))
                        if (user.username.isNotBlank()) {
                            Text("locket.cam/${user.username}", color = LocketXTextDim, style = profileTextStyle(15.sp, 19.sp, FontWeight.Medium))
                        }
                    }
                    IconButton(onClick = { showQrModal = true }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.Share, null, tint = Color.LightGray)
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Section: LocketX Gold
            SectionTitle("LocketX Gold")
            SettingsItem(
                icon = {
                    Box(Modifier.size(20.dp).background(LocketXYellow, RoundedCornerShape(3.dp)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Favorite, null, tint = LocketXBlack, modifier = Modifier.size(14.dp))
                    }
                },
                title = "Choose app icon",
                onClick = { appearanceSheet = "icon" }
            )
            SettingsItem(
                icon = {
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.align(Alignment.BottomStart).size(19.dp).border(2.dp, LocketXYellow, RoundedCornerShape(3.dp)))
                        Icon(Icons.Default.Edit, null, tint = LocketXYellow, modifier = Modifier.align(Alignment.TopEnd).size(19.dp).background(LocketXBlack, CircleShape))
                    }
                },
                title = "Chỉnh sửa khung widget",
                onClick = { appearanceSheet = "widget" }
            )
            SettingsItem(
                icon = { Icon(Icons.Default.Brush, null, tint = LocketXYellow) },
                title = "Choose camera theme",
                onClick = { appearanceSheet = "camera" }
            )
            SettingsItem(
                icon = {
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Stars, null, tint = LocketXYellow, modifier = Modifier.fillMaxSize())
                        Icon(Icons.Default.Favorite, null, tint = LocketXBlack, modifier = Modifier.size(14.dp).background(LocketXYellow, CircleShape))
                    }
                },
                title = "Huy hiệu Gold (Local)",
                trailing = {
                    Switch(
                        checked = goldBadgeActive,
                        onCheckedChange = { goldBadgeActive = it; AppearancePrefs.setBadge(context, it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = LocketXOnYellow,
                            checkedTrackColor = LocketXYellow
                        )
                    )
                }
            )
            SettingsItem(
                icon = { Icon(Icons.AutoMirrored.Filled.ReceiptLong, null, tint = LocketXYellow) },
                title = "Quản lý Gói đăng ký",
                onClick = { appearanceSheet = "subscription" }
            )

            Spacer(modifier = Modifier.height(16.dp))

            SectionTitle("Mod Center")
            ModCenterSettings(viewModel)
            Spacer(modifier = Modifier.height(16.dp))

            SectionTitle("Tổng quát")
            GeneralProfileSettings(viewModel, user.displayName) { showEditNameDialog = true }
            Spacer(modifier = Modifier.height(16.dp))

            // Section: Riêng tư & bảo mật
            SectionTitle("Riêng tư & bảo mật")
            // Danh sach that: doc tu Firestore users/{uid}/blocked_users
            // (xem ApiClient.fetchBlockedUsers), khong phai Toast gia.
            SettingsItem(
                icon = { Icon(Icons.Default.Block, null, tint = Color.White) },
                title = "Tài khoản bị chặn",
                onClick = {
                    viewModel.refreshBlockedUsers()
                    showBlockedUsers = true
                }
            )
            SettingsItem(
                icon = { Icon(Icons.Default.Security, null, tint = Color.White) },
                title = "Privacy and Data",
                onClick = { Toast.makeText(context, "Privacy", Toast.LENGTH_SHORT).show() }
            )

            Spacer(modifier = Modifier.height(16.dp))

            SectionTitle("Tài khoản")
            SettingsItem(
                icon = { Icon(Icons.Default.Person, null, tint = Color.White) },
                title = "Chuyển tài khoản",
                onClick = onSwitchAccounts
            )
            Spacer(modifier = Modifier.height(16.dp))

            // Section: Vùng nguy hiểm
            SectionTitle("Vùng nguy hiểm")
            SettingsItem(
                icon = { Icon(Icons.Default.Delete, null, tint = LocketXRed) },
                title = "Xóa tài khoản",
                textColor = LocketXRed,
                onClick = { Toast.makeText(context, "Yêu cầu xóa tài khoản", Toast.LENGTH_SHORT).show() }
            )
            SettingsItem(
                icon = { Icon(Icons.AutoMirrored.Filled.ExitToApp, null, tint = Color.White) },
                title = "Đăng xuất",
                onClick = {
                    viewModel.logout {
                        Toast.makeText(context, "Đã đăng xuất", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }

        // Keep back and QR controls anchored to the viewport, not the scroll content.
        // When content scrolls underneath, an opaque header keeps controls legible.
        Row(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .background(if (scrollState.value > 0) LocketXBlack else Color.Transparent)
                .padding(top = 8.dp, start = 4.dp, end = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại", tint = LocketXTextDim)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { showAppInfo = true }) {
                    Icon(Icons.Default.Info, "Giới thiệu ứng dụng", tint = LocketXYellow)
                }
                IconButton(onClick = { showQrModal = true }) {
                    Icon(Icons.Default.QrCode, "Mã QR", tint = LocketXYellow)
                }
            }
        }

        appearanceSheet?.let { page ->
            AppearanceSheet(page, viewModel, onDismiss = { appearanceSheet = null })
        }

        if (rollcallOpen) RollcallBrowseDialog(viewModel, user.uid, rollcallFriends) { rollcallOpen = false }

        // Modals & Dialogs
        if (showAppInfo) LocketXAppInfoDialog { showAppInfo = false }
        if (showQrModal) {
            QrShareBottomSheet(user = user, viewModel = viewModel, onDismiss = { showQrModal = false })
        }

        if (showEditNameDialog) {
            EditNameDialog(
                currentDisplayName = user.displayName,
                viewModel = viewModel,
                onDismiss = { showEditNameDialog = false }
            )
        }

        if (showBlockedUsers) {
            BlockedUsersBottomSheet(
                viewModel = viewModel,
                blockedUsers = blockedUsers,
                onDismiss = { showBlockedUsers = false }
            )
        }
    }
}

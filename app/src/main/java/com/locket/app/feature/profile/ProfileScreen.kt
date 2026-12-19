package com.locket.app.feature.profile



import com.locket.app.designsystem.motion.LocketXVerticalModalBottomSheet
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.core.content.FileProvider
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.locket.app.designsystem.components.LocalAvatarFallbackBackground
import com.locket.app.designsystem.motion.locketXPressScale
import com.locket.app.designsystem.motion.rememberLocketXSheetExit
import com.locket.app.designsystem.theme.LocketXSheetBg
import com.locket.app.designsystem.theme.ambientOverlayColor
import java.io.File
import java.util.UUID
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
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
import com.locket.app.designsystem.components.DialogAction
import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.LocketXRed
import com.locket.app.designsystem.theme.LocketXSheetSurface
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.feature.friends.refreshBlockedUsers
import com.locket.app.feature.rollcall.RollcallBrowseDialog
import com.locket.app.feature.settings.AppearanceSheet
import com.locket.app.feature.settings.FreeFeaturesScreen
import com.locket.app.feature.settings.ModCenterSettings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@OptIn(ExperimentalFoundationApi::class)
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
    var showChangePassword by remember { mutableStateOf(false) }
    var joinedLabel by remember { mutableStateOf<String?>(null) }
    var appearanceSheet by remember { mutableStateOf<String?>(null) }

    val user by viewModel.currentUser.collectAsStateWithLifecycle()
    var editingAvatar by remember(user.uid) { mutableStateOf(false) }
    var confirmRemoval by remember(user.uid, user.profilePictureUrl) { mutableStateOf(false) }
    var showAvatarSources by remember(user.uid) { mutableStateOf(false) }
    var pendingOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var capturePath by rememberSaveable { mutableStateOf<String?>(null) }

    fun acceptAvatar(uri: Uri?, capture: File? = null) {
        val owner = pendingOwner
        pendingOwner = null
        if (uri == null || editingAvatar || owner.isNullOrBlank() || viewModel.currentUser.value.uid != owner) {
            capture?.delete()
            return
        }
        editingAvatar = true
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                try {
                    val bitmap = if (capture == null) {
                        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                    } else {
                        // Decode the camera file with EXIF orientation and bounded memory.
                        val result = context.imageLoader.execute(
                            ImageRequest.Builder(context).data(capture).size(2048).allowHardware(false).build()
                        )
                        (result as? SuccessResult)?.image?.let { it.toBitmap(it.width, it.height) }
                    } ?: return@withContext null
                    ByteArrayOutputStream().use { out ->
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) return@withContext null
                        out.toByteArray()
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } finally {
                    capture?.delete()
                }
            }
            if (viewModel.currentUser.value.uid != owner) {
                editingAvatar = false
                return@launch
            }
            if (bytes == null) {
                editingAvatar = false
                com.locket.app.designsystem.components.reportFailure("Không đọc được ảnh đã chọn")
                return@launch
            }
            viewModel.updateProfilePicture(
                imageBytes = bytes,
                onSuccess = {
                    editingAvatar = false
                    Toast.makeText(context, "Đã đổi ảnh đại diện", Toast.LENGTH_SHORT).show()
                },
                onError = { err ->
                    editingAvatar = false
                    com.locket.app.designsystem.components.reportFailure("Lỗi: $err")
                }
            )
        }
    }

    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
        acceptAvatar(it)
    }
    val avatarCamera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val file = capturePath?.let { File(it) }
        capturePath = null
        acceptAvatar(if (saved && file != null) Uri.fromFile(file) else null, file)
    }

    fun openAvatarCamera() {
        if (pendingOwner != viewModel.currentUser.value.uid) {
            pendingOwner = null
            return
        }
        try {
            val directory = File(context.cacheDir, "avatar-capture").apply { mkdirs() }
            val output = File(directory, "${UUID.randomUUID()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", output)
            capturePath = output.path
            avatarCamera.launch(uri)
        } catch (_: Exception) {
            capturePath?.let { File(it).delete() }
            capturePath = null
            pendingOwner = null
            reportFailure("Không mở được máy ảnh")
        }
    }

    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openAvatarCamera() else pendingOwner = null
    }

    val rollcallFriends by viewModel.friends.collectAsStateWithLifecycle()
    var rollcallOpen by remember(user.uid) { mutableStateOf(false) }
    val isSyncing by viewModel.isSyncing.collectAsStateWithLifecycle()
    val blockedUsers by viewModel.blockedUsers.collectAsStateWithLifecycle()
    LaunchedEffect(user.uid) {
        if (user.uid.isNotBlank()) {
            viewModel.refreshProfileScreen()
            joinedLabel = formatJoinedLabel(viewModel.cachedGeneralAccount()?.joinedAtMs)
            viewModel.readGeneralAccount().onSuccess { joinedLabel = formatJoinedLabel(it.joinedAtMs) }
        }
    }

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
                            .combinedClickable(
                                enabled = !editingAvatar,
                                onClick = {},
                                onLongClickLabel = "Đổi ảnh đại diện",
                                onLongClick = { showAvatarSources = true }
                            )
                            .background(LocketXBlack).border(3.dp, if (user.profilePictureUrl.isBlank()) LocketXAvatarBg else LocketXYellow, CircleShape)
                            .padding(7.dp).clip(CircleShape).background(LocketXAvatarBg),
                        contentAlignment = Alignment.Center
                    ) {
                        AvatarAsyncImage(user.profilePictureUrl, null, Modifier.fillMaxSize(), name = user.displayName.ifBlank { user.username }, uid = user.uid, displayDp = 102f, hasOuterRing = true)
                    }

                    Box(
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

            // Name, with the join date under it in yellow. Long-pressing
            // the avatar changes the photo; renaming lives in Tong quat.
            Text(
                text = user.displayName.ifBlank { user.username.ifBlank { "Tài khoản Locket" } },
                color = Color.White,
                style = profileTextStyle(24.sp, 29.sp, FontWeight.Bold)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = joinedLabel?.let { "Tham gia từ $it" }.orEmpty(),
                color = LocketXYellow,
                style = profileTextStyle(14.sp, 18.sp, FontWeight.SemiBold)
            )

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
                            .background(LocketXBlack).border(2.dp, if (user.profilePictureUrl.isBlank()) LocketXAvatarBg else LocketXYellow, CircleShape)
                            .padding(4.dp).clip(CircleShape).background(LocketXAvatarBg),
                        contentAlignment = Alignment.Center
                    ) {
                        AvatarAsyncImage(user.profilePictureUrl, null, Modifier.fillMaxSize(), name = user.displayName.ifBlank { user.username }, uid = user.uid, hasOuterRing = true)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Mời bạn bè tham gia Locket!", color = Color.White, style = profileTextStyle(16.sp, 20.sp, FontWeight.Bold))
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
            SectionTitle("Locket Gold")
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
            Spacer(modifier = Modifier.height(16.dp))

            SectionTitle("Tài khoản")
            SettingsItem(
                icon = { Icon(Icons.Default.Lock, null, tint = Color.White) },
                title = "Đổi mật khẩu",
                onClick = { showChangePassword = true }
            )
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

        if (showAvatarSources) {
            AvatarSourceSheet(
                dismiss = { showAvatarSources = false },
                remove = if (user.profilePictureUrl.isBlank()) null else ({ confirmRemoval = true }),
                gallery = {
                    pendingOwner = user.uid
                    try {
                        avatarPicker.launch("image/*")
                    } catch (_: android.content.ActivityNotFoundException) {
                        pendingOwner = null
                        reportFailure("Không mở được thư viện")
                    }
                },
                camera = {
                    pendingOwner = user.uid
                    if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        openAvatarCamera()
                    } else {
                        cameraPermission.launch(Manifest.permission.CAMERA)
                    }
                }
            )
        }

        if (confirmRemoval) {
            val owner = user.uid
            val photo = user.profilePictureUrl
            LocketXDialog(
                onDismissRequest = { confirmRemoval = false },
                title = { Text("Xóa ảnh hồ sơ?") },
                dismissButton = { DialogAction(secondary = true, onClick = { confirmRemoval = false }) { Text("Hủy") } },
                confirmButton = {
                    DialogAction(destructive = true, enabled = !editingAvatar, onClick = {
                        confirmRemoval = false
                        editingAvatar = true
                        viewModel.removeOwnPhoto(owner, photo) { error ->
                            editingAvatar = false
                            if (error != null) reportFailure(error)
                        }
                    }) { Text("Xóa") }
                }
            )
        }

        // Modals & Dialogs
        if (showAppInfo) FreeFeaturesScreen { showAppInfo = false }
        if (showChangePassword) {
            ChangePasswordDialog(
                viewModel,
                email = viewModel.cachedGeneralAccount()?.email ?: viewModel.sessionManager.savedEmail,
                onDismiss = { showChangePassword = false }
            )
        }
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

private fun formatJoinedLabel(joinedAtMs: Long?): String? = joinedAtMs?.let { ms ->
    runCatching {
        java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    }.getOrNull()
}?.let { "${it.dayOfMonth}/${it.monthValue}/${it.year}" }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AvatarSourceSheet(
    dismiss: () -> Unit, gallery: () -> Unit, camera: () -> Unit, remove: (() -> Unit)?
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberLocketXSheetExit(state)
    val base = LocalAvatarFallbackBackground.current
    val divider = Color.White.copy(alpha = 0.08f)
    LocketXVerticalModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = state,
        showHandle = false,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        containerColor = ambientOverlayColor(base, LocketXSheetBg, 0.05f)
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 14.dp, vertical = 4.dp)) {
            AvatarSourceRow("Chọn từ thư viện") {
                close {
                    dismiss()
                    gallery()
                }
            }
            AvatarSourceRow("Chụp ảnh") {
                close {
                    dismiss()
                    camera()
                }
            }
            if (remove != null) {
                AvatarSourceRow("Xóa ảnh hồ sơ", Color(0xFFFF534A)) {
                    close {
                        dismiss()
                        remove()
                    }
                }
            }
            HorizontalDivider(color = divider)
            AvatarSourceRow("Hủy", Color.White.copy(alpha = 0.72f)) { close(dismiss) }
        }
    }
}

@Composable
private fun AvatarSourceRow(label: String, color: Color = Color.White, action: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    Box(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(interactionSource = press, indication = null, role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center
    ) {
        Text(label, modifier = Modifier.locketXPressScale(press), color = color,
            style = profileTextStyle(17.sp, 22.sp, FontWeight.SemiBold))
    }
}

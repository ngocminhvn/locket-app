package com.locket.app.feature.streak

import com.locket.app.designsystem.components.showNotice

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.media.readSmallMomentOriginal
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.feature.capture.GalleryCropSource
import com.locket.app.feature.capture.GalleryPhotoCropDialog
import com.locket.app.feature.capture.rememberMomentReviewSlots
import com.locket.app.feature.moment.PhotoZoomHost
import com.locket.app.feature.profile.ProfileSettingsRow
import com.locket.app.feature.upload.RecoveryCandidate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

private fun formatRecoveryDate(date: Int): String = "%02d/%02d/%04d".format(date % 100, date / 100 % 100, date / 10000)

private data class RecoveryPhoto(val bitmap: Bitmap, val original: ByteArray?)

@Composable
internal fun StreakRecoverySetting(viewModel: LocketXViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val user by viewModel.currentUser.collectAsStateWithLifecycle()
    var candidate by remember(user.uid) { mutableStateOf<RecoveryCandidate?>(null) }
    var loading by remember(user.uid) { mutableStateOf(false) }
    var selectedDate by remember(user.uid) { mutableStateOf<Int?>(null) }
    var photo by remember(user.uid) { mutableStateOf<RecoveryPhoto?>(null) }
    var cropSource by remember(user.uid) { mutableStateOf<GalleryCropSource?>(null) }
    var busy by remember(user.uid) { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) {
            selectedDate = null
            photo = null
        } else if (selectedDate != null && !busy) {
            val requestedOwner = user.uid
            val requestedDate = selectedDate
            busy = true
            scope.launch {
                try {
                    val decoded = withContext(Dispatchers.IO) {
                        val original = context.contentResolver.openInputStream(uri)?.use { readSmallMomentOriginal(it) }
                        val bitmap = if (original != null) {
                            BitmapFactory.decodeByteArray(original, 0, original.size)
                        } else {
                            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                            check(options.outWidth > 0 && options.outHeight > 0) { "Ảnh không hợp lệ" }
                            var sample = 1
                            while (maxOf(options.outWidth, options.outHeight) / sample > 4096) sample *= 2
                            context.contentResolver.openInputStream(uri)?.use {
                                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                            }
                        }
                        RecoveryPhoto(checkNotNull(bitmap) { "Không đọc được ảnh" }, original)
                    }
                    if (viewModel.currentUser.value.uid == requestedOwner && selectedDate == requestedDate) cropSource = GalleryCropSource(decoded.bitmap, decoded.original)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    selectedDate = null
                    photo = null
                    if (viewModel.currentUser.value.uid == requestedOwner) {
                        com.locket.app.designsystem.components.reportFailure(e.message ?: "Không đọc được ảnh")
                    }
                }
                finally { busy = false }
            }
        }
    }
    val candidateDate = candidate?.date
    ProfileSettingsRow(
        icon = { Icon(Icons.Default.LocalFireDepartment, null, tint = Color(0xFFCCCCCC)) },
        title = "Khôi phục chuỗi",
        trailing = {
            if (loading || busy) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    com.locket.app.designsystem.components.DelayedProgress(Modifier.size(18.dp), color = LocketXTextDim, strokeWidth = 2.dp)
                }
            } else Icon(Icons.Default.ChevronRight, null, tint = LocketXTextDim)
        },
        enabled = user.uid.isNotBlank() && !busy && !loading && selectedDate == null,
        onClick = {
            if (!loading && !busy && selectedDate == null && user.uid.isNotBlank()) {
                val owner = user.uid
                loading = true
                candidate = null
                scope.launch {
                    try {
                        val current = viewModel.fetchRecoveryCandidate(owner).getOrThrow()
                        if (viewModel.currentUser.value.uid != owner) return@launch
                        candidate = current
                        if (current == null) {
                            showNotice("Không có chuỗi để khôi phục", warning = true)
                        } else {
                            selectedDate = current.date
                            photo = null
                            picker.launch("image/*")
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) {
                        if (viewModel.currentUser.value.uid == owner) {
                            selectedDate = null
                            candidate = null
                            com.locket.app.designsystem.components.reportFailure(e.message ?: "Không kiểm tra được chuỗi")
                        }
                    } finally { loading = false }
                }
            }
        }
    )
    cropSource?.let { source ->
        GalleryPhotoCropDialog(source,
            onDismiss = { cropSource = null; selectedDate = null; photo = null },
            onConfirm = { selected ->
                photo = RecoveryPhoto(selected.bitmap, selected.original)
                cropSource = null
            })
    }
    selectedDate?.let { date ->
        val chosen = photo
        if (chosen != null) {
            StreakRecoveryReview(
                viewModel = viewModel,
                photo = chosen,
                date = date,
                eligible = candidateDate == date,
                streak = candidate?.count ?: 0,
                owner = user.uid,
                avatarUrl = user.profilePictureUrl,
                avatarName = user.displayName.ifBlank { user.username },
                onClose = { selectedDate = null; photo = null; candidate = null }
            )
        }
    }
}

@Composable
private fun StreakRecoveryReview(
    viewModel: LocketXViewModel,
    photo: RecoveryPhoto,
    date: Int,
    eligible: Boolean,
    streak: Int,
    owner: String,
    avatarUrl: String,
    avatarName: String,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var posting by remember(photo, owner) { mutableStateOf(false) }
    var attempt by remember(photo, owner) { mutableIntStateOf(0) }
    var failure by remember(photo, owner) { mutableStateOf<String?>(null) }
    val prepared = remember(photo, owner, attempt) {
        viewModel.prepareMomentThumbnail(photo.bitmap, photo.original)
    }
    val transferred = remember(prepared) { booleanArrayOf(false) }
    DisposableEffect(prepared) {
        onDispose { if (!transferred[0]) prepared.cancel() }
    }
    var preview by remember(prepared) { mutableStateOf<Bitmap?>(null) }
    var previewFailed by remember(prepared) { mutableStateOf(false) }
    LaunchedEffect(prepared) {
        try {
            val bytes = prepared.await()
            preview = if (bytes === photo.original) photo.bitmap else withContext(Dispatchers.Default) {
                checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "Không giải mã được ảnh gửi" }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { previewFailed = true }
    }
 
    Dialog(
        onDismissRequest = { if (!posting) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val review = rememberMomentReviewSlots(
            bitmap = photo.bitmap,
            previewBitmap = preview,
            previewFailed = previewFailed,
            onRetryPreview = { attempt++ },
            originalJpeg = photo.original?.takeIf { it.size >= 2 && it[0] == 0xff.toByte() && it[1] == 0xd8.toByte() },
            preparedThumbnail = prepared,
            videoFile = null,
            friends = emptyList(),
            groups = emptyList(),
            recipientsReady = eligible,
            selfUid = owner,
            selfAvatarUrl = avatarUrl,
            selfAvatarName = avatarName,
            replyToFriend = null,
            streak = streak,
            isPosting = posting,
            streakRecovery = true,
            onCancel = { if (!posting) onClose() },
            onSend = { caption, recipients, overlays, selfOnly, expectedOwner, groupId ->
                if (!posting && eligible && preview != null && groupId == null && recipients.isEmpty()) {
                    posting = true
                    failure = null
                    scope.launch {
                        try {
                            val outcome = viewModel.enqueueMoment(photo.bitmap, caption, recipients, null, prepared,
                                overlaysJson = overlays, restoreDate = date, selfOnly = selfOnly, expectedOwner = expectedOwner,
                                originalPhoto = photo.original)
                            check(outcome != null) { "Hàng đợi đầy hoặc chưa đăng nhập" }
                            transferred[0] = true
                            onClose()
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { failure = e.message ?: "Không gửi được yêu cầu" }
                        finally { posting = false }
                    }
                }
            }
        )
        PhotoZoomHost(Modifier.fillMaxSize().background(Color.Black)) {
        BoxWithConstraints(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
            val frameSize = minOf(maxWidth, (maxHeight - if (review.editingCaption) 24.dp else 310.dp).coerceAtLeast(120.dp))
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!review.editingCaption) {
                    Box(Modifier.fillMaxWidth().height(66.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding())) {
                        review.header()
                    }
                    Text("Ngày cần khôi phục: ${formatRecoveryDate(date)}", color = LocketXYellow,
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(frameSize).clip(RoundedCornerShape(48.dp))) { review.frame() }
                if (!review.editingCaption) {
                    review.indicators()
                    Spacer(Modifier.weight(1f))
                    review.controls()
                    Spacer(Modifier.weight(1f))
                    review.recipients()
                    if (!eligible) Text("Ngày khôi phục không còn phù hợp", color = MaterialTheme.colorScheme.error)
                    failure?.let { com.locket.app.designsystem.components.FailureDetails(it, color = MaterialTheme.colorScheme.error) }
                    Spacer(Modifier.height(16.dp))
                } else Spacer(Modifier.weight(1f))
            }
        }
        }
    }
}

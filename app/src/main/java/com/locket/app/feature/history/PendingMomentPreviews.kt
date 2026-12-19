package com.locket.app.feature.history

import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import coil3.request.ImageRequest
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.*
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.motion.locketXPressScale
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.compactLabelSize
import com.locket.app.feature.upload.UploadPreview
import com.locket.app.feature.upload.UploadPreviewStatus

@Composable
internal fun PendingMomentPreviews(
    uploads: List<UploadPreview>, viewModel: LocketXViewModel, animate: Boolean,
    tileSize: Dp = 136.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 24.dp)
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var discardId by remember { mutableStateOf<Long?>(null) }
    androidx.compose.foundation.lazy.LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(uploads, key = { it.id }) { row ->
            val failed = row.status == UploadPreviewStatus.FAILED
            val confirmed = row.status == UploadPreviewStatus.CONFIRMED
            val uncertain = failed && row.mayHavePosted
            val label = when {
                uncertain -> "Chưa rõ"
                failed -> "Chờ gửi"
                confirmed -> "Đã gửi"
                else -> "Đang gửi"
            }
            val description = if (uncertain) "Chưa xác nhận lần đăng trước" else label
            val image = if (confirmed) row.remoteUrl else row.thumbnail
            val request = remember(image) { ImageRequest.Builder(context).data(image)
                .diskCachePolicy(coil3.request.CachePolicy.DISABLED)
                .memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build() }
            Box(Modifier.size(tileSize).clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF251E16))) {
                MediaAsyncImage(model = request, contentDescription = row.caption.ifBlank { "Moment" },
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Row(Modifier.align(Alignment.TopStart).padding(5.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.82f))
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .clearAndSetSemantics { contentDescription = description },
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val tint = if (failed) LocketXYellow else Color.White
                    if (!failed && !confirmed && animate) {
                        CircularProgressIndicator(Modifier.size(12.dp), color = tint, strokeWidth = 1.5.dp)
                    } else {
                        Icon(when {
                            uncertain -> Icons.Default.HelpOutline
                            failed -> Icons.Default.Schedule
                            confirmed -> Icons.Default.Check
                            else -> Icons.Default.CloudUpload
                        }, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
                    }
                    Text(label, color = tint, fontSize = 11.sp, maxLines = 1,
                        autoSize = compactLabelSize(11.sp))
                }
                if (failed) {
                    Row(Modifier.align(Alignment.BottomEnd).padding(2.dp)) {
                        PendingMomentAction(
                            Icons.Default.Refresh,
                            if (uncertain) "Kiểm tra lần đăng trước" else "Gửi tiếp",
                            LocketXYellow
                        ) { viewModel.retryMomentUpload(row.id) }
                        PendingMomentAction(Icons.Default.DeleteOutline, "Xóa khỏi hàng đợi", Color.White) {
                            discardId = row.id
                        }
                    }
                }
            }
        }
    }
    discardId?.takeIf { id -> uploads.any { it.id == id && it.status == UploadPreviewStatus.FAILED } }?.let { id ->
        LocketXDialog(onDismissRequest = { discardId = null }, title = { Text("Xóa khỏi hàng đợi?") },
            text = { Text("Không xóa Moment đã đăng.") },
            confirmButton = { DialogAction(destructive = true, onClick = { discardId = null; viewModel.discardMomentUpload(id) }) { Text("Xóa") } },
            dismissButton = { DialogAction(secondary = true, onClick = { discardId = null }) { Text("Hủy") } })
    }
}

@Composable
internal fun PendingMomentAction(
    icon: ImageVector, label: String, tint: Color, onClick: () -> Unit
) {
    val press = remember { MutableInteractionSource() }
    Box(Modifier.size(48.dp).clickable(interactionSource = press, indication = null,
        role = Role.Button, onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(34.dp).locketXPressScale(press).clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.82f)), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(19.dp))
        }
    }
}

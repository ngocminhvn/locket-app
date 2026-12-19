package com.locket.app.feature.moment

import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.selection.selectableGroup
import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction
import com.locket.app.designsystem.components.DialogPanel
import com.locket.app.designsystem.components.DialogChoice

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
internal fun DeleteMomentDialog(
    title: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onDelete: (Boolean) -> Unit
) {
    var globally by remember { mutableStateOf(true) }
    LocketXDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(DialogPanel).selectableGroup()) {
                DialogChoice("Xóa cho mọi người", "Bạn bè cũng không còn xem được.", globally, !busy) {
                    globally = true
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Color.White.copy(alpha = 0.1f))
                DialogChoice("Chỉ xóa của mình", "Bạn bè vẫn xem được.", !globally, !busy) {
                    globally = false
                }
            }
        },
        confirmButton = {
            DialogAction(enabled = !busy, destructive = true, onClick = { onDelete(globally) }) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.Black)
                else Text("Xóa")
            }
        },
        dismissButton = { DialogAction(enabled = !busy, secondary = true, onClick = onDismiss) { Text("Hủy") } }
    )
}

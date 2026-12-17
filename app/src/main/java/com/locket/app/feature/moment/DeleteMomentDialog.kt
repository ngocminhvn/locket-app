package com.locket.app.feature.moment

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.designsystem.theme.LocketXModalBg
import com.locket.app.designsystem.theme.LocketXRed
import com.locket.app.designsystem.theme.LocketXTextDim

@Composable
internal fun DeleteMomentDialog(
    title: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onDelete: (Boolean) -> Unit
) {
    var globally by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = LocketXModalBg,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(true, false).forEach { global ->
                    val selected = globally == global
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = if (selected) LocketXRed.copy(alpha = 0.12f) else Color(0xFF29292B),
                        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) LocketXRed.copy(alpha = 0.65f) else Color.Transparent),
                        modifier = Modifier.fillMaxWidth().clickable(enabled = !busy) { globally = global }
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected, onClick = null, enabled = !busy,
                                colors = RadioButtonDefaults.colors(selectedColor = LocketXRed))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(if (global) "Xóa cho mọi người" else "Chỉ xóa của mình", fontWeight = FontWeight.SemiBold)
                                Text(if (global) "Bạn bè cũng không còn xem được." else "Bạn bè vẫn xem được.", color = LocketXTextDim, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = !busy, onClick = { onDelete(globally) },
                colors = ButtonDefaults.buttonColors(containerColor = LocketXRed, contentColor = Color.White)) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                else Text("Xóa", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Hủy", color = Color.White) } }
    )
}

package com.locket.app.feature.profile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.model.decodeBirthday
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.theme.LocketXModalBg
import com.locket.app.designsystem.theme.LocketXYellow

@Composable
internal fun BirthdayEditDialog(existing: Int?, viewModel: LocketXViewModel, onDismiss: () -> Unit) {
    val initial = remember(existing) { decodeBirthday(existing) }
    var month by remember(existing) { mutableIntStateOf(initial?.monthValue ?: 1) }
    var day by remember(existing) { mutableIntStateOf(initial?.dayOfMonth ?: 1) }
    var monthOpen by remember { mutableStateOf(false) }
    var dayOpen by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val days = java.time.Month.of(month).maxLength()
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        containerColor = LocketXModalBg,
        title = { Text("Sinh nhật của bạn", color = Color.White) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Chọn ngày và tháng sinh của bạn.", color = Color.White.copy(alpha = 0.7f))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box {
                        OutlinedButton(onClick = { dayOpen = true }, enabled = !saving) { Text("Ngày $day") }
                        DropdownMenu(expanded = dayOpen, onDismissRequest = { dayOpen = false }) {
                            (1..days).forEach { value ->
                                DropdownMenuItem(text = { Text("$value") }, onClick = { day = value; dayOpen = false })
                            }
                        }
                    }
                    Box {
                        OutlinedButton(onClick = { monthOpen = true }, enabled = !saving) { Text("Tháng $month") }
                        DropdownMenu(expanded = monthOpen, onDismissRequest = { monthOpen = false }) {
                            (1..12).forEach { value ->
                                DropdownMenuItem(text = { Text("$value") }, onClick = {
                                    month = value
                                    day = day.coerceAtMost(java.time.Month.of(value).maxLength())
                                    monthOpen = false
                                })
                            }
                        }
                    }
                }
                error?.let { com.locket.app.designsystem.components.FailureDetails(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !saving, colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow, contentColor = Color.Black), onClick = {
                saving = true
                error = null
                viewModel.updateBirthday(month * 100 + day, onSuccess = onDismiss, onError = { saving = false; error = it })
            }) { Text(if (saving) "Đang lưu…" else "Lưu") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("Hủy") } }
    )
}

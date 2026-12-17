package com.locket.app.feature.profile

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.network.changeProfileInfo
import com.locket.app.designsystem.components.LocketXInputField
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXModalBg
import com.locket.app.designsystem.theme.LocketXYellow

/**
 * Dialog doi ten hien thi that (changeProfileInfo {first_name,
 * last_name}). Goc chi luu first_name/last_name rieng, khong co truong
 * displayName — tach ten hien tai: tu cuoi = last_name, phan truoc =
 * first_name.
 */
@Composable
internal fun EditNameDialog(
    currentDisplayName: String,
    viewModel: LocketXViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val parts = remember(currentDisplayName) {
        currentDisplayName.trim().split(" ").filter { it.isNotBlank() }
    }
    var firstName by remember {
        mutableStateOf(parts.dropLast(1).joinToString(" "))
    }
    var lastName by remember {
        mutableStateOf(parts.lastOrNull() ?: "")
    }
    var isLoading by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LocketXModalBg,
        title = { Text("Đổi tên hồ sơ", color = Color.White, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LocketXInputField(
                    value = firstName,
                    onValueChange = { firstName = it },
                    label = { Text("Tên") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LocketXInputField(
                    value = lastName,
                    onValueChange = { lastName = it },
                    label = { Text("Họ") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (firstName.isBlank() && lastName.isBlank()) {
                        Toast.makeText(context, "Nhập tên hiển thị", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    isLoading = true
                    viewModel.updateProfileName(
                        firstName = firstName,
                        lastName = lastName,
                        onSuccess = {
                            isLoading = false
                            Toast.makeText(context, "Đã lưu tên", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        },
                        onError = { err ->
                            isLoading = false
                            com.locket.app.designsystem.components.reportFailure("Lỗi: $err")
                        }
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow)
            ) {
                if (isLoading) CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.Black)
                else Text("Lưu", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy", color = Color.White) }
        }
    )
}

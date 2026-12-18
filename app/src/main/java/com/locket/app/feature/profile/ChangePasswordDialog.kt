package com.locket.app.feature.profile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.locket.app.app.LocketXViewModel
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.components.LocketXInputField
import com.locket.app.designsystem.theme.LocketXModalBg
import com.locket.app.designsystem.theme.LocketXRed
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow

/** Pure validation for the change-password form; unit-tested. */
internal fun passwordChangeError(current: String, new: String, confirm: String): String? = when {
    current.isEmpty() -> "Nhập mật khẩu hiện tại"
    new.length < 6 -> "Mật khẩu mới cần ít nhất 6 ký tự"
    new == current -> "Mật khẩu mới phải khác mật khẩu hiện tại"
    confirm != new -> "Mật khẩu xác nhận chưa khớp"
    else -> null
}

@Composable
internal fun ChangePasswordDialog(
    viewModel: LocketXViewModel,
    email: String?,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val validation = passwordChangeError(current, new, confirm)
    val hasEmail = !email.isNullOrBlank()

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = LocketXModalBg,
        title = { Text("Đổi mật khẩu", color = Color.White) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!hasEmail) {
                    Text(
                        "Tài khoản này không đăng nhập bằng email nên không đổi mật khẩu tại đây được.",
                        color = LocketXTextDim, fontSize = 14.sp
                    )
                } else {
                    Text(email.orEmpty(), color = LocketXTextDim, fontSize = 14.sp)
                    PasswordField(current, { current = it }, "Mật khẩu hiện tại", visible, { visible = it }, !busy)
                    PasswordField(new, { new = it }, "Mật khẩu mới", visible, { visible = it }, !busy)
                    PasswordField(confirm, { confirm = it }, "Xác nhận mật khẩu mới", visible, { visible = it }, !busy)
                    Text(
                        "Đổi mật khẩu có thể đăng xuất tài khoản trên các thiết bị khác.",
                        color = LocketXTextDim, fontSize = 13.sp
                    )
                    if (current.isNotEmpty() && validation != null) {
                        Text(validation, color = LocketXRed, fontSize = 13.sp)
                    }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            error = null
                            scope.launch {
                                try {
                                    viewModel.sendPasswordReset(email.orEmpty())
                                        .onSuccess { notice = "Đã gửi email đặt lại mật khẩu tới ${email.orEmpty()}." }
                                        .onFailure { error = it.localizedMessage ?: "Không gửi được email đặt lại mật khẩu" }
                                } finally { busy = false }
                            }
                        }
                    ) { Text("Quên mật khẩu?", color = LocketXYellow) }
                }
                error?.let { FailureDetails(it, color = LocketXRed, fontSize = 13.sp) }
                notice?.let { Text(it, color = Color.White, fontSize = 14.sp) }
            }
        },
        confirmButton = {
            Button(
                enabled = hasEmail && validation == null && !busy,
                colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow, contentColor = Color.Black),
                onClick = {
                    busy = true
                    error = null
                    notice = null
                    scope.launch {
                        try {
                            viewModel.changePassword(email.orEmpty(), current, new)
                                .onSuccess {
                                    current = ""; new = ""; confirm = ""
                                    notice = "Đã đổi mật khẩu."
                                }
                                .onFailure { error = it.localizedMessage ?: "Không đổi được mật khẩu" }
                        } finally { busy = false }
                    }
                }
            ) {
                if (busy) CircularProgressIndicator(
                    modifier = Modifier.size(18.dp), color = Color.Black, strokeWidth = 2.dp
                ) else Text("Đổi mật khẩu", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Đóng", color = Color.White) }
        }
    )
}

@Composable
private fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    visible: Boolean,
    onVisibleChange: (Boolean) -> Unit,
    enabled: Boolean
) {
    LocketXInputField(
        value, onValueChange,
        label = { Text(label) },
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { onVisibleChange(!visible) }) {
                Icon(
                    if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (visible) "Ẩn mật khẩu" else "Hiện mật khẩu",
                    tint = LocketXTextDim
                )
            }
        }
    )
}

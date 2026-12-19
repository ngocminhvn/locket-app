package com.locket.app.feature.profile

import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction


import android.util.Patterns
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.MonthDay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.components.LocketXInputField
import com.locket.app.designsystem.theme.LocketXRed
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
internal fun GeneralProfileSettings(viewModel: LocketXViewModel, displayName: String, onEditName: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val user by viewModel.currentUser.collectAsStateWithLifecycle()
    var details by remember(user.uid) { mutableStateOf(viewModel.cachedGeneralAccount()) }
    var loading by remember(user.uid) { mutableStateOf(true) }
    var readError by remember(user.uid) { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var codeSent by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        loading = true
        readError = null
        try {
            viewModel.readGeneralAccount().onSuccess { details = it }
                .onFailure { readError = it.localizedMessage ?: "Không tải được thông tin tài khoản" }
        } finally { loading = false }
    }
    LaunchedEffect(user.uid) { if (user.uid.isNotBlank()) refresh() else loading = false }

    fun open(kind: String) {
        editing = kind
        error = null
        code = ""
        codeSent = false
        draft = when (kind) {
            "email" -> details?.email.orEmpty()
            "phone" -> details?.phone.orEmpty()
            else -> ""
        }
    }
    fun shown(value: String?): String = value?.takeIf { it.isNotBlank() }
        ?: if (details == null && loading) "—" else if (details == null && readError != null) "Không tải được" else "Chưa có thông tin"

    GeneralRow(Icons.Default.AccountBox, "Đổi tên", displayName.takeIf { it.isNotBlank() }, onEditName)
    GeneralRow(Icons.Default.Phone, "Thay đổi số điện thoại", shown(details?.phone)) { open("phone") }
    GeneralRow(Icons.Default.Email, "Thay đổi địa chỉ email", shown(details?.email)) { open("email") }
    val birthdayLabel = (user.birthdayMdd ?: details?.birthdayMdd)?.let {
        runCatching { MonthDay.of(it / 100, it % 100) }.getOrNull()
    }?.let { "${it.dayOfMonth}/${it.monthValue}" }
    GeneralRow(Icons.Default.Cake, "Ngày sinh", shown(birthdayLabel)) { open("birthday") }
    if (readError != null) {
        com.locket.app.designsystem.components.FailureDetails(readError.orEmpty(), onRetry = if (loading) null else {{ scope.launch { refresh() }; Unit }})
    }

    if (editing == "birthday") {
        BirthdayEditDialog(user.birthdayMdd ?: details?.birthdayMdd, viewModel, onDismiss = { editing = null })
    }
    editing?.takeUnless { it == "birthday" }?.let { kind ->
        val title = when (kind) {
            "email" -> "Thay đổi địa chỉ email"
            "phone" -> "Thay đổi số điện thoại"
            else -> ""
        }
        val valid = when (kind) {
            "email" -> Patterns.EMAIL_ADDRESS.matcher(draft.trim()).matches() && draft.trim() != details?.email
            "phone" -> Regex("""\+[1-9]\d{7,14}""").matches(draft.trim()) && draft.trim() != details?.phone &&
                (!codeSent || Regex("""\d{4,8}""").matches(code))
            else -> false
        }
        LocketXDialog(
            onDismissRequest = { if (!busy) editing = null },
            title = { Text(title, color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        LocketXInputField(draft, { draft = it }, label = { Text(if (kind == "email") "Email mới" else "Số điện thoại (+84...)") },
                            enabled = !busy && !codeSent, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = if (kind == "email") KeyboardType.Email else KeyboardType.Phone))
                        if (kind == "phone" && codeSent) LocketXInputField(code, { code = it.filter(Char::isDigit).take(8) },
                            label = { Text("Mã xác nhận SMS") }, enabled = !busy, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    error?.let { com.locket.app.designsystem.components.FailureDetails(it, color = LocketXRed, fontSize = 13.sp) }
                }
            },
            confirmButton = {
                DialogAction(enabled = valid && !busy, dimWhenDisabled = kind != "phone" || codeSent, onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val sendingCode = kind == "phone" && !codeSent
                            val result = when {
                                kind == "email" -> viewModel.changeGeneralEmail(draft.trim())
                                sendingCode -> viewModel.requestGeneralPhoneCode(draft.trim())
                                kind == "phone" -> viewModel.changeGeneralPhone(draft.trim(), code)
                                else -> Result.failure(IllegalStateException("Thao tác không hợp lệ"))
                            }
                            result.onSuccess {
                                if (sendingCode) codeSent = true
                                else {
                                    editing = null
                                    refresh()
                                    notice = "Máy chủ đã xác nhận thay đổi."
                                }
                            }.onFailure { error = it.localizedMessage ?: "Không cập nhật được" }
                        } finally { busy = false }
                    }
                }) { Text(if (kind == "phone" && !codeSent) "Gửi mã" else "Xác nhận", fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { DialogAction(secondary = true, enabled = !busy, onClick = { editing = null }) { Text("Hủy") } }
        )
    }
    notice?.let { value ->
        LocketXDialog(onDismissRequest = { notice = null }, title = { Text("Tổng quát") }, text = { Text(value) },
            confirmButton = { DialogAction(onClick = { notice = null }) { Text("OK") } })
    }
}

@Composable
private fun GeneralRow(icon: ImageVector, title: String, subtitle: String? = null, onClick: (() -> Unit)? = null) {
    ProfileSettingsRow(
        icon = { Icon(icon, null, tint = Color(0xFFCCCCCC), modifier = Modifier.size(24.dp)) },
        title = title, subtitle = subtitle, onClick = onClick
    )
}

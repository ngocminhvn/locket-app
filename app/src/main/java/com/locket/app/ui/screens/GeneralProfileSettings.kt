package com.locket.app.ui.screens

import com.locket.app.ui.theme.*

import android.content.Intent
import android.provider.Settings
import android.util.Patterns
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.api.LocketApiClient
import com.locket.app.ui.LocketViewModel
import kotlinx.coroutines.launch
import java.time.MonthDay
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun GeneralProfileSettings(viewModel: LocketViewModel, displayName: String, onEditName: () -> Unit) {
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
    var sharingAck by remember(user.uid) { mutableStateOf(viewModel.lastConfirmedBirthdaySharing(user.uid)) }
    var sharingDialog by remember(user.uid) { mutableStateOf(false) }
    var sharingChoice by remember(user.uid) { mutableStateOf<Boolean?>(null) }
    var sharingBusy by remember(user.uid) { mutableStateOf(false) }
    var sharingError by remember(user.uid) { mutableStateOf<String?>(null) }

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
    if (user.uid.isNotBlank()) {
        GeneralRow(Icons.Default.Cake, "Chia sẻ sinh nhật", when (sharingAck) {
            true -> "Lần xác nhận gần nhất: bật"
            false -> "Lần xác nhận gần nhất: tắt"
            null -> "Chưa xác minh trạng thái"
        }) {
            sharingChoice = null
            sharingError = null
            sharingDialog = true
        }
    }
    if (sharingDialog) {
        val owner = user.uid
        AlertDialog(
            onDismissRequest = { if (!sharingBusy) sharingDialog = false },
            title = { Text("Chia sẻ sinh nhật") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Chọn quyền chia sẻ với bạn bè. Trạng thái hiện tại trên máy chủ chưa được xác minh.")
                    listOf(false, true).forEach { enabled ->
                        Row(Modifier.fillMaxWidth().clickable(enabled = !sharingBusy) { sharingChoice = enabled },
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = sharingChoice == enabled, onClick = { sharingChoice = enabled },
                                enabled = !sharingBusy)
                            Text(if (enabled) "Cho phép chia sẻ" else "Không chia sẻ")
                        }
                    }
                    if (sharingBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    sharingError?.let { com.locket.app.ui.components.FailureDetails(it) }
                }
            },
            confirmButton = {
                TextButton(enabled = !sharingBusy && sharingChoice != null, onClick = {
                    val choice = sharingChoice ?: return@TextButton
                    sharingBusy = true
                    sharingError = null
                    scope.launch {
                        try {
                            val result = viewModel.changeBirthdaySharing(owner, choice)
                            if (viewModel.currentUser.value.uid != owner) return@launch
                            if (result.isSuccess) {
                                sharingAck = choice
                                sharingDialog = false
                            } else {
                                sharingAck = null
                                sharingError = result.exceptionOrNull()?.message ?: "Không cập nhật được"
                            }
                        } finally { sharingBusy = false }
                    }
                }) { Text("Xác nhận") }
            },
            dismissButton = { TextButton(enabled = !sharingBusy, onClick = { sharingDialog = false }) { Text("Hủy") } }
        )
    }
    if (readError != null) {
        com.locket.app.ui.components.FailureDetails(readError.orEmpty(), onRetry = if (loading) null else {{ scope.launch { refresh() }; Unit }})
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
        AlertDialog(
            onDismissRequest = { if (!busy) editing = null },
            containerColor = LocketModalBg,
            title = { Text(title, color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        LocketInputField(draft, { draft = it }, label = { Text(if (kind == "email") "Email mới" else "Số điện thoại (+84...)") },
                            enabled = !busy && !codeSent, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = if (kind == "email") KeyboardType.Email else KeyboardType.Phone))
                        if (kind == "phone" && codeSent) LocketInputField(code, { code = it.filter(Char::isDigit).take(8) },
                            label = { Text("Mã xác nhận SMS") }, enabled = !busy, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    error?.let { com.locket.app.ui.components.FailureDetails(it, color = LocketRed, fontSize = 13.sp) }
                }
            },
            confirmButton = {
                Button(enabled = valid && !busy, colors = ButtonDefaults.buttonColors(containerColor = LocketYellow, contentColor = Color.Black), onClick = {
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
            dismissButton = { TextButton(enabled = !busy, onClick = { editing = null }) { Text("Hủy", color = Color.White) } }
        )
    }
    notice?.let { value ->
        AlertDialog(onDismissRequest = { notice = null }, title = { Text("Tổng quát") }, text = { Text(value) },
            confirmButton = { TextButton(onClick = { notice = null }) { Text("OK") } })
    }
}

@Composable
private fun GeneralRow(icon: ImageVector, title: String, subtitle: String? = null, onClick: () -> Unit) {
    ProfileSettingsRow(
        icon = { Icon(icon, null, tint = Color(0xFFCCCCCC), modifier = Modifier.size(24.dp)) },
        title = title, subtitle = subtitle, onClick = onClick
    )
}

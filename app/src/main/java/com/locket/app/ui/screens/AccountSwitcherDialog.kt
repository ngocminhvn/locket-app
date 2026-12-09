package com.locket.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.locket.app.model.User
import com.locket.app.storage.SessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AccountSwitcherDialog(
    session: SessionManager,
    activeUser: User?,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onAdd: () -> Unit
) {
    var accounts by remember { mutableStateOf<List<User>?>(null) }
    LaunchedEffect(session, activeUser?.uid) {
        accounts = withContext(Dispatchers.IO) { session.savedAccounts() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chuyển tài khoản") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                activeUser?.let { AccountRow(it, true, null) }
                if (accounts == null) {
                    CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(12.dp))
                } else {
                    accounts.orEmpty().forEach { user ->
                        AccountRow(user, false) { onSelect(user.uid) }
                        HorizontalDivider()
                    }
                }
                TextButton(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
                    Text("+ Thêm tài khoản")
                }
                Text("Phiên đăng nhập được lưu trên thiết bị. Khi chuyển, dữ liệu sẽ được tải lại theo tài khoản đã chọn.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Đóng") } }
    )
}

@Composable
private fun AccountRow(user: User, active: Boolean, onClick: (() -> Unit)?) {
    val name = user.displayName.ifBlank { user.username.ifBlank { user.email.ifBlank { user.uid } } }
    Row(
        modifier = Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            if (user.email.isNotBlank() && user.email != name) {
                Text(user.email, style = MaterialTheme.typography.bodySmall)
            }
            if (active) Text("Đang sử dụng", color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodySmall)
        }
        if (active) Text("✓", color = MaterialTheme.colorScheme.primary)
        else Text("›")
    }
}

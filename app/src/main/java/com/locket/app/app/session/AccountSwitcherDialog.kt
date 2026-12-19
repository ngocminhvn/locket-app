package com.locket.app.app.session

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.motion.locketXPressScale
import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction
import com.locket.app.designsystem.components.DialogPanel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.locket.app.core.model.User
import com.locket.app.core.storage.SessionManager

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
    LocketXDialog(
        onDismissRequest = onDismiss,
        showClose = true,
        title = { Text("Chuyển tài khoản") },
        text = {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(DialogPanel)) {
                activeUser?.let { AccountRow(it, true, null) }
                if (accounts == null) {
                    CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(12.dp))
                } else {
                    accounts.orEmpty().forEachIndexed { index, user ->
                        if (activeUser != null || index > 0) {
                            HorizontalDivider(Modifier.padding(start = 72.dp, end = 16.dp), color = Color.White.copy(alpha = 0.1f))
                        }
                        AccountRow(user, false) { onSelect(user.uid) }
                    }
                }
            }
        },
        confirmButton = {
            DialogAction(onClick = onAdd, secondary = true) {
                Icon(Icons.Default.Add, null, tint = LocketXYellow)
                Spacer(Modifier.width(6.dp))
                Text("Thêm tài khoản", color = LocketXYellow)
            }
        }
    )
}

@Composable
private fun AccountRow(user: User, active: Boolean, onClick: (() -> Unit)?) {
    val name = user.displayName.ifBlank { user.username.ifBlank { user.email.ifBlank { user.uid } } }
    val press = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.locketXPressScale(press)
                .clickable(press, null, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(42.dp).background(if (active) Color(0xFFFFDA82) else Color(0xFFC6BCFF), CircleShape),
            contentAlignment = Alignment.Center) {
            Text(name.trim().take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = Color.Black)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            if (user.email.isNotBlank() && user.email != name) {
                Text(user.email, style = MaterialTheme.typography.bodySmall, color = Color(0xFFB8B9BF))
            }
        }
        Spacer(Modifier.width(8.dp))
        if (active) Icon(Icons.Default.Check, "Đang sử dụng",
            Modifier.size(20.dp).background(LocketXYellow, CircleShape).padding(3.dp), tint = Color.Black)
        else Text("›", style = MaterialTheme.typography.titleLarge)
    }
}

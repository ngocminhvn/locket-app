package com.locket.app.feature.friends

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.activeAccount
import com.locket.app.core.model.User
import com.locket.app.core.network.*
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.motion.LocketXVerticalModalBottomSheet
import com.locket.app.designsystem.theme.LocketXSheetBg
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Relation(val label: String, val done: String? = null) {
    SELF("Đây là bạn"), FRIENDS("Đã là bạn"),
    INCOMING("Chấp nhận", "Đã kết bạn"), OUTGOING("Hủy lời mời", "Đã hủy lời mời"),
    NONE("Kết bạn", "Đã gửi lời mời")
}

private data class Preview(val user: User, val relation: Relation)

private fun LocketXViewModel.checkInvite(pending: PendingInvite) {
    check(activeAccount(pending.owner) && InviteStore.current.value?.version == pending.version &&
        pending.forAccount(pending.owner, System.currentTimeMillis()) != null)
}

private suspend fun LocketXViewModel.previewInvite(pending: PendingInvite): Preview {
    checkInvite(pending)
    val (user, status) = apiClient.resolveInvite(pending.link, pending.owner)
    checkInvite(pending)
    val uid = user.uid
    val relation = when {
        uid == pending.owner || status == "self" -> Relation.SELF
        status == "friends" || friends.value.any { it.uid == uid } -> Relation.FRIENDS
        status in setOf("incoming", "incoming_request", "request_received") -> Relation.INCOMING
        status in setOf("outgoing", "outgoing_request", "request_sent") -> Relation.OUTGOING
        status in setOf("none", "not_friends", "strangers") -> Relation.NONE
        else -> {
            // Older servers may use a single pending status without a direction.
            val incoming = apiClient.fetchIncomingFriendRequests().getOrThrow()
            when {
                incoming.any { it.uid == uid } -> Relation.INCOMING
                uid in apiClient.fetchOutgoingFriendRequestIds(pending.owner) -> Relation.OUTGOING
                else -> error("Unknown friendship status")
            }
        }
    }
    checkInvite(pending)
    return Preview(user, relation)
}

@Composable
internal fun InviteHost(vm: LocketXViewModel, owner: String) {
    val context = LocalContext.current
    val pending by InviteStore.current.collectAsState()
    LaunchedEffect(owner) { InviteStore.restore(context, owner) }
    val item = pending ?: return
    LaunchedEffect(item.version) {
        delay((item.received + PendingInvite.TTL - System.currentTimeMillis()).coerceIn(0L, PendingInvite.TTL))
        InviteStore.dismiss(context, item.version)
    }
    if (owner.isNotBlank() && item.owner == owner) key(item.version, owner) {
        InviteSheet(vm, item) { InviteStore.dismiss(context, item.version) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InviteSheet(vm: LocketXViewModel, item: PendingInvite, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<Preview?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<String?>(null) }

    fun load(previous: Preview? = null) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                val fresh = vm.previewInvite(item)
                if (previous == null) {
                    preview = fresh
                    return@launch
                }
                val uid = fresh.user.uid
                if (uid != previous.user.uid) {
                    preview = null
                    message = "Người mời đã thay đổi. Hãy kiểm tra lại liên kết."
                    return@launch
                }
                preview = fresh
                if (fresh.relation != previous.relation) {
                    message = "Trạng thái kết bạn vừa thay đổi."
                    return@launch
                }
                vm.checkInvite(item)
                when (fresh.relation) {
                    Relation.NONE -> check(vm.sendTrackedFriendRequest(uid).getOrThrow())
                    Relation.INCOMING -> {
                        check(vm.apiClient.acceptFriendRequest(uid, item.owner).getOrThrow())
                        vm.checkInvite(item)
                        vm.publishInbox(item.owner, vm.incomingFriendRequests.value.filterNot { it.uid == uid })
                        vm.refreshFriendsScreen(force = true)
                    }
                    Relation.OUTGOING -> check(vm.cancelOutgoingFriendRequest(item.owner, uid, verifyRemote = true))
                    else -> return@launch
                }
                vm.checkInvite(item)
                done = fresh.relation.done
                delay(1000)
                dismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = if (previous == null) "Không mở được lời mời. Kiểm tra kết nối hoặc liên kết."
                    else "Chưa xác nhận được thao tác. Hãy thử lại."
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { load() }
    LocketXVerticalModalBottomSheet(onDismissRequest = dismiss, containerColor = LocketXSheetBg,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val person = preview
            person?.user?.let { user ->
                AvatarAsyncImage(user.profilePictureUrl, null, Modifier.size(76.dp).clip(CircleShape),
                    name = user.displayName, uid = user.uid)
                Text(user.displayName, fontWeight = FontWeight.Bold, fontSize = 21.sp, color = Color.White)
                if (user.username.isNotBlank()) Text("@" + user.username, color = LocketXTextDim)
            }
            message?.let { Text(it, color = LocketXTextDim) }
            when {
                done != null -> Text(done.orEmpty(), color = LocketXYellow)
                busy -> CircularProgressIndicator(color = LocketXYellow)
                person == null -> TextButton(onClick = { load() }) { Text("Thử lại", color = LocketXYellow) }
                person.relation.done == null -> {
                    Text(person.relation.label, color = Color.White)
                    TextButton(onClick = dismiss) { Text("Đóng", color = LocketXYellow) }
                }
                else -> Button(onClick = { load(person) },
                    colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow, contentColor = Color.Black)) {
                    Text(person.relation.label, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

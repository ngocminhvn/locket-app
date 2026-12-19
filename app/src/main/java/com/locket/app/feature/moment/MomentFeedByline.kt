package com.locket.app.feature.moment

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.locket.app.designsystem.components.LocalAvatarFallbackBackground
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.gson.JsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.common.formatChatRelativeTime
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.LocalTabMediaActive
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.feature.caption.SpotifyCaptionSource
import com.locket.app.feature.chat.GroupAvatar
import com.locket.app.feature.chat.resolveGroupMemberProfiles
import androidx.compose.runtime.getValue

private fun JsonObject?.text(key: String): String =
    this?.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()

private fun compactAge(seconds: Long): String =
    if (seconds <= 0L) "" else formatChatRelativeTime(seconds * 1000L)

internal fun groupFeedTitle(explicitName: String, members: List<String>, owner: String, profiles: Map<String, Friend>): String {
    if (explicitName.isNotBlank()) return explicitName
    val others = members.filter { it != owner }.distinct()
    val names = others.mapNotNull { profiles[it]?.let { f -> f.displayName.ifBlank { f.username }.trim().substringBefore(' ').takeIf { it.isNotBlank() } } }
    return when {
        names.isEmpty() -> "Đã gửi vào nhóm"
        others.size == 1 && names.size == 1 -> "Bạn và ${names[0]}"
        names.size != others.size -> "${others.size + 1} người"
        names.size <= 3 -> names.joinToString(", ")
        else -> "${names[0]}, ${names[1]} +${others.size - 2}"
    }
}

@Composable
internal fun MomentFeedByline(viewModel: LocketXViewModel, moment: Moment, owner: String, ownName: String, active: Boolean) {
    val own = moment.userUid == owner
    val sender = if (own) ownName else moment.userName
    val age = compactAge(moment.timestampSeconds)
    val overlay = moment.overlay
    val provider = remember(overlay) {
        if (overlay?.kind != "music") null
        else if (SpotifyCaptionSource.canonicalTrack(overlay.spotifyUrl) != null) "Spotify"
        else if (runCatching { val u = java.net.URI(overlay.linkUrl); u.scheme == "https" && u.userInfo == null && u.host == "music.apple.com" }.getOrDefault(false)) "Apple Music"
        else null
    }
    val groupId = moment.groupId
    if (groupId != null) {
        val groups by viewModel.groupRows.collectAsStateWithLifecycle()
        val friends by viewModel.friends.collectAsStateWithLifecycle()
        val groupProfiles by viewModel.groupMemberProfiles.collectAsStateWithLifecycle()
        val row = remember(groups, groupId, owner) { groups.orEmpty().firstOrNull { candidate ->
            candidate.text("id") == groupId && candidate.get("removed_at")?.let { v -> !v.isJsonNull } != true &&
                candidate.get("users")?.takeIf { it.isJsonArray }?.asJsonArray?.any { member ->
                    member.isJsonObject && member.asJsonObject.text("user_id") == owner
                } == true
        } }
        val members = remember(row) { row?.get("users")?.takeIf { it.isJsonArray }?.asJsonArray.orEmptyList().mapNotNull {
            it.takeIf { v -> v.isJsonObject }?.asJsonObject?.text("user_id")?.takeIf { uid -> uid.isNotBlank() }
        }.distinct() }
        val current by viewModel.currentUser.collectAsStateWithLifecycle()
        val profiles = remember(friends, groupProfiles, moment, current) {
            val known = groupProfiles + friends.associateBy { it.uid }
            val prior = known[moment.userUid]
            known + mapOf(moment.userUid to Friend(moment.userUid, prior?.username.orEmpty(),
                sender.ifBlank { prior?.displayName.orEmpty() }, moment.userAvatarUrl.ifBlank { prior?.avatarUrl.orEmpty() }),
                owner to Friend(owner, current.username, ownName, current.profilePictureUrl))
        }
        val visible = LocalTabMediaActive.current
        LaunchedEffect(owner, groupId, members, active, visible) {
            if (active && visible && members.isNotEmpty()) viewModel.resolveGroupMemberProfiles(owner, members.toSet())
        }
        val title = groupFeedTitle(row.text("name"), members, owner, profiles)
        Row(Modifier.widthIn(max = 300.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupAvatar(row.text("image_url"), members, profiles, owner, Modifier.size(44.dp),
                containerColor = LocalAvatarFallbackBackground.current?.let { lerp(it, Color.White, 0.07f) }
                    ?: LocketXAvatarBg, feedSenderUid = moment.userUid)
            Column(Modifier.weight(1f, fill = false)) {
                Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.32.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val name = if (own) "Bạn" else sender.trim()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val tint = Color.White.copy(alpha = 0.4f)
                    if (name.isNotBlank()) {
                        Text(name, modifier = Modifier.weight(1f, fill = false), color = tint,
                            fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (age.isNotBlank()) {
                        Text(if (name.isNotBlank()) " • $age" else age, color = tint,
                            fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            }
            if (provider != null) ProviderLabel(provider, 16)
        }
    } else {
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!own) Box(Modifier.size(27.dp).clip(CircleShape).background(LocketXAvatarBg),
                contentAlignment = Alignment.Center) {
                AvatarAsyncImage(moment.userAvatarUrl, null, Modifier.fillMaxSize(), name = sender, uid = moment.userUid)
            }
            Text(if (own) "Bạn" else sender.trim().ifBlank { moment.userUid },
                modifier = Modifier.weight(1f, fill = false), color = Color.White,
                fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val dateLabel = if (own && overlay?.kind != "music" && moment.timestampSeconds > 0L) {
                SimpleDateFormat("dd/MM/yyyy", Locale.ENGLISH).format(Date(moment.timestampSeconds * 1000L))
            } else age
            Text(dateLabel, color = Color.White.copy(alpha = 0.44f), fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (provider != null) ProviderLabel(provider, 16)
        }
    }
}

private fun com.google.gson.JsonArray?.orEmptyList(): List<com.google.gson.JsonElement> = this?.toList().orEmpty()

@Composable
private fun ProviderLabel(provider: String, size: Int) {
    Box(Modifier.width(2.dp).height(16.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.5f)))
    Text(provider, color = Color.White.copy(alpha = 0.5f), fontSize = size.sp, fontWeight = FontWeight.Bold, maxLines = 1)
}

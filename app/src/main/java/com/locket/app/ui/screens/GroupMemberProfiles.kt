package com.locket.app.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.google.gson.JsonObject
import com.locket.app.model.Friend
import com.locket.app.ui.LocketViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal fun groupMemberName(uid: String?, profiles: Map<String, Friend>): String {
    val profile = profiles[uid]
    return profile?.displayName?.takeIf { it.isNotBlank() && it != uid }
        ?: profile?.username?.takeIf { it.isNotBlank() && it != uid }
        ?: "Người dùng"
}

/** Identity lookup only: never add these profiles to the actual friend/recipient list. */
@Composable
internal fun rememberGroupMemberProfiles(
    viewModel: LocketViewModel,
    owner: String,
    friends: List<Friend>,
    groups: List<JsonObject>,
    historicalUids: Set<String> = emptySet(),
    active: Boolean = true
): Map<String, Friend> {
    val uids = remember(groups, historicalUids, owner) {
        (groups.flatMap { row ->
            row.get("users")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { member ->
                    member.takeIf { it.isJsonObject }?.asJsonObject?.get("user_id")
                        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                }.orEmpty()
        } + historicalUids).filter { it.isNotBlank() && it != owner }.toSet()
    }
    val live = remember(friends, uids) {
        friends.filter { it.uid in uids &&
            (it.displayName.isNotBlank() && it.displayName != it.uid ||
                it.username.isNotBlank() && it.username != it.uid)
        }.associateBy { it.uid }
    }
    val cached by viewModel.groupMemberProfiles.collectAsStateWithLifecycle()
    LaunchedEffect(owner, uids, live, active) {
        if (active && owner.isNotBlank() && uids.isNotEmpty()) viewModel.resolveGroupMemberProfiles(owner, uids)
    }
    return remember(cached, live, uids) { cached.filterKeys { it in uids } + live }
}

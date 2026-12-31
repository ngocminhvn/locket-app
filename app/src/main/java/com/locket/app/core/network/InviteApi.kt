package com.locket.app.core.network

import com.google.gson.JsonObject
import com.locket.app.core.model.User
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class InvitePerson(val user: User, val status: String)

internal suspend fun LocketXApiClient.resolveInvite(link: InviteLink, owner: String): InvitePerson =
    withContext(Dispatchers.IO) {
        check(owner.isNotBlank() && getUid() == owner && ensureFreshToken() && getUid() == owner)
        val token = link.token ?: withTimeoutOrNull(10_000L) {
            val data = inviteData("resolveDynamicLink", "link", link.url, owner)
            InviteLink.parse(optString(data, "link"), allowWrapper = false)?.token
        } ?: error("Không mở được liên kết ngắn")
        fetchInviter(token, owner)
    }

private suspend fun LocketXApiClient.inviteData(
    endpoint: String, key: String, value: String, owner: String
): JsonObject {
    val payload = JsonObject().apply { add("data", JsonObject().apply { addProperty(key, value) }) }
    val result = callEndpoint(endpoint, payload, expectedOwner = owner)
    check(getUid() == owner && result != null && callableSuccess(result))
    check((result.get("errors")?.takeUnless { it.isJsonNull }?.asJsonArray?.size() ?: 0) == 0)
    return checkNotNull(asObj(result, "data"))
}

internal suspend fun LocketXApiClient.fetchInviter(token: String, owner: String): InvitePerson {
    val user = checkNotNull(asObj(inviteData("fetchUserForInviteToken", "invite_token", token, owner), "user"))
    val uid = optString(user, "uid")
    check(uid.isNotBlank() && '/' !in uid)
    val name = listOf(optString(user, "first_name"), optString(user, "last_name")).joinToString(" ").trim()
    val username = optString(user, "username")
    return InvitePerson(User(uid = uid, username = username, displayName = name.ifBlank { username },
        profilePictureUrl = profileAvatar(user).orEmpty(), badge = optString(user, "badge")),
        optString(user, "friendship_status").lowercase())
}

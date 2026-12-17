package com.locket.app.core.network

import com.google.gson.JsonObject
import java.util.*
import com.locket.app.app.LocketXApplication
import com.locket.app.core.model.Friend
import com.locket.app.core.storage.AvatarProfiles

internal fun LocketXApiClient.profileAvatar(profile: JsonObject?, firestore: Boolean = false): String? {
    val field = profile?.get("profile_picture_url") ?: return null
    val value = if (firestore && field.isJsonObject) {
        val typed = field.asJsonObject
        if (typed.has("nullValue")) return ""
        typed.get("stringValue") ?: return null
    } else field
    return when {
        value.isJsonNull -> ""
        value.isJsonPrimitive && value.asJsonPrimitive.isString -> value.asString
        else -> null
    }
}

internal fun LocketXApiClient.observeAvatar(
    account: AvatarProfiles.Account?, uid: String, profile: JsonObject, startedAt: Long,
    firestore: Boolean = false
) {
    if (account == null) return
    val url = profileAvatar(profile, firestore) ?: return
    avatarProfiles.record(account, uid, url, startedAt)
}

internal fun LocketXApiClient.nameKey(uid: String) = "${getUid().orEmpty()}:$uid"

internal fun LocketXApiClient.nameNow() = System.currentTimeMillis()

internal fun LocketXApiClient.storedName(uid: String): CachedName? {
    val account = getUid().orEmpty()
    if (account.isBlank()) return null
    return runCatching {
        val raw = com.locket.app.app.LocketXApplication.instance.sessionManager.readAux(account, "profile:$uid") ?: return null
        val obj = org.json.JSONObject(raw)
        CachedName(obj.getString("name") to obj.getString("avatar"), obj.getLong("expires"),
            obj.optString("username").takeIf { obj.has("username") })
    }.getOrNull()
}

internal fun LocketXApiClient.cacheName(uid: String, pair: Pair<String, String>, account: String? = getUid(), username: String? = null) {
    if (account.isNullOrBlank() || getUid() != account || pair.first.isBlank() || pair.first == uid) return
    val entry = CachedName(pair, nameNow() + 86_400_000L, username ?: cachedName(uid)?.username)
    nameCache["$account:$uid"] = entry
    runCatching {
        com.locket.app.app.LocketXApplication.instance.sessionManager.writeAux(account, "profile:$uid",
            org.json.JSONObject().put("name", pair.first).put("avatar", pair.second).put("expires", entry.expiresAt).put("username", entry.username).toString())
    }
}

internal fun LocketXApiClient.cachedName(uid: String): CachedName? = nameCache[nameKey(uid)] ?: storedName(uid)?.also {
    nameCache.putIfAbsent(nameKey(uid), it)
}

internal fun LocketXApiClient.seedUserNames(friends: List<Friend>, fresh: Boolean = false) {
    for (friend in friends) {
        if (friend.uid.isBlank() || friend.displayName.isBlank() || friend.displayName == friend.uid) continue
        val key = nameKey(friend.uid)
        if (fresh) cacheName(friend.uid, friend.displayName to friend.avatarUrl, username = friend.username)
        else nameCache.putIfAbsent(key, storedName(friend.uid) ?: CachedName(friend.displayName to friend.avatarUrl, 0L))
    }
}

// Group identities outlive friendships; reuse the account-scoped profile cache.
internal fun LocketXApiClient.rememberGroupMemberNames(friends: List<Friend>) {
    val account = getUid() ?: return
    for (friend in friends) {
        val name = friend.displayName.takeIf { it.isNotBlank() && it != friend.uid }
            ?: friend.username.takeIf { it.isNotBlank() && it != friend.uid } ?: continue
        val pair = name to friend.avatarUrl
        if (storedName(friend.uid)?.value != pair) {
            cacheName(friend.uid, pair, account, friend.username)
        }
    }
}

internal fun LocketXApiClient.cachedGroupMemberNames(uids: List<String>): Map<String, Pair<String, String>> {
    val account = avatarProfiles.account()?.takeIf { it.uid == getUid() }
    return cachedUserNames(uids).filter { (uid, pair) ->
        pair.first.isNotBlank() && pair.first != uid
    }.mapValues { (uid, pair) ->
        pair.first to (account?.let { avatarProfiles.source(it, uid, pair.second).url } ?: pair.second)
    }
}

internal fun LocketXApiClient.clearUserNameCache() = nameCache.clear()

internal fun LocketXApiClient.cachedUserNames(uids: List<String>): Map<String, Pair<String, String>> =
    uids.distinct().mapNotNull { uid -> cachedName(uid)?.value?.let { uid to it } }.toMap()

package com.locket.app.core.storage

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import com.locket.app.core.storage.SessionManager
import com.locket.app.core.media.AvatarImages

/** Account-scoped profile metadata. Coil owns all cached friend image bytes. */
internal class AvatarProfiles(private val session: SessionManager) {
    data class Account(val uid: String, val generation: Long)
    data class Source(val url: String)
    private data class Entry(val url: String?, val checkedAt: Long)
    private val entries = mutableMapOf<Pair<Account, String>, Entry>()
    private val revision = MutableStateFlow(0L)

    fun account(): Account? = synchronized(session) {
        session.currentUser.uid.takeIf { it.isNotBlank() && session.isLoggedIn }
            ?.let { Account(it, session.avatarGeneration) }
    }

    fun isActive(account: Account): Boolean = account() == account

    private fun entry(account: Account, uid: String): Entry? =
        entries[account to uid] ?: session.readAux(account.uid, "avatar:$uid")?.let { raw ->
            runCatching {
                val json = JSONObject(raw)
                Entry(json.optString("url").takeUnless { json.isNull("url") },
                    json.optLong("checkedAt"))
            }.getOrNull()?.also { entries[account to uid] = it }
        }

    fun source(account: Account, uid: String, fallback: String): Source = synchronized(session) {
        if (!isActive(account)) return@synchronized Source("")
        if (uid == account.uid) return@synchronized Source(session.currentUser.profilePictureUrl)
        val known = if (uid.isBlank()) null else entry(account, uid)
        Source(known?.url ?: fallback)
    }

    fun observe(account: Account, uid: String, fallback: String) =
        revision.map { source(account, uid, fallback) }.distinctUntilChanged()

    fun isFresh(account: Account, uid: String): Boolean = synchronized(session) {
        isActive(account) && entry(account, uid)?.let {
            System.currentTimeMillis() - it.checkedAt in 0 until 24 * 60 * 60_000L
        } == true
    }

    /** A present empty/null field is a deletion. An omitted field is unknown. */
    fun record(account: Account, uid: String, url: String, startedAt: Long) = synchronized(session) {
        if (!isActive(account) || uid.isBlank() || uid == account.uid) return@synchronized
        val old = entry(account, uid)
        if (old != null && old.checkedAt > startedAt) return@synchronized
        save(account, uid, Entry(url, startedAt))
        if (old?.url != url) {
            if (old != null && !AvatarImages.sameAvatarAsset(old.url, url)) {
                AvatarImages.invalidate(account, uid)
            }
            revision.value++
        }
    }

    fun onLogout() = synchronized(session) {
        AvatarImages.clearRetained()
        entries.clear()
        revision.value++
    }

    private fun save(account: Account, uid: String, entry: Entry) {
        entries[account to uid] = entry
        session.writeAux(account.uid, "avatar:$uid", JSONObject().apply {
            put("url", entry.url ?: JSONObject.NULL)
            put("checkedAt", entry.checkedAt)
        }.toString())
    }
}

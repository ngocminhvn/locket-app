package com.locket.app.core.storage

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.locket.app.core.model.Moment
import com.locket.app.core.model.User
import com.locket.app.core.model.Friend

class SessionManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("locket_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()

    internal val tokenRefreshLock = kotlinx.coroutines.sync.Mutex()
    internal val accountTransitionLock = kotlinx.coroutines.sync.Mutex()

    @Synchronized
    internal fun replaceTokens(
        owner: String, previousId: String?, previousRefresh: String?, nextId: String, nextRefresh: String
    ): Boolean = synchronized(SecureSessionTokens.lock) {
        if (owner.isBlank() || currentUser.uid != owner || idToken != previousId ||
            refreshToken != previousRefresh || roomCacheClearPending ||
            (previousId == null && !SecureSessionTokens.hasEncryptedValue(prefs, "id_token"))) return@synchronized false
        val encryptedId = SecureSessionTokens.encode("id_token", nextId)
        val encryptedRefresh = SecureSessionTokens.encode("refresh_token", nextRefresh)
        prefs.edit().putString("id_token", encryptedId).putString("refresh_token", encryptedRefresh)
            .putLong("id_token_obtained_at", System.currentTimeMillis()).apply()
        SecureSessionTokens.remember("id_token", encryptedId, nextId)
        SecureSessionTokens.remember("refresh_token", encryptedRefresh, nextRefresh)
        true
    }

    // Scope the server-issued cursor to the authenticated account.
    var feedSyncToken: String?
        get() = prefs.getString("feed_sync_token_" + currentUser.uid, null)
        set(value) = prefs.edit().putString("feed_sync_token_" + currentUser.uid, value).apply()

    // Ngay YYYYMMDD (Gregorian) gan nhat da bao server cap nhat streak qua
    // postMomentV2 (field update_streak_for_yyyymmdd). Goc so sanh voi
    // streak.last_updated_yyyymmdd (bundle ~1257420-1257480): khac ngay
    // hom nay thi gui field, giong thi khong gui. Luu theo uid nhu
    // feedSyncToken; logout xoa het prefs nen reset theo tai khoan.
    var streakLastUpdatedYyyymmdd: String?
        get() = prefs.getString("streak_last_updated_yyyymmdd_" + currentUser.uid, null)
        set(value) = prefs.edit().putString("streak_last_updated_yyyymmdd_" + currentUser.uid, value).apply()

    // Uid da an (dismiss) trong muc Goi y ket ban — goc gui lai qua
    // dismissed_user_ids moi lan goi getFriendSuggestions
    // (bundle ~1244447, getDismissedFofUids). Luu theo uid; logout xoa
    // het prefs nen reset theo tai khoan.
    var dismissedRecommendationUids: Set<String>
        get() = prefs.getStringSet("dismissed_recommendations_" + currentUser.uid, emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet("dismissed_recommendations_" + currentUser.uid, value).apply()

    // Small account-scoped cache, separate from Room's large lists.
    fun readAux(owner: String, key: String): String? =
        if (owner.isBlank()) null else prefs.getString("aux:${owner}:${key}", null)
    fun writeAux(owner: String, key: String, json: String?) {
        if (owner.isNotBlank() && currentUser.uid == owner) prefs.edit().putString("aux:${owner}:${key}", json).apply()
    }

    // Used for write-ahead command journals, not ordinary cache writes.
    // Call on IO; the account-transition monitor makes the check and commit atomic.
    @Synchronized
    internal fun writeAuxDurably(owner: String, generation: Long, key: String, json: String): Boolean {
        if (owner.isBlank() || !isLoggedIn || roomCacheClearPending ||
            currentUser.uid != owner || avatarGeneration != generation) return false
        return prefs.edit().putString("aux:${owner}:${key}", json).commit()
    }

    var savedEmail: String?
        get() = prefs.getString("saved_email", null)
        set(value) = prefs.edit().putString("saved_email", value).apply()

    var tokenObtainedAtMs: Long
        get() = prefs.getLong("id_token_obtained_at", 0L)
        set(value) = prefs.edit().putLong("id_token_obtained_at", value).apply()

    var idToken: String?
        get() = SecureSessionTokens.read(prefs, "id_token")
        set(value) {
            synchronized(SecureSessionTokens.lock) {
                val encrypted = value?.let { SecureSessionTokens.encode("id_token", it) }
                val edit = prefs.edit().putString("id_token", encrypted)
                if (!value.isNullOrBlank()) edit.putLong("id_token_obtained_at", System.currentTimeMillis())
                edit.apply()
                SecureSessionTokens.remember("id_token", encrypted, value)
            }
        }

    // idToken chi song 1 gio -> coi la cu sau 50 phut, refresh truoc 10 phut
    val isTokenStale: Boolean
        get() {
            val t = tokenObtainedAtMs
            return t == 0L || System.currentTimeMillis() - t > 50 * 60 * 1000L
        }

    var refreshToken: String?
        get() = SecureSessionTokens.read(prefs, "refresh_token")
        set(value) {
            synchronized(SecureSessionTokens.lock) {
                val encrypted = value?.let { SecureSessionTokens.encode("refresh_token", it) }
                prefs.edit().putString("refresh_token", encrypted).apply()
                SecureSessionTokens.remember("refresh_token", encrypted, value)
            }
        }

    // Co danh dau migrate cache JSON cu (cached_moments/cached_friends)
    // sang Room da chay xong chua (LocketXCache.migrateLegacyCacheIfNeeded).
    // Logout xoa het prefs nen co nay reset theo — dung vi Room cung bi
    // xoa het khi logout.
    var roomCacheMigrated: Boolean
        get() = prefs.getBoolean("room_cache_migrated_v1", false)
        set(value) = prefs.edit().putBoolean("room_cache_migrated_v1", value).apply()

    // Hien/An chip luot xem tren moment cua minh (Batch 7a).
    // Mac dinh BAT. Tat thi an chip du server co tra so lieu.
    var showViewCount: Boolean
        get() = prefs.getBoolean("show_view_count", true)
        set(value) = prefs.edit().putBoolean("show_view_count", value).apply()

    @Volatile private var decodedUser: Pair<String, User>? = null

    var currentUser: User
        get() {
            val json = prefs.getString("current_user", null) ?: return defaultUser()
            decodedUser?.takeIf { it.first == json }?.let { return it.second }
            val user = runCatching { gson.fromJson(json, User::class.java) }.getOrNull() ?: defaultUser()
            decodedUser = json to user
            return user
        }
        set(value) {
            val json = gson.toJson(value)
            prefs.edit().putString("current_user", json).apply()
            decodedUser = json to value
        }

    internal fun warmSessionTokens() {
        // Invoke on IO before exposing authenticated UI.
        idToken
        refreshToken
    }

    internal fun hasUnreadableIdToken(): Boolean =
        SecureSessionTokens.hasEncryptedValue(prefs, "id_token") && idToken.isNullOrBlank()

    val isLoggedIn: Boolean
        get() = !idToken.isNullOrBlank()

    var roomCacheClearPending: Boolean
        get() = prefs.getBoolean("room_cache_clear_pending", false)
        set(value) = prefs.edit().putBoolean("room_cache_clear_pending", value).apply()

    @Volatile internal var avatarGeneration = 0L
        private set

    // Inactive sessions are encrypted separately, with UID-bound associated data.
    // Keep the active keys unchanged for compatibility with existing consumers.
    internal class SavedSession(
        val user: User, val id: String, val refresh: String?,
        val email: String?, val obtainedAt: Long
    ) {
        override fun toString() = "SavedSession(redacted)"
    }

    private val accountPrefix = "saved_account:"
    private fun accountKey(uid: String) = accountPrefix + uid

    private fun encodeAccount(session: SavedSession): String {
        val json = com.google.gson.JsonObject().apply {
            add("user", gson.toJsonTree(session.user))
            addProperty("id", session.id)
            addProperty("refresh", session.refresh)
            addProperty("email", session.email)
            addProperty("obtainedAt", session.obtainedAt)
        }
        return SecureSessionTokens.encode(accountKey(session.user.uid), json.toString())
    }

    internal fun savedSession(uid: String): SavedSession? = synchronized(SecureSessionTokens.lock) {
        if (uid.isBlank()) return@synchronized null
        val key = accountKey(uid)
        if (!SecureSessionTokens.hasEncryptedValue(prefs, key)) return@synchronized null
        val raw = SecureSessionTokens.read(prefs, key) ?: return@synchronized null
        runCatching {
            val json = gson.fromJson(raw, com.google.gson.JsonObject::class.java)
            fun str(key: String) = json.get(key)?.takeUnless { it.isJsonNull }?.asString
            val user = gson.fromJson(json.get("user"), User::class.java)
            require(user.uid == uid)
            SavedSession(user, checkNotNull(str("id")).also { require(it.isNotBlank()) },
                str("refresh"), str("email"), json.get("obtainedAt").asLong)
        }.getOrNull()
    }

    internal fun savedAccounts(): List<User> = synchronized(SecureSessionTokens.lock) {
        prefs.all.keys.asSequence().filter { it.startsWith(accountPrefix) }
            .mapNotNull { savedSession(it.removePrefix(accountPrefix)) }
            .filter { it.user.uid != currentUser.uid || !isLoggedIn }
            .map { it.user.copy(email = it.user.email.ifBlank { it.email.orEmpty() }) }
            .sortedBy { it.displayName.ifBlank { it.email.ifBlank { it.uid } } }
            .toList()
    }

    internal fun updateSavedTokens(old: SavedSession, nextId: String, nextRefresh: String): Boolean =
        synchronized(SecureSessionTokens.lock) {
            val stored = savedSession(old.user.uid) ?: return@synchronized false
            if (stored.id != old.id || stored.refresh != old.refresh) return@synchronized false
            val next = SavedSession(stored.user, nextId, nextRefresh, stored.email, System.currentTimeMillis())
            val key = accountKey(old.user.uid)
            val encrypted = encodeAccount(next)
            val ok = prefs.edit().putString(key, encrypted).commit()
            SecureSessionTokens.clearMemory()
            ok
        }

    private fun accountScoped(key: String): Boolean =
        key.startsWith("aux:") || key.startsWith("feed_sync_token_") ||
            key.startsWith("streak_last_updated_yyyymmdd_") || key.startsWith("dismissed_recommendations_")

    private fun belongsTo(key: String, owner: String): Boolean =
        key.startsWith("aux:$owner:") || key == "feed_sync_token_$owner" ||
            key == "streak_last_updated_yyyymmdd_$owner" || key == "dismissed_recommendations_$owner"

    private fun clearActive(editor: SharedPreferences.Editor, owner: String, forget: Boolean) {
        for (key in prefs.all.keys) {
            val keep = when {
                key.startsWith(accountPrefix) -> !forget || key != accountKey(owner)
                accountScoped(key) -> !forget || !belongsTo(key, owner)
                key == "show_view_count" && !forget -> true
                else -> false
            }
            if (!keep) editor.remove(key)
        }
        // Room is shared by the active account. Never retain a delta cursor
        // across a full cache reset; otherwise a subsequent sync can miss rows.
        editor.remove("feed_sync_token_$owner").putBoolean("room_cache_clear_pending", true)
    }

    @Synchronized
    internal fun pauseActiveAccount(): Boolean = synchronized(SecureSessionTokens.lock) {
        val user = currentUser
        val token = idToken
        if (user.uid.isBlank() && token.isNullOrBlank()) return@synchronized true
        if (user.uid.isBlank() || user.uid == "user_me" || token.isNullOrBlank()) return@synchronized false
        val saved = SavedSession(user, token, refreshToken, savedEmail, tokenObtainedAtMs)
        val encrypted = encodeAccount(saved)
        val editor = prefs.edit()
        clearActive(editor, user.uid, forget = false)
        editor.putString(accountKey(user.uid), encrypted)
        val committed = editor.commit()
        avatarGeneration++
        decodedUser = null
        SecureSessionTokens.clearMemory()
        committed
    }

    @Synchronized
    internal fun activateSavedAccount(uid: String): Boolean = synchronized(SecureSessionTokens.lock) {
        val saved = savedSession(uid) ?: return@synchronized false
        if (roomCacheClearPending || currentUser.uid.isNotBlank() || !idToken.isNullOrBlank()) return@synchronized false
        installSession(saved)
    }

    @Synchronized
    internal fun installAuthenticatedAccount(user: User, id: String, refresh: String?, email: String?): Boolean =
        synchronized(SecureSessionTokens.lock) {
            if (user.uid.isBlank() || user.uid == "user_me" || id.isBlank() ||
                isLoggedIn || roomCacheClearPending) return@synchronized false
            // A previously unreadable legacy credential may be renewed by its
            // owner, but must not accidentally inherit another account's data.
            if (currentUser.uid.isNotBlank() && currentUser.uid != user.uid) return@synchronized false
            installSession(SavedSession(user, id, refresh, email, System.currentTimeMillis()))
        }

    private fun installSession(session: SavedSession): Boolean {
        val encryptedId = SecureSessionTokens.encode("id_token", session.id)
        val encryptedRefresh = session.refresh?.let { SecureSessionTokens.encode("refresh_token", it) }
        val json = gson.toJson(session.user)
        val committed = prefs.edit().putString("id_token", encryptedId)
            .putString("refresh_token", encryptedRefresh)
            .putLong("id_token_obtained_at", session.obtainedAt)
            .putString("saved_email", session.email)
            .putString("current_user", json)
            .remove(accountKey(session.user.uid))
            .commit()
        avatarGeneration++
        decodedUser = null
        SecureSessionTokens.clearMemory()
        if (committed) {
            SecureSessionTokens.remember("id_token", encryptedId, session.id)
            SecureSessionTokens.remember("refresh_token", encryptedRefresh, session.refresh)
        }
        return committed
    }

    @Synchronized
    fun logout() {
        synchronized(SecureSessionTokens.lock) {
            avatarGeneration++
            val editor = prefs.edit()
            clearActive(editor, currentUser.uid, forget = true)
            editor.apply()
            decodedUser = null
            SecureSessionTokens.clearMemory()
        }
    }

    private fun defaultUser(): User {
        return User(
            uid = "",
            username = "",
            displayName = "",
            profilePictureUrl = "",
            badge = ""
        )
    }

    fun getSavedMoments(): List<Moment> {
        val json = prefs.getString("cached_moments", null)
        if (json != null) {
            try {
                val type = object : TypeToken<List<Moment>>() {}.type
                val list: List<Moment> = gson.fromJson(json, type)
                return list
            } catch (e: Exception) {
                // ignore
            }
        }
        return emptyList()
    }

    fun hasWidgetMoment(owner: String): Boolean =
        readAux(owner, "widget_moment")?.let {
            runCatching { gson.fromJson(it, Moment::class.java) }.getOrNull() != null
        } == true

    fun getWidgetMoment(owner: String): Moment? {
        if (owner.isBlank() || !isLoggedIn || currentUser.uid != owner) return null
        val raw = readAux(owner, "widget_moment") ?: return getSavedMoments().firstOrNull()
        return runCatching { gson.fromJson(raw, Moment::class.java) }.getOrNull()
    }

    fun saveWidgetMoment(owner: String, moment: Moment?) {
        if (!isLoggedIn || currentUser.uid != owner) return
        // Store a real removal, not the JSON string "null".
        writeAux(owner, "widget_moment", moment?.let { gson.toJson(it) })
    }

    fun getFriends(): List<Friend> {
        val json = prefs.getString("cached_friends", null)
        if (json != null) {
            try {
                val type = object : TypeToken<List<Friend>>() {}.type
                val list: List<Friend> = gson.fromJson(json, type)
                return list
            } catch (e: Exception) {
                // ignore
            }
        }
        return emptyList()
    }

    fun saveFriends(friends: List<Friend>) {
        prefs.edit().putString("cached_friends", gson.toJson(friends)).apply()
    }
}

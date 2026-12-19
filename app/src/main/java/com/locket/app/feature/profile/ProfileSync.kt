package com.locket.app.feature.profile

import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import com.locket.app.app.LocketXApplication
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.activeAccount
import com.locket.app.core.model.User
import com.locket.app.core.model.decodeBirthday
import com.locket.app.core.network.AccountDetails
import com.locket.app.core.network.changeAccountEmail
import com.locket.app.core.network.changePassword
import com.locket.app.core.network.sendPasswordResetEmail
import com.locket.app.core.network.changeBirthday
import com.locket.app.core.network.changeProfileInfo
import com.locket.app.core.network.changeProfilePictureUrl
import com.locket.app.core.network.createInviteLink
import com.locket.app.core.network.fetchAccountDetails
import com.locket.app.core.network.fetchOwnBirthday
import com.locket.app.core.network.fetchSharedBirthdays
import com.locket.app.core.network.fetchUserProfile
import com.locket.app.core.network.requestEditedPhoneCode
import com.locket.app.core.network.removeProfilePicture
import com.locket.app.core.network.uploadProfilePicture
import com.locket.app.core.network.verifyEditedPhone
import com.locket.app.integration.widget.LocketXWidgetUpdater
import com.locket.app.app.LocketXViewModel.BirthdaySnapshot
import com.locket.app.app.session.now

internal fun LocketXViewModel.cachedGeneralAccount(): AccountDetails? {
    val raw = sessionManager.readAux(sessionManager.currentUser.uid, "account_details") ?: return null
    return runCatching {
        val obj = org.json.JSONObject(raw)
        AccountDetails(
            if (obj.isNull("email")) null else obj.getString("email"),
            if (obj.isNull("phone")) null else obj.getString("phone"),
            if (obj.isNull("birthday")) null else obj.getInt("birthday"),
            if (!obj.has("joinedAt") || obj.isNull("joinedAt")) null
            else obj.getLong("joinedAt").takeIf { it > 0 })
    }.getOrNull()
}

internal fun LocketXViewModel.writeGeneralAccount(owner: String, value: AccountDetails) {
    if (activeAccount(owner)) sessionManager.writeAux(owner, "account_details", org.json.JSONObject().apply {
        put("email", value.email ?: org.json.JSONObject.NULL)
        put("phone", value.phone ?: org.json.JSONObject.NULL)
        put("birthday", value.birthdayMdd ?: org.json.JSONObject.NULL)
        put("joinedAt", value.joinedAtMs ?: org.json.JSONObject.NULL)
        put("fetchedAt", System.currentTimeMillis())
    }.toString())
}

internal fun LocketXViewModel.publishBirthday(owner: String, mdd: Int) {
    if (!activeAccount(owner) || _currentUser.value.uid != owner || decodeBirthday(mdd) == null) return
    val user = _currentUser.value.copy(birthdayMdd = mdd)
    _currentUser.value = user
    sessionManager.currentUser = user
    cachedGeneralAccount()?.let { writeGeneralAccount(owner, it.copy(birthdayMdd = mdd)) }
}

// Do not let a profile response missing this optional field, or one started
// before an edit, erase a birthday already confirmed by the server.
internal fun LocketXViewModel.mergeFetchedProfile(user: User, before: User): User {
    val current = _currentUser.value.takeIf { it.uid == user.uid } ?: return user
    // A refresh started before an edit must not restore the old avatar or birthday.
    return user.copy(
        birthdayMdd = if (current.birthdayMdd != before.birthdayMdd) current.birthdayMdd
            else user.birthdayMdd ?: current.birthdayMdd,
        profilePictureUrl = if (current.profilePictureUrl != before.profilePictureUrl)
            current.profilePictureUrl else user.profilePictureUrl
    )
}

internal suspend fun LocketXViewModel.readGeneralAccount(): Result<AccountDetails> {
    val owner = sessionManager.currentUser.uid
    val birthdayAtStart = _currentUser.value.birthdayMdd
    return apiClient.fetchAccountDetails().map { value ->
        if (!activeAccount(owner)) return@map value
        val current = _currentUser.value.birthdayMdd
        val birthday = if (current != birthdayAtStart) current else value.birthdayMdd ?: current
        if (birthday != null) publishBirthday(owner, birthday)
        value.copy(birthdayMdd = birthday).also { writeGeneralAccount(owner, it) }
    }
}

internal suspend fun LocketXViewModel.changeGeneralEmail(email: String): Result<Unit> {
    val result = apiClient.changeAccountEmail(email)
    if (result.isSuccess) {
        sessionManager.savedEmail = email.trim()
        refreshProfile()
    }
    return result
}

internal suspend fun LocketXViewModel.changePassword(
    email: String, currentPassword: String, newPassword: String
): Result<Unit> {
    val owner = sessionManager.currentUser.uid
    if (!activeAccount(owner)) return Result.failure(IllegalStateException("Chưa đăng nhập"))
    val result = apiClient.changePassword(email, currentPassword, newPassword)
    if (result.isSuccess && activeAccount(owner)) sessionManager.savedEmail = email.trim()
    return result
}

internal suspend fun LocketXViewModel.sendPasswordReset(email: String): Result<Unit> =
    apiClient.sendPasswordResetEmail(email)

internal suspend fun LocketXViewModel.requestGeneralPhoneCode(phone: String) = apiClient.requestEditedPhoneCode(phone)

internal suspend fun LocketXViewModel.changeGeneralPhone(phone: String, code: String) = apiClient.verifyEditedPhone(phone, code)

internal suspend fun LocketXViewModel.changeGeneralBirthday(month: Int, day: Int): Result<Unit> {
    val owner = _currentUser.value.uid
    if (!activeAccount(owner)) return Result.failure(IllegalStateException("Chưa đăng nhập"))
    val result = apiClient.changeBirthday(month, day)
    if (!activeAccount(owner)) return Result.failure(IllegalStateException("Phiên đăng nhập đã thay đổi"))
    if (result.isSuccess) publishBirthday(owner, month * 100 + day)
    return result
}

internal suspend fun LocketXViewModel.ensureCalendarOwnBirthday(owner: String) = ownBirthdayLock.withLock {
    if (!activeAccount(owner) || _currentUser.value.birthdayMdd != null) return@withLock
    cachedGeneralAccount()?.birthdayMdd?.takeIf { decodeBirthday(it) != null }?.let {
        publishBirthday(owner, it)
        return@withLock
    }
    val now = System.currentTimeMillis()
    if (ownBirthdayRetry?.let { it.first == owner && it.second > now } == true) return@withLock
    val result = apiClient.fetchOwnBirthday(owner)
    if (!activeAccount(owner)) return@withLock
    ownBirthdayRetry = owner to (System.currentTimeMillis() + if (result.isSuccess) 3_600_000L else 300_000L)
    if (_currentUser.value.birthdayMdd == null) result.getOrNull()?.let { publishBirthday(owner, it) }
}

internal fun LocketXViewModel.refreshOwnAvatar(user: User, force: Boolean = false) {
    val app = LocketXApplication.instance
    val account = app.avatarProfiles.account()?.takeIf { it.uid == user.uid } ?: return
    val source = account to user.profilePictureUrl
    if (!force && ownAvatarJob?.isActive == true && ownAvatarJobSource == source) return
    ownAvatarJob?.cancel()
    ownAvatarJobSource = source
    ownAvatarJob = scope.launch {
        val previous = app.ownAvatarStore.snapshot.value
        app.ownAvatarStore.refresh(user.uid, user.profilePictureUrl, force, generation = account.generation)
        val current = app.ownAvatarStore.snapshot.value
        if (activeAccount(user.uid) && app.avatarProfiles.isActive(account) &&
            (previous?.file != current?.file || previous?.requestedUrl != current?.requestedUrl)) {
            LocketXWidgetUpdater.updateAll(app)
        }
    }
}

internal fun LocketXViewModel.cachedCalendarBirthdays(owner: String, friendIds: List<String>): Map<String, Int> {
    if (owner.isBlank() || !activeAccount(owner)) return emptyMap()
    val ids = friendIds.distinct().sorted()
    val now = System.currentTimeMillis()
    val cached = runCatching {
        auxGson.fromJson(sessionManager.readAux(owner, "calendar_birthdays_v2"), BirthdaySnapshot::class.java)
    }.getOrNull()
    return cached?.takeIf { it.ids == ids && it.expiresAt in (now + 1)..(now + 3_600_000L) }?.values.orEmpty()
}

internal suspend fun LocketXViewModel.calendarBirthdays(owner: String, friendIds: List<String>): BirthdaySnapshot = birthdayLock.withLock {
    val ids = friendIds.distinct().sorted()
    val now = System.currentTimeMillis()
    fun empty(retryAt: Long) = BirthdaySnapshot(ids, emptyMap(), retryAt)
    if (!activeAccount(owner) || ids.isEmpty()) return@withLock empty(now + 3_600_000L)
    if (ids != _friends.value.map { it.uid }.distinct().sorted()) return@withLock empty(now + 300_000L)
    val cached = runCatching {
        auxGson.fromJson(sessionManager.readAux(owner, "calendar_birthdays_v2"), BirthdaySnapshot::class.java)
    }.getOrNull()
    if (cached != null && cached.ids == ids && cached.expiresAt in (now + 1)..(now + 3_600_000L)) {
        return@withLock cached
    }
    sessionManager.writeAux(owner, "calendar_birthdays_v2", null)
    val fetched = apiClient.fetchSharedBirthdays(owner, ids)
    if (!activeAccount(owner) || ids != _friends.value.map { it.uid }.distinct().sorted()) {
        return@withLock empty(System.currentTimeMillis() + 300_000L)
    }
    val values = fetched.getOrNull() ?: return@withLock empty(System.currentTimeMillis() + 300_000L)
    BirthdaySnapshot(ids, values, System.currentTimeMillis() + 3_600_000L).also {
        sessionManager.writeAux(owner, "calendar_birthdays_v2", auxGson.toJson(it))
    }
}

internal fun LocketXViewModel.updateBirthday(mdd: Int, onSuccess: () -> Unit, onError: (String) -> Unit) {
    val owner = _currentUser.value.uid
    if (!activeAccount(owner)) { onError("Chưa đăng nhập"); return }
    scope.launch {
        val result = changeGeneralBirthday(mdd / 100, mdd % 100)
        if (!activeAccount(owner)) return@launch
        if (result.isSuccess) onSuccess()
        else onError(result.exceptionOrNull()?.message ?: "Không thể lưu sinh nhật")
    }
}

internal fun LocketXViewModel.refreshProfileScreen() {
    val account = LocketXApplication.instance.avatarProfiles.account() ?: return
    val previous = profileScreenRefresh
    if (previous != null && previous.first == account && now() - previous.second < 30_000L) return
    profileScreenRefresh = account to now()
    refreshProfile()
}

internal fun LocketXViewModel.refreshProfile(onDone: () -> Unit = {}) = refreshProfileInternal(onDone, false)

internal fun LocketXViewModel.refreshProfileInternal(onDone: () -> Unit, forceAvatar: Boolean) {
    scope.launch {
        val uid = sessionManager.currentUser.uid
        if (uid.isBlank()) {
            onDone()
            return@launch
        }
        val before = _currentUser.value
        apiClient.fetchUserProfile(uid).onSuccess { user ->
            if (activeAccount(uid)) {
                val merged = mergeFetchedProfile(user, before)
                _currentUser.value = merged
                sessionManager.currentUser = merged
                refreshOwnAvatar(merged, forceAvatar)
            }
        }
        onDone()
    }
}

/** Doi ten hien thi qua changeProfileInfo {first_name, last_name}. */
internal fun LocketXViewModel.updateProfileName(
    firstName: String,
    lastName: String,
    onSuccess: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    scope.launch {
        val res = apiClient.changeProfileInfo(firstName, lastName)
        if (res.isSuccess) refreshProfile(onSuccess)
        else onError(res.exceptionOrNull()?.message ?: "Lỗi đổi tên hồ sơ")
    }
}

/**
 * Doi anh dai dien: upload JPEG len Storage
 * users/{uid}/public/profile_pic.jpg (locket-img) roi
 * changeProfileInfo {profile_picture_url} nhu goc.
 */
internal fun LocketXViewModel.updateProfilePicture(
    imageBytes: ByteArray,
    onSuccess: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    val owner = _currentUser.value.uid
    scope.launch {
        avatarEditLock.withLock {
            if (!activeAccount(owner)) return@launch
            val up = apiClient.uploadProfilePicture(imageBytes)
            if (!activeAccount(owner)) return@launch
            if (!up.success || up.downloadUrl.isNullOrBlank()) {
                onError(up.errorMessage ?: "Lỗi tải ảnh lên")
                return@launch
            }
            val res = apiClient.changeProfilePictureUrl(owner, up.downloadUrl)
            if (!activeAccount(owner)) return@launch
            if (res.isSuccess) refreshProfileInternal(onSuccess, forceAvatar = true)
            else onError(res.exceptionOrNull()?.message ?: "Lỗi đổi ảnh đại diện")
        }
    }
}

internal fun LocketXViewModel.removeOwnPhoto(owner: String, url: String, done: (String?) -> Unit) {
    scope.launch {
        avatarEditLock.withLock {
            if (!activeAccount(owner)) return@launch
            val result = apiClient.removeProfilePicture(owner, url)
            if (!activeAccount(owner) || _currentUser.value.uid != owner) return@launch
            val cleaned = result.getOrElse {
                done("Không thể xác nhận đã xóa ảnh hồ sơ. Hãy tải lại hồ sơ.")
                return@launch
            }
            val updated = _currentUser.value.copy(profilePictureUrl = "")
            sessionManager.currentUser = updated
            _currentUser.value = updated
            refreshOwnAvatar(updated, force = true)
            done(if (cleaned) null else "Đã gỡ ảnh khỏi hồ sơ nhưng chưa xóa được tệp cũ.")
        }
    }
}

/**
 * Link mời theo type như gốc (zc8: QRCode/CopyLink/Messenger/Zalo/
 * InstagramStories/Link...), cache persistent theo uid + type. Mỗi type
 * tạo dynamic link riêng một lần rồi giữ, không tạo lại mỗi lần mở sheet.
 */
internal suspend fun LocketXViewModel.inviteLinkForType(type: String): Result<String> {
    val owner = sessionManager.currentUser.uid
    if (!activeAccount(owner)) return Result.failure(Exception("Chưa đăng nhập"))
    sessionManager.readAux(owner, "invite:$type")?.takeIf { it.isNotBlank() }
        ?.let { return Result.success(it) }
    return apiClient.createInviteLink(type).onSuccess {
        if (activeAccount(owner)) sessionManager.writeAux(owner, "invite:$type", it)
    }
}

internal fun LocketXViewModel.loadInviteLink(onError: (String) -> Unit = {}) {
    val owner = sessionManager.currentUser.uid
    if (!activeAccount(owner) || _inviteLinkLoading.value) return
    sessionManager.readAux(owner, "invite:QRCode")?.takeIf { it.isNotBlank() }
        ?.let { _inviteLink.value = it; return }
    _inviteLinkLoading.value = true
    scope.launch {
        try {
            inviteLinkForType("QRCode")
                .onSuccess { if (activeAccount(owner)) _inviteLink.value = it }
                .onFailure { if (activeAccount(owner)) onError(it.message ?: "Không tạo được link mời") }
        } finally { if (activeAccount(owner)) _inviteLinkLoading.value = false }
    }
}

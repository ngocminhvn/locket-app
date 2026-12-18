package com.locket.app.feature.streak

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.activeAccount
import com.locket.app.app.session.now
import com.locket.app.core.network.PastStreak
import com.locket.app.core.network.ServerStreak
import com.locket.app.core.network.fetchServerStreak
import com.locket.app.app.LocketXViewModel.OwnStreakDisplay
import com.locket.app.app.LocketXViewModel.StreakSnapshot

/** Ngay hom nay dang YYYYMMDD (Gregorian), nhu getGregorianYYYYMMDD goc. */
internal fun LocketXViewModel.todayYyyymmdd(): String =
    SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

internal fun LocketXViewModel.readStreakCache(owner: String): StreakSnapshot? = runCatching {
    val fields = sessionManager.readAux(owner, "server_streak_display_v1")?.split('|') ?: return@runCatching null
    require(fields.size == 3 || fields.size == 5)
    val count = fields[1].toInt()
    val last = fields[2].takeIf(String::isNotBlank)?.let(java.time.LocalDate::parse)
    require(count >= 0 && (count == 0 || last != null))
    val past = fields.getOrNull(3)?.toIntOrNull()?.takeIf { it > 0 }?.let { n ->
        fields.getOrNull(4)?.takeIf(String::isNotBlank)?.let {
            PastStreak(n, java.time.LocalDate.parse(it))
        }
    }
    StreakSnapshot(owner, java.time.LocalDate.parse(fields[0]), ServerStreak(count, last, past))
}.getOrNull()

internal suspend fun LocketXViewModel.fetchAndRememberServerStreak(owner: String): Result<ServerStreak> =
    streakReadLock.withLock {
        if (owner.isBlank() || !activeAccount(owner))
            return@withLock Result.failure(IllegalStateException("Phiên đăng nhập đã thay đổi"))
        val result = apiClient.fetchServerStreak(owner)
        if (activeAccount(owner)) {
            result.onSuccess { streak ->
                val day = java.time.LocalDate.now()
                displayStreak.value = StreakSnapshot(owner, day, streak)
                sessionManager.writeAux(owner, "server_streak_display_v1",
                    "$day|${streak.count}|${streak.lastUpdated ?: ""}|${streak.past?.count ?: ""}|${streak.past?.lastUpdated ?: ""}")
                lastStreakReadOwner = owner
                lastStreakReadAt = now()
            }
        }
        result
    }

internal fun LocketXViewModel.refreshDisplayStreak(owner: String, force: Boolean = false) {
    if (owner.isBlank() || !foreground || !activeAccount(owner)) return
    if (!force && streakDisplayJob?.isActive == true) return
    val day = java.time.LocalDate.now()
    if (!force && lastStreakReadOwner == owner && displayStreak.value?.fetchedDay == day &&
        now() - lastStreakReadAt < 5 * 60_000L) return
    if (force) streakDisplayJob?.cancel()
    streakDisplayJob = scope.launch {
        fetchAndRememberServerStreak(owner)
    }
}

internal fun LocketXViewModel.invalidateDisplayStreak(owner: String) {
    if (!activeAccount(owner)) return
    streakDisplayJob?.cancel()
    streakDisplayJob = null
    displayStreak.value = null
    sessionManager.writeAux(owner, "server_streak_display_v1", null)
    lastStreakReadOwner = null
    lastStreakReadAt = 0L
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun LocketXViewModel.observeOwnStreak(account: String, today: java.time.LocalDate, zone: java.time.ZoneId): Flow<OwnStreakDisplay> = flow {
    cacheReady.await()
    cacheClearJob?.join()
    if (account.isBlank() || !activeAccount(account)) {
        emit(OwnStreakDisplay(0, false))
    } else {
        if (displayStreak.value?.owner != account) displayStreak.value = readStreakCache(account)
        refreshDisplayStreak(account)
        // Stop the local history streak query while a current authoritative
        // snapshot is available; re-subscribe only when a fallback is needed.
        emitAll(displayStreak.flatMapLatest { snapshot ->
            val server = snapshot?.takeIf { it.owner == account && it.fetchedDay == today }?.streak
            if (server == null || (server.lastUpdated?.isAfter(today) == true)) {
                cache.observeOwnStreak(account, today, zone).map { OwnStreakDisplay(it.count, false, it.end) }
            } else {
                val count = if (server.lastUpdated == today || server.lastUpdated == today.minusDays(1))
                    server.count else 0
                flowOf(OwnStreakDisplay(count, true, server.lastUpdated.takeIf { count > 0 }))
            }
        }.distinctUntilChanged())
    }
}.catch { error ->
    if (error is CancellationException) throw error
    emit(OwnStreakDisplay(0, false))
}

package com.locket.app.feature.feed

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import com.locket.app.app.LocketXApplication
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.activeAccount
import com.locket.app.app.session.awaitRealtimeNetwork
import com.locket.app.app.session.hasRealtimeNetwork
import com.locket.app.app.session.now
import com.locket.app.app.session.readAuxList
import com.locket.app.core.model.Moment
import com.locket.app.core.network.HistoryCursor
import com.locket.app.core.network.ListenFailure
import com.locket.app.core.network.fetchHistoryPage
import com.locket.app.core.network.getSampledMoments
import com.locket.app.core.network.listenDiagnostic
import com.locket.app.core.network.listenFeed
import com.locket.app.core.network.slowListenRetry
import com.locket.app.feature.history.REWIND_MAX_MOMENTS
import com.locket.app.feature.history.finalizeRewindPicks
import com.locket.app.feature.history.rewindMonthRange
import com.locket.app.integration.widget.LocketXWidgetUpdater
import com.locket.app.app.LocketXViewModel.HistoryPagingProblem
import com.locket.app.app.LocketXViewModel.FriendHistory

internal fun LocketXViewModel.restoreDeletedMomentIds(owner: String) {
    deletedMomentIds.clear()
    deletedMomentIds.addAll(readAuxList<String>(owner, "confirmed-deleted-moments",
        object : com.google.gson.reflect.TypeToken<List<String>>() {}.type))
    trimDeletedMomentIds()
    deletedMediaUrls.clear()
}

// Bounded tombstones: keep the most recent ids so prefs cannot grow
// without limit. Server deletion is permanent; this set only guards
// against stale local/cache rows resurrecting a moment.
internal fun LocketXViewModel.trimDeletedMomentIds() {
    while (deletedMomentIds.size > 1_000) deletedMomentIds.remove(deletedMomentIds.first())
}

internal fun LocketXViewModel.rememberDeletedMoment(owner: String, id: String) {
    if (deletedMomentIds.add(id)) {
        trimDeletedMomentIds()
        sessionManager.writeAux(owner, "confirmed-deleted-moments", auxGson.toJson(deletedMomentIds.toList()))
        LocketXApplication.instance.momentBadgeStore.record(owner, emptyList(), setOf(id))
    }
}

internal suspend fun LocketXViewModel.publishMomentDelta(account: String, delta: MomentDelta) {
    val index = _momentIndex.value
    val next = withContext(Dispatchers.Default) { index.update(delta.upserts, delta.deleted) }
    if (!activeAccount(account)) return
    _momentIndex.value = next
    _moments.value = delta.moments
    pruneConfirmedUploadPreviews(next)
}

internal fun LocketXViewModel.replaceMomentSnapshot(rows: List<Moment>) {
    val visible = rows.filterNot { it.groupConversationOnly }
    _momentIndex.value = MomentIndex(_momentIndex.value.zone).update(visible, emptySet())
    _moments.value = visible
    pruneConfirmedUploadPreviews(_momentIndex.value)
}

internal suspend fun LocketXViewModel.updateMomentIndexZone(zone: java.time.ZoneId) = momentWriteLock.withLock {
    val index = _momentIndex.value
    if (index.zone != zone) {
        val updated = withContext(Dispatchers.Default) { index.withZone(zone) }
        if (_momentIndex.value === index) _momentIndex.value = updated
    }
}

internal fun LocketXViewModel.publishHistoryAvailability() {
    _historyHasMore.value = cachedFeed.hasMore || serverFeedHasMore
    _ownHistoryHasMore.value = cachedOwn.hasMore || serverOwnHasMore
    _displayOwnCoveredThrough.value = if (ownHistoryHasCountOnlyPages && cachedOwn.hasMore) {
        cachedOwn.coveredThrough
    } else listOfNotNull(cachedOwn.coveredThrough, _ownHistoryCoveredThrough.value).minOrNull()
}

internal suspend fun LocketXViewModel.loadCachedHistory(account: String, ownOnly: Boolean): Boolean = momentWriteLock.withLock {
    if (!activeAccount(account)) return@withLock false
    val paging = if (ownOnly) cachedOwn else cachedFeed
    val owner = account.takeIf { ownOnly }
    while (paging.hasMore) {
        val page = cache.readMomentPage(paging.next, owner)
        if (!activeAccount(account)) return@withLock false
        val current = _moments.value
        val known = momentIndex.value
        val newRows = page.rows.filter { known[it.id] == null && it.id !in deletedMomentIds && it.userUid !in hiddenFriendUids }
        val delta = withContext(Dispatchers.Default) {
            mergeMomentDelta(current, newRows, emptySet(), emptySet(), emptySet())
        }
        if (!activeAccount(account)) return@withLock false
        paging.advance(page)
        publishHistoryAvailability()
        if (delta.moments !== current) {
            publishMomentDelta(account, delta)
            return@withLock true
        }
    }
    false
}

// Independent cursor: calendar queries own posts only and never advance
// the friends-feed pagination cursor.
internal fun LocketXViewModel.loadOwnHistory(verifyRecent: Boolean = false, countOnly: Boolean = false) {
    if (!_isLoggedIn.value || _ownHistoryLoading.value ||
        (if (verifyRecent || countOnly) !serverOwnHasMore else !_ownHistoryHasMore.value)) return
    _ownHistoryLoading.value = true
    _ownHistoryError.value = null
    val account = sessionManager.currentUser.uid
    ownHistoryJob = scope.launch {
        try {
            cacheReady.await()
            if (!activeAccount(account)) return@launch
            cacheClearJob?.join()
            if (!verifyRecent && !countOnly && loadCachedHistory(account, ownOnly = true)) return@launch
            if (!activeAccount(account) || !serverOwnHasMore) return@launch
            historyReads.track { outdated ->
                val page = apiClient.fetchHistoryPage(ownHistoryCursor, ownOnly = true).getOrThrow()
                if (!_isLoggedIn.value || account != sessionManager.currentUser.uid) return@track
                val own = page.moments.filter { it.userUid == account }.map {
                    it.copy(userName = _currentUser.value.displayName.ifBlank { "Bạn" },
                        userAvatarUrl = _currentUser.value.profilePictureUrl)
                }
                if (countOnly) {
                    storeOwnCountPage(account, own, outdated)
                } else {
                    mergeMoments(account, own, outdated = outdated)
                }
                if (!activeAccount(account)) return@track
                val next = page.nextPageToken
                if (next == null && page.partial) error("Phản hồi lịch sử chưa đầy đủ")
                if (next != null && next == ownHistoryCursor) error("Máy chủ trả lại cùng con trỏ")
                ownHistoryCursor = next
                _ownHistoryCoveredThrough.value = next?.let { java.time.Instant.parse(it.date).epochSecond }
                serverOwnHasMore = next != null
                publishHistoryAvailability()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            _ownHistoryError.value = e.localizedMessage ?: "Không tải được kỷ niệm"
        } finally {
            _ownHistoryLoading.value = false
        }
    }
}

internal suspend fun LocketXViewModel.storeOwnCountPage(account: String, rows: List<Moment>, outdated: Set<String>) {
    momentWriteLock.withLock {
        if (!activeAccount(account)) return
        val candidates = rows.filter { it.userUid == account && it.id !in outdated && it.id !in deletedMomentIds }
            .distinctBy { it.id }
        val existing = cache.momentsByIds(candidates.map { it.id })
        if (!activeAccount(account)) return
        // Never replace a cached or live record with a potentially older REST snapshot.
        val missing = candidates.filter { it.id !in existing && it.id !in outdated && it.id !in deletedMomentIds }
        withContext(kotlinx.coroutines.NonCancellable) {
            cache.applyMomentChanges(account, missing, emptySet(), null, false)
            if (activeAccount(account)) {
                ownHistoryHasCountOnlyPages = true
                cachedOwn.onInsert(missing)
                publishHistoryAvailability()
            }
        }
    }
}

internal fun LocketXViewModel.loadOlderMoments() = loadOlderMoments(48)

/** Fetch up to three 24-row server pages, counting newly visible IDs rather
 * than raw rows. Cache hits still take priority over additional network reads.
 * With a friend selected, pages come from that friend's filtered history
 * with its own cursor; the shared feed cursor is left untouched. */
internal fun LocketXViewModel.loadOlderMoments(minResults: Int) {
    val selection = _selectedFriend.value?.uid
    val friendState = selection?.let { friendHistory.getOrPut(it) { FriendHistory() } }
    if (!_isLoggedIn.value || _historyLoading.value) return
    if (friendState != null && !friendState.hasMore) return
    if (friendState == null && !_historyHasMore.value) return
    // A manual retry after a stall gets a fresh duplicate-window budget;
    // paging still resumes from the saved per-friend cursor.
    if (_historyProblem.value is HistoryPagingProblem.Stalled) friendState?.duplicateWindows = 0
    _historyLoading.value = true
    _historyProblem.value = null
    val account = sessionManager.currentUser.uid
    val generation = sessionManager.avatarGeneration
    fun active() = activeAccount(account) && sessionManager.avatarGeneration == generation
    historyJob = scope.launch {
        try {
            cacheReady.await()
            if (!active()) return@launch
            cacheClearJob?.join()
            if (!active() || loadCachedHistory(account, ownOnly = false) || !active()) return@launch
            if (friendState == null && !serverFeedHasMore) return@launch
            var added = 0
            var requests = 0
            val seenCursors = HashSet<HistoryCursor?>()
            while (active() && (friendState?.hasMore ?: serverFeedHasMore) && _historyProblem.value == null &&
                _selectedFriend.value?.uid == selection && requests < 3 && added < minResults.coerceIn(1, 48)) {
                currentCoroutineContext().ensureActive()
                // Null starts a new friend query at its newest row.
                val cursor = if (friendState != null) friendState.cursor else historyCursor
                if (!seenCursors.add(cursor)) {
                    _historyProblem.value = HistoryPagingProblem.Stalled("Phân trang lịch sử bị lặp; hãy thử lại")
                    break
                }
                requests++
                val count = historyReads.track { outdated ->
                    val page = apiClient.fetchHistoryPage(cursor, friendUid = selection).getOrThrow()
                    if (!active()) return@track 0
                    val friends = _friends.value.associateBy { it.uid }
                    val incoming = page.moments.map { m ->
                        val friend = friends[m.userUid]
                        when {
                            m.userUid == account -> m.copy(userName = _currentUser.value.displayName.ifBlank { "Bạn" },
                                userAvatarUrl = _currentUser.value.profilePictureUrl)
                            friend != null -> m.copy(userName = friend.displayName.ifBlank { m.userName }, userAvatarUrl = friend.avatarUrl.ifBlank { m.userAvatarUrl })
                            else -> m
                        }
                    }
                    val resolved = knownMomentNames(incoming)
                    if (!active()) return@track 0
                    val index = momentIndex.value
                    val candidates = resolved.asSequence()
                        .filter { it.id !in outdated && index[it.id] == null }.map { it.id }.toSet()
                    mergeMoments(account, resolved, outdated = outdated)
                    if (!active()) return@track 0
                    enrichMomentNames(account, resolved)
                    val next = page.nextPageToken
                    if (next == null && page.partial) {
                        _historyProblem.value = HistoryPagingProblem.Failure("Phản hồi lịch sử chưa đầy đủ")
                    } else if (next != null && next in seenCursors) {
                        _historyProblem.value = HistoryPagingProblem.Stalled("Máy chủ trả lại con trỏ lịch sử đã đọc")
                    } else {
                        if (friendState != null && selection != null) {
                            if (active()) {
                                friendState.cursor = next
                                friendState.hasMore = next != null
                                if (next == null) _friendHistoryExhausted.value += selection
                            }
                        } else {
                            historyCursor = next
                            serverFeedHasMore = next != null
                            publishHistoryAvailability()
                            cache.recordPaging(account, "history", exhausted = next == null)
                        }
                        if (active()) cache.touchProfiles(account, resolved.map { it.userUid })
                    }
                    val updated = momentIndex.value
                    candidates.count { id ->
                        val moment = updated[id]
                        id !in outdated && moment != null && moment.thumbnailUrl.isNotBlank() &&
                            (selection == null || moment.userUid == selection)
                    }
                }
                added += count
            }
            if (added > 0) friendState?.duplicateWindows = 0
            // A sparse or duplicate-only window must not trigger an
            // unbounded chain of automatic requests from a near-end grid.
            if (active() && requests == 3 && added == 0 &&
                _historyProblem.value == null && _selectedFriend.value?.uid == selection) {
                if (friendState == null) {
                    if (serverFeedHasMore) {
                        _historyProblem.value = HistoryPagingProblem.Stalled("Chưa tìm thấy thêm ảnh phù hợp; hãy thử lại")
                    }
                } else if (friendState.hasMore && ++friendState.duplicateWindows >= 20) {
                    // 20 duplicate-only windows are 1,440 filtered rows
                    // already known; stop the automatic chain here and let
                    // a manual retry continue from the saved cursor.
                    _historyProblem.value = HistoryPagingProblem.Stalled("Chưa tìm thấy thêm ảnh phù hợp; hãy thử lại")
                }
                // Otherwise the problem stays clear on purpose: the
                // near-end grid retriggers loadOlderMoments when loading
                // flips off, so filtered paging walks past already-known
                // rows by itself instead of dead-ending on a banner.
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (active()) _historyProblem.value = HistoryPagingProblem.Failure(e.localizedMessage ?: "Không tải được ảnh cũ")
        } finally {
            if (active()) _historyLoading.value = false
        }
    }
}

internal suspend fun LocketXViewModel.applyFeed(
    account: String,
    records: List<Moment>,
    tombstones: Set<String> = emptySet(),
    outdated: Set<String> = emptySet(),
    live: Boolean = false
) {
    if (!activeAccount(account) || (records.isEmpty() && tombstones.isEmpty())) return
    val resolved = if (records.isEmpty()) emptyList() else knownMomentNames(records)
    mergeMoments(account, resolved, tombstones, outdated, live)
    if (!activeAccount(account)) return
    enrichMomentNames(account, resolved)
}

internal suspend fun LocketXViewModel.refreshFeedNow(account: String, force: Boolean = false) = feedSyncLock.withLock {
    if (!activeAccount(account)) return@withLock
    if (!force && lastFeedRefreshAt > 0 && now() - lastFeedRefreshAt < 10_000L) return@withLock
    _feedLoading.value = true
    _feedError.value = null
    try {
        // Read the same history collection as Listen, not the widget endpoint.
        historyReads.track { outdated ->
            val page = apiClient.fetchHistoryPage().getOrThrow()
            if (activeAccount(account)) {
                applyFeed(account, page.moments, outdated = outdated)
                if (!activeAccount(account)) return@track
                lastFeedRefreshAt = now()
                // Initialize pagination once from the same query; don't fetch page 1 twice.
                if (historyCursor == null && serverFeedHasMore && historyJob?.isActive != true &&
                    (page.nextPageToken != null || !page.partial)) {
                    historyCursor = page.nextPageToken
                    serverFeedHasMore = page.nextPageToken != null
                    publishHistoryAvailability()
                    _historyProblem.value = null
                }
                val app = LocketXApplication.instance
                val before = app.momentBadgeStore.counts.value
                app.momentBadgeStore.scan(apiClient, account, firstPage = page, unchanged = true)
                if (app.momentBadgeStore.counts.value != before) LocketXWidgetUpdater.updateAll(app)
            }
        }
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { if (activeAccount(account)) _feedError.value = e.message ?: "Không tải được khoảnh khắc" }
    finally { if (activeAccount(account)) _feedLoading.value = false }
}

/** Hydrate the tapped widget's trusted local snapshot before opening the pager.
 * The widget refresh already fetched this row, so no duplicate network call
 * is needed on the normal path. Deleted/hidden rows remain excluded.
 */
internal suspend fun LocketXViewModel.prepareWidgetOpen(owner: String, targetId: String?, snapshot: Moment?): String? {
    cacheReady.await()
    cacheClearJob?.join()
    if (!activeAccount(owner)) return null
    if (targetId.isNullOrBlank()) {
        refreshFeedNow(owner, force = true)
        return _moments.value.firstOrNull()?.id
    }
    if (targetId in deletedMomentIds) return null
    if (_moments.value.none { it.id == targetId }) {
        val candidate = snapshot?.takeIf { it.id == targetId && it.userUid !in hiddenFriendUids }
            ?: cache.momentsByIds(listOf(targetId))[targetId]
        if (candidate != null && activeAccount(owner)) {
            mergeMoments(owner, listOf(candidate), live = true, fromWidgetCache = true)
        }
    }
    if (_moments.value.none { it.id == targetId }) refreshFeedNow(owner, force = true)
    return targetId.takeIf { activeAccount(owner) && _moments.value.any { row -> row.id == it } }
}

internal fun LocketXViewModel.refreshFeed() {
    val account = sessionManager.currentUser.uid
    if (account.isNotBlank() && activeAccount(account) && feedRefreshJob?.isActive != true) {
        feedRefreshJob = scope.launch { refreshFeedNow(account, force = true) }
    }
}

internal fun LocketXViewModel.startFeedListener() {
    val account = sessionManager.currentUser.uid
    if (!foreground || !cacheHydrated || !activeAccount(account) || account.isBlank() || feedListenJob?.isActive == true) return
    feedListenJob = scope.launch {
        var retry = 1_000L
        while (foreground && activeAccount(account)) {
            awaitRealtimeNetwork()
            try {
                if (realtimeUnavailable) throw com.locket.app.core.network.ListenFailure("transport_disabled_after_linkage_error")
                apiClient.listenFeed(account).collect { delta ->
                    if (!activeAccount(account)) return@collect
                    applyFeed(account, delta.upserts, delta.deletedIds, live = true)
                    if (delta.ready) {
                        retry = 1_000L
                        _feedRealtime.value = true
                        _feedError.value = null
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: LinkageError) { listenerLinkageFailure(e); retry = 120_000L }
            catch (e: Exception) {
                if (com.locket.app.core.network.slowListenRetry(e)) retry = 120_000L
                android.util.Log.w("LocketXListen", "Feed Listen disconnected: " + com.locket.app.core.network.listenDiagnostic(e))
            } finally { _feedRealtime.value = false }
            if (foreground && activeAccount(account)) {
                if (hasRealtimeNetwork()) refreshFeedNow(account)
                kotlinx.coroutines.delay(retry + kotlin.random.Random.nextLong(0L, retry / 4 + 1))
                retry = (retry * 2).coerceAtMost(if (retry >= 120_000L) 120_000L else 30_000L)
            }
        }
    }
}

internal suspend fun LocketXViewModel.loadMonthlyRewind(account: String, month: java.time.YearMonth,
    zone: java.time.ZoneId, refresh: Boolean = false): List<Moment> = rewindLock.withLock {
    cacheReady.await()
    cacheClearJob?.join()
    check(activeAccount(account)) { "Phiên đăng nhập đã thay đổi" }
    val range = rewindMonthRange(month, zone)
    val eventKey = "${month}:${zone.id}"
    fun allowed(row: Moment): Boolean = row.id !in deletedMomentIds && row.userUid !in hiddenFriendUids
    val cached = momentWriteLock.withLock {
        check(activeAccount(account)) { "Phiên đăng nhập đã thay đổi" }
        cache.readRewind(account, eventKey).filter(::allowed)
    }
    if (!refresh && cached.isNotEmpty()) return@withLock cached
    // The server samples the feed; Room supplements it with real cached moments.
    // No server-side Rewind event is written, and no sample pollutes the history count.
    val sampled = apiClient.getSampledMoments(account, range.first, range.second, REWIND_MAX_MOMENTS).getOrThrow()
    momentWriteLock.withLock {
        check(activeAccount(account)) { "Phiên đăng nhập đã thay đổi" }
        val candidates = cache.rewindCandidates(account, range.first / 1000, range.second / 1000, REWIND_MAX_MOMENTS)
        val selected = finalizeRewindPicks((candidates + sampled).filter(::allowed),
            account, range.first, range.second)
        check(activeAccount(account)) { "Phiên đăng nhập đã thay đổi" }
        cache.saveRewind(account, eventKey, selected)
        selected
    }
}

internal fun LocketXViewModel.observeOwnMomentCount(account: String): Flow<Int?> = flow {
    cacheReady.await()
    cacheClearJob?.join()
    if (account.isBlank() || !activeAccount(account)) emit(null)
    else emitAll(cache.observeOwnMomentCount(account))
}.catch { error ->
    if (error is CancellationException) throw error
    emit(null)
}

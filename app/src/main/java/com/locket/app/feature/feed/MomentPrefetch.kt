package com.locket.app.feature.feed

import coil3.imageLoader
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import com.locket.app.app.LocketXApplication
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.activeAccount
import com.locket.app.core.media.AvatarImages
import com.locket.app.feature.moment.MomentVideoCache
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment
import com.locket.app.core.network.listenOwnMomentReactions
import com.locket.app.core.network.resolveUserNames
import com.locket.app.core.storage.AvatarProfiles
import com.locket.app.designsystem.ambient.prefetchAmbientPalettes
import com.locket.app.core.media.PhotoRequestPurpose
import com.locket.app.core.media.diskPhotoRequest
import com.locket.app.core.media.photoRequest
import com.locket.app.feature.moment.loadMomentViews
import com.locket.app.integration.widget.LocketXWidgetUpdater
import com.locket.app.integration.widget.WidgetRefreshJob

/** One-shot snapshots for the adjacent history cards. No persistent listeners or receipts. */
internal suspend fun LocketXViewModel.prefetchHistoryActivity(moments: List<Moment>, avatarSizePx: Int) = withForegroundPrefetch {
    val owner = sessionManager.currentUser.uid
    val generation = sessionManager.avatarGeneration
    fun valid() = foreground && activeAccount(owner) && generation == sessionManager.avatarGeneration
    for (moment in moments.distinctBy { it.id }.take(2)) {
        if (!valid()) return@withForegroundPrefetch
        if (moment.userUid != owner || moment.isLocal || moment.id.isBlank()) continue
        // Only one neighbour at a time; reuse the visible viewer request's in-flight guard.
        kotlinx.coroutines.coroutineScope {
            if (_momentViewers.value[moment.id] == null) launch {
                withTimeoutOrNull(8_000L) { loadMomentViews(moment, prefetch = true) }
            }
            if (_momentReactionSnapshots.value[moment.id] == null) launch {
                try {
                    val items = withTimeoutOrNull(6_000L) {
                        apiClient.listenOwnMomentReactions(owner, moment).first()
                    }
                    if (items != null && valid()) {
                        // A live subscription may have won the race; never overwrite it.
                        _momentReactionSnapshots.update { cached ->
                            if (cached.containsKey(moment.id)) cached else boundedActivity(cached, moment.id, items)
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Visible card owns retry and error UI. */ }
                catch (_: LinkageError) { /* Visible card owns retry and error UI. */ }
            }
        }
        if (!valid()) return@withForegroundPrefetch
        val viewers = _momentViewers.value[moment.id].orEmpty()
        val profiles = (viewers + _friends.value).associateBy { it.uid }
        val people = (_momentReactionSnapshots.value[moment.id].orEmpty().map { it.uid } +
            viewers.map { it.uid }).distinct().take(3).mapNotNull { profiles[it] }
        prefetchVisibleAvatars(people, avatarSizePx)
    }
}

// The screen owns the moving window. STOP, logout and deletion also cancel outstanding I/O.
internal suspend fun LocketXViewModel.withForegroundPrefetch(block: suspend CoroutineScope.() -> Unit) {
    if (!foreground) return
    try {
        kotlinx.coroutines.coroutineScope {
            val job = checkNotNull(coroutineContext[Job])
            foregroundPrefetchJobs.add(job)
            try { block() } finally { foregroundPrefetchJobs.remove(job) }
        }
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
    }
}

internal fun LocketXViewModel.cancelPrefetch() {
    foregroundPrefetchJobs.toList().forEach { it.cancel() }
}

internal suspend fun LocketXViewModel.preload(request: coil3.request.ImageRequest, owner: String, url: String, generation: Long) {
    val app = LocketXApplication.instance
    val key = request.memoryCacheKey ?: return
    if (!prefetchInFlight.add(key)) return
    try {
        prefetchSlots.acquire()
        try {
            if (foreground && activeAccount(owner) && sessionManager.avatarGeneration == generation &&
                url !in deletedMediaUrls && app.imageLoader.memoryCache?.get(coil3.memory.MemoryCache.Key(key, request.memoryCacheKeyExtras)) == null) {
                app.imageLoader.execute(request)
            }
        } finally {
            prefetchSlots.release()
        }
    } finally {
        prefetchInFlight.remove(key)
    }
}

internal suspend fun LocketXViewModel.preloadDisk(url: String, owner: String, generation: Long) {
    val app = LocketXApplication.instance
    val key = "disk:$url"
    if (!prefetchInFlight.add(key)) return
    try {
        prefetchSlots.acquire()
        try {
            if (!foreground || !activeAccount(owner) || sessionManager.avatarGeneration != generation || url in deletedMediaUrls) return
            val cached = withContext(Dispatchers.IO) {
                app.imageLoader.diskCache?.openSnapshot(url)?.use { true } ?: false
            }
            if (!cached && foreground && activeAccount(owner) && sessionManager.avatarGeneration == generation && url !in deletedMediaUrls) {
                app.imageLoader.execute(diskPhotoRequest(app, url))
            }
        } finally {
            prefetchSlots.release()
        }
    } finally {
        prefetchInFlight.remove(key)
    }
}

internal suspend fun LocketXViewModel.prefetchThumbnailWindow(urls: List<String>, sizePx: Int) =
    prefetchMomentWindow(MomentPrefetchWindow(emptyList(), null, urls.take(9)), sizePx)

internal suspend fun LocketXViewModel.prefetchDiskWindow(urls: List<String>) =
    prefetchMomentWindow(MomentPrefetchWindow(emptyList(), null, urls.take(10)), 1)

internal suspend fun LocketXViewModel.prefetchMomentWindow(window: MomentPrefetchWindow, sizePx: Int) = withForegroundPrefetch {
    val app = LocketXApplication.instance
    val owner = sessionManager.currentUser.uid
    val generation = sessionManager.avatarGeneration
    val decoded = window.photos.filter { it.isNotBlank() && it !in deletedMediaUrls }.distinct().take(2)
    // The nearest full-size requests run first; distant files never fill
    // the decoded memory cache. Keep the existing shared concurrency bound.
    kotlinx.coroutines.coroutineScope {
        decoded.forEach { url ->
            launch {
                if (foreground && activeAccount(owner) && url !in deletedMediaUrls) {
                    preload(photoRequest(app, url, sizePx, PhotoRequestPurpose.Ui).build(), owner, url, generation)
                }
            }
        }
    }
    if (foreground && activeAccount(owner) && sessionManager.avatarGeneration == generation) {
        com.locket.app.designsystem.ambient.prefetchAmbientPalettes(app, decoded.filterNot { it in deletedMediaUrls })
    }
    val queue = window.diskPhotos.asSequence().filter { it.isNotBlank() && it !in decoded }
        .distinct().take(10).iterator()
    kotlinx.coroutines.coroutineScope {
        repeat(2) {
            launch {
                while (foreground && activeAccount(owner) && queue.hasNext()) {
                    preloadDisk(queue.next(), owner, generation)
                }
            }
        }
    }
    val video = window.video ?: return@withForegroundPrefetch
    kotlinx.coroutines.delay(350L)
    prefetchSlots.acquire()
    try {
        if (foreground && activeAccount(owner) && sessionManager.avatarGeneration == generation && video !in deletedMediaUrls) MomentVideoCache.prefetch(app, video)
    } finally {
        prefetchSlots.release()
    }
}

internal suspend fun LocketXViewModel.preloadAvatar(
    account: com.locket.app.core.storage.AvatarProfiles.Account,
    friend: Friend,
    sizePx: Int
) {
    val app = LocketXApplication.instance
    val profiles = app.avatarProfiles
    val source = profiles.source(account, friend.uid, friend.avatarUrl)
    if (source.url.isBlank()) return
    if (AvatarImages.sameAvatarAsset(AvatarImages.retainedUrl(account, friend.uid, sizePx), source.url)) return
    val request = AvatarImages.request(app, account, friend.uid, source, sizePx)
    val key = request.memoryCacheKey ?: return
    if (!prefetchInFlight.add(key)) return
    try {
        avatarPrefetchSlots.acquire()
        try {
            if (foreground && profiles.isActive(account)) {
                AvatarImages.retain(account, friend.uid, source, sizePx, app.imageLoader.execute(request))
            }
        } finally {
            avatarPrefetchSlots.release()
        }
    } finally {
        prefetchInFlight.remove(key)
    }
}

internal suspend fun LocketXViewModel.prefetchVisibleAvatars(friends: List<Friend>, sizePx: Int) = withForegroundPrefetch {
    val profiles = LocketXApplication.instance.avatarProfiles
    val account = profiles.account() ?: return@withForegroundPrefetch
    for (friend in friends.take(4)) {
        if (!foreground || !profiles.isActive(account)) return@withForegroundPrefetch
        if (friend.uid == account.uid) continue
        preloadAvatar(account, friend, sizePx)
    }
}

/** Warm only active senders and recent peers. Visible rows have their own requests. */
internal fun LocketXViewModel.prefetchRecentAvatars(friends: List<Friend>) {
    if (!foreground || friends.isEmpty()) return
    recentAvatarJob?.cancel()
    recentAvatarJob = scope.launch {
        withForegroundPrefetch {
            kotlinx.coroutines.delay(450)
            val app = LocketXApplication.instance
            val account = app.avatarProfiles.account() ?: return@withForegroundPrefetch
            val sizePx = AvatarImages.bucketPx(64f, app.resources.displayMetrics.density)
            val ids = (_moments.value.take(4).map { it.userUid } +
                _conversations.value.take(4).map { it.friend.uid }).distinct().take(6)
            // Sequential background requests leave permits free for visible rows.
            for (id in ids) {
                if (!foreground || !app.avatarProfiles.isActive(account)) break
                if (id == account.uid) continue
                val friend = friends.firstOrNull { it.uid == id } ?: continue
                preloadAvatar(account, friend, sizePx)
            }
        }
    }
}

internal suspend fun LocketXViewModel.knownMomentNames(incoming: List<Moment>): List<Moment> {
    val friends = _friends.value
    val own = _currentUser.value
    val profiles = LocketXApplication.instance.avatarProfiles
    val avatarAccount = profiles.account()
    return withContext(Dispatchers.Default) {
        val byOwner = if (incoming.size > 1) friends.associateBy { it.uid } else null
        val byId = momentIndex.value
        incoming.map { m ->
            val friend = if (byOwner == null) friends.firstOrNull { it.uid == m.userUid } else byOwner[m.userUid]
            val prior = byId[m.id]
            val name = when {
                m.userUid == own.uid -> own.displayName
                friend != null && friend.displayName != friend.uid -> friend.displayName
                else -> m.userName.takeUnless { it == m.userUid }.orEmpty()
            }.ifBlank { prior?.userName.orEmpty() }.ifBlank { m.userUid }
            val fallback = friend?.avatarUrl.orEmpty().ifBlank { m.userAvatarUrl }
                .ifBlank { prior?.userAvatarUrl.orEmpty() }
            val avatar = when {
                m.userUid == own.uid -> own.profilePictureUrl
                avatarAccount != null -> profiles.source(avatarAccount, m.userUid, fallback).url
                else -> fallback
            }
            if (m.userName == name && m.userAvatarUrl == avatar) m else m.copy(userName = name, userAvatarUrl = avatar).decodedFrom(m)
        }
    }
}

internal fun LocketXViewModel.enrichMomentNames(account: String, records: List<Moment>) {
    val missing = records.filter { it.userName.isBlank() || it.userName == it.userUid }.map { it.userUid }.distinct()
    if (missing.isEmpty()) return
    scope.launch {
        val profiles = LocketXApplication.instance.avatarProfiles
        val avatarAccount = profiles.account()?.takeIf { it.uid == account } ?: return@launch
        val names = apiClient.resolveUserNames(missing)
        if (!activeAccount(account) || !profiles.isActive(avatarAccount) || names.isEmpty()) return@launch
        momentWriteLock.withLock {
            if (!activeAccount(account)) return@withLock
            val updated = _moments.value.map { m ->
                val name = names[m.userUid]
                if (name != null && (m.userName.isBlank() || m.userName == m.userUid)) {
                    val avatar = profiles.source(avatarAccount, m.userUid, name.second.ifBlank { m.userAvatarUrl }).url
                    m.copy(userName = name.first, userAvatarUrl = avatar).decodedFrom(m)
                } else m
            }
            if (updated != _moments.value) {
                persistMoments(account, updated)
            }
        }
    }
}

internal suspend fun LocketXViewModel.persistMoments(account: String, updated: List<Moment>, tombstones: Set<String> = emptySet()) {
    val before = _moments.value
    val changed = updated != before
    val widgetChanged = before.firstOrNull() != updated.firstOrNull() || !sessionManager.hasWidgetMoment(account)
    if (!changed && tombstones.isEmpty() && !widgetChanged) return
    cache.saveMomentChanges(account, before, updated, tombstones)
    if (!activeAccount(account)) return
    if (changed) {
        val previous = momentIndex.value
        val updates = updated.filter { previous[it.id] != it }
        val kept = updated.mapTo(HashSet()) { it.id }
        publishMomentDelta(account, MomentDelta(updated, updates, before.mapNotNullTo(HashSet()) { it.id.takeUnless(kept::contains) }))
    }
    if (widgetChanged || changed || tombstones.isNotEmpty()) LocketXWidgetUpdater.updateAll(LocketXApplication.instance)
}

internal suspend fun LocketXViewModel.mergeMoments(
    account: String,
    incoming: List<Moment>,
    tombstones: Set<String> = emptySet(),
    outdated: Set<String> = emptySet(),
    live: Boolean = false,
    fromWidgetCache: Boolean = false
) {
    cacheReady.await()
    cacheClearJob?.join()
    momentWriteLock.withLock {
        if (!activeAccount(account)) return
        // Firestore DOCUMENT_DELETE (not a bounded-query removal).
        tombstones.forEach { rememberDeletedMoment(account, it) }
        if (tombstones.isNotEmpty()) _cachedChatAttachments.update { it - tombstones }
        if (live) historyReads.invalidate(incoming, tombstones)
        val accepted = if (outdated.isEmpty()) incoming else incoming.filter { it.id !in outdated }
        if (!fromWidgetCache) LocketXApplication.instance.momentBadgeStore.record(account, accepted.filterNot { it.groupConversationOnly }, deletedMomentIds)
        val current = _moments.value
        val deleted = deletedMomentIds.toSet()
        val hidden = hiddenFriendUids.toSet()
        val index = momentIndex.value
        val cold = accepted.mapNotNullTo(HashSet()) { if (index[it.id] == null && it.id !in deleted) it.id else null }
        val persisted = if (cold.isEmpty()) emptyMap() else cache.momentsByIds(cold)
        if (!activeAccount(account)) return
        val delta = withContext(Dispatchers.Default) {
            mergeMomentDelta(current, accepted, tombstones, deleted, hidden, persisted)
        }
        if (!activeAccount(account)) return
        val changed = delta.moments !== current
        val widgetChanged = current.firstOrNull() != delta.moments.firstOrNull() ||
            !sessionManager.hasWidgetMoment(account)
        if (!changed && delta.deleted.isEmpty() && !widgetChanged) return
        withContext(kotlinx.coroutines.NonCancellable) {
            cache.applyMomentChanges(account, delta.upserts.filter { it != persisted[it.id] }, delta.deleted, delta.moments.firstOrNull(), widgetChanged)
            if (activeAccount(account)) {
                if (changed) publishMomentDelta(account, delta)
                if (changed || widgetChanged || tombstones.isNotEmpty()) LocketXWidgetUpdater.updateAll(LocketXApplication.instance)
                if (tombstones.isNotEmpty() && LocketXWidgetUpdater.hasDisplayedDeletion(LocketXApplication.instance, account, tombstones)) {
                    com.locket.app.integration.widget.WidgetRefreshJob.schedule(LocketXApplication.instance, immediate = true, automatic = true)
                }
            }
        }
    }
}

internal suspend fun LocketXViewModel.removeMomentsFromCache(
    account: String,
    tombstones: Set<String> = emptySet(),
    hiddenOwner: String? = null,
    predicate: (Moment) -> Boolean
) {
    cacheReady.await()
    cacheClearJob?.join()
    momentWriteLock.withLock {
        if (activeAccount(account)) {
            if (hiddenOwner != null) {
                _cachedChatAttachments.update { rows -> rows.filterValues { it.userUid != hiddenOwner } }
                cache.deleteMomentsByOwner(account, hiddenOwner)
            }
            if (tombstones.isNotEmpty()) _cachedChatAttachments.update { it - tombstones }
            val updated = withContext(Dispatchers.Default) { _moments.value.filterNot(predicate) }
            if (activeAccount(account)) persistMoments(account, updated, tombstones)
        }
    }
}

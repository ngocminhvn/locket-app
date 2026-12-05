package com.locket.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.RemoteViews
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.locket.app.MainActivity
import com.locket.app.R
import com.locket.app.model.Moment
import com.locket.app.storage.AvatarImages
import com.locket.app.storage.AvatarProfiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/**
 * Renders the persisted latest moment and supports the legacy cache on upgrade.
 * Anh thumbnail tai that bang Coil ra Bitmap; that bai thi giu khung hinh, khong dung anh gia.
 */
object LocketWidgetUpdater {

    private val renderLock = kotlinx.coroutines.sync.Mutex()
    internal const val EXTRA_WIDGET_ID = "locket_widget_id"
    internal const val EXTRA_WIDGET_MOMENT = "locket_widget_moment_id"
    internal const val EXTRA_WIDGET_OWNER = "locket_widget_owner"
    private const val CHECKED_AT = "widget_checked_at_ms"
    private val gson = com.google.gson.Gson()
    private const val RECONCILE_MS = 24 * 60 * 60 * 1000L
    private const val OVERLAP_MS = 60 * 60 * 1000L
    private const val MAX_TRACKED = 2_000
    private const val BADGE_RECHECK_MS = 30 * 60 * 1000L

    // Read only locally persisted widget data, not a caller-supplied Moment.
    internal fun displayedMoment(context: Context, owner: String, widgetId: Int, expectedId: String?): Moment? {
        val session = (context.applicationContext as com.locket.app.LocketApplication).sessionManager
        if (!session.isLoggedIn || owner.isBlank() || session.currentUser.uid != owner ||
            widgetId == AppWidgetManager.INVALID_APPWIDGET_ID || expectedId.isNullOrBlank()) return null
        return session.readAux(owner, "widget_displayed_moment:$widgetId")?.let { raw ->
            runCatching { gson.fromJson(raw, Moment::class.java) }.getOrNull()
        }?.takeIf { it.id == expectedId && it.thumbnailUrl.isNotBlank() && it.id !in deletedIds(session, owner) }
    }

    private data class CountState(val checkedAt: Long, val fullAt: Long, val scannedAt: Long, val posts: Map<String, Long>)
    // An authoritative snapshot can move backwards after a deletion. Its
    // watermark prevents a stale Room/preferences row from winning again.
    private data class ServerSnapshot(val latest: Moment?, val rejectThrough: Long,
        val provisionalExcluded: List<String>? = null)
    private data class FetchResult(val moment: Moment?, val authoritative: Boolean, val unchanged: Boolean,
        val historyOnly: Boolean = false)
    private data class Suspect(val baselineId: String, val replacementId: String?)

    // Private persistent artwork, one file per widget. Filename binds the
    // owner and complete render signature; no cross-account or stale replay.
    private fun artworkDir(context: Context, id: Int) =
        java.io.File(context.noBackupFilesDir, "widget-render/$id")
    private fun artworkFile(context: Context, id: Int, owner: String, signature: String): java.io.File {
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest((owner + "\u0000" + signature).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return java.io.File(artworkDir(context, id), "$hash.png")
    }
    internal fun clearRenderedCache(context: Context, id: Int? = null) {
        val dir = if (id == null) java.io.File(context.noBackupFilesDir, "widget-render") else artworkDir(context, id)
        runCatching { dir.deleteRecursively() }
    }
    private fun readArtwork(file: java.io.File): Bitmap? = runCatching {
        if (!file.isFile || file.length() > 8L * 1024 * 1024) null
        else android.graphics.BitmapFactory.decodeFile(file.path)
    }.getOrNull()
    private fun saveArtwork(file: java.io.File, bitmap: Bitmap) {
        runCatching {
            file.parentFile?.mkdirs()
            val atomic = android.util.AtomicFile(file)
            val stream = atomic.startWrite()
            try {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                atomic.finishWrite(stream)
            } catch (e: Exception) {
                atomic.failWrite(stream)
                throw e
            }
            file.parentFile?.listFiles()?.filter { it != file }?.forEach { it.delete() }
        }
    }
    private fun deletedIds(session: com.locket.app.storage.SessionManager, owner: String): Set<String> =
        runCatching {
            session.readAux(owner, "confirmed-deleted-moments")?.let {
                gson.fromJson<Array<String>>(it, Array<String>::class.java).toSet()
            }.orEmpty()
        }.getOrDefault(emptySet())

    internal fun hasDisplayedDeletion(context: Context, owner: String, ids: Set<String>): Boolean {
        val session = (context.applicationContext as com.locket.app.LocketApplication).sessionManager
        val manager = AppWidgetManager.getInstance(context)
        return manager.getAppWidgetIds(ComponentName(context, LocketWidgetProvider::class.java)).any { id ->
            session.readAux(owner, "widget_displayed_moment:$id")?.let { raw ->
                runCatching { gson.fromJson(raw, Moment::class.java)?.id in ids }.getOrDefault(false)
            } == true
        }
    }

    /** Opening the app acknowledges the widget's new-post badge for this account. */
    fun markAppChecked(context: Context) {
        val session = (context.applicationContext as com.locket.app.LocketApplication).sessionManager
        val owner = session.currentUser.uid.takeIf { session.isLoggedIn }.orEmpty()
        if (owner.isBlank()) return
        session.writeAux(owner, CHECKED_AT, System.currentTimeMillis().toString())
        updateAll(context)
    }

    private suspend fun countNewMoments(
        api: com.locket.app.api.LocketApiClient,
        owner: String,
        selection: String,
        checkedAt: Long,
        prior: CountState?,
        firstPage: com.locket.app.api.LocketApiClient.HistoryPage?
    ): CountState {
        // Overlap the last scan to cover delayed arrivals and equal-second timestamps.
        // A daily full reconciliation also corrects older deleted/backdated posts.
        val now = System.currentTimeMillis()
        val old = prior?.takeIf {
            it.checkedAt == checkedAt && it.fullAt <= now && it.scannedAt <= now &&
                now - it.fullAt < RECONCILE_MS
        }
        val cutoff = if (old == null) checkedAt else maxOf(checkedAt, old.scannedAt - OVERLAP_MS)
        val seen = HashMap<String, Long>()
        old?.posts?.forEach { (id, time) -> if (time <= cutoff) seen[id] = time }
        val cursors = HashSet<com.locket.app.api.LocketApiClient.HistoryCursor>()
        var cursor: com.locket.app.api.LocketApiClient.HistoryCursor? = null
        do {
            val page = if (cursor == null && firstPage != null) firstPage else
                api.fetchHistoryPage(pageToken = cursor, friendUid = selection.takeIf { it.isNotBlank() }).getOrThrow()
            for (moment in page.moments) {
                val time = moment.timestampSeconds * 1000L
                if (time > cutoff && moment.userUid.isNotBlank() && moment.userUid != owner &&
                    (selection.isBlank() || moment.userUid == selection) && moment.id.isNotBlank()) {
                    seen[moment.id] = time
                }
            }
            if (page.moments.any { it.timestampSeconds * 1000L <= cutoff }) break
            cursor = page.nextPageToken
            if (cursor != null && !cursors.add(cursor)) error("Repeated widget history cursor")
        } while (cursor != null)
        return CountState(checkedAt, old?.fullAt ?: now, now, seen)
    }

    fun updateAll(context: Context, avatarNetwork: Boolean = false, forceRender: Boolean = false): kotlinx.coroutines.Job =
        CoroutineScope(Dispatchers.IO).launch {
            val localMiss = java.util.concurrent.atomic.AtomicBoolean(false)
            renderAll(context.applicationContext, false, avatarNetwork = avatarNetwork,
                forceRender = forceRender, localMiss = localMiss)
            // Boot/upgrade force-render with no artwork and no cached photo:
            // one event-driven network refresh instead of a stuck empty widget.
            if (forceRender && localMiss.get()) {
                WidgetRefreshJob.schedule(context.applicationContext, immediate = true, automatic = true)
            }
        }

    internal suspend fun refreshAll(context: Context, automatic: Boolean = false): Boolean =
        kotlinx.coroutines.withContext(Dispatchers.IO) { renderAll(context.applicationContext, true, automatic) }

    private suspend fun renderAll(
        context: Context, network: Boolean, automatic: Boolean = false, avatarNetwork: Boolean = network,
        forceRender: Boolean = false, localMiss: java.util.concurrent.atomic.AtomicBoolean? = null
    ): Boolean = renderLock.withLock {
        val app = context.applicationContext as com.locket.app.LocketApplication
        val session = app.sessionManager
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, LocketWidgetProvider::class.java))
        if (ids.isEmpty()) return@withLock true
        val account = app.avatarProfiles.account()
        val owner = account?.uid.orEmpty()
        fun active() = account != null && app.avatarProfiles.isActive(account) && !session.roomCacheClearPending
        val api = if (network && active()) com.locket.app.api.LocketApiClient(
            getToken = { session.idToken.takeIf { active() } },
            getUid = { owner.takeIf { active() } },
            getRefreshToken = { session.refreshToken.takeIf { active() } },
            isTokenStale = { session.isTokenStale },
            tokenRefreshLock = session.tokenRefreshLock,
            replaceTokens = session::replaceTokens
        ) else null
        val friends = if (active()) session.getFriends().associateBy { it.uid } else emptyMap()
        val fetched = mutableMapOf<String, Result<FetchResult>>()
        val decoded = mutableMapOf<Pair<String, Int>, Bitmap?>()
        val firstPages = mutableMapOf<String, com.locket.app.api.LocketApiClient.HistoryPage>()
        // On upgrade/first configuration, start a baseline instead of counting the entire history.
        if (active() && session.readAux(owner, CHECKED_AT) == null) {
            session.writeAux(owner, CHECKED_AT, System.currentTimeMillis().toString())
        }
        val checkedAt = session.readAux(owner, CHECKED_AT)?.toLongOrNull() ?: 0L
        val counts = mutableMapOf<String, Int>()
        var success = true
        fun stillCurrent(id: Int, selection: String): Boolean =
            app.avatarProfiles.account() == account &&
                (!active() || session.readAux(owner, CHECKED_AT) == checkedAt.toString()) &&
                session.readAux(owner, "widget_friend:$id").orEmpty() == selection &&
                id in manager.getAppWidgetIds(ComponentName(context, LocketWidgetProvider::class.java))
        for (id in ids) {
            val selection = session.readAux(owner, "widget_friend:$id").orEmpty()
            val friend = friends[selection]
            val cachedMoment = when {
                !active() -> null
                selection.isEmpty() -> session.getWidgetMoment(owner)
                friend != null -> app.cache.latestMomentByFriend(selection)
                else -> null
            }
            val manualKey = "widget_manual_moment:$id"
            val manualMoment = if (active() && (selection.isEmpty() || friend != null) &&
                session.readAux(owner, "widget_manual_selection:$id") == selection) {
                session.readAux(owner, manualKey)?.let { raw ->
                    runCatching { gson.fromJson(raw, Moment::class.java) }.getOrNull()
                }
            } else null
            val deleted = if (active()) deletedIds(session, owner) else emptySet()
            fun allowed(moment: Moment?) = moment?.takeUnless { it.id in deleted }
            val snapshotKey = "widget_server_latest:$selection"
            val snapshot = if (active()) session.readAux(owner, snapshotKey)?.let {
                runCatching { gson.fromJson(it, ServerSnapshot::class.java) }.getOrNull()
            } else null
            val provisionalExcluded = snapshot?.provisionalExcluded.orEmpty()
            val local = listOfNotNull(allowed(cachedMoment), allowed(manualMoment))
                .filterNot { it.id in provisionalExcluded }.maxByOrNull { it.timestampSeconds }
            val priorDisplayed = if (active()) session.readAux(owner, "widget_displayed_moment:$id")?.let {
                runCatching { gson.fromJson(it, Moment::class.java) }.getOrNull()
            } else null
            val eligibleSelection = active() && (selection.isEmpty() || friend != null)
            // Keep the last authoritative snapshot's watermark from older
            // builds, but do not infer deletion from an incremental feed reply.
            val baseline = if (!eligibleSelection) null
                else if (snapshot == null) local
                else if (snapshot.latest?.id in deleted) local
                else if (local != null && local.timestampSeconds > snapshot.rejectThrough) local
                else allowed(snapshot.latest)
            var verifiedReplacement = false
            var unchangedFeed = false
            val latest = if (api != null && eligibleSelection) {
                val result = fetched[selection] ?: (if (selection.isEmpty()) {
                    // canonical_uid remains the incremental sync token.
                    api.fetchMomentsFeed(baseline?.id).mapCatching { page ->
                        val candidate = page.moments.filter { it.id !in deleted }.maxByOrNull { it.timestampSeconds }
                        val suspectKey = "widget_suspect_latest:$selection"
                        if (page.notModified && candidate == null && baseline != null && baseline.id !in deleted) {
                            // Live: 304 confirms the latest canonical UID remains current.
                            session.writeAux(owner, suspectKey, null)
                            FetchResult(baseline, false, true)
                        } else if (candidate != null && (baseline == null || candidate.id == baseline.id ||
                                candidate.timestampSeconds >= baseline.timestampSeconds)) {
                            session.writeAux(owner, suspectKey, null)
                            FetchResult(candidate, true, candidate.id == baseline?.id)
                        } else if (baseline == null && candidate == null && priorDisplayed == null) {
                            FetchResult(null, false, true)
                        } else {
                            // A 200 empty/older reply still needs History corroboration.
                            // Verify only on this event, never on a timer.
                            val check = api.fetchHistoryPage(limit = 1)
                            val history = check.getOrNull()
                            if (history == null) {
                                FetchResult(baseline, false, true)
                            } else {
                                val replacement = history.moments.firstOrNull()?.takeUnless { it.id in deleted }
                                // An invalid/filtered document is not an empty history.
                                if (replacement == null && history.nextPageToken != null) {
                                    FetchResult(baseline, false, true)
                                } else if (replacement?.id == baseline?.id && baseline != null) {
                                    session.writeAux(owner, suspectKey, null)
                                    FetchResult(baseline, false, true)
                                } else {
                                    val suspect = Suspect(baseline?.id ?: priorDisplayed?.id.orEmpty(), replacement?.id)
                                    val previous = session.readAux(owner, suspectKey)?.let {
                                        runCatching { gson.fromJson(it, Suspect::class.java) }.getOrNull()
                                    }
                                    // Older feed + matching history is corroboration.
                                    // When the first read is inconclusive, confirm with a second
                                    // bounded history read on this same event, not a timer.
                                    // Keep the existing reversible snapshot (not a global tombstone).
                                    val alreadyCorroborated = !automatic || previous == suspect ||
                                        (candidate != null && candidate.id == replacement?.id) ||
                                        replacement != null && baseline != null &&
                                            replacement.timestampSeconds > baseline.timestampSeconds ||
                                        baseline == null
                                    val corroboratedNow = if (!alreadyCorroborated && active()) {
                                        val verification = api.fetchHistoryPage(limit = 2).getOrNull()
                                        val first = verification?.moments?.firstOrNull()
                                        if (replacement == null) {
                                            verification != null && verification.moments.isEmpty() &&
                                                verification.nextPageToken == null
                                        } else {
                                            first?.id == replacement.id &&
                                                verification?.moments?.none { it.id == suspect.baselineId } == true
                                        }
                                    } else false
                                    val accept = alreadyCorroborated || corroboratedNow
                                    session.writeAux(owner, suspectKey, if (accept) null else gson.toJson(suspect))
                                    FetchResult(if (accept) replacement else baseline, accept, !accept,
                                        historyOnly = accept && (candidate == null || candidate.id != replacement?.id))
                                }
                            }
                        }
                    }
                } else {
                    api.fetchHistoryPage(friendUid = selection).map { page ->
                        firstPages[selection] = page
                        val moment = page.moments.firstOrNull { it.id !in deleted && it.userUid == selection }
                        if (moment == null && page.nextPageToken != null) {
                            FetchResult(baseline, false, true)
                        } else FetchResult(moment, true, moment?.id == baseline?.id,
                            historyOnly = moment?.id != baseline?.id)
                    }
                }).also { fetched[selection] = it }
                if (result.isFailure) {
                    val failure = result.exceptionOrNull()
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    success = false
                    if (priorDisplayed == null || priorDisplayed.id !in deleted) continue
                    // A confirmed deletion must not survive a failed network read.
                    verifiedReplacement = true
                    null
                } else {
                    val received = result.getOrThrow()
                    val server = received.moment
                    unchangedFeed = received.unchanged
                    verifiedReplacement = received.authoritative
                    if (!stillCurrent(id, selection)) continue
                    // No re-affirmation of old cached snapshots on ambiguous replies.
                    if (received.authoritative) {
                        val watermark = if (received.historyOnly) {
                            maxOf(snapshot?.rejectThrough ?: 0L, server?.timestampSeconds ?: 0L)
                        } else maxOf(snapshot?.rejectThrough ?: 0L, server?.timestampSeconds ?: 0L,
                            local?.timestampSeconds ?: 0L, priorDisplayed?.timestampSeconds ?: 0L)
                        // A suspected missing cached ID is excluded locally, not globally
                        // tombstoned. Positive server evidence can restore it later.
                        val excluded = (provisionalExcluded + listOfNotNull(
                            (baseline?.id ?: priorDisplayed?.id)?.takeIf {
                                received.historyOnly && it != server?.id
                            })).filterNot { it == server?.id || it in deleted }.distinct().takeLast(8)
                        session.writeAux(owner, snapshotKey, gson.toJson(ServerSnapshot(server, watermark, excluded)))
                        session.writeAux(owner, manualKey, gson.toJson(server))
                        session.writeAux(owner, "widget_manual_selection:$id", selection)
                    }
                    server
                }
            } else baseline
            val confirmedOldInvalid = priorDisplayed != null && (
                priorDisplayed.id in deleted || !eligibleSelection ||
                    (priorDisplayed.id in provisionalExcluded && latest?.id != priorDisplayed.id) ||
                    (verifiedReplacement && (latest == null || latest.timestampSeconds < priorDisplayed.timestampSeconds)) ||
                    (snapshot != null && (snapshot.latest == null || snapshot.latest.timestampSeconds < priorDisplayed.timestampSeconds) &&
                        priorDisplayed.timestampSeconds <= snapshot.rejectThrough))
            if (confirmedOldInvalid || !eligibleSelection) clearRenderedCache(context, id)
            val named = latest?.let { moment ->
                if (moment.userUid == owner) moment.copy(userName = session.currentUser.displayName.ifBlank { session.currentUser.username }.ifBlank { moment.userName })
                else friends[moment.userUid]?.let { f ->
                    moment.copy(userName = f.displayName.ifBlank { f.username }.ifBlank { moment.userName })
                } ?: moment
            }
            val options = manager.getAppWidgetOptions(id)
            // Pair the host's portrait/landscape dimensions rather than mixing
            // the minimum width of one orientation with the minimum height of another.
            val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 150).takeIf { it > 0 } ?: 150
            val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 150).takeIf { it > 0 } ?: 150
            val maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, minWidth).coerceAtLeast(minWidth)
            val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, minHeight).coerceAtLeast(minHeight)
            val side = when (context.resources.configuration.orientation) {
                android.content.res.Configuration.ORIENTATION_LANDSCAPE -> minOf(maxWidth, minHeight)
                android.content.res.Configuration.ORIENTATION_PORTRAIT -> minOf(minWidth, maxHeight)
                else -> minOf(minWidth, minHeight)
            }
            val scale = side / 150f
            val avatarSource = if (named != null && account != null) {
                val fallback = friends[named.userUid]?.avatarUrl ?: named.userAvatarUrl
                app.avatarProfiles.source(account, named.userUid, fallback)
            } else AvatarProfiles.Source("")
            // The photo is the critical path. Own-avatar revalidation must not
            // delay a moment refresh: the foreground avatar pipeline handles it.
            val ownFile = if (account != null && named?.userUid == owner && avatarSource.url.isNotBlank()) {
                val snapshot = app.ownAvatarStore.snapshot.value
                if (snapshot == null || snapshot.owner != owner || snapshot.requestedUrl != avatarSource.url) {
                    kotlinx.coroutines.withTimeoutOrNull(1_000L) {
                        app.ownAvatarStore.refresh(owner, avatarSource.url, cacheOnly = true,
                            generation = account.generation)
                    }
                }
                app.ownAvatarStore.cachedFile(avatarSource.url)
            } else null
            val countKey = "widget_new_count:$selection"
            val cachedCount = if (eligibleSelection && checkedAt > 0L) session.readAux(owner, countKey)
                ?.takeIf { it.substringBefore(':') == checkedAt.toString() }
                ?.substringAfter(':')?.toIntOrNull() ?: 0 else 0
            val renderKey = "widget_render:$id"
            val pixels = (side * context.resources.displayMetrics.density).toInt().coerceIn(128, 896)
            val newCount = if (named == null || !eligibleSelection || checkedAt <= 0L) 0
            else if (api != null) counts.getOrPut(selection) {
                try {
                    val stateKey = "widget_count_state:$selection"
                    val prior = session.readAux(owner, stateKey)?.let { raw ->
                        runCatching { gson.fromJson(raw, CountState::class.java) }.getOrNull()
                    }
                    val latestKey = "widget_count_latest:$selection"
                    val latestStamp = "${named.id}:${named.timestampSeconds}"
                    val now = System.currentTimeMillis()
                    // Reuse an exact count on unchanged events; server missed-count
                    // accumulation needs a real response fixture before replacing it.
                    if (automatic && unchangedFeed && !confirmedOldInvalid && prior != null &&
                        session.readAux(owner, latestKey) == latestStamp &&
                        prior.checkedAt == checkedAt && now - prior.scannedAt in 0L until BADGE_RECHECK_MS &&
                        now - prior.fullAt in 0L until RECONCILE_MS &&
                        prior.posts.keys.none { it in deleted } &&
                        session.readAux(owner, countKey) == "$checkedAt:${prior.posts.size}") {
                        return@getOrPut prior.posts.size
                    }
                    // Keep the exact history count, but do not query it on every
                    // automatic new-moment event: increment the exact prior state
                    // by the one qualifying latest moment. scannedAt deliberately
                    // stays at the last real scan, so BADGE_RECHECK_MS still forces
                    // an exact reconciliation (its 1h overlap also catches posts
                    // coalesced into this event). Manual refresh always scans.
                    // Server missed_moments_count stays unused until its delta
                    // semantics are verified against a real response.
                    if (automatic && firstPages[selection] == null && !confirmedOldInvalid && prior != null &&
                        prior.checkedAt == checkedAt && now - prior.scannedAt in 0L until BADGE_RECHECK_MS &&
                        now - prior.fullAt in 0L until RECONCILE_MS &&
                        prior.posts.keys.none { it in deleted } &&
                        session.readAux(owner, countKey) == "$checkedAt:${prior.posts.size}" &&
                        named.userUid.isNotBlank() && named.userUid != owner &&
                        (selection.isBlank() || named.userUid == selection) &&
                        named.id.isNotBlank() && named.id !in prior.posts && named.id !in deleted &&
                        named.timestampSeconds * 1000L > checkedAt &&
                        named.timestampSeconds * 1000L > prior.scannedAt - 60_000L) {
                        val posts = prior.posts + (named.id to named.timestampSeconds * 1000L)
                        if (active() && session.readAux(owner, CHECKED_AT) == checkedAt.toString()) {
                            session.writeAux(owner, countKey, "$checkedAt:${posts.size}")
                            if (posts.size <= MAX_TRACKED) {
                                session.writeAux(owner, stateKey, gson.toJson(prior.copy(posts = posts)))
                            }
                            session.writeAux(owner, latestKey, latestStamp)
                        }
                        return@getOrPut posts.size
                    }
                    val state = countNewMoments(api, owner, selection, checkedAt, prior, firstPages[selection])
                    val posts = state.posts.filterKeys { it !in deleted }
                    posts.size.also { n ->
                        if (active() && session.readAux(owner, CHECKED_AT) == checkedAt.toString()) {
                            session.writeAux(owner, countKey, "$checkedAt:$n")
                            session.writeAux(owner, stateKey, if (n <= MAX_TRACKED) gson.toJson(state.copy(posts = posts)) else null)
                            session.writeAux(owner, latestKey, latestStamp)
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) {
                    // Badge failure should not retry an otherwise valid photo.
                    cachedCount
                }
            } else cachedCount
            fun signatureFor(moment: Moment?, count: Int) = gson.toJson(listOf("v12-widget-storage", selection, moment?.id,
                moment?.thumbnailUrl, moment?.userName, moment?.caption, moment?.overlaysJson,
                avatarSource.url, ownFile?.name, side, count,
                com.locket.app.ui.screens.AppearancePrefs.frame(context),
                WidgetFrameRenderer.settings(context), context.resources.displayMetrics.densityDpi,
                WidgetFrameRenderer.RENDER_VERSION, WidgetCaptionRenderer.RENDER_VERSION,
                com.locket.app.ui.theme.FontStylePrefs.get(context).name))
            // Structural identity: everything except the photo/badge content
            // baked into the single bitmap. When it is unchanged and a prior
            // full render exists, a partial update lets the launcher apply the
            // new bitmap to the existing view tree instead of re-inflating it
            // (the suspected HyperOS black-flash path).
            fun structuralFor(moment: Moment?) = gson.toJson(listOf("v1-structural", selection, side,
                com.locket.app.ui.screens.AppearancePrefs.frame(context),
                WidgetFrameRenderer.settings(context), context.resources.displayMetrics.densityDpi,
                WidgetFrameRenderer.RENDER_VERSION, WidgetCaptionRenderer.RENDER_VERSION,
                com.locket.app.ui.theme.FontStylePrefs.get(context).name, moment != null))
            val structuralKey = "widget_structural:$id"
            if (!stillCurrent(id, selection)) continue
            var rendered = named
            var signature = signatureFor(rendered, newCount)
            if (!forceRender && active() && session.readAux(owner, renderKey) == signature) continue
            val file = artworkFile(context, id, owner, signature)
            val composite = if (active() && named != null) readArtwork(file) else null
            val bitmap = if (composite != null) null else named?.let {
                val key = it.thumbnailUrl to pixels
                if (!decoded.containsKey(key)) decoded[key] = loadBitmap(context, it.thumbnailUrl, pixels, network)
                decoded[key]
            }
            if (named != null && bitmap == null && composite == null) {
                if (!network) localMiss?.set(true)
                if (network) success = false
                if (!confirmedOldInvalid && !forceRender) {
                    android.util.Log.w("LocketWidget", "Photo unavailable; keeping valid previous render")
                    continue
                }
                if (!confirmedOldInvalid) continue
                rendered = null
                signature = signatureFor(null, 0)
            }
            val (views, output) = buildViews(context, rendered, scale, side, avatarSource,
                if (rendered == null) 0 else newCount, bitmap.takeIf { rendered != null },
                avatarNetwork, id, account, composite.takeIf { rendered != null })
            if (!stillCurrent(id, selection)) continue
            if (rendered != null && rendered.id in deletedIds(session, owner)) {
                clearRenderedCache(context, id)
                if (network) success = false
                continue
            }
            val structural = structuralFor(rendered)
            val partial = !forceRender && active() && rendered != null && priorDisplayed != null &&
                session.readAux(owner, renderKey) != null &&
                session.readAux(owner, structuralKey) == structural
            if (partial) manager.partiallyUpdateAppWidget(id, views)
            else manager.updateAppWidget(id, views)
            if (active()) {
                session.writeAux(owner, "widget_displayed_moment:$id", rendered?.let { gson.toJson(it) })
                session.writeAux(owner, renderKey, signature)
                session.writeAux(owner, structuralKey, structural)
                if (rendered == null) clearRenderedCache(context, id)
                else if (output != null && composite == null) {
                    saveArtwork(artworkFile(context, id, owner, signature), output)
                    if (!active() || !stillCurrent(id, selection) || rendered.id in deletedIds(session, owner))
                        clearRenderedCache(context, id)
                }
            } else clearRenderedCache(context, id)
            android.util.Log.i("LocketWidget",
                "Widget committed one complete render; photo=${rendered != null}; partial=$partial")
        }
        success
    }

    private suspend fun buildViews(
        context: Context, latest: Moment?, scale: Float, width: Int, avatarSource: AvatarProfiles.Source,
        newCount: Int, bitmap: Bitmap?, avatarNetwork: Boolean, widgetId: Int, account: AvatarProfiles.Account?,
        cachedArtwork: Bitmap? = null
    ): Pair<RemoteViews, Bitmap?> {
        val owner = account?.uid.orEmpty()
        val views = RemoteViews(context.packageName, R.layout.widget_locket)
        views.setViewVisibility(R.id.widget_refresh, View.VISIBLE)
        views.setViewVisibility(R.id.widget_refresh_loading, View.GONE)
        // Keep the photo square inside non-square launcher cells on Android 12+.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            views.setViewLayoutWidth(R.id.widget_content, width.toFloat(), android.util.TypedValue.COMPLEX_UNIT_DIP)
            views.setViewLayoutHeight(R.id.widget_content, width.toFloat(), android.util.TypedValue.COMPLEX_UNIT_DIP)
            for (refreshId in intArrayOf(R.id.widget_refresh, R.id.widget_refresh_loading)) {
                views.setViewLayoutWidth(refreshId, 40f * scale, android.util.TypedValue.COMPLEX_UNIT_DIP)
                views.setViewLayoutHeight(refreshId, 40f * scale, android.util.TypedValue.COMPLEX_UNIT_DIP)
            }
        }
        // Preserve the tap target; only shrink the visible refresh glyph.
        val refreshScale = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) scale else 1f
        val refreshPadding = (9f * refreshScale * context.resources.displayMetrics.density).toInt()
        for (refreshId in intArrayOf(R.id.widget_refresh, R.id.widget_refresh_loading)) {
            views.setViewPadding(refreshId, refreshPadding, refreshPadding, refreshPadding, refreshPadding)
        }
        require(latest == null || bitmap != null || cachedArtwork != null) { "Refusing incomplete widget photo" }
        val frame = com.locket.app.ui.screens.AppearancePrefs.frame(context)
        // Render the decoration into the same bitmap as the photo instead
        // of swapping several RemoteViews image layers on HyperOS Launcher.
        views.setViewVisibility(R.id.widget_custom_frame, View.GONE)
        views.setViewVisibility(R.id.widget_footer, View.GONE)
        views.setViewVisibility(R.id.widget_new_count, View.GONE)

        // Bam widget -> mo app dung man Home
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra("open_home", true)
            putExtra(EXTRA_WIDGET_ID, widgetId)
            putExtra(EXTRA_WIDGET_MOMENT, latest?.id)
            putExtra(EXTRA_WIDGET_OWNER, owner)
            // Different moments have distinct PendingIntent identities. Preparing
            // a new RemoteViews cannot mutate the tap target of the old image.
            data = android.net.Uri.Builder().scheme("locket-widget").authority("open")
                .appendPath(widgetId.toString()).appendPath(owner).appendPath(latest?.id.orEmpty()).build()
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context, widgetId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)
        val refreshIntent = Intent(context, WidgetRefreshReceiver::class.java)
            .setAction(WidgetRefreshReceiver.MANUAL_WIDGET_UPDATE)
        val refresh = PendingIntent.getBroadcast(context, 41205, refreshIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        views.setOnClickPendingIntent(R.id.widget_refresh, refresh)
        views.setOnClickPendingIntent(R.id.widget_refresh_loading, refresh)

        if (latest == null) {
            // Chua co du lieu that: hien trang thai trong that, khong dung anh mau
            views.setViewVisibility(R.id.widget_image, View.GONE)
            views.setViewVisibility(R.id.widget_footer, View.GONE)
            views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
            return views to null
        }

        views.setViewVisibility(R.id.widget_image, View.VISIBLE)
        views.setViewVisibility(R.id.widget_empty, View.GONE)
        fun bindArtwork(output: Bitmap) {
            views.setImageViewBitmap(R.id.widget_image, output)
            views.setContentDescription(R.id.widget_image,
                listOf(latest.userName, com.locket.app.model.CaptionOverlays.label(latest),
                    if (newCount > 0) "$newCount bài đăng mới" else "").filter { it.isNotBlank() }.joinToString(", "))
        }
        if (cachedArtwork != null) {
            bindArtwork(cachedArtwork)
            return views to cachedArtwork
        }

        val avatarDp = 32f * scale
        val density = context.resources.displayMetrics.density
        val request = if (account != null && avatarSource.url.isNotBlank()) {
            AvatarImages.request(context, account, latest.userUid, avatarSource,
                AvatarImages.bucketPx(avatarDp, density), avatarNetwork)
        } else null
        val avatarResult = request?.let {
            // Optional artwork may fall back to initials; do not wait for a
            // slow avatar URL before publishing the actual moment.
            try {
                kotlinx.coroutines.withTimeoutOrNull(1_500L) { context.imageLoader.execute(it) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
        }
        val realAvatar = AvatarImages.bitmap(avatarResult)
        val avatar = realAvatar ?: com.locket.app.model.AvatarFallback.bitmap(
            latest.userName, (avatarDp * density).toInt(), widget = true
        )
        // A framed photo already has the desired footer spacing. Without the ring,
        // bring the footer closer to the rounded edge without clipping the avatar.
        val inset = (if (frame == 0) 7f else 10f) * scale
        val gapDp = 6f * scale
        val caption = WidgetCaptionRenderer.render(context, latest,
            (width - 2 * inset - avatarDp - gapDp).coerceAtLeast(1f), scale,
            photo = bitmap, photoSide = width.toFloat(), left = inset + avatarDp + gapDp,
            bottom = inset, avatarSize = avatarDp)
        val footer = buildFooter(context, avatar, caption, scale)
        val photo = checkNotNull(bitmap)
        val physical = (width * density).coerceAtLeast(1f)
        val outputSize = physical.toInt().coerceIn(128, 896)
        val output = Bitmap.createBitmap(outputSize, outputSize, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(output)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        val cropSide = minOf(photo.width, photo.height)
        val left = (photo.width - cropSide) / 2
        val top = (photo.height - cropSide) / 2
        val destination = android.graphics.RectF(0f, 0f, outputSize.toFloat(), outputSize.toFloat())
        canvas.drawBitmap(photo, android.graphics.Rect(left, top, left + cropSide, top + cropSide), destination, paint)
        val ratio = outputSize / physical
        if (footer != null) {
            val padding = inset * density * ratio
            val w = footer.width * ratio
            val h = footer.height * ratio
            canvas.drawBitmap(footer, null, android.graphics.RectF(padding, outputSize - padding - h,
                padding + w, outputSize - padding), paint)
        }
        if (frame != 0) {
            val radius = (context.getDrawable(R.drawable.widget_background) as? android.graphics.drawable.GradientDrawable)
                ?.cornerRadius ?: (24f * density)
            val ring = WidgetFrameRenderer.render(frame, physical, radius, WidgetFrameRenderer.settings(context), photo)
            canvas.drawBitmap(ring, null, destination, paint)
        }
        if (newCount > 0) {
            val badge = buildCountBadge(context, newCount, scale)
            val padding = 8f * scale * density * ratio
            val w = badge.width * ratio
            canvas.drawBitmap(badge, null, android.graphics.RectF(outputSize - padding - w, padding,
                outputSize - padding, padding + w), paint)
        }
        bindArtwork(output)
        return views to output
    }

    private fun buildCountBadge(context: Context, count: Int, scale: Float): Bitmap {
        val density = context.resources.displayMetrics.density
        val size = (28f * scale * density).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bitmap.density = context.resources.displayMetrics.densityDpi
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val center = size / 2f
        paint.color = 0xFFFFD052.toInt()
        canvas.drawCircle(center, center, center, paint)
        paint.color = 0xFFFFBF16.toInt()
        canvas.drawCircle(center, center, center * 0.84f, paint)
        paint.color = 0xFF302309.toInt()
        paint.typeface = com.locket.app.ui.theme.FontStylePrefs.widgetTypeface(context, bold = true)
        paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.textSize = size * 0.56f
        val text = count.toString()
        if (paint.measureText(text) > size * 0.68f) {
            paint.textSize *= size * 0.68f / paint.measureText(text)
        }
        canvas.drawText(text, center, center - (paint.ascent() + paint.descent()) / 2f, paint)
        return bitmap
    }

    private fun buildFooter(context: Context, avatar: Bitmap?, caption: Bitmap?, scale: Float): Bitmap? {
        if (avatar == null && caption == null) return null
        val density = context.resources.displayMetrics.density
        val avatarSize = if (avatar != null) (32f * scale * density).toInt().coerceAtLeast(1) else 0
        val gap = if (avatar != null && caption != null) (6f * scale * density).toInt() else 0
        val width = avatarSize + gap + (caption?.width ?: 0)
        val height = maxOf(avatarSize, caption?.height ?: 0)
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.density = context.resources.displayMetrics.densityDpi
        val canvas = android.graphics.Canvas(result)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        if (avatar != null) {
            val side = minOf(avatar.width, avatar.height)
            val shader = android.graphics.BitmapShader(avatar, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
            val factor = avatarSize.toFloat() / side
            val top = (height - avatarSize).toFloat()
            shader.setLocalMatrix(android.graphics.Matrix().apply {
                setScale(factor, factor)
                postTranslate((side - avatar.width) * factor / 2f, top + (side - avatar.height) * factor / 2f)
            })
            paint.shader = shader
            canvas.drawCircle(avatarSize / 2f, top + avatarSize / 2f, avatarSize / 2f, paint)
            paint.shader = null
        }
        if (caption != null) {
            val left = (avatarSize + gap).toFloat()
            val top = (height - caption.height) / 2f
            canvas.drawBitmap(caption, null, android.graphics.RectF(left, top, left + caption.width, top + caption.height), paint)
        }
        return result
    }

    private suspend fun loadBitmap(context: Context, url: String, size: Int, network: Boolean = false): Bitmap? {
        if (url.isBlank()) return null
        return try {
            // Dung ImageLoader singleton cua app (LocketApplication):
            // disk cache 250 MB da cau hinh san, anh load tu disk khi mo lai.
            val loader = context.imageLoader
            val request = ImageRequest.Builder(context)
                .data(url)
                .allowHardware(false)
                // Reuse decoded widget-size images through Coil's bounded LRU.
                .memoryCachePolicy(CachePolicy.ENABLED)
                .scale(coil.size.Scale.FILL)
                .networkCachePolicy(if (network) CachePolicy.ENABLED else CachePolicy.DISABLED)
                .size(size, size)
                .build()
            val result = loader.execute(request)
            (result.drawable as? BitmapDrawable)?.bitmap
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}

/** Edge-to-edge gradient ring. The host's existing rounded outline clips the outside,
 * and the inner cutout uses the same radius minus the border thickness.
 * Shared with the appearance preview; no second, inset outline over the photo.
 */
internal object WidgetFrameRenderer {
    const val RENDER_VERSION = 4
    const val ADAPTIVE = 21
    const val CUSTOM = 24
    val names = listOf("Không có", "Hồng", "Cam", "Vàng", "Xanh lá", "Xanh ngọc",
        "Xanh dương", "Tím", "Tím pastel", "Kem", "Mint", "Xanh băng",
        "Pastel", "Rainbow", "Neon", "Luxury Gold", "Glass", "Film", "Love",
        "Sparkle", "Daisy", "Adaptive", "Wallpaper", "Day & Night", "Custom", "Seasonal", "Minimal")
    val swatches = intArrayOf(0xFFFF9DB9.toInt(), 0xFFFF477A.toInt(), 0xFFFFD052.toInt(),
        0xFF59D05F.toInt(), 0xFF1CB8B5.toInt(), 0xFF52C9FF.toInt(),
        0xFF4161FF.toInt(), 0xFF922AFF.toInt(), 0xFFFFFFFF.toInt(), 0xFF202020.toInt())

    data class Settings(val start: Int, val end: Int, val thickness: Int, val dark: Boolean,
        val accentStart: Int, val accentEnd: Int, val season: Int)

    fun settings(context: Context): Settings {
        val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        val dark = context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val accents = if (android.os.Build.VERSION.SDK_INT >= 31)
            context.getColor(android.R.color.system_accent1_200) to context.getColor(android.R.color.system_accent1_600)
        else swatches[2] to swatches[1]
        val month = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) + 1
        val season = when (month) { 12 -> 1; 1, 2 -> 2; in 3..5 -> 3; in 6..8 -> 4; else -> 5 }
        return Settings(prefs.getInt("frame_start", swatches[0]), prefs.getInt("frame_end", swatches[6]),
            prefs.getInt("frame_thickness", 3).coerceIn(1, 5), dark, accents.first, accents.second, season)
    }

    fun setCustom(context: Context, start: Int, end: Int, thickness: Int) {
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit()
            .putInt("frame_start", start).putInt("frame_end", end)
            .putInt("frame_thickness", thickness.coerceIn(1, 5)).apply()
        LocketWidgetUpdater.updateAll(context)
    }

    private val colors = arrayOf(
        0xFF9DB9 to 0xFF477A, 0xFFD78F to 0xFF801E,
        0xFFF9B0 to 0xF5E724, 0xBAFFAD to 0x59D05F,
        0x8EFFE4 to 0x1CB8B5, 0x52C9FF to 0x4161FF,
        0xCE9EFF to 0x922AFF, 0xECD7FF to 0xC9A3F4,
        0xFFFDE7 to 0xFFEAB0, 0xE6FFE9 to 0xA8E4BC,
        0xD9F6FF to 0x9DDBFF
    )
    private fun opaque(rgb: Int) = rgb or 0xFF000000.toInt()

    // Sample a fixed grid of the actual center-cropped photo, not the full image.
    private fun adaptive(photo: Bitmap?): IntArray {
        if (photo == null || photo.isRecycled) return intArrayOf(opaque(0xD9F6FF), opaque(0x9DDBFF))
        val side = minOf(photo.width, photo.height)
        val x0 = (photo.width - side) / 2
        val y0 = (photo.height - side) / 2
        val bins = IntArray(12)
        val hue = FloatArray(3)
        for (y in 0..7) for (x in 0..7) {
            android.graphics.Color.colorToHSV(photo.getPixel(x0 + x * (side - 1) / 7, y0 + y * (side - 1) / 7), hue)
            if (hue[1] > .15f && hue[2] > .18f) bins[(hue[0] / 30f).toInt().coerceIn(0, 11)]++
        }
        val index = bins.indices.maxByOrNull { bins[it] } ?: 0
        if (bins[index] == 0) return intArrayOf(opaque(0xEEEEEE), opaque(0x999999))
        val h = index * 30f + 15f
        return intArrayOf(android.graphics.Color.HSVToColor(floatArrayOf(h, .22f, 1f)),
            android.graphics.Color.HSVToColor(floatArrayOf(h, .62f, .87f)))
    }

    fun render(frame: Int, sidePx: Float, cornerRadiusPx: Float, settings: Settings, photo: Bitmap? = null): Bitmap {
        val size = sidePx.toInt().coerceIn(1, 512)
        val side = size.toFloat()
        val radius = (cornerRadiusPx * side / sidePx.coerceAtLeast(1f)).coerceIn(0f, side / 2f)
        val thickness = side * 0.78f * when (frame) {
            17 -> .044f
            16, 14 -> .035f
            26 -> .009f
            CUSTOM -> settings.thickness / 108f
            else -> 3f / 108f
        }
        fun rgb(vararg values: Int) = values.map(::opaque).toIntArray()
        val gradient = when (frame) {
            in 1..11 -> colors[frame - 1].let { rgb(it.first, it.second) }
            12 -> rgb(0xFFD0E5, 0xC6B2FF)
            13 -> rgb(0xFF7697, 0xFFE67B, 0x76DDC9, 0x9C83FF)
            14 -> rgb(0xC8FFF3, 0x00CFA8, 0x55FFD8)
            15 -> rgb(0xFFF1C7, 0xB28229, 0xFFE59E, 0xC0953F)
            16 -> intArrayOf(0xE6FFFFFF.toInt(), 0x33FFFFFF, 0x99FFFFFF.toInt())
            17 -> rgb(0x181818, 0x303030)
            18 -> rgb(0xFFD4E1, 0xFF8DB3)
            19 -> rgb(0xD4DEFA, 0xF8E2AC)
            20 -> rgb(0xFFF6E2, 0xE9DDBF)
            ADAPTIVE -> adaptive(photo)
            22 -> intArrayOf(settings.accentStart, settings.accentEnd)
            23 -> if (settings.dark) rgb(0x4F6189, 0x25263B) else rgb(0xFFF2C7, 0xF8B96D)
            CUSTOM -> intArrayOf(settings.start, settings.end)
            25 -> when (settings.season) {
                1 -> rgb(0xC52A38, 0x287A52)
                2 -> rgb(0xFFCF63, 0xCC2635)
                3 -> rgb(0xFFBDD2, 0xA8E7B4)
                4 -> rgb(0xFFE9A5, 0x68D9E6)
                else -> rgb(0xF8C078, 0xAF633E)
            }
            else -> rgb(0xEEEEEE, 0xEEEEEE)
        }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        fun ring(inset: Float) = android.graphics.Path().apply {
            fillType = android.graphics.Path.FillType.EVEN_ODD
            addRect(0f, 0f, side, side, android.graphics.Path.Direction.CW)
            val innerRadius = (radius - inset).coerceAtLeast(0f)
            addRoundRect(inset, inset, side - inset, side - inset,
                innerRadius, innerRadius, android.graphics.Path.Direction.CW)
        }
        paint.shader = android.graphics.LinearGradient(0f, 0f, side, side, gradient, null, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawPath(ring(thickness), paint)
        paint.shader = null
        // Clip decorative motifs to the actual photo shape; keep the bottom footer clear.
        val clip = android.graphics.Path().apply {
            addRoundRect(0f, 0f, side, side, radius, radius, android.graphics.Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clip)
        fun mark(x: Float, y: Float, kind: Int, r: Float) {
            val cx = x * side
            val cy = y * side
            val d = r * side
            val path = android.graphics.Path()
            when (kind) {
                18 -> {
                    paint.color = opaque(0xFF9DB9)
                    path.moveTo(cx, cy + d)
                    path.cubicTo(cx - 2*d, cy - .3f*d, cx - d, cy - 1.7f*d, cx, cy - .6f*d)
                    path.cubicTo(cx + d, cy - 1.7f*d, cx + 2*d, cy - .3f*d, cx, cy + d)
                    path.close()
                    canvas.drawPath(path, paint)
                }
                19 -> {
                    paint.color = opaque(0xFFF5CE)
                    path.moveTo(cx, cy-d)
                    path.quadTo(cx+.2f*d, cy-.2f*d, cx+d, cy)
                    path.quadTo(cx+.2f*d, cy+.2f*d, cx, cy+d)
                    path.quadTo(cx-.2f*d, cy+.2f*d, cx-d, cy)
                    path.quadTo(cx-.2f*d, cy-.2f*d, cx, cy-d)
                    path.close()
                    canvas.drawPath(path, paint)
                }
                20 -> {
                    paint.color = opaque(0xFFFFFF)
                    repeat(5) { i ->
                        val a = i * 2.0 * Math.PI / 5.0
                        canvas.drawCircle(cx + (kotlin.math.cos(a)*d*.55).toFloat(),
                            cy + (kotlin.math.sin(a)*d*.55).toFloat(), d*.46f, paint)
                    }
                    paint.color = opaque(0xF6C94A)
                    canvas.drawCircle(cx, cy, d*.38f, paint)
                }
            }
        }
        when (frame) {
            14, 16 -> {
                paint.color = if (frame == 14) 0xBFFFFFFF.toInt() else 0xAAFFFFFF.toInt()
                canvas.drawPath(ring(thickness * .22f), paint)
            }
            17 -> {
                paint.color = opaque(0xDDD8CA)
                for (i in 2..8) {
                    val at = side * i / 10f
                    val s = side*.018f
                    canvas.drawRoundRect(at-s, side*.013f, at+s, side*.031f, s*.25f, s*.25f, paint)
                    canvas.drawRoundRect(at-s, side*.969f, at+s, side*.987f, s*.25f, s*.25f, paint)
                }
            }
            18, 19, 20 -> {
                mark(.12f,.12f,frame,.046f); mark(.88f,.12f,frame,.046f)
                if (frame != 18) { mark(.045f,.43f,frame,.027f); mark(.955f,.43f,frame,.027f) }
                if (frame == 20) mark(.50f,.035f,frame,.031f)
            }
            25 -> if (settings.season == 1) {
                mark(.12f,.12f,19,.04f); mark(.88f,.12f,19,.04f)
            } else if (settings.season in 2..3) {
                mark(.12f,.12f,20,.04f); mark(.88f,.12f,20,.04f)
            }
        }
        canvas.restore()
        return bitmap
    }
}

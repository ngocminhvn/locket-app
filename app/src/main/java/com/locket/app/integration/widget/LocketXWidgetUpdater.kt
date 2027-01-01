package com.locket.app.integration.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.SizeF
import android.widget.RemoteViews
import coil3.imageLoader
import coil3.request.CachePolicy
import com.locket.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import com.locket.app.app.LocketXApplication
import com.locket.app.core.storage.SessionManager
import com.locket.app.core.media.AvatarImages
import com.locket.app.core.model.AvatarFallback
import com.locket.app.core.model.Moment
import com.locket.app.core.network.LocketXApiClient
import com.locket.app.core.network.fetchHistoryPage
import com.locket.app.core.network.fetchMomentsFeed
import com.locket.app.core.storage.AvatarProfiles
import com.locket.app.designsystem.theme.FontStylePrefs
import com.locket.app.core.model.CaptionOverlays
import com.locket.app.feature.caption.WidgetCaptionRenderer
import com.locket.app.core.media.photoRequest
import com.locket.app.feature.settings.AppearancePrefs

/**
 * Renders the persisted latest moment and supports the legacy cache on upgrade.
 * Anh thumbnail tai that bang Coil ra Bitmap; that bai thi giu khung hinh, khong dung anh gia.
 */
object LocketXWidgetUpdater {
    private const val FOOTER_AVATAR_DP = 32f
    private const val FOOTER_GAP_DP = 6f

    private val renderLock = kotlinx.coroutines.sync.Mutex()
    internal const val EXTRA_WIDGET_ID = "locket_widget_id"
    internal const val EXTRA_WIDGET_MOMENT = "locket_widget_moment_id"
    internal const val EXTRA_WIDGET_OWNER = "locket_widget_owner"
    private const val ENTRY = "com.locket.app.InternalEntry"
    private const val ACTION_OPEN = "com.locket.app.action.OPEN_WIDGET"

    internal fun isWidgetTap(context: Context, intent: Intent): Boolean =
        intent.component == ComponentName(context, ENTRY) &&
            intent.action == ACTION_OPEN &&
            (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

    private val gson = com.google.gson.Gson()

    // Read only locally persisted widget data, not a caller-supplied Moment.
    internal fun displayedMoment(context: Context, owner: String, widgetId: Int, expectedId: String?): Moment? {
        val session = (context.applicationContext as com.locket.app.app.LocketXApplication).sessionManager
        if (!session.isLoggedIn || owner.isBlank() || session.currentUser.uid != owner ||
            widgetId == AppWidgetManager.INVALID_APPWIDGET_ID || expectedId.isNullOrBlank()) return null
        return session.readAux(owner, "widget_displayed_moment:$widgetId")?.let { raw ->
            runCatching { gson.fromJson(raw, Moment::class.java) }.getOrNull()
        }?.takeIf { it.id == expectedId && it.thumbnailUrl.isNotBlank() && it.id !in deletedIds(session, owner) }
    }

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
    private fun readArtwork(file: java.io.File, densityDpi: Int): Bitmap? = runCatching {
        if (!file.isFile || file.length() > 8L * 1024 * 1024) null
        else android.graphics.BitmapFactory.decodeFile(file.path)?.apply { density = densityDpi }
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
        }
    }
    private fun deletedIds(session: com.locket.app.core.storage.SessionManager, owner: String): Set<String> =
        runCatching {
            session.readAux(owner, "confirmed-deleted-moments")?.let {
                gson.fromJson<Array<String>>(it, Array<String>::class.java).toSet()
            }.orEmpty()
        }.getOrDefault(emptySet())

    internal fun hasDisplayedDeletion(context: Context, owner: String, ids: Set<String>): Boolean {
        val session = (context.applicationContext as com.locket.app.app.LocketXApplication).sessionManager
        val manager = AppWidgetManager.getInstance(context)
        return manager.getAppWidgetIds(ComponentName(context, LocketXWidgetProvider::class.java)).any { id ->
            session.readAux(owner, "widget_displayed_moment:$id")?.let { raw ->
                runCatching { gson.fromJson(raw, Moment::class.java)?.id in ids }.getOrDefault(false)
            } == true
        }
    }

    // Coalesce bursts (feed delta + badge + avatar events): one render at a
    // time, requests arriving mid-render OR their flags into a single
    // follow-up render instead of queueing a full render per event.
    private val updateScope = CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
    private val updateLock = Any()
    private var updateJob: kotlinx.coroutines.Job? = null
    // Independent of the option flags: updateAll(false, false) during a
    // render is still a request that must run a follow-up render.
    private var pendingUpdate = false
    private var pendingAvatarNetwork = false
    private var pendingForceRender = false

    fun updateAll(context: Context, avatarNetwork: Boolean = false, forceRender: Boolean = false): kotlinx.coroutines.Job {
        val appContext = context.applicationContext
        synchronized(updateLock) {
            pendingUpdate = true
            pendingAvatarNetwork = pendingAvatarNetwork || avatarNetwork
            pendingForceRender = pendingForceRender || forceRender
            updateJob?.takeIf { it.isActive }?.let { return it }
            val job = updateScope.launch {
                while (true) {
                    // A bounded window merges nearby cache events without starving a busy feed.
                    if (!synchronized(updateLock) { pendingForceRender }) kotlinx.coroutines.delay(160L)
                    val (avatar, force) = synchronized(updateLock) {
                        val flags = pendingAvatarNetwork to pendingForceRender
                        pendingUpdate = false
                        pendingAvatarNetwork = false
                        pendingForceRender = false
                        flags
                    }
                    val localMiss = java.util.concurrent.atomic.AtomicBoolean(false)
                    // A render failure must not kill the coalescing loop or
                    // strand pending flags; the next event retries.
                    // Cancellation still propagates.
                    try {
                        renderAll(appContext, false, avatarNetwork = avatar,
                            forceRender = force, localMiss = localMiss)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                    // Boot/upgrade force-render with no artwork and no cached
                    // photo: one event-driven network refresh instead of a
                    // stuck empty widget.
                    if (force && localMiss.get()) {
                        WidgetRefreshJob.schedule(appContext, immediate = true, automatic = true)
                    }
                    synchronized(updateLock) {
                        if (!pendingUpdate) {
                            updateJob = null
                            return@launch
                        }
                    }
                }
            }
            updateJob = job
            return job
        }
    }

    internal suspend fun refreshAll(context: Context, automatic: Boolean = false): Boolean =
        kotlinx.coroutines.withContext(Dispatchers.IO) { renderAll(context.applicationContext, true, automatic) }

    private suspend fun renderAll(
        context: Context, network: Boolean, automatic: Boolean = false, avatarNetwork: Boolean = network,
        forceRender: Boolean = false, localMiss: java.util.concurrent.atomic.AtomicBoolean? = null
    ): Boolean = renderLock.withLock {
        val app = context.applicationContext as com.locket.app.app.LocketXApplication
        val session = app.sessionManager
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, LocketXWidgetProvider::class.java))
        if (ids.isEmpty()) return@withLock true
        val account = app.avatarProfiles.account()
        val owner = account?.uid.orEmpty()
        fun active() = account != null && app.avatarProfiles.isActive(account) && !session.roomCacheClearPending
        val api = if (network && active()) com.locket.app.core.network.LocketXApiClient(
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
        val badges = app.momentBadgeStore
        val checkedAt = if (active()) badges.open(owner) else null
        var scannedBadges = false
        var success = true
        var avatarMiss = false
        fun stillCurrent(id: Int, selection: String): Boolean =
            app.avatarProfiles.account() == account &&
                (!active() || badges.open(owner) == checkedAt) &&
                session.readAux(owner, "widget_friend:$id").orEmpty() == selection &&
                id in manager.getAppWidgetIds(ComponentName(context, LocketXWidgetProvider::class.java))
        for (id in ids.sortedBy { session.readAux(owner, "widget_friend:$it").orEmpty().isNotBlank() }) {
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
                        if (active()) badges.record(owner, page.moments.filterNot { it.groupConversationOnly }, deleted)
                        val candidate = page.moments.filter { it.id !in deleted && !it.groupConversationOnly }.maxByOrNull { it.timestampSeconds }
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
                                val replacement = history.moments.firstOrNull { it.id !in deleted && !it.groupConversationOnly }
                                // An invalid/filtered document is not an empty history.
                                if (history.partial || replacement == null) {
                                    FetchResult(baseline, false, true)
                                } else if (replacement.id == baseline?.id) {
                                    session.writeAux(owner, suspectKey, null)
                                    FetchResult(baseline, false, true)
                                } else {
                                    val suspect = Suspect(baseline?.id ?: priorDisplayed?.id.orEmpty(), replacement.id)
                                    val previous = session.readAux(owner, suspectKey)?.let {
                                        runCatching { gson.fromJson(it, Suspect::class.java) }.getOrNull()
                                    }
                                    // Older feed + matching history is corroboration.
                                    // When the first read is inconclusive, confirm with a second
                                    // bounded history read on this same event, not a timer.
                                    // Keep the existing reversible snapshot (not a global tombstone).
                                    val alreadyCorroborated = !automatic || previous == suspect ||
                                        candidate?.id == replacement.id || baseline == null ||
                                        replacement.timestampSeconds > baseline.timestampSeconds
                                    val corroboratedNow = if (!alreadyCorroborated && active()) {
                                        val verification = api.fetchHistoryPage(limit = 2).getOrNull()
                                        verification != null && !verification.partial &&
                                            verification.moments.firstOrNull()?.id == replacement.id &&
                                            verification.moments.none { it.id == suspect.baselineId }
                                    } else false
                                    val accept = alreadyCorroborated || corroboratedNow
                                    session.writeAux(owner, suspectKey, if (accept) null else gson.toJson(suspect))
                                    FetchResult(if (accept) replacement else baseline, accept, !accept,
                                        historyOnly = accept && (candidate == null || candidate.id != replacement.id))
                                }
                            }
                        }
                    }
                } else {
                    api.fetchHistoryPage(friendUid = selection).map { page ->
                        if (active()) badges.record(owner, page.moments.filterNot { it.groupConversationOnly }, deleted)
                        val moment = page.moments.firstOrNull { it.id !in deleted && it.userUid == selection && !it.groupConversationOnly }
                        if (page.partial || moment == null) {
                            FetchResult(baseline, false, true)
                        } else FetchResult(moment, true, moment.id == baseline?.id,
                            historyOnly = moment.id != baseline?.id)
                    }
                }).also { fetched[selection] = it }
                if (result.isFailure) {
                    val failure = result.exceptionOrNull()
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    success = false
                    // A confirmed deletion must not survive a failed network read.
                    if (priorDisplayed?.id in deleted) verifiedReplacement = true
                    baseline ?: priorDisplayed?.takeIf { it.id !in deleted }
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
            val named = latest?.takeUnless { it.groupConversationOnly }?.let { moment ->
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
            val fallbackSide = when (context.resources.configuration.orientation) {
                android.content.res.Configuration.ORIENTATION_LANDSCAPE -> minOf(maxWidth, minHeight)
                android.content.res.Configuration.ORIENTATION_PORTRAIT -> minOf(minWidth, maxHeight)
                else -> minOf(minWidth, minHeight)
            }
            @Suppress("DEPRECATION")
            val hostSizes = if (android.os.Build.VERSION.SDK_INT >= 31) {
                options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                    .orEmpty().map { WidgetSize(it.width.toInt(), it.height.toInt()) }
            } else emptyList()
            val sizes = widgetSizes(hostSizes, WidgetSize(fallbackSide, fallbackSide))
            val metrics = context.resources.displayMetrics
            val cap = widgetPixelCap(metrics.widthPixels, metrics.heightPixels, sizes.size)
            val side = sizes.last().side
            val avatarSource = if (named != null && account != null) {
                val fallback = friends[named.userUid]?.avatarUrl.orEmpty()
                    .ifBlank { named.userAvatarUrl }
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
            val renderKey = "widget_render:$id"
            val pixels = (side * metrics.density).toInt().coerceIn(1, cap)
            if (api != null && eligibleSelection && !scannedBadges && stillCurrent(id, selection)) {
                scannedBadges = true
                badges.scan(api, owner, unchanged = automatic && selection.isEmpty() && unchangedFeed && !confirmedOldInvalid)
            }
            val newCount = if (named == null || !eligibleSelection) 0
                else badges.counts.value.takeIf { it.owner == owner }?.forFriend(selection)?.coerceAtMost(100) ?: 0
            // Include size order, density and memory cap in the artwork identity.
            fun signatureFor(moment: Moment?, count: Int) = gson.toJson(listOf("v16-widget-sizes", selection, moment?.id,
                moment?.thumbnailUrl, moment?.userName, moment?.caption, moment?.overlaysJson,
                avatarSource.url, ownFile?.name, sizes.map { listOf(it.width, it.height) }, cap, count,
                com.locket.app.feature.settings.AppearancePrefs.frame(context),
                WidgetFrameRenderer.settings(context), context.resources.displayMetrics.densityDpi,
                WidgetFrameRenderer.RENDER_VERSION, WidgetCaptionRenderer.RENDER_VERSION,
                com.locket.app.designsystem.theme.FontStylePrefs.get(context).name))
            if (!stillCurrent(id, selection)) continue
            var rendered = named
            var signature = signatureFor(rendered, newCount)
            val priorRenderKey = if (active()) session.readAux(owner, renderKey) else null
            // A pending marker commits an initials render without poisoning
            // it: cache-only events skip it (no full re-render, no repeated
            // network refresh) until the avatar reaches the disk cache or a
            // network render retries it.
            val avatarNowCached = when {
                named == null || account == null -> false
                named.userUid == owner -> ownFile != null
                else -> AvatarImages.hasDiskCache(account, named.userUid)
            }
            if (!forceRender && active() && (priorRenderKey == signature ||
                    (priorRenderKey == "$signature|avatar-pending" &&
                        !avatarNetwork && !avatarNowCached))) continue
            val files = sizes.distinctBy { it.side }.associate { size ->
                size.side to artworkFile(context, id, owner, "$signature|${size.side}")
            }
            val composite = if (active() && named != null && files.values.all { it.isFile }) {
                files.mapNotNull { (width, file) ->
                    readArtwork(file, metrics.densityDpi)?.let { width to it }
                }.toMap().takeIf { it.size == files.size }
            } else null
            val bitmap = if (composite != null) null else named?.let {
                val key = it.thumbnailUrl to pixels
                if (!decoded.containsKey(key)) decoded[key] = loadBitmap(context, it.thumbnailUrl, pixels, network)
                decoded[key]
            }
            if (named != null && bitmap == null && composite == null) {
                if (!network) localMiss?.set(true)
                if (network) success = false
                if (!confirmedOldInvalid && !forceRender) {
                    android.util.Log.w("LocketXWidget", "Photo unavailable; keeping valid previous render")
                    continue
                }
                if (!confirmedOldInvalid) continue
                rendered = null
                signature = signatureFor(null, 0)
            }
            fun publish(views: RemoteViews, phase: String) {
                manager.updateAppWidget(id, views)
                android.util.Log.i("LocketXWidget",
                    "Sent widget=$id phase=$phase sizes=$sizes maxPixels=$pixels network=$network")
            }
            var firstArtwork: Map<Int, Bitmap>? = null
            val (views, output, avatarResolved) = buildViews(context, rendered, sizes, cap, avatarSource,
                if (rendered == null) 0 else newCount, bitmap.takeIf { rendered != null },
                avatarNetwork, id, account, composite.takeIf { rendered != null },
                onFirstArtwork = { initialViews, initialArtwork ->
                    val item = rendered
                    if (item != null && active() && stillCurrent(id, selection) && item.id !in deletedIds(session, owner)) {
                        publish(initialViews, "initial")
                        session.writeAux(owner, "widget_displayed_moment:$id", gson.toJson(item))
                        session.writeAux(owner, renderKey, "$signature|avatar-pending")

                        firstArtwork = initialArtwork
                    }
                })
            if (!stillCurrent(id, selection)) continue
            if (rendered != null && rendered.id in deletedIds(session, owner)) {
                clearRenderedCache(context, id)
                if (network) success = false
                continue
            }
            if (firstArtwork == null || output !== firstArtwork) {
                publish(views, if (firstArtwork == null) "single" else "enriched")
            }
            // Only the first miss of this render earns a network refresh;
            // a pending render that misses again stays quiet.
            if (!avatarResolved && priorRenderKey != "$signature|avatar-pending") avatarMiss = true
            if (active()) {
                session.writeAux(owner, "widget_displayed_moment:$id", rendered?.let { gson.toJson(it) })
                // Initials from a transient avatar miss commit as pending,
                // never into the artwork cache, so the real avatar replaces
                // them on the next network render or disk-cache hit.
                session.writeAux(owner, renderKey,
                    if (avatarResolved) signature else "$signature|avatar-pending")

                if (rendered == null) clearRenderedCache(context, id)
                else if (output != null && composite == null && avatarResolved) {
                    output.forEach { (width, image) -> saveArtwork(files.getValue(width), image) }
                    artworkDir(context, id).listFiles()?.filter { it !in files.values }?.forEach { it.delete() }
                    if (!active() || !stillCurrent(id, selection) || rendered.id in deletedIds(session, owner))
                        clearRenderedCache(context, id)
                }
            } else clearRenderedCache(context, id)
        }
        // A cache-only render's first avatar miss gets one event-driven
        // network refresh, mirroring the photo localMiss path. A network
        // render that still missed does not reschedule itself.
        if (avatarMiss && !avatarNetwork && active()) {
            WidgetRefreshJob.schedule(context, immediate = true, automatic = true)
        }
        success
    }

    // Third component: whether the footer avatar is final (real avatar, or
    // genuinely no avatar URL). False means initials stand in for a missed
    // load and the render must not be committed to the artwork cache.
    private suspend fun buildViews(
        context: Context, latest: Moment?, sizes: List<WidgetSize>, cap: Int, avatarSource: AvatarProfiles.Source,
        newCount: Int, bitmap: Bitmap?, avatarNetwork: Boolean, widgetId: Int, account: AvatarProfiles.Account?,
        cachedArtwork: Map<Int, Bitmap>? = null,
        onFirstArtwork: ((RemoteViews, Map<Int, Bitmap>) -> Unit)? = null
    ): Triple<RemoteViews, Map<Int, Bitmap>?, Boolean> {
        val owner = account?.uid.orEmpty()
        require(latest == null || bitmap != null || cachedArtwork != null) { "Refusing incomplete widget photo" }
        val frame = AppearancePrefs.frame(context)
        val intent = Intent(ACTION_OPEN).apply {
            component = ComponentName(context, ENTRY)
            putExtra(EXTRA_WIDGET_ID, widgetId)
            putExtra(EXTRA_WIDGET_MOMENT, latest?.id)
            putExtra(EXTRA_WIDGET_OWNER, owner)
            // Different moments have distinct PendingIntent identities. Preparing
            // a new RemoteViews cannot mutate the tap target of the old image.
            data = android.net.Uri.Builder().scheme("locket-widget").authority("open")
                .appendPath(widgetId.toString()).appendPath(owner).appendPath(latest?.id.orEmpty()).build()
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context, widgetId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val density = context.resources.displayMetrics.density
        val description = if (latest == null) "Chưa có khoảnh khắc nào" else
            listOf(latest.userName, CaptionOverlays.label(latest),
                if (newCount > 0) "${if (newCount > 99) "99+" else newCount.toString()} bài đăng mới" else "")
                .filter { it.isNotBlank() }.joinToString(", ")
        // Each publication has a fresh action list and exactly one bitmap per size.
        fun bind(output: Bitmap) = RemoteViews(context.packageName, R.layout.widget_locketx).apply {
            setImageViewBitmap(R.id.widget_image, output)
            setOnClickPendingIntent(R.id.widget_image, pendingIntent)
            setContentDescription(R.id.widget_image, description)
        }
        if (latest == null) {
            val size = sizes.last()
            val px = (size.side * density).toInt().coerceIn(1, cap)
            val empty = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(empty)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.color = 0xFF242424.toInt()
            val radius = px * 24f / size.side
            canvas.drawRoundRect(0f, 0f, px.toFloat(), px.toFloat(), radius, radius, paint)
            paint.color = android.graphics.Color.WHITE
            paint.textAlign = android.graphics.Paint.Align.CENTER
            paint.typeface = FontStylePrefs.widgetTypeface(context)
            paint.textSize = minOf(14f * px / size.side, px / 10f)
            paint.textSize *= minOf(1f, px * 0.84f / paint.measureText(description))
            canvas.drawText(description, px / 2f, (px - paint.ascent() - paint.descent()) / 2f, paint)
            return Triple(bind(empty), null, true)
        }
        fun bindSizes(artwork: Map<Int, Bitmap>): RemoteViews =
            if (android.os.Build.VERSION.SDK_INT >= 31 && artwork.size > 1) {
                RemoteViews(sizes.associate { size ->
                    SizeF(size.width.toFloat(), size.height.toFloat()) to bind(artwork.getValue(size.side))
                })
            } else bind(artwork.getValue(sizes.last().side))

        if (cachedArtwork != null) return Triple(bindSizes(cachedArtwork), cachedArtwork, true)

        val request = if (account != null && avatarSource.url.isNotBlank()) {
            AvatarImages.request(context, account, latest.userUid, avatarSource,
                AvatarImages.bucketPx(FOOTER_AVATAR_DP * sizes.last().scale, density), avatarNetwork)
        } else null
        val frameSettings = if (frame != 0) WidgetFrameRenderer.settings(context) else null
        val overlay = latest.overlay
        val iconUrl = overlay?.iconData.orEmpty().takeIf { overlay?.iconKind == "image" && it.startsWith("https://") }.orEmpty()
        val backgroundUrl = overlay?.backgroundImage.orEmpty()

        fun compose(assets: Triple<Bitmap?, Bitmap?, Bitmap?>): Pair<RemoteViews, Map<Int, Bitmap>> {
            val artwork = sizes.distinctBy { it.side }.associate { size ->
                size.side to renderArtwork(context, latest, checkNotNull(bitmap), size, cap,
                    frame, frameSettings, newCount, assets.first, assets.second, assets.third)
            }
            return bindSizes(artwork) to artwork
        }
        return coroutineScope {
            val avatarJob = async {
                val result = request?.let {
                    try { context.imageLoader.execute(it) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { null }
                }
                AvatarImages.bitmap(result)
            }
            val iconJob = async { loadBitmap(context, iconUrl, 64, avatarNetwork) }
            val backgroundJob = async { loadBitmap(context, backgroundUrl, 512, avatarNetwork) }
            suspend fun snapshot() = Triple(
                if (avatarJob.isCompleted) avatarJob.await() else null,
                if (iconJob.isCompleted) iconJob.await() else null,
                if (backgroundJob.isCompleted) backgroundJob.await() else null
            )
            suspend fun waitForArtwork(timeout: Long) {
                kotlinx.coroutines.withTimeoutOrNull(timeout) {
                    avatarJob.await(); iconJob.await(); backgroundJob.await()
                }
            }
            waitForArtwork(2_000L)
            val initial = snapshot()
            var output = compose(initial)
            // Asset jobs may finish while the first bitmap is being composed.
            // In that case skip the intermediate publication and bind only the enriched one.
            if (avatarNetwork && onFirstArtwork != null &&
                (!avatarJob.isCompleted || !iconJob.isCompleted || !backgroundJob.isCompleted)) {
                onFirstArtwork(output.first, output.second)
                waitForArtwork(5_000L)
            }
            val final = snapshot()
            if (final != initial) output = compose(final)
            // Cancel only after the final snapshot; timeout of await does not
            // cancel the asset jobs themselves, so the second pass reuses I/O.
            avatarJob.cancel(); iconJob.cancel(); backgroundJob.cancel()
            Triple(output.first, output.second, (final.first != null || avatarSource.url.isBlank()) &&
                (iconUrl.isBlank() || final.second != null) && (backgroundUrl.isBlank() || final.third != null))
        }
    }

    private fun renderArtwork(
        context: Context, latest: Moment, bitmap: Bitmap, size: WidgetSize, cap: Int,
        frame: Int, frameSettings: WidgetFrameRenderer.Settings?, newCount: Int,
        realAvatar: Bitmap?, captionIcon: Bitmap?, captionBackground: Bitmap?
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val width = size.side
        val scale = size.scale
        val avatarDp = FOOTER_AVATAR_DP * scale
        val inset = (if (frame == 0) 8f else 11f) * scale
        val gapDp = FOOTER_GAP_DP * scale
        val avatar = realAvatar ?: AvatarFallback.bitmap(
            latest.userName, (avatarDp * density).toInt(), widget = true
        )
        val caption = WidgetCaptionRenderer.render(context, latest,
            (width - 2 * inset - avatarDp - gapDp).coerceAtLeast(1f), scale,
            captionIcon = captionIcon, captionBackground = captionBackground)
        val photo = bitmap
        val physical = (width * density).coerceAtLeast(1f)
        val outputSize = physical.toInt().coerceIn(1, cap)
        val output = Bitmap.createBitmap(outputSize, outputSize, Bitmap.Config.ARGB_8888)
        output.density = context.resources.displayMetrics.densityDpi
        val canvas = android.graphics.Canvas(output)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        val destination = android.graphics.RectF(0f, 0f, outputSize.toFloat(), outputSize.toFloat())
        val ratio = outputSize / physical
        val radius = 24f * density * ratio
        val factor = outputSize.toFloat() / minOf(photo.width, photo.height)
        paint.shader = android.graphics.BitmapShader(photo, android.graphics.Shader.TileMode.CLAMP,
            android.graphics.Shader.TileMode.CLAMP).apply {
            setLocalMatrix(android.graphics.Matrix().apply {
                setScale(factor, factor)
                postTranslate((outputSize - photo.width * factor) / 2f, (outputSize - photo.height * factor) / 2f)
            })
        }
        canvas.drawRoundRect(destination, radius, radius, paint)
        paint.shader = null
        val padding = inset * density * ratio
        val bottom = outputSize - padding
        val avatarSize = avatarDp * density * ratio
        val avatarFactor = avatarSize / minOf(avatar.width, avatar.height)
        val centerX = padding + avatarSize / 2f
        val centerY = bottom - avatarSize / 2f
        paint.shader = android.graphics.BitmapShader(avatar, android.graphics.Shader.TileMode.CLAMP,
            android.graphics.Shader.TileMode.CLAMP).apply {
            setLocalMatrix(android.graphics.Matrix().apply {
                setScale(avatarFactor, avatarFactor)
                postTranslate(centerX - avatar.width * avatarFactor / 2f, centerY - avatar.height * avatarFactor / 2f)
            })
        }
        canvas.drawCircle(centerX, centerY, avatarSize / 2f, paint)
        paint.shader = null
        if (caption != null) {
            val x = padding + avatarSize + gapDp * density * ratio
            canvas.drawBitmap(caption, null, android.graphics.RectF(x, bottom - caption.height * ratio,
                x + caption.width * ratio, bottom), paint)
        }
        if (frameSettings != null) {
            val ring = WidgetFrameRenderer.render(frame, physical, 24f * density, frameSettings, photo)
            canvas.drawBitmap(ring, null, destination, paint)
        }
        if (newCount > 0) {
            val badge = buildCountBadge(context, newCount, scale)
            val badgeInset = 8f * scale * density * ratio
            val w = badge.width * ratio
            canvas.drawBitmap(badge, null, android.graphics.RectF(outputSize - badgeInset - w, badgeInset,
                outputSize - badgeInset, badgeInset + w), paint)
        }
        return output
    }

    // Preview never publishes RemoteViews, updates widget bindings or fetches a feed page.
    internal suspend fun cachedPreview(context: Context, owner: String, selection: String): Bitmap? =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val app = context.applicationContext as LocketXApplication
            val session = app.sessionManager
            val account = app.avatarProfiles.account() ?: return@withContext null
            fun valid() = owner.isNotBlank() && account.uid == owner && session.isLoggedIn &&
                session.currentUser.uid == owner && app.avatarProfiles.isActive(account) && !session.roomCacheClearPending
            if (!valid()) return@withContext null
            val friends = session.getFriends()
            if (selection.isNotBlank() && friends.none { it.uid == selection }) return@withContext null
            val moment = (if (selection.isBlank()) session.getWidgetMoment(owner)
                else app.cache.latestMomentByFriend(selection)) ?: return@withContext null
            val sender = friends.firstOrNull { it.uid == moment.userUid }
            if (moment.groupConversationOnly || (sender == null && moment.userUid != owner) ||
                (selection.isNotBlank() && selection != moment.userUid) ||
                moment.id in deletedIds(session, owner)) return@withContext null
            val size = WidgetSize(150, 150)
            val density = context.resources.displayMetrics.density
            val px = (size.side * density).toInt().coerceIn(1, 512)
            val photo = loadBitmap(context, moment.thumbnailUrl, px) ?: return@withContext null
            val source = app.avatarProfiles.source(account, moment.userUid,
                sender?.avatarUrl.orEmpty().ifBlank { moment.userAvatarUrl })
            val avatar = if (source.url.isBlank()) null else AvatarImages.bitmap(context.imageLoader.execute(
                AvatarImages.request(context, account, moment.userUid, source,
                    AvatarImages.bucketPx(FOOTER_AVATAR_DP * size.scale, density), false)))
            val overlay = moment.overlay
            val icon = overlay?.iconData.orEmpty().takeIf { overlay?.iconKind == "image" && it.startsWith("https://") }.orEmpty()
            val frame = AppearancePrefs.frame(context)
            val result = renderArtwork(context, moment, photo, size, px, frame,
                if (frame == 0) null else WidgetFrameRenderer.settings(context), 0, avatar,
                loadBitmap(context, icon, 64), loadBitmap(context, overlay?.backgroundImage.orEmpty(), 512))
            result.takeIf { valid() && moment.id !in deletedIds(session, owner) }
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
        paint.typeface = com.locket.app.designsystem.theme.FontStylePrefs.widgetTypeface(context, bold = true)
        paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.textSize = size * 0.56f
        val text = if (count > 99) "99+" else count.toString()
        if (paint.measureText(text) > size * 0.68f) {
            paint.textSize *= size * 0.68f / paint.measureText(text)
        }
        canvas.drawText(text, center, center - (paint.ascent() + paint.descent()) / 2f, paint)
        return bitmap
    }

    private suspend fun loadBitmap(context: Context, url: String, size: Int, network: Boolean = false): Bitmap? {
        if (url.isBlank()) return null
        return try {
            // Dung ImageLoader singleton cua app (LocketXApplication):
            // disk cache 250 MB da cau hinh san, anh load tu disk khi mo lai.
            val loader = context.imageLoader
            val request = photoRequest(context, url, size)
                .networkCachePolicy(if (network) CachePolicy.ENABLED else CachePolicy.DISABLED)
                .build()
            val result = loader.execute(request)
            (result.image as? coil3.BitmapImage)?.bitmap
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}

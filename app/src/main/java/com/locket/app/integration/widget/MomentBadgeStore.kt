package com.locket.app.integration.widget

import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import com.locket.app.core.storage.SessionManager
import com.locket.app.core.model.Moment
import com.locket.app.core.network.HistoryCursor
import com.locket.app.core.network.HistoryPage
import com.locket.app.core.network.LocketXApiClient
import com.locket.app.core.network.fetchHistoryPage

/** One account-wide ledger for the History badge and each widget filter. */
internal class MomentBadgeStore(private val session: SessionManager) {
    data class Counts(val owner: String = "", val total: Int = 0, val byFriend: Map<String, Int> = emptyMap()) {
        fun forFriend(uid: String) = if (uid.isBlank()) total else byFriend[uid] ?: 0
    }

    private data class Scan(
        val startedAt: Long,
        val cutoff: Long,
        val cursor: HistoryCursor?,
        val unmatched: Set<String>,
        val partial: Boolean = false,
        val sawRows: Boolean = false
    )

    private data class Post(val author: String, val timestampMs: Long)

    private data class State(
        val checkedAt: Long,
        val posts: Map<String, Post> = emptyMap(), // keyed by canonical ID
        val legacyCounts: Map<String, Int> = emptyMap(),
        val scannedAt: Long = 0L,
        val fullAt: Long = 0L,
        val missingOnce: Set<String> = emptySet(),
        val scan: Scan? = null
    )

    private data class LegacyCount(val checkedAt: Long, val posts: Map<String, Long>)

    private val gson = Gson()
    private val scanLock = Mutex()
    private val _counts = MutableStateFlow(Counts())
    val counts = _counts.asStateFlow()
    private var loadedAccount: Pair<String, Long>? = null
    private var state: State? = null

    private fun active(owner: String) =
        owner.isNotBlank() && session.isLoggedIn && session.currentUser.uid == owner

    @Synchronized
    fun open(owner: String): Long? = load(owner)?.checkedAt

    @Synchronized
    fun acknowledge(owner: String) {
        val current = load(owner) ?: return
        save(owner, State(checkedAt = maxOf(System.currentTimeMillis(), current.checkedAt + 1)))
    }

    @Synchronized
    fun record(owner: String, moments: List<Moment>, deleted: Set<String> = emptySet()) {
        val current = load(owner) ?: return
        val updated = addPosts(owner, current, moments, confirmedDeleted(owner) + deleted)
        if (updated != current) save(owner, updated)
    }

    private fun load(owner: String): State? {
        if (!active(owner)) return null
        val account = owner to session.avatarGeneration
        if (loadedAccount == account) return state
        loadedAccount = account
        val deleted = confirmedDeleted(owner)
        val cleaned = session.readAux(owner, STATE_KEY)?.let { raw ->
            runCatching {
                val stored = gson.fromJson(raw, State::class.java)
                require(stored.checkedAt > 0)
                addPosts(owner, stored, emptyList(), deleted)
            }.getOrNull()
        } ?: addPosts(owner, migrate(owner), emptyList(), deleted)
        save(owner, cleaned)
        return cleaned
    }

    private fun migrate(owner: String): State {
        val baseline = session.readAux(owner, "widget_checked_at_ms")?.toLongOrNull()?.takeIf { it > 0 }
            ?: return State(System.currentTimeMillis())
        val posts = linkedMapOf<String, Post>()
        val legacyCounts = mutableMapOf<String, Int>()
        val selections = listOf("") + session.getFriends().map { it.uid }.filter { it.isNotBlank() }
        for (selection in selections) {
            val old = session.readAux(owner, "widget_count_state:$selection")?.let {
                runCatching { gson.fromJson(it, LegacyCount::class.java) }.getOrNull()
            }
            val cachedPosts = old?.takeIf { it.checkedAt == baseline }?.posts.orEmpty()
            cachedPosts.forEach { (id, timestamp) -> posts[id] = Post(selection, timestamp) }
            val cachedCount = session.readAux(owner, "widget_new_count:$selection")
                ?.takeIf { it.substringBefore(':') == baseline.toString() }?.substringAfter(':')?.toIntOrNull()
            // Very large legacy counts could be persisted without their IDs.
            if (cachedCount != null && cachedCount > cachedPosts.size) legacyCounts[selection] = cachedCount
        }
        return State(baseline, posts, legacyCounts)
    }

    private fun save(owner: String, next: State) {
        if (!active(owner) || loadedAccount != (owner to session.avatarGeneration)) return
        val countsChanged = _counts.value.owner != owner ||
            state?.posts != next.posts || state?.legacyCounts != next.legacyCounts
        state = next
        session.writeAux(owner, STATE_KEY, gson.toJson(next))
        if (countsChanged) {
            val byFriend = next.posts.values.map { it.author }.filter { it.isNotBlank() }.groupingBy { it }.eachCount().toMutableMap()
            for ((selection, count) in next.legacyCounts) {
                if (selection.isNotBlank()) byFriend[selection] = maxOf(byFriend[selection] ?: 0, count)
            }
            _counts.value = Counts(owner, maxOf(next.posts.size, next.legacyCounts[""] ?: 0), byFriend)
        }
    }

    private fun confirmedDeleted(owner: String): Set<String> =
        session.readAux(owner, "confirmed-deleted-moments")?.let {
            runCatching { gson.fromJson(it, Array<String>::class.java).toSet() }.getOrNull()
        }.orEmpty()

    private fun addPosts(owner: String, current: State, moments: List<Moment>, deleted: Set<String>): State {
        val posts = current.posts.toMutableMap()
        val unmatched = current.scan?.unmatched?.toMutableSet()
        val missingOnce = current.missingOnce.toMutableSet()
        for (moment in moments) {
            if (moment.id.isNotBlank() && moment.userUid.isNotBlank() && moment.userUid != owner &&
                !moment.isLocal && moment.timestampMs > current.checkedAt && moment.id !in deleted) {
                posts[moment.id] = Post(moment.userUid, moment.timestampMs)
                unmatched?.remove(moment.id)
                missingOnce.remove(moment.id)
            }
        }
        posts.keys.removeAll(deleted)
        unmatched?.removeAll(deleted)
        missingOnce.removeAll(deleted)
        return current.copy(
            posts = posts, missingOnce = missingOnce,
            scan = current.scan?.let { it.copy(unmatched = checkNotNull(unmatched)) }
        )
    }

    /**
     * Resume at the last persisted cursor on the next existing sync event.
     * Corroborate absence in two complete, nonempty scans covering the ID.
     * Explicit tombstones take effect immediately.
     */
    suspend fun scan(
        api: LocketXApiClient,
        owner: String,
        firstPage: HistoryPage? = null,
        unchanged: Boolean = false
    ) {
        if (!scanLock.tryLock()) return
        try {
            val account = owner to session.avatarGeneration
            val started = synchronized(this) {
                val initial = load(owner) ?: return
                val now = System.currentTimeMillis()
                if (initial.scan == null && initial.missingOnce.isEmpty() && unchanged &&
                    now - initial.scannedAt in 0 until RECHECK_MS && now - initial.fullAt in 0 until FULL_MS) return
                val overlapCutoff = maxOf(initial.checkedAt, initial.scannedAt - OVERLAP_MS)
                val suspectCutoff = initial.missingOnce.minOfOrNull { initial.posts.getValue(it).timestampMs - 1 }
                val cutoff = if (now - initial.fullAt in 0 until FULL_MS)
                    minOf(overlapCutoff, suspectCutoff ?: overlapCutoff) else initial.checkedAt
                val scan = initial.scan ?: Scan(
                    now, cutoff, null,
                    initial.posts.filterValues { it.timestampMs in (cutoff + 1)..now }.keys
                ).also { save(owner, initial.copy(scan = it)) }
                initial.checkedAt to scan
            }
            val (checkedAt, firstScan) = started
            var cursor = firstScan.cursor
            val visited = hashSetOf(cursor)
            repeat(PAGES_PER_EVENT) { index ->
                if (!active(owner) || account.second != session.avatarGeneration) return
                val page = (if (index == 0 && cursor == null) firstPage else null)
                    ?: api.fetchHistoryPage(pageToken = cursor).getOrNull() ?: return
                val nextCursor = page.nextPageToken
                val reachedCutoff = page.moments.any { it.timestampMs <= firstScan.cutoff }
                val repeated = nextCursor != null && !visited.add(nextCursor)
                val ended = reachedCutoff || nextCursor == null || repeated
                synchronized(this) {
                    val current = load(owner)
                    if (current == null || loadedAccount != account || current.checkedAt != checkedAt) return
                    val updated = addPosts(owner, current, page.moments, confirmedDeleted(owner))
                    val progress = checkNotNull(updated.scan).let {
                        it.copy(cursor = nextCursor, partial = it.partial || page.partial || repeated,
                            sawRows = it.sawRows || page.moments.isNotEmpty())
                    }
                    val reconciled = when {
                        !ended -> updated.copy(scan = progress)
                        progress.partial || !progress.sawRows -> updated.copy(scan = null)
                        else -> {
                            val full = progress.cutoff == checkedAt
                            val confirmedAbsent = updated.missingOnce.intersect(progress.unmatched)
                            updated.copy(
                                posts = updated.posts - confirmedAbsent,
                                missingOnce = (updated.missingOnce + progress.unmatched) - confirmedAbsent,
                                legacyCounts = if (full) emptyMap() else updated.legacyCounts,
                                scan = null,
                                scannedAt = progress.startedAt,
                                fullAt = if (full) progress.startedAt else updated.fullAt
                            )
                        }
                    }
                    if (reconciled != current) save(owner, reconciled)
                }
                if (ended) return
                cursor = nextCursor
            }
        } finally {
            scanLock.unlock()
        }
    }

    private companion object {
        const val STATE_KEY = "moment_badge_state"
        const val PAGES_PER_EVENT = 4
        const val RECHECK_MS = 30 * 60 * 1000L
        const val OVERLAP_MS = 60 * 60 * 1000L
        const val FULL_MS = 24 * 60 * 60 * 1000L
    }
}

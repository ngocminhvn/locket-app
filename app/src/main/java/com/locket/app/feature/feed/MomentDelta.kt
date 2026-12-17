package com.locket.app.feature.feed
import com.locket.app.core.model.Moment
import com.locket.app.core.model.reconcileFields


internal data class MomentDelta(val moments: List<Moment>, val upserts: List<Moment>, val deleted: Set<String>)

internal val momentOrder = compareByDescending<Moment> { it.timestampSeconds }.thenByDescending { it.id }

/** The cache snapshot is ordered by timestamp and ID. Only incoming rows need reconciliation. */
internal fun mergeMomentDelta(
    current: List<Moment>,
    incoming: List<Moment>,
    tombstones: Set<String>,
    blockedIds: Set<String>,
    hiddenOwners: Set<String>,
    persisted: Map<String, Moment> = emptyMap()
): MomentDelta {
    val patches = LinkedHashMap<String, MutableList<Moment>>()
    for (row in incoming) {
        if (row.id.isNotBlank() && row.id !in blockedIds) {
            patches.getOrPut(row.id) { ArrayList(1) }.add(row)
        }
    }
    val deleted = HashSet(tombstones)
    val changes = HashMap<Int, Moment?>()
    val ordered = ArrayList<Moment>()
    val upserts = ArrayList<Moment>()
    for ((index, old) in current.withIndex()) {
        val updates = patches.remove(old.id)
        val next = updates?.fold(old) { prev, patch -> patch.reconcileFields(prev) } ?: old
        if (old.id in blockedIds || next.userUid in hiddenOwners || next.groupConversationOnly) {
            changes[index] = null
            deleted.add(old.id)
        } else if (next != old) {
            upserts.add(next)
            if (old.timestampSeconds == next.timestampSeconds) changes[index] = next
            else {
                changes[index] = null
                ordered.add(next)
            }
        }
    }
    for (updates in patches.values) {
        var next = persisted[updates.first().id]
        for (patch in updates) {
            val old = next
            val reconciled = patch.reconcileFields(old)
            next = if (old != null && old.userUid == patch.userUid) {
                val name = reconciled.userName.takeUnless { it.isBlank() || it == patch.userUid } ?: old.userName
                val avatar = reconciled.userAvatarUrl.ifBlank { old.userAvatarUrl }
                if (name != reconciled.userName || avatar != reconciled.userAvatarUrl) {
                    reconciled.copy(userName = name, userAvatarUrl = avatar).decodedFrom(reconciled)
                } else reconciled
            } else reconciled
        }
        val row = checkNotNull(next)
        if (row.groupConversationOnly) { deleted.add(row.id) }
        else if (row.userUid !in hiddenOwners) {
            ordered.add(row)
            upserts.add(row)
        }
    }
    if (upserts.isEmpty() && changes.isEmpty()) return MomentDelta(current, upserts, deleted)
    ordered.sortWith(momentOrder)
    val result = ArrayList<Moment>(current.size + ordered.size)
    var cursor = 0
    for ((index, old) in current.withIndex()) {
        val row = changes.getOrDefault(index, old) ?: continue
        while (cursor < ordered.size && momentOrder.compare(ordered[cursor], row) < 0) {
            result.add(ordered[cursor++])
        }
        result.add(row)
    }
    while (cursor < ordered.size) result.add(ordered[cursor++])
    return MomentDelta(result, upserts, deleted)
}

/** Main-thread bookkeeping. An in-flight REST page must not overwrite newer Listen events. */
internal class MomentReadFence {
    private val reads = ArrayList<MutableSet<String>>(3)

    suspend fun <T> track(block: suspend (Set<String>) -> T): T {
        val outdated = HashSet<String>()
        reads.add(outdated)
        return try {
            block(outdated)
        } finally {
            val index = reads.indexOfFirst { it === outdated }
            reads.removeAt(index)
        }
    }

    fun invalidate(moments: List<Moment>, deleted: Set<String>) {
        for (read in reads) {
            moments.mapTo(read) { it.id }
            read.addAll(deleted)
        }
    }
}

package com.locket.app.feature.feed

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentHashMapOf
import kotlinx.collections.immutable.toPersistentList
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import com.locket.app.core.model.Moment
import com.locket.app.feature.chat.ChatMomentAttachment
import com.locket.app.feature.chat.ChatThumbnailKey
import com.locket.app.feature.chat.chatThumbnailKey

/** Immutable snapshots share untouched keys and buckets across updates. Room owns the full history. */
internal class MomentIndex(
    val zone: ZoneId,
    private val ids: PersistentMap<String, Moment> = persistentHashMapOf(),
    private val owners: PersistentMap<String, List<Moment>> = persistentHashMapOf(),
    private val days: PersistentMap<Day, List<Moment>> = persistentHashMapOf(),
    private val urls: PersistentMap<String, List<Moment>> = persistentHashMapOf(),
    private val objects: PersistentMap<ChatThumbnailKey, List<Moment>> = persistentHashMapOf()
) {
    internal data class Day(val owner: String, val date: LocalDate)

    operator fun get(id: String): Moment? = ids[id]
    fun byOwner(owner: String): List<Moment> = owners[owner].orEmpty()
    fun onDay(owner: String, date: LocalDate): Moment? = days[Day(owner, date)]?.firstOrNull()
    fun oldestDay(owner: String): LocalDate? = byOwner(owner).lastOrNull()?.let { day(it.timestampSeconds) }

    fun resolve(replyId: String?, thumbnailUrl: String?, cold: Moment? = null): ChatMomentAttachment {
        val key = chatThumbnailKey(thumbnailUrl)
        fun Moment.matchesOwner() = userUid.isNotBlank() && (key == null || key.owner == userUid)
        val linked = replyId?.let { (ids[it] ?: cold?.takeIf { row -> row.id == it })?.takeIf { it.matchesOwner() } }
            ?: thumbnailUrl?.let { urls[it]?.lastOrNull { row -> row.matchesOwner() } }
            ?: key?.let { objects[it]?.lastOrNull { row -> row.matchesOwner() } }
        return ChatMomentAttachment(linked?.userUid ?: key?.owner, linked)
    }

    fun update(upserts: List<Moment>, deleted: Set<String>): MomentIndex {
        if (upserts.isEmpty() && deleted.isEmpty()) return this
        val affected = HashSet(deleted)
        upserts.mapTo(affected) { it.id }
        val removed = affected.mapNotNull { ids[it] }
        val nextIds = ids.builder().apply {
            for (id in deleted) remove(id)
            for (row in upserts) put(row.id, row)
        }.build()
        return MomentIndex(
            zone, nextIds,
            owners.updateBuckets(affected, removed, upserts) { it.userUid },
            days.updateBuckets(affected, removed, upserts) { Day(it.userUid, day(it.timestampSeconds)) },
            urls.updateBuckets(affected, removed, upserts) { it.thumbnailUrl.takeIf(String::isNotBlank) },
            objects.updateBuckets(affected, removed, upserts) { chatThumbnailKey(it.thumbnailUrl) }
        )
    }

    fun withZone(next: ZoneId): MomentIndex {
        if (next == zone) return this
        val regrouped = persistentHashMapOf<Day, List<Moment>>().builder()
        for ((key, rows) in ids.values.groupBy {
            Day(it.userUid, Instant.ofEpochSecond(it.timestampSeconds).atZone(next).toLocalDate())
        }) regrouped[key] = rows.sortedWith(momentOrder).toPersistentList()
        return MomentIndex(next, ids, owners, regrouped.build(), urls, objects)
    }

    private fun day(seconds: Long): LocalDate = Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate()

    private fun <K> PersistentMap<K, List<Moment>>.updateBuckets(
        affected: Set<String>, removed: List<Moment>, upserts: List<Moment>, key: (Moment) -> K?
    ): PersistentMap<K, List<Moment>> {
        val old = removed.singleOrNull()
        val updated = upserts.singleOrNull()
        if (affected.size == 1 && old != null && updated != null &&
            old.id == updated.id && old.timestampSeconds == updated.timestampSeconds) {
            val bucket = key(old)
            val newBucket = key(updated)
            if (bucket == null && newBucket == null) return this
            if (bucket != null && bucket == newBucket) {
                val rows = get(bucket) as? PersistentList<Moment>
                val position = rows?.binarySearch(old, momentOrder) ?: -1
                if (rows != null && position >= 0) {
                    return putting(bucket, rows.replacingAt(position, updated))
                }
            }
        }
        val added = upserts.mapNotNull { row -> key(row)?.let { it to row } }.groupBy({ it.first }, { it.second })
        val changedKeys = removed.mapNotNullTo(HashSet(), key)
        changedKeys.addAll(added.keys)
        if (changedKeys.isEmpty()) return this
        val next = builder()
        for (bucket in changedKeys) {
            val rows = get(bucket).orEmpty().filterNot { it.id in affected } + added[bucket].orEmpty()
            if (rows.isEmpty()) next.remove(bucket) else next[bucket] = rows.sortedWith(momentOrder).toPersistentList()
        }
        return next.build()
    }
}

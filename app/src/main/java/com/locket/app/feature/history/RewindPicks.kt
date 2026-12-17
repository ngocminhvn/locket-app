package com.locket.app.feature.history

import java.time.YearMonth
import java.time.ZoneId
import com.locket.app.core.model.Moment

internal const val REWIND_MAX_MOMENTS = 120

internal fun rewindMonthRange(month: YearMonth, zone: ZoneId): Pair<Long, Long> =
    month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli() to
        month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()

// Local bounded selection. Server sampling is non-deterministic and may exceed count.
internal fun finalizeRewindPicks(rows: List<Moment>, owner: String, start: Long, end: Long,
    count: Int = REWIND_MAX_MOMENTS): List<Moment> {
    require(count > 0)
    val candidates = rows.filter {
        !it.isLocal && it.id.isNotBlank() && it.userUid.isNotBlank() &&
            (it.thumbnailUrl.isNotBlank() || !it.videoUrl.isNullOrBlank()) &&
            it.timestampSeconds >= start / 1000 && it.timestampSeconds < end / 1000
    }.distinctBy { it.id }.sortedWith(compareBy<Moment> { it.timestampSeconds }.thenBy { it.id })
    val own = candidates.filter { it.userUid == owner }
    val others = candidates.filter { it.userUid != owner }
    val ownCount = minOf(own.size, maxOf(count / 2, count - others.size))
    fun spread(source: List<Moment>, limit: Int): List<Moment> = when {
        limit <= 0 -> emptyList()
        source.size <= limit -> source
        limit == 1 -> listOf(source[source.size / 2])
        else -> List(limit) { i -> source[(i.toLong() * (source.lastIndex) / (limit - 1)).toInt()] }
    }
    return (spread(own, ownCount) + spread(others, count - ownCount))
        .sortedWith(compareBy<Moment> { it.timestampSeconds }.thenBy { it.id })
}

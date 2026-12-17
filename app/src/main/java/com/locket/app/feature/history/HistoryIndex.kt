package com.locket.app.feature.history

import java.time.LocalDate
import java.time.YearMonth
import com.locket.app.core.model.Moment
import com.locket.app.feature.feed.MomentIndex

internal class HistoryIndex(private val index: MomentIndex, private val owner: String) {
    val moments: List<Moment> get() = index.byOwner(owner)
    val oldestMonth: YearMonth? get() = index.oldestDay(owner)?.let(YearMonth::from)

    fun moment(year: Int, month: Int, day: Int): Moment? =
        if (day in 1..YearMonth.of(year, month).lengthOfMonth()) index.onDay(owner, LocalDate.of(year, month, day)) else null
}

internal fun historyPhotos(history: List<Moment>, selected: Moment): List<Moment> {
    val seen = HashSet<String>()
    val photos = ArrayList<Moment>(history.size + 1)
    var sorted = true
    for (photo in history) {
        if (!seen.add(photo.id)) continue
        if (photos.lastOrNull()?.let { it.timestampSeconds < photo.timestampSeconds } == true) sorted = false
        photos.add(photo)
    }
    if (seen.add(selected.id)) {
        if (photos.lastOrNull()?.let { it.timestampSeconds < selected.timestampSeconds } == true) sorted = false
        photos.add(selected)
    }
    if (!sorted) photos.sortByDescending { it.timestampSeconds }
    return photos
}

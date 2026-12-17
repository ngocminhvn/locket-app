package com.locket.app.feature.streak

import java.time.LocalDate

/** Only offer the single missed day supported by live verification. */
internal fun streakRecoveryDate(today: LocalDate, count: Int, lastUpdated: LocalDate?): Int? {
    if (count <= 0 || lastUpdated != today.minusDays(2)) return null
    val date = today.minusDays(1)
    return date.year * 10000 + date.monthValue * 100 + date.dayOfMonth
}

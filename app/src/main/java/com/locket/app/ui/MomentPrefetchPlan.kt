package com.locket.app.ui

import com.locket.app.model.Moment

internal data class MomentPrefetchWindow(val photos: List<String>, val video: String?)

/** The target has priority, then the current item and the nearest items in the scroll direction. */
internal fun momentPrefetchOrder(size: Int, current: Int, target: Int, forward: Boolean): List<Int> {
    val step = if (forward) 1 else -1
    return buildList {
        add(target)
        add(current)
        for (offset in 1..4) add(current + step * offset)
        for (offset in 1..3) add(current - step * offset)
    }.distinct().filter { it in 0 until size }
}

internal fun momentPrefetchWindow(
    moments: List<Moment>, current: Int, target: Int, forward: Boolean
): MomentPrefetchWindow {
    val order = momentPrefetchOrder(moments.size, current, target, forward)
    return MomentPrefetchWindow(
        photos = order.map { moments[it].thumbnailUrl }.filter(String::isNotBlank).distinct(),
        video = order.firstNotNullOfOrNull { index ->
            moments[index].videoUrl?.takeIf { index != current && it.isNotBlank() }
        }
    )
}

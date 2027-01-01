package com.locket.app.feature.moment

import androidx.compose.animation.core.tween
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.locket.app.core.model.Moment

// Use the order the user saw, even if new moments arrived during the request.
internal fun deletionNeighbour(before: List<Moment>, removed: String, live: List<Moment>): Int? {
    val index = before.indexOfFirst { it.id == removed }
    if (index < 0) return null
    val ids = live.mapTo(HashSet()) { it.id }
    for (i in index + 1 until before.size) if (before[i].id in ids) return i
    for (i in index - 1 downTo 0) if (before[i].id in ids) return i
    return null
}

// Keep the outgoing page mounted until the server acknowledges and the slide finishes.
internal class MomentDeletion {
    private var before by mutableStateOf<List<Moment>?>(null)
    private var confirmed by mutableStateOf<String?>(null)
    val busy get() = before != null

    fun pages(live: List<Moment>) = before ?: live

    fun begin(pages: List<Moment>) { before = pages }
    fun success(id: String) { confirmed = id }
    fun clear() {
        before = null
        confirmed = null
    }

    @Composable
    fun FollowDeletion(pager: PagerState, live: List<Moment>, offset: Int) {
        val latest by rememberUpdatedState(live)
        val removed = confirmed ?: return
        val snapshot = before ?: return
        val published = live.none { it.id == removed }
        LaunchedEffect(removed, published) {
            if (!published) return@LaunchedEffect
            val neighbour = deletionNeighbour(snapshot, removed, latest)
            val target = neighbour?.let { snapshot[it].id }
            try {
                if (neighbour != null) {
                    pager.animateScrollToPage(neighbour + offset, animationSpec = tween(220))
                }
            } finally {
                // Rebase the pager before its next measure, including the feed's camera page.
                val index = latest.indexOfFirst { it.id == target }
                if (latest.isNotEmpty()) pager.requestScrollToPage(index.coerceAtLeast(0) + offset)
                clear()
            }
        }
    }
}

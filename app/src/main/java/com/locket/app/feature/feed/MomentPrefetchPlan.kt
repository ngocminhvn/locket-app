package com.locket.app.feature.feed
import com.locket.app.core.model.Moment


internal data class MomentPrefetchWindow(
    val photos: List<String>,
    val video: String?,
    val diskPhotos: List<String> = emptyList()
)

/** Prioritize the likely destination, then its nearest neighbors. */
internal fun momentPrefetchOrder(size: Int, current: Int, target: Int, forward: Boolean): List<Int> {
    val step = if (forward) 1 else -1
    return buildList {
        add(target)
        for (offset in 1..3) {
            add(current + step * offset)
            add(current - step * offset)
        }
    }.distinct().filter { it in 0 until size && it != current }
}

internal fun momentPrefetchWindow(
    moments: List<Moment>, current: Int, target: Int, forward: Boolean
): MomentPrefetchWindow {
    val order = momentPrefetchOrder(moments.size, current, target, forward)
    val visibleUrl = moments.getOrNull(current)?.thumbnailUrl
    val urls = order.map { moments[it].thumbnailUrl }
        .filter { it.isNotBlank() && it != visibleUrl }.distinct()
    return MomentPrefetchWindow(
        photos = urls.take(2),
        video = order.firstNotNullOfOrNull { index ->
            moments[index].videoUrl?.takeIf { it.isNotBlank() }
        },
        diskPhotos = urls.drop(2).take(4)
    )
}

/** Two images per nearby offscreen Rollcall post, in priority order. */
internal fun rollcallDiskPrefetchUrls(
    posts: List<List<String>>, first: Int, last: Int, currentUrls: List<String> = emptyList()
): List<String> {
    if (first < 0 || last < first || last >= posts.size) return emptyList()
    val visible = (first..last).flatMap { posts[it].take(2) }.toSet()
    val nearby = listOf(last + 1, first - 1, last + 2, first - 2)
        .flatMap { posts.getOrNull(it).orEmpty().take(2) }
    return (nearby + currentUrls.take(2))
        .filter { it.startsWith("https://") && it !in visible }.distinct().take(10)
}

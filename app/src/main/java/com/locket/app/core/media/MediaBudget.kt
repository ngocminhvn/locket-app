package com.locket.app.core.media

internal data class MediaBudget(val imageMiB: Int, val videoMiB: Int) {
    val imageBytes get() = imageMiB * 1024L * 1024L
    val videoBytes get() = videoMiB * 1024L * 1024L
}

// Sample free space when opening a disk cache, never in the image or playback loop.
internal fun mediaBudget(availableBytes: Long): MediaBudget = when (availableBytes / (1024L * 1024 * 1024)) {
    0L -> MediaBudget(64, 32)
    in 1L..2L -> MediaBudget(128, 64)
    in 3L..7L -> MediaBudget(192, 96)
    else -> MediaBudget(250, 128)
}

internal fun avatarConcurrency(lowRam: Boolean, memoryClass: Int): Int = when {
    lowRam || memoryClass < 192 -> 2
    memoryClass < 256 -> 3
    else -> 4
}

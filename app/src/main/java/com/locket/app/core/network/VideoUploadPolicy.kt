package com.locket.app.core.network

internal object VideoUploadPolicy {
    const val TARGET_BYTES = 6L * 1024 * 1024
    const val CHUNK_BYTES = 1024 * 1024
    const val MIN_GRANULARITY = 256 * 1024

    // Target, not an asserted server limit. Reserve space for AAC and mux overhead.
    fun bitrate(bytes: Long, durationMs: Long): Int? {
        if (bytes <= TARGET_BYTES || durationMs !in 1..20_000L) return null
        return ((TARGET_BYTES * 8 * 950 / durationMs) - 160_000)
            .coerceIn(250_000L, 12_000_000L).toInt()
    }

    fun nextChunk(offset: Long, total: Long, granularity: Int): Int {
        require(offset in 0..total && total in 1..100_000_000L)
        require(granularity in MIN_GRANULARITY..CHUNK_BYTES && CHUNK_BYTES % granularity == 0)
        require(offset == total || offset % granularity == 0L)
        return minOf(CHUNK_BYTES.toLong(), total - offset).toInt()
    }

    fun acknowledged(value: String?, total: Long): Long {
        val offset = value?.toLongOrNull() ?: error("Thiếu offset từ Storage")
        require(offset in 0..total) { "Offset Storage không hợp lệ" }
        return offset
    }
}

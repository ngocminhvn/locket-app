package com.locket.app.storage

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import android.net.Uri
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.BitmapImage
import coil3.Extras
import coil3.fetch.SourceFetchResult
import coil3.request.allowHardware
import coil3.request.crossfade
import okio.FileSystem
import coil3.imageLoader
import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import com.locket.app.LocketApplication
import kotlinx.coroutines.sync.Mutex
import okio.Buffer
import okio.ByteString
import kotlinx.coroutines.sync.withLock
import kotlin.math.ceil

internal object AvatarImages {
    private data class RequestTag(
        val account: AvatarProfiles.Account, val uid: String, val source: AvatarProfiles.Source
    )

    private val requestTagKey = Extras.Key<RequestTag?>(null)

    fun bucketPx(displayDp: Float, density: Float): Int =
        ceil((if (displayDp <= 64f) 64f else maxOf(128f, displayDp)) * density)
            .toInt().coerceAtLeast(1)

    // Friend avatars are keyed by uid, never by URL: the same friend arrives
    // with different signed URL strings from different endpoints, and a
    // URL-keyed disk cache missed (network fetch) on every screen change and
    // every cold start. A genuinely changed avatar invalidates these keys
    // from AvatarProfiles.record. Own avatar keeps model-keyed caching.
    private fun diskKey(account: AvatarProfiles.Account, uid: String) =
        "avatar:${account.uid}:$uid"
    private fun memoryKey(account: AvatarProfiles.Account, uid: String, size: Int) =
        "avatar:${account.uid}:$uid:$size"

    /** Whether a friend avatar is already on disk, without decoding it. */
    fun hasDiskCache(account: AvatarProfiles.Account, uid: String): Boolean =
        runCatching {
            LocketApplication.instance.imageLoader.diskCache
                ?.openSnapshot(diskKey(account, uid))?.use { true } ?: false
        }.getOrDefault(false)

    fun request(
        context: Context,
        account: AvatarProfiles.Account,
        uid: String,
        source: AvatarProfiles.Source,
        size: Int,
        network: Boolean = true
    ): ImageRequest {
        val app = context.applicationContext as LocketApplication
        val own = source.url.isNotBlank() && uid == account.uid
        val snapshot = if (own) app.ownAvatarStore.snapshot.value?.takeIf {
            it.owner == account.uid && it.requestedUrl == source.url
        } else null
        val file = snapshot?.file?.takeIf { it.isFile }
        // Let OwnAvatarStore finish its initial read before falling back to the URL.
        val model = file ?: source.url.takeIf { it.isNotBlank() && snapshot?.loading != true }
        return ImageRequest.Builder(context)
            .data(model)
            .size(size, size)
            .precision(Precision.EXACT)
            .scale(Scale.FILL)
            .allowHardware(false) // Also drawn into the widget's software Canvas.
            .crossfade(false)
            .networkCachePolicy(if (network) CachePolicy.ENABLED else CachePolicy.DISABLED)
            .apply {
                if (own) {
                    if (model != null) memoryCacheKey("avatar:${account.uid}:own:$size:$model")
                    if (model is String) diskCacheKey("avatar:${account.uid}:own:$model")
                } else if (model is String) {
                    memoryCacheKey(memoryKey(account, uid, size))
                    diskCacheKey(diskKey(account, uid))
                }
                extras[requestTagKey] = RequestTag(account, uid, source)
            }
            .build()
    }

    fun bitmap(result: ImageResult?) = (result?.image as? BitmapImage)?.bitmap

    /**
     * Decoded friend avatars kept resident outside Coil's shared memory cache,
     * where full-size moment photos evict them. 64 entries at the usual
     * 192 px bucket is roughly 9 MB worst case, about 4 MB for 25 friends.
     * Keyed by account generation so an account switch never serves the
     * previous account's avatars; cleared on logout as well.
     */
    private class Retained(val url: String, val bitmap: Bitmap)

    private val retained = LruCache<String, Retained>(64)

    private fun retainedKey(account: AvatarProfiles.Account, uid: String, size: Int) =
        "avatar:${account.uid}:${account.generation}:$uid:$size"

    fun retainedBitmap(account: AvatarProfiles.Account, uid: String, size: Int): Bitmap? =
        retained.get(retainedKey(account, uid, size))?.bitmap

    fun retainedUrl(account: AvatarProfiles.Account, uid: String, size: Int): String? =
        retained.get(retainedKey(account, uid, size))?.url

    fun retain(
        account: AvatarProfiles.Account, uid: String,
        source: AvatarProfiles.Source, size: Int, result: ImageResult?
    ) {
        val bitmap = bitmap(result) ?: return
        if (source.url.isNotBlank()) {
            retained.put(retainedKey(account, uid, size), Retained(source.url, bitmap))
        }
    }

    fun clearRetained() = retained.evictAll()

    /** Drop every cached copy of one friend avatar after its URL changes. */
    fun invalidate(account: AvatarProfiles.Account, uid: String) {
        val prefix = "avatar:${account.uid}:${account.generation}:$uid:"
        retained.snapshot().keys.filter { it.startsWith(prefix) }
            .forEach { retained.remove(it) }
        val loader = LocketApplication.instance.imageLoader
        loader.diskCache?.remove(diskKey(account, uid))
        // Bucket sizes are 64dp and 128dp at the device density; clear a
        // generous range of exact keys rather than tracking which were used.
        for (size in 48..512 step 16) {
            loader.memoryCache?.remove(coil3.memory.MemoryCache.Key(memoryKey(account, uid, size)))
        }
    }

    /** Coil checks memory/disk independently in each request on simultaneous misses. */
    class SingleFlight(private val profiles: AvatarProfiles) : Interceptor {
        private class Flight {
            val mutex = Mutex()
            var users = 0
            var completed = false
            var failure: Throwable? = null
            var diskKey: String? = null
            var bytes: ByteString? = null
            var mimeType: String? = null
        }

        private val flights = mutableMapOf<String, Flight>()

        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            val request = chain.request
            val tag = request.extras[requestTagKey] ?: return chain.proceed()
            fun valid() = profiles.isActive(tag.account)
            fun stale() = ErrorResult(null, request, IllegalStateException("Inactive avatar request"))
            if (!valid()) return stale()
            val key = request.diskCacheKey?.takeIf { request.data is String }
            val result = if (key == null) chain.proceed() else {
                val flight = synchronized(flights) {
                    flights.getOrPut(key) { Flight() }.also { it.users++ }
                }
                try {
                    flight.mutex.withLock {
                        if (!valid()) return@withLock stale()
                        load(chain, flight)
                    }
                } finally {
                    synchronized(flights) {
                        if (--flight.users == 0) flights.remove(key)
                    }
                }
            }
            return if (valid()) result else stale()
        }

        @OptIn(ExperimentalCoilApi::class)
        private suspend fun load(chain: Interceptor.Chain, flight: Flight): ImageResult {
            val request = chain.request
            if (flight.completed || flight.bytes != null) {
                val cachedRequest = request.newBuilder().networkCachePolicy(CachePolicy.DISABLED)
                val bytes = flight.bytes
                val diskKey = flight.diskKey
                if (bytes != null || diskKey != null) {
                    cachedRequest.fetcherFactory(Fetcher.Factory<Uri> { _, options, loader ->
                        Fetcher {
                            if (bytes != null) {
                                SourceFetchResult(ImageSource(Buffer().write(bytes), FileSystem.SYSTEM),
                                    flight.mimeType, DataSource.MEMORY)
                            } else {
                                val disk = loader.diskCache
                                val snapshot = disk?.openSnapshot(checkNotNull(diskKey))
                                snapshot?.let {
                                    SourceFetchResult(ImageSource(it.data, disk.fileSystem, diskKey, it),
                                        flight.mimeType, DataSource.DISK)
                                }
                            }
                        }
                    })
                }
                val cached = chain.withRequest(cachedRequest.build()).proceed()
                if (cached is SuccessResult || !request.networkCachePolicy.readEnabled) return cached
                flight.failure?.let { return ErrorResult(null, request, it) }
            }
            if (!request.networkCachePolicy.readEnabled) return chain.proceed()

            val capture = Fetcher.Factory<Uri> { data, options, loader ->
                val delegate = loader.components.newFetcher(data, options, loader)?.first
                delegate?.let {
                    Fetcher {
                        val fetched = delegate.fetch()
                        // Coil already shares disk-backed bytes. For an uncacheable response,
                        // keep only a bounded copy while concurrent consumers are still present.
                        if (fetched is SourceFetchResult) flight.mimeType = fetched.mimeType
                        if (fetched is SourceFetchResult && fetched.dataSource == DataSource.NETWORK &&
                            fetched.source.fileOrNull() == null) {
                            try {
                                val peek = fetched.source.source().peek()
                                if (!peek.request(MAX_SHARED_BYTES + 1)) {
                                    flight.bytes = peek.readByteString()
                                }
                            } catch (error: Throwable) {
                                fetched.source.close()
                                throw error
                            }
                        }
                        fetched
                    }
                }
            }
            val result = chain.withRequest(request.newBuilder().fetcherFactory(capture).build()).proceed()
            flight.completed = true
            flight.diskKey = (result as? SuccessResult)?.diskCacheKey
            flight.failure = (result as? ErrorResult)?.throwable
            return result
        }

        private companion object {
            const val MAX_SHARED_BYTES = 4L * 1024 * 1024
        }
    }
}

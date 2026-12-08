package com.locket.app.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import android.net.Uri
import coil.annotation.ExperimentalCoilApi
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.intercept.Interceptor
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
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

    fun bucketPx(displayDp: Float, density: Float): Int =
        ceil((if (displayDp <= 64f) 64f else maxOf(128f, displayDp)) * density)
            .toInt().coerceAtLeast(1)

    private fun diskKey(account: AvatarProfiles.Account, url: String) = "avatar:${account.uid}:$url"
    private fun memoryKey(account: AvatarProfiles.Account, model: Any, size: Int) =
        "avatar:${account.uid}:$size:$model"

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
                if (model != null) memoryCacheKey(memoryKey(account, model, size))
                if (model is String) diskCacheKey(diskKey(account, model))
                tag(RequestTag::class.java, RequestTag(account, uid, source))
            }
            .build()
    }

    fun bitmap(result: ImageResult?) = (result?.drawable as? BitmapDrawable)?.bitmap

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

    /** Coil 2.7 checks memory/disk independently in each request on simultaneous misses. */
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
            val tag = request.tags.tag(RequestTag::class.java) ?: return chain.proceed(request)
            fun valid() = profiles.isActive(tag.account) &&
                profiles.source(tag.account, tag.uid, tag.source.url).url == tag.source.url
            fun stale() = ErrorResult(null, request, IllegalStateException("Inactive avatar request"))
            if (!valid()) return stale()
            val key = request.diskCacheKey?.takeIf { request.data is String }
            val result = if (key == null) chain.proceed(request) else {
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
                                SourceResult(ImageSource(Buffer().write(bytes), options.context),
                                    flight.mimeType, DataSource.MEMORY)
                            } else {
                                val disk = loader.diskCache
                                val snapshot = disk?.openSnapshot(checkNotNull(diskKey))
                                snapshot?.let {
                                    SourceResult(ImageSource(it.data, disk.fileSystem, diskKey, it),
                                        flight.mimeType, DataSource.DISK)
                                }
                            }
                        }
                    })
                }
                val cached = chain.proceed(cachedRequest.build())
                if (cached is SuccessResult || !request.networkCachePolicy.readEnabled) return cached
                flight.failure?.let { return ErrorResult(null, request, it) }
            }
            if (!request.networkCachePolicy.readEnabled) return chain.proceed(request)

            val capture = Fetcher.Factory<Uri> { data, options, loader ->
                val delegate = loader.components.newFetcher(data, options, loader)?.first
                delegate?.let {
                    Fetcher {
                        val fetched = delegate.fetch()
                        // Coil already shares disk-backed bytes. For an uncacheable response,
                        // keep only a bounded copy while concurrent consumers are still present.
                        if (fetched is SourceResult) flight.mimeType = fetched.mimeType
                        if (fetched is SourceResult && fetched.dataSource == DataSource.NETWORK &&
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
            val result = chain.proceed(request.newBuilder().fetcherFactory(capture).build())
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

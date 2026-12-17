package com.locket.app.core.storage

import android.content.Context
import android.graphics.BitmapFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import com.locket.app.core.storage.SessionManager

/**
 * Only the signed-in account's own avatar is persisted outside Coil's evictable cache.
 * Server validators are kept with the original image bytes. An unsuccessful refresh
 * must not remove the last verified image.
 */
internal class OwnAvatarStore(private val context: Context, private val session: SessionManager) {
    data class Snapshot(val owner: String, val requestedUrl: String, val file: File?, val loading: Boolean)
    private val _snapshot = MutableStateFlow<Snapshot?>(
        session.currentUser.takeIf { session.isLoggedIn && it.uid.isNotBlank() && it.profilePictureUrl.isNotBlank() }
            ?.let { Snapshot(it.uid, it.profilePictureUrl, null, true) }
    )
    val snapshot = _snapshot.asStateFlow()
    private val lock = Mutex()
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS).build()
    private val directory = File(context.noBackupFilesDir, "own-avatar")
    private val prefs = context.getSharedPreferences("own_avatar", Context.MODE_PRIVATE)
    private var lastCheckedOwner = ""
    private var lastCheckedUrl = ""
    private var lastCheckedAt = 0L

    private fun digest(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                md.update(buffer, 0, count)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun ownerKey(owner: String) = MessageDigest.getInstance("SHA-256")
        .digest(owner.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    private fun active(owner: String, url: String, generation: Long) = synchronized(session) {
        val user = session.currentUser
        session.avatarGeneration == generation && session.isLoggedIn && user.uid == owner && user.profilePictureUrl == url
    }

    private suspend fun readResponse(request: Request, read: (okhttp3.Response) -> Unit) {
        val finished = CompletableDeferred<Unit>()
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                val call = client.newCall(request)
                continuation.invokeOnCancellation { call.cancel() }
                val callback = object : okhttp3.Callback {
                    override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                        finished.complete(Unit)
                        continuation.resumeWith(Result.failure(e))
                    }

                    override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                        val result = runCatching { response.use { if (continuation.isActive) read(it) } }
                        finished.complete(Unit)
                        continuation.resumeWith(result)
                    }
                }
                try {
                    call.enqueue(callback)
                } catch (error: Exception) {
                    finished.complete(Unit)
                    continuation.resumeWith(Result.failure(error))
                }
            }
        } finally {
            // Keep the store lock until a cancelled response has closed its file and socket.
            withContext(NonCancellable) { finished.await() }
        }
    }

    /** For QR export and other non-Compose consumers; never resolves a friend's URL. */
    fun cachedFile(url: String): File? = snapshot.value?.takeIf {
        it.owner == session.currentUser.uid && it.requestedUrl == url && session.isLoggedIn
    }?.file?.takeIf { it.isFile }

    suspend fun refresh(
        owner: String, url: String, force: Boolean = false, cacheOnly: Boolean = false,
        generation: Long = synchronized(session) { session.avatarGeneration }
    ) = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext().job
        fun active() = job.isActive && active(owner, url, generation)
        lock.withLock {
            if (owner.isBlank() || !active()) return@withLock
            val key = ownerKey(owner)
            val folder = File(directory, key)
            fun saved(): File? = prefs.getString("$key:file", null)?.let { File(folder, it) }
                ?.takeIf { it.isFile && it.length() > 0L }
            if (url.isBlank()) {
                synchronized(session) {
                    if (!active()) return@withLock
                    _snapshot.value = Snapshot(owner, url, null, false)
                    folder.deleteRecursively()
                    prefs.edit().remove("$key:file").remove("$key:url").remove("$key:etag")
                        .remove("$key:modified").remove("$key:verifiedAt").apply()
                    if (lastCheckedOwner == owner) lastCheckedUrl = ""
                }
                return@withLock
            }
            var old = saved().takeIf { prefs.getString("$key:url", null) == url }
            synchronized(session) {
                if (!active()) return@withLock
                _snapshot.value = Snapshot(owner, url, old, old == null && url.startsWith("https://"))
            }
            if (cacheOnly || !url.startsWith("https://")) return@withLock
            val now = android.os.SystemClock.elapsedRealtime()
            if (!force && old != null && owner == lastCheckedOwner && url == lastCheckedUrl &&
                now - lastCheckedAt < TimeUnit.MINUTES.toMillis(15)) return@withLock
            val verifiedAt = prefs.getLong("$key:verifiedAt", 0L)
            val age = System.currentTimeMillis() - verifiedAt
            if (!force && old != null && verifiedAt > 0 && age in 0 until TimeUnit.MINUTES.toMillis(15)) return@withLock
            try {
                val request = Request.Builder().url(url).header("Cache-Control", "no-cache").apply {
                    if (old != null && !force) {
                        prefs.getString("$key:etag", null)?.let { header("If-None-Match", it) }
                        prefs.getString("$key:modified", null)?.let { header("If-Modified-Since", it) }
                    }
                }.build()
                readResponse(request) { response ->
                    if (!active()) return@readResponse
                    if (response.code == 304 && old != null) {
                        synchronized(session) {
                            if (!active()) return@readResponse
                            prefs.edit().putLong("$key:verifiedAt", System.currentTimeMillis()).apply()
                            lastCheckedOwner = owner; lastCheckedUrl = url; lastCheckedAt = now
                        }
                        return@readResponse
                    }
                    check(response.isSuccessful) { "Avatar HTTP ${response.code}" }
                    val body = checkNotNull(response.body)
                    check(body.contentLength() <= MAX_BYTES)
                    folder.mkdirs()
                    val next = File(folder, UUID.randomUUID().toString() + ".img")
                    try {
                        body.byteStream().use { input ->
                            next.outputStream().use { output ->
                                val buffer = ByteArray(16 * 1024)
                                var total = 0L
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    check(total <= MAX_BYTES)
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(next.path, bounds)
                        check(bounds.outWidth > 0 && bounds.outHeight > 0)
                        if (!active()) return@readResponse
                        // Publish an immutable file name only after the entire image was written.
                        val unchanged = old?.let { previous ->
                            previous.length() == next.length() && digest(previous) == digest(next)
                        } ?: false
                        val chosen = if (unchanged) checkNotNull(old) else next
                        synchronized(session) {
                            if (!active()) return@readResponse
                            check(prefs.edit().putString("$key:file", chosen.name).putString("$key:url", url)
                                .putString("$key:etag", response.header("ETag"))
                                .putString("$key:modified", response.header("Last-Modified"))
                                .putLong("$key:verifiedAt", System.currentTimeMillis()).commit())
                            old = chosen
                            _snapshot.value = Snapshot(owner, url, chosen, false)
                            folder.listFiles()?.filter { it != chosen }?.forEach { it.delete() }
                            lastCheckedOwner = owner; lastCheckedUrl = url; lastCheckedAt = now
                        }
                    } finally {
                        if (next != old) next.delete()
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                // Keep the verified file for this exact URL if refresh fails.
            } finally {
                synchronized(session) {
                    if (active()) _snapshot.value = Snapshot(owner, url, old, false)
                }
            }
        }
    }

    fun hide(owner: String) {
        if (_snapshot.value?.owner == owner) _snapshot.value = null
    }

    suspend fun clear(owner: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (owner.isBlank() || session.isLoggedIn && session.currentUser.uid == owner) return@withLock
            val key = ownerKey(owner)
            File(directory, key).deleteRecursively()
            prefs.edit().remove("$key:file").remove("$key:url").remove("$key:etag")
                .remove("$key:modified").remove("$key:verifiedAt").apply()
            if (lastCheckedOwner == owner) { lastCheckedOwner = ""; lastCheckedUrl = ""; lastCheckedAt = 0L }
            hide(owner)
        }
    }
    private companion object { const val MAX_BYTES = 16L * 1024 * 1024 }
}

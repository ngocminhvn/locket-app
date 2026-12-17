package com.locket.app.core.nativebridge

import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.io.EOFException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.BufferUnderflowException
import com.locket.app.core.model.ChatMessage
import com.locket.app.core.model.MOMENT_MISSING_MASK
import com.locket.app.core.model.MessageReaction
import com.locket.app.core.model.Moment
import com.locket.app.core.model.CaptionOverlay
import com.locket.app.core.model.CaptionOverlays
import com.locket.app.core.model.needsWeatherSymbolFallback
import com.locket.app.core.model.momentAge

/** Batch JNI adapter. Network and lifecycle remain Kotlin-owned. */
object RustLocketXCore {
    val isAvailable: Boolean = runCatching { System.loadLibrary("locket_core") }.isSuccess

    private external fun motionVideoOffsetNative(path: String, length: Long): Long
    internal fun motionVideoOffset(path: String, length: Long): Long? {
        if (!isAvailable) return null
        return try { motionVideoOffsetNative(path, length) } catch (_: UnsatisfiedLinkError) { null }
    }

    private external fun parseSocialNative(response: ByteArray, kind: Int): ByteArray
    internal fun parseSocial(response: ByteArray, kind: Int): ByteArray? {
        if (!isAvailable) return null
        return try { parseSocialNative(response, kind) } catch (_: UnsatisfiedLinkError) { null }
    }

    private external fun parseFeedNative(responseBody: ByteArray): ByteArray
    private external fun parseHistoryNative(responseBody: ByteArray, ownUid: String, ownOnly: Boolean, limit: Int): ByteArray
    private external fun parseChatNative(responseBody: ByteArray): ByteArray
    private external fun buildSendChatMessagePayloadNative(receiverUid: String, message: String, momentUid: String, clientToken: String): ByteArray
    private external fun recoveryDateNative(timestamps: LongArray, now: Long, timezone: String): Int
    internal fun recoveryDate(timestamps: LongArray, now: Long, timezone: String): Int? {
        if (!isAvailable) return null
        return try { recoveryDateNative(timestamps, now, timezone) } catch (_: UnsatisfiedLinkError) { null }
    }
    private external fun verifyUpdateManifestNative(responseBody: ByteArray, build: Long, version: String, url: String, size: Long, assetDigest: String): String

    data class FeedDelta(
        val notModified: Boolean,
        val syncToken: String?,
        val moments: List<Moment>,
    )

    fun parseFeed(responseBody: ByteArray, nowSeconds: Long = System.currentTimeMillis() / 1000): FeedDelta {
        check(isAvailable) { "locket_core native library is unavailable" }
        return FeedWireDecoder.decode(parseFeedNative(responseBody), nowSeconds)
    }

    data class HistoryPage(val moments: List<Moment>, val nextTimestamp: String?, val nextDocument: String?, val partial: Boolean)
    data class ChatPage(val messages: List<ChatMessage>, val nextPageToken: String?)

    fun parseHistory(responseBody: ByteArray, ownUid: String, ownOnly: Boolean, limit: Int = 24, nowSeconds: Long = System.currentTimeMillis() / 1000): HistoryPage {
        check(isAvailable)
        return FeedWireDecoder.decodeHistory(parseHistoryNative(responseBody, ownUid, ownOnly, limit), nowSeconds)
    }

    fun parseChat(responseBody: ByteArray, conversationId: String, myUid: String): ChatPage {
        check(isAvailable)
        return FeedWireDecoder.decodeChat(parseChatNative(responseBody), conversationId, myUid)
    }

    fun buildSendChatMessagePayload(receiverUid: String, message: String, momentUid: String?, clientToken: String): ByteArray {
        if (isAvailable) return buildSendChatMessagePayloadNative(receiverUid, message, momentUid.orEmpty(), clientToken)
        return buildSendChatMessagePayloadFallback(receiverUid, message, momentUid, clientToken)
    }

    // Developer builds without native libraries must preserve the same callable contract.
    internal fun buildSendChatMessagePayloadFallback(receiverUid: String, message: String, momentUid: String?, clientToken: String): ByteArray {
        require(receiverUid.isNotBlank() && message.isNotBlank()) { "Thiếu người nhận hoặc nội dung" }
        require(clientToken.isNotBlank()) { "Thiếu client token" }
        val data = com.google.gson.JsonObject().apply {
            addProperty("msg", message)
            addProperty("receiver_uid", receiverUid)
            addProperty("client_token", clientToken)
            add("moment_uid", momentUid?.takeIf { it.isNotBlank() }?.let { com.google.gson.JsonPrimitive(it) } ?: com.google.gson.JsonNull.INSTANCE)
        }
        return com.google.gson.JsonObject().apply { add("data", data) }.toString().toByteArray(Charsets.UTF_8)
    }

    fun verifyUpdateManifest(responseBody: ByteArray, build: Long, version: String, url: String, size: Long, assetDigest: String?): String {
        check(isAvailable)
        return verifyUpdateManifestNative(responseBody, build, version, url, size, assetDigest.orEmpty())
    }

    // Pixel kernels run in place on locked software bitmaps (no JNI copy).
    // Every wrapper reports failure instead of throwing so callers keep
    // their existing Kotlin loop as the fallback path.
    // One native pixel render at a time: preview renders cancelled by a
    // newer slider value must not pile up behind (or beside) the latest
    // one, and each kernel already fans out to several Rust threads.
    // A cancelled waiter never acquires the lock, so stale work is dropped
    // instead of running to completion. The native call itself is short
    // (480px preview) and not interruptible; latest-request-wins for the
    // UI is preserved by the caller's ensureActive after it returns.
    private val pixelRenderMutex = Mutex()

    private external fun renderPhotoNative(bitmap: Bitmap, ops: FloatArray, tint: Int, amount: Float, screen: Boolean, adjust: FloatArray): Boolean
    internal suspend fun renderPhoto(bitmap: Bitmap, ops: FloatArray, tint: Int, amount: Float, screen: Boolean, adjust: FloatArray): Boolean {
        if (!isAvailable) return false
        return pixelRenderMutex.withLock {
            currentCoroutineContext().ensureActive()
            try { renderPhotoNative(bitmap, ops, tint, amount, screen, adjust) }
            catch (_: UnsatisfiedLinkError) { false }
        }
    }

    private external fun applyEffectNative(bitmap: Bitmap, effect: Int): Boolean
    internal suspend fun applyEffect(bitmap: Bitmap, effect: Int): Boolean {
        if (!isAvailable) return false
        return pixelRenderMutex.withLock {
            currentCoroutineContext().ensureActive()
            try { applyEffectNative(bitmap, effect) }
            catch (_: UnsatisfiedLinkError) { false }
        }
    }

    private external fun sampleColorsNative(bitmap: Bitmap, regions: IntArray): IntArray?
    /** One 0xRRGGBB per [start,end) row region; -1 means fallback tint. */
    internal fun sampleColors(bitmap: Bitmap, regions: IntArray): IntArray? {
        if (!isAvailable) return null
        return try { sampleColorsNative(bitmap, regions) }
        catch (_: UnsatisfiedLinkError) { null }
    }

}

internal object FeedWireDecoder {
    private const val MAX_WIRE_BYTES = 64 * 1024 * 1024
    private const val MAX_RECORDS = 100_000
    private const val MAX_STRING_BYTES = 8 * 1024 * 1024
    private val utf8Decoder = ThreadLocal.withInitial { Charsets.UTF_8.newDecoder() }

    fun decode(bytes: ByteArray, nowSeconds: Long): RustLocketXCore.FeedDelta =
        reader(bytes, 1) { input ->
            val notModified = input.bool()
            val syncToken = input.optionalUtf8()
            val moments = List(input.count(39)) { input.moment(nowSeconds) }
            require(input.remaining() == 0) { "Trailing Rust wire bytes" }
            RustLocketXCore.FeedDelta(notModified, syncToken, moments)
        }

    fun decodeHistory(bytes: ByteArray, nowSeconds: Long): RustLocketXCore.HistoryPage =
        reader(bytes, 2) { input ->
            val timestamp = input.optionalUtf8()
            val document = input.optionalUtf8()
            require((timestamp == null) == (document == null)) { "Incomplete history cursor" }
            val count = input.count(39)
            val moments = List(count) { input.moment(nowSeconds) }
            val partial = input.remaining() > 0 && input.bool()
            require(input.remaining() == 0) { "Trailing Rust wire bytes" }
            RustLocketXCore.HistoryPage(moments, timestamp, document, partial)
        }

    fun decodeChat(bytes: ByteArray, conversationId: String, myUid: String): RustLocketXCore.ChatPage =
        reader(bytes, 3) { input ->
            val token = input.optionalUtf8()
            val messages = List(input.count(27)) {
                val id = input.utf8()
                val sender = input.utf8()
                val body = input.utf8()
                val created = input.readLong()
                val clientToken = input.optionalUtf8()
                val reply = input.optionalUtf8()
                val thumbnail = input.optionalUtf8()
                val reactions = List(input.count(16)) {
                    MessageReaction(input.utf8(), input.utf8(), input.readLong())
                }
                ChatMessage(id, conversationId, sender, sender == myUid, body, created, clientToken, reply, thumbnail, reactions)
            }
            require(input.remaining() == 0) { "Trailing Rust wire bytes" }
            RustLocketXCore.ChatPage(messages, token)
        }

    private fun <T> reader(bytes: ByteArray, recordType: Int, block: (WireReader) -> T): T {
        require(bytes.size <= MAX_WIRE_BYTES) { "Rust batch exceeds wire limit" }
        val input = WireReader(ByteBuffer.wrap(bytes))
        try {
            require(input.readInt() == 0x4c4b5431)
            require(input.readUnsignedShort() == 6)
            require(input.readUnsignedByte() == recordType)
            return block(input)
        } catch (_: BufferUnderflowException) {
            throw EOFException("Truncated Rust wire batch")
        }
    }

    private class WireReader(private val data: ByteBuffer) {
        fun remaining() = data.remaining()
        fun readInt() = data.int
        fun readLong() = data.long
        fun readFloat() = data.float
        fun readUnsignedShort() = data.short.toInt() and 0xffff
        fun readUnsignedByte() = data.get().toInt() and 0xff

        fun readString(length: Int): String {
            require(length in 0..remaining()) { "Truncated Rust string" }
            val limit = data.limit()
            data.limit(data.position() + length)
            try {
                return checkNotNull(utf8Decoder.get()).decode(data).toString()
            } finally {
                data.limit(limit)
            }
        }
    }

    private fun WireReader.count(minimumRecordBytes: Int): Int = readInt().also {
        require(it in 0..MAX_RECORDS && it <= remaining() / minimumRecordBytes) { "Invalid Rust record count" }
    }

    private fun WireReader.moment(nowSeconds: Long): Moment {
        val id = utf8()
        val owner = utf8()
        val thumbnail = utf8()
        val video = optionalUtf8()
        val caption = utf8()
        val seconds = readLong()
        val nanos = readInt()
        require(seconds in -62_135_596_800L..253_402_300_799L && nanos in 0..999_999_999)
        val md5 = utf8()
        val raw = utf8()
        val missing = readUnsignedByte().also { require(it in 0..MOMENT_MISSING_MASK) }
        val groupId = optionalUtf8()?.takeIf { it.isNotBlank() }
        val conversationOnly = bool()
        // Wire v6 also carries group metadata; overlay remains decoded in Rust.
        val decoded = if (bool()) captionOverlay() else null
        // Common SF-symbol captions stay on the native fast path. Only missing/unknown
        // weather icons need the bounded, cached Kotlin payload decoder; no wire change.
        val overlay = if (decoded != null && decoded.weatherSymbol == null &&
            needsWeatherSymbolFallback(decoded.kind, decoded.iconKind, decoded.iconData)) {
            val fallback = CaptionOverlays.fromRaw(raw)?.weatherSymbol
            if (fallback != null) decoded.copy(weatherSymbol = fallback) else decoded
        } else decoded
        CaptionOverlays.cacheDecoded(raw, overlay)
        return Moment(id, owner, "", "", thumbnail, video, caption, seconds, momentAge(nowSeconds, seconds),
            md5 = md5, overlaysJson = raw, missingFields = missing,
            groupId = groupId, groupConversationOnly = conversationOnly, groupMetadataKnown = true,
            timestampSubsecondMs = nanos / 1_000_000).also { it.setDecodedOverlay(overlay) }
    }

    private fun WireReader.captionOverlay(): CaptionOverlay {
        val kind = utf8(32)
        require(CaptionOverlays.isSupported(kind))
        val text = utf8(4096)
        val altText = utf8(4096)
        val foreground = readInt()
        val colors = List(readInt().also { require(it in 0..16) }) { readInt() }
        val maxLines = readUnsignedByte().also { require(it in 1..4) }
        val iconKind = utf8(4096)
        val iconData = utf8(4096)
        val iconColor = readInt()
        val rating = readFloat().also { require(it in 0f..5f) }
        val comment = utf8(4096)
        val spotifyUrl = utf8(4096)
        val linkUrl = utf8(4096)
        val cloudCover = if (bool()) readFloat().also { require(it in 0f..1f) } else null
        val snow = bool()
        val blur = utf8(4096)
        val backgroundImage = utf8(4096)
        return CaptionOverlay(kind, text, altText, foreground, colors, maxLines, iconKind, iconData,
            iconColor, rating, comment, spotifyUrl, linkUrl, cloudCover, snow, blur, backgroundImage)
    }

    private fun WireReader.bool(): Boolean = when (readUnsignedByte()) {
        0 -> false
        1 -> true
        else -> throw IllegalArgumentException("Invalid Rust boolean tag")
    }

    private fun WireReader.optionalUtf8(): String? = when (readUnsignedByte()) {
        0 -> null
        1 -> utf8()
        else -> throw IllegalArgumentException("Invalid optional string tag")
    }

    private fun WireReader.utf8(maxBytes: Int = MAX_STRING_BYTES): String {
        val length = readInt()
        require(length in 0..maxBytes) { "Invalid Rust string length" }
        if (length == 0) return ""
        return readString(length)
    }

}

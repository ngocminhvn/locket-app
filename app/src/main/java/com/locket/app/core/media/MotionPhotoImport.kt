package com.locket.app.core.media

import android.content.Context
import android.net.Uri
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Xml
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import com.locket.app.core.model.MomentVideoLimits
import com.locket.app.core.nativebridge.RustLocketXCore

/** JPEG Motion Photo 1.0 import. Keep the original MP4 bytes; no transcode. */
internal object MotionPhotoImport {
    private const val CAMERA = "http://ns.google.com/photos/1.0/camera/"
    private const val ITEM = "http://ns.google.com/photos/1.0/container/item/"
    private val XMP = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
    private const val MAX_SOURCE = MomentVideoLimits.MAX_BYTES + 64_000_000L
    data class Imported(val still: Bitmap, val video: File)

    private data class Item(val semantic: String, val mime: String, val length: Long)
    private fun xmpLength(xml: String): Long? {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(xml.reader())
        }
        var motion = false
        val items = mutableListOf<Item>()
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                if (parser.getAttributeValue(CAMERA, "MotionPhoto") == "1") motion = true
                if (parser.namespace == CAMERA && parser.name == "MotionPhoto" && parser.nextText().trim() == "1") motion = true
                if (parser.eventType == XmlPullParser.START_TAG) {
                    val semantic = parser.getAttributeValue(ITEM, "Semantic")
                    val mime = parser.getAttributeValue(ITEM, "Mime")
                    if (semantic != null && mime != null) {
                        val length = parser.getAttributeValue(ITEM, "Length")?.toLongOrNull() ?: 0L
                        items.add(Item(semantic, mime, length))
                    }
                }
            }
            parser.next()
        }
        if (!motion || items.firstOrNull()?.semantic != "Primary" ||
            items.count { it.semantic == "MotionPhoto" } != 1) return null
        val last = items.lastOrNull() ?: return null
        return last.length.takeIf { last.semantic == "MotionPhoto" && last.mime == "video/mp4" && it >= 16 }
    }

    private suspend fun readLength(context: Context, uri: Uri): Long? = try {
        context.contentResolver.openInputStream(uri)?.use { raw ->
            val input = DataInputStream(raw.buffered())
            if (input.readUnsignedShort() != 0xffd8) return@use null
            var scanned = 2L
            val prefix = ByteArray(XMP.size)
            while (scanned < 4_000_000L) {
                currentCoroutineContext().ensureActive()
                if (input.readUnsignedByte() != 0xff) break
                var marker = input.readUnsignedByte()
                while (marker == 0xff) {
                    scanned++
                    if (scanned >= 4_000_000L) return@use null
                    marker = input.readUnsignedByte()
                }
                if (marker == 0xda || marker == 0xd9) break
                if (marker == 0x01 || marker in 0xd0..0xd7) {
                    scanned += 2
                    continue
                }
                val length = input.readUnsignedShort() - 2
                if (length < 0) break
                scanned += length + 4L
                var remaining = length
                if (marker == 0xe1 && length > prefix.size) {
                    input.readFully(prefix)
                    remaining -= prefix.size
                    if (prefix.contentEquals(XMP)) {
                        val xml = ByteArray(remaining).also { input.readFully(it) }
                        xmpLength(xml.toString(Charsets.UTF_8))?.let { return@use it }
                        remaining = 0
                    }
                }
                if (input.skipBytes(remaining) != remaining) return@use null
            }
            null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun fallbackOffset(source: File, length: Long): Long {
        val start = source.length() - length
        if (start < 4 || length < 16) return -1
        return RandomAccessFile(source, "r").use { file ->
            if (file.readUnsignedShort() != 0xffd8) return@use -1L
            file.seek(start)
            val box = file.readInt().toLong() and 0xffffffffL
            if (file.readInt() != 0x66747970 || box !in 16L..length) -1L else start
        }
    }

    suspend fun extract(context: Context, uri: Uri): Imported? {
        val length = readLength(context, uri) ?: return null
        check(length <= MomentVideoLimits.MAX_BYTES) { "Video Motion Photo vượt 100 MB" }
        val source = File.createTempFile("motion-source-", ".jpg", context.cacheDir)
        var video: File? = null
        val buffer = ByteArray(64 * 1024)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                source.outputStream().use { out ->
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= MAX_SOURCE) { "Tệp Motion Photo quá lớn" }
                        out.write(buffer, 0, count)
                    }
                }
            } ?: return null
            val offset = RustLocketXCore.motionVideoOffset(source.absolutePath, length) ?: fallbackOffset(source, length)
            if (offset < 0) return null // XMP can remain after the clip has been stripped.
            val output = File.createTempFile("motion-video-", ".mp4", context.cacheDir)
            video = output
            RandomAccessFile(source, "r").use { input ->
                input.seek(offset)
                output.outputStream().use { out ->
                    var remaining = length
                    while (remaining > 0) {
                        currentCoroutineContext().ensureActive()
                        val count = minOf(buffer.size.toLong(), remaining).toInt()
                        input.readFully(buffer, 0, count)
                        out.write(buffer, 0, count)
                        remaining -= count
                    }
                }
            }
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(output.absolutePath)
                if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") return null
                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                check(duration != null && duration in 1L..MomentVideoLimits.MAX_DURATION_MS) { "Video Motion Photo tối đa 20 giây" }
            } finally { retriever.release() }
            val still = BitmapFactory.decodeFile(source.absolutePath) ?: return null
            video = null
            return Imported(still, output)
        } finally {
            source.delete()
            video?.delete()
        }
    }
}

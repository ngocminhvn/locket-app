package com.locket.app.feature.upload

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import com.locket.app.core.model.MomentVideoLimits
import com.locket.app.core.network.MomentAudience

internal data class StoredMomentUpload(
    val id: Long,
    val owner: String,
    val directory: File,
    val caption: String,
    val recipients: List<String>,
    val hasVideo: Boolean,
    var thumbnailUrl: String? = null,
    var md5: String? = null,
    var videoUrl: String? = null,
    var attemptedPost: Boolean = false,
    var confirmed: Boolean = false,
    var failure: String? = null,
    val overlaysJson: String = "[]",
    val restoreDate: Int? = null,
    var mediaObjectId: String? = null,
    val selfOnly: Boolean = false,
    val groupId: String? = null
) {
    val thumbnail: File get() = File(directory, "thumbnail")
    val video: File? get() = if (hasVideo) File(directory, "video.mp4") else null
}

/** Private per-account disk journal. Metadata uses explicit JSON, not reflection.
 * A job is accepted only after its payload and atomic metadata are committed. */
internal class MomentUploadStore(private val filesDir: File) {
    private fun folder(owner: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(File(filesDir, "moment_uploads"), hash)
    }

    fun create(id: Long, owner: String, video: File?, caption: String, recipients: List<String>, overlaysJson: String = "[]", restoreDate: Int? = null, selfOnly: Boolean = false, groupId: String? = null, writeThumbnail: (OutputStream) -> Unit): StoredMomentUpload {
        com.locket.app.core.network.MomentAudience.validate(owner, recipients, selfOnly, groupId)
        require(groupId == null || restoreDate == null)
        val dir = File(folder(owner), id.toString())
        check(dir.mkdirs()) { "Không tạo được hàng đợi gửi" }
        val item = StoredMomentUpload(id, owner, dir, caption, recipients, video != null, overlaysJson = overlaysJson, restoreDate = restoreDate, selfOnly = selfOnly, groupId = groupId)
        try {
            FileOutputStream(item.thumbnail).use { output ->
                writeThumbnail(output)
                output.fd.sync()
            }
            if (video != null) {
                FileOutputStream(checkNotNull(item.video)).use { out ->
                    video.inputStream().use { input ->
                        val size = com.locket.app.core.model.MomentVideoLimits.MAX_BYTES
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            check(total <= size) { "Video vượt quá 100 MB" }
                            out.write(buffer, 0, count)
                        }
                        check(total > 0) { "Video không hợp lệ" }
                    }
                    out.fd.sync()
                }
            }
            save(item)
            return item
        } catch (e: Exception) { dir.deleteRecursively(); throw e }
    }

    fun save(item: StoredMomentUpload) {
        val json = JSONObject().apply {
            put("id", item.id); put("owner", item.owner); put("caption", item.caption)
            // Older APKs must fail closed rather than interpret a group job as send-all.
            if (item.groupId == null) put("recipients", JSONArray(item.recipients))
            else put("groupId", item.groupId)
            put("video", item.hasVideo)
            put("sent_to_self_only", item.selfOnly)
            put("overlays", JSONArray(item.overlaysJson))
            put("restoreDate", item.restoreDate ?: JSONObject.NULL)
            put("thumbnailUrl", item.thumbnailUrl ?: JSONObject.NULL)
            put("md5", item.md5 ?: JSONObject.NULL)
            put("videoUrl", item.videoUrl ?: JSONObject.NULL)
            put("mediaObjectId", item.mediaObjectId ?: JSONObject.NULL)
            put("attemptedPost", item.attemptedPost)
            put("confirmed", item.confirmed)
            put("failure", item.failure ?: JSONObject.NULL)
        }
        val atomic = AtomicFile(File(item.directory, "job.json"))
        val output = atomic.startWrite()
        try { output.write(json.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(output) }
        catch (e: Exception) { atomic.failWrite(output); throw e }
    }

    fun read(owner: String): List<StoredMomentUpload> {
        return folder(owner).listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { dir ->
            try {
                val meta = AtomicFile(File(dir, "job.json"))
                val json = JSONObject(String(meta.readFully(), Charsets.UTF_8))
                check(json.getString("owner") == owner)
                val id = json.getLong("id")
                check(dir.name == id.toString())
                if (uploadRecovery(json.optBoolean("confirmed"), json.optBoolean("attemptedPost"), false) == MomentUploadRecovery.CLEANUP) {
                    dir.deleteRecursively()
                    return@mapNotNull null
                }
                val groupId = if (json.has("groupId")) json.getString("groupId").also { check(it.isNotBlank()) } else null
                val recipients = if (groupId == null || json.has("recipients")) json.getJSONArray("recipients") else JSONArray()
                val selfOnly = if (json.has("sent_to_self_only")) json.getBoolean("sent_to_self_only") else false
                val storedRecipients = List(recipients.length()) { recipients.getString(it) }
                // Migrate only the previous self-only representation, never a public job.
                val actualRecipients = if (selfOnly && storedRecipients == listOf(owner)) emptyList() else storedRecipients
                val item = StoredMomentUpload(id, owner, dir, json.getString("caption"),
                    actualRecipients, json.getBoolean("video"),
                    optional(json, "thumbnailUrl"), optional(json, "md5"), optional(json, "videoUrl"),
                    json.optBoolean("attemptedPost"), false, optional(json, "failure"),
                    json.optJSONArray("overlays")?.toString() ?: "[]",
                    if (json.isNull("restoreDate")) null else json.getInt("restoreDate"),
                    optional(json, "mediaObjectId"),
                    selfOnly, groupId)
                com.locket.app.core.network.MomentAudience.validate(owner, item.recipients, item.selfOnly, item.groupId)
                require(item.groupId == null || item.restoreDate == null)
                if (!item.thumbnail.isFile || item.thumbnail.length() == 0L ||
                    (item.hasVideo && item.video?.let { it.isFile && it.length() in 1L..com.locket.app.core.model.MomentVideoLimits.MAX_BYTES } != true)) {
                    item.failure = "Thiếu tệp của khoảnh khắc đã lưu; hãy bỏ mục này và chọn lại ảnh."
                }
                item
            } catch (e: Exception) {
                // A partial initial write has no committed job. Keep any journal
                // that exists for manual recovery rather than silently posting it.
                if (!File(dir, "job.json").exists() && !File(dir, "job.json.bak").exists()) dir.deleteRecursively()
                android.util.Log.w("LocketXUpload", "Unable to read upload journal: " + e.javaClass.simpleName)
                null
            }
        }.sortedBy { it.id }
    }

    private fun optional(json: JSONObject, key: String): String? =
        if (json.isNull(key)) null else json.optString(key).takeIf { it.isNotBlank() }

    fun remove(item: StoredMomentUpload): Boolean = item.directory.deleteRecursively()
    fun clear(owner: String) { if (owner.isNotBlank()) folder(owner).deleteRecursively() }
}

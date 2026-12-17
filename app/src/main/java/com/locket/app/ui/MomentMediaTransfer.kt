package com.locket.app.ui

import com.locket.app.LocketApplication
import com.locket.app.api.LocketApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The same checkpointed media transfer is used by the foreground and the outbox. */
internal suspend fun uploadMomentMedia(
    app: LocketApplication, api: LocketApiClient, store: MomentUploadStore,
    item: StoredMomentUpload, active: () -> Boolean
) {
    val mediaId = item.mediaObjectId ?: newMediaObjectId().also {
        item.mediaObjectId = it
        // Reserve the same Storage path before sending any bytes.
        withContext(Dispatchers.IO) { store.save(item) }
    }
    while (true) {
        check(active()) { "Phiên đăng nhập đã thay đổi" }
        when (mediaPhase(item.thumbnailUrl, item.md5, item.hasVideo, item.videoUrl)) {
            MomentMediaPhase.THUMBNAIL -> {
                val upload = api.uploadMomentThumbnail(item.thumbnail, item.owner, mediaId)
                check(upload.success && !upload.downloadUrl.isNullOrBlank()) {
                    "Bước upload ảnh: " + com.locket.app.api.safeMomentDiagnostic(upload.errorMessage ?: "Storage không trả URL ảnh")
                }
                item.md5 = checkNotNull(upload.md5)
                item.thumbnailUrl = upload.downloadUrl
            }
            MomentMediaPhase.VIDEO -> {
                val experimental = VideoUploadSettings.enabled(app)
                val source = AdaptiveVideoEncoding.prepare(app, checkNotNull(item.video), experimental)
                check(active()) { "Phiên đăng nhập đã thay đổi" }
                val hasSession = java.io.File(item.directory, "video-session.json").exists() ||
                    java.io.File(item.directory, "video-session.json.bak").exists()
                val upload = if (experimental || hasSession) api.uploadVideoResumable(source, item.owner, mediaId)
                    else api.uploadMomentVideo(source, item.owner, mediaId)
                check(upload.success && !upload.downloadUrl.isNullOrBlank()) {
                    "Bước upload video: " + com.locket.app.api.safeMomentDiagnostic(upload.errorMessage ?: "Storage không trả URL video")
                }
                item.videoUrl = upload.downloadUrl
            }
            MomentMediaPhase.READY_TO_POST -> break
        }
        withContext(Dispatchers.IO) { store.save(item) }
    }
}

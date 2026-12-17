package com.locket.app.feature.upload

import android.graphics.Bitmap
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import com.locket.app.app.LocketXApplication
import com.locket.app.core.storage.SessionManager
import com.locket.app.core.media.PhotoEncodingStats
import com.locket.app.core.media.encodeMomentThumbnail
import com.locket.app.core.media.encodeVideoMomentThumbnail
import com.locket.app.core.model.Moment
import com.locket.app.core.model.MomentVideoLimits
import com.locket.app.core.network.LocketXApiClient
import com.locket.app.core.network.MomentAudience
import com.locket.app.core.network.ServerStreak
import com.locket.app.core.network.ensureFreshToken
import com.locket.app.core.network.fetchHistoryPage
import com.locket.app.core.network.postMoment
import com.locket.app.core.common.safeMomentDiagnostic
import com.locket.app.core.model.UploadCaption
import com.locket.app.feature.feed.MomentIndex
import com.locket.app.feature.streak.streakRecoveryDate

// Real pending work, independent from camera/review composables. Never
// inject a synthetic posted moment into the feed.
data class MomentUploadFailure(val id: Long, val message: String, val mayHavePosted: Boolean, val showBanner: Boolean = true)

// UI-only projection of the durable journal; never enters Room, feed,
// widget, streak or server history counts.
enum class UploadPreviewStatus { SENDING, FAILED, CONFIRMED }

data class UploadPreview(
    val id: Long, val owner: String, val thumbnail: java.io.File,
    val caption: String, val status: UploadPreviewStatus,
    val remoteUrl: String?, val canonicalId: String? = null,
    val mayHavePosted: Boolean = false
) {
    fun matches(moment: Moment): Boolean = moment.userUid == owner &&
        ((canonicalId != null && moment.id == canonicalId) ||
            (remoteUrl != null && moment.thumbnailUrl == remoteUrl))
}

data class RecoveryCandidate(val date: Int, val count: Int)

/**
 * Owns the durable Moment upload queue: journal restore, foreground drain,
 * retry/discard and upload preview state. The journal on disk
 * ([MomentUploadStore]) plus [MomentOutboxJob] remain authoritative across
 * process death; this coordinator is the in-app drain and must never post a
 * job whose POST was already attempted without server reconciliation.
 */
internal class UploadCoordinator(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val sessionManager: com.locket.app.core.storage.SessionManager,
    private val apiClient: com.locket.app.core.network.LocketXApiClient,
    private val activeAccount: (String) -> Boolean,
    private val momentIndex: () -> com.locket.app.feature.feed.MomentIndex,
    private val refreshFeed: () -> Unit,
    private val hasRealtimeNetwork: () -> Boolean,
    private val fetchServerStreak: suspend (String) -> Result<com.locket.app.core.network.ServerStreak>,
    private val todayYyyymmdd: () -> String,
    private val invalidateDisplayStreak: (String) -> Unit,
    private val refreshDisplayStreak: (String, Boolean) -> Unit
) {
    private val uploadStore by lazy { MomentUploadStore(LocketXApplication.instance.noBackupFilesDir) }

    private val uploadRestoreLock = Mutex()

    private var restoredUploadOwner: String? = null

    private val pendingUploads = ArrayDeque<StoredMomentUpload>()

    private val failedUploads = linkedMapOf<Long, StoredMomentUpload>()

    private var activeUpload: StoredMomentUpload? = null

    private var uploadJob: Job? = null

    private var uploadSequence = 0L

    private val _momentUploadFailures = MutableStateFlow<List<MomentUploadFailure>>(emptyList())

    val momentUploadFailures = _momentUploadFailures.asStateFlow()

    private val _uploadPreviews = MutableStateFlow<List<UploadPreview>>(emptyList())

    internal val uploadPreviews = _uploadPreviews.asStateFlow()

    private fun publishUploadPreview(item: StoredMomentUpload, status: UploadPreviewStatus, canonicalId: String? = null) {
        if (!activeAccount(item.owner)) return
        val row = UploadPreview(item.id, item.owner, item.thumbnail, item.caption, status,
            item.thumbnailUrl, canonicalId, item.attemptedPost)
        _uploadPreviews.update { rows ->
            (rows.filterNot { it.id == item.id } + row)
                .filterNot { it.status == UploadPreviewStatus.CONFIRMED && momentIndex().byOwner(it.owner).any(it::matches) }
                .sortedByDescending { it.id }
        }
    }

    private fun rememberQueuedUpload(item: StoredMomentUpload, message: String) {
        if (!activeAccount(item.owner)) return
        failedUploads[item.id] = item
        publishUploadPreview(item, UploadPreviewStatus.FAILED)
        _momentUploadFailures.update { rows -> rows.filterNot { it.id == item.id } +
            MomentUploadFailure(item.id, message, item.attemptedPost, showBanner = false) }
    }

    internal fun acceptOutboxUpdate(update: MomentOutboxUpdate) {
        val item = update.item
        if (!activeAccount(item.owner)) return
        if (update.sent) {
            failedUploads.remove(item.id)
            _momentUploadFailures.update { rows -> rows.filterNot { it.id == item.id } }
            // Acknowledged by the worker, not inferred from a missing file.
            publishUploadPreview(item, UploadPreviewStatus.CONFIRMED, update.canonicalId)
            refreshFeed()
        } else if (MomentOutboxJob.foregroundClaim(item.owner, item.id) == null &&
            failedUploads.containsKey(item.id)) {
            rememberQueuedUpload(item, item.failure ?: "Chưa gửi được. Hãy thử lại.")
        }
    }

    private fun removeUploadPreview(id: Long) {
        _uploadPreviews.update { rows -> rows.filterNot { it.id == id } }
    }

    internal fun pruneConfirmedUploadPreviews(index: MomentIndex) {
        _uploadPreviews.update { rows -> rows.filterNot { row ->
            row.status == UploadPreviewStatus.CONFIRMED && index.byOwner(row.owner).any(row::matches)
        } }
    }

    internal fun prepareMomentThumbnail(
        bitmap: Bitmap,
        original: ByteArray? = null,
        onStats: ((PhotoEncodingStats) -> Unit)? = null
    ): Deferred<ByteArray> =
        scope.async(Dispatchers.Default) { encodeMomentThumbnail(bitmap, original, onStats) }

    private suspend fun restoreUploadsLocked(owner: String) {
        if (restoredUploadOwner == owner || !activeAccount(owner)) return
        MomentOutboxJob.gate.withLock {
            val saved = withContext(Dispatchers.IO) { uploadStore.read(owner) }
            if (!activeAccount(owner)) return@withLock
            restoredUploadOwner = owner
            for (item in saved) {
                uploadSequence = maxOf(uploadSequence, item.id)
                if (item.confirmed) continue
                rememberQueuedUpload(item, item.failure ?: if (item.attemptedPost)
                    "Chưa xác nhận lần đăng trước." else "Ảnh đang chờ gửi.")
            }
            if (saved.any { !it.attemptedPost && !it.confirmed && it.restoreDate == null }) {
                MomentOutboxJob.schedule(LocketXApplication.instance, owner)
            }
        }
    }

    internal fun restoreMomentUploads() {
        val owner = sessionManager.currentUser.uid
        if (owner.isBlank() || !activeAccount(owner)) return
        scope.launch {
            uploadRestoreLock.withLock { restoreUploadsLocked(owner) }
        }
    }

    private val _streakRecoveryRevision = MutableStateFlow(0)

    val streakRecoveryRevision = _streakRecoveryRevision.asStateFlow()

    internal suspend fun fetchRecoveryCandidate(owner: String): Result<RecoveryCandidate?> {
        if (owner.isBlank() || !activeAccount(owner)) return Result.failure(IllegalStateException("Phiên đăng nhập đã thay đổi"))
        val result = fetchServerStreak(owner)
        if (!activeAccount(owner)) return Result.failure(IllegalStateException("Phiên đăng nhập đã thay đổi"))
        return result.map { streak ->
            // Server metadata is authoritative; never hide a candidate using
            // legacy local success flags or retained moment history.
            streakRecoveryDate(java.time.LocalDate.now(), streak.count, streak.lastUpdated)
                ?.let { RecoveryCandidate(it, streak.count) }
        }
    }

    internal suspend fun enqueueMoment(
        bitmap: Bitmap,
        caption: String,
        recipients: List<String>,
        videoFile: File?,
        preparedThumbnail: Deferred<ByteArray>?,
        overlaysJson: String = "[]",
        restoreDate: Int? = null,
        selfOnly: Boolean = false,
        expectedOwner: String? = null,
        groupId: String? = null,
        originalPhoto: ByteArray? = null
    ): MomentSendOutcome? {
        val firstAttempt = uploadRestoreLock.withLock {
            val owner = sessionManager.currentUser.uid
            if (owner.isBlank() || !activeAccount(owner) || (expectedOwner != null && expectedOwner != owner)) return@withLock null
            com.locket.app.core.network.MomentAudience.validate(owner, recipients, selfOnly, groupId)
            require(groupId == null || restoreDate == null) { "Không thể dùng bài nhóm để khôi phục chuỗi" }
            require(restoreDate == null || recipients.isEmpty()) { "Khôi phục chuỗi chỉ hỗ trợ Tất cả hoặc Tôi" }
            restoreUploadsLocked(owner)
            if (!activeAccount(owner) ||
                pendingUploads.size + failedUploads.size + (if (activeUpload != null) 1 else 0) >= 8) return@withLock null
            if (restoreDate != null) {
                check(videoFile == null && restoreDate == fetchRecoveryCandidate(owner).getOrThrow()?.date) { "Ngày khôi phục không còn phù hợp" }
                check(activeUpload?.restoreDate != restoreDate && pendingUploads.none { it.restoreDate == restoreDate } && failedUploads.values.none { it.restoreDate == restoreDate }) { "Ảnh khôi phục ngày này đã có trong hàng đợi" }
            }
            UploadCaption.validate(caption, overlaysJson)
            if (videoFile != null) check(videoFile.length() in 1L..com.locket.app.core.model.MomentVideoLimits.MAX_BYTES) { "Video không hợp lệ hoặc vượt quá 100 MB" }
            val bytes = if (videoFile == null) {
                // A reviewed payload must never silently change after preview.
                preparedThumbnail?.await()
                    ?: withContext(Dispatchers.Default) { encodeMomentThumbnail(bitmap, originalPhoto) }
            } else withContext(Dispatchers.Default) { encodeVideoMomentThumbnail(bitmap) }
            if (!activeAccount(owner)) return@withLock null
            uploadSequence = maxOf(uploadSequence + 1, System.currentTimeMillis())
            val id = uploadSequence
            // Once disk commit starts, finish the handoff even if the review
            // composable is disposed. An accepted job must not get stranded.
            withContext(kotlinx.coroutines.NonCancellable) {
                // Register ownership before the durable job can be seen by the worker.
                val completion = MomentOutboxJob.claim(owner, id)
                val item = try {
                    // A journal scan may clean an incomplete directory. Serialize the
                    // initial file commit with every worker scan and media transfer.
                    MomentOutboxJob.gate.withLock {
                        withContext(Dispatchers.IO) {
                            uploadStore.create(id, owner, videoFile, caption, recipients.toList(), overlaysJson, restoreDate, selfOnly, groupId) { output ->
                                output.write(bytes)
                            }
                        }
                    }
                } catch (e: Exception) {
                    MomentOutboxJob.finish(owner, id, MomentSendOutcome.QUEUED)
                    throw e
                }
                if (!activeAccount(owner)) {
                    MomentOutboxJob.gate.withLock {
                        withContext(Dispatchers.IO) { uploadStore.remove(item) }
                    }
                    MomentOutboxJob.finish(owner, id, MomentSendOutcome.QUEUED)
                    null
                } else {
                    if (!hasRealtimeNetwork() && restoreDate == null) {
                        rememberQueuedUpload(item, "Không có mạng. Ảnh đang chờ gửi.")
                        MomentOutboxJob.finish(owner, id, MomentSendOutcome.QUEUED)
                    } else {
                        pendingUploads.addLast(item)
                        publishUploadPreview(item, UploadPreviewStatus.SENDING)
                        drainMomentUploads()
                    }
                    if (restoreDate == null) MomentOutboxJob.schedule(LocketXApplication.instance, owner, newJob = true)
                    completion
                }
            }
        } ?: return null
        // The journal lock is released before waiting for the network.
        return firstAttempt.await()
    }

    fun retryMomentUpload(id: Long) {
        scope.launch {
            uploadRestoreLock.withLock {
                MomentOutboxJob.gate.withLock operation@{
                    val previous = failedUploads[id] ?: return@operation
                    if (!activeAccount(previous.owner)) return@operation
                    val item = withContext(Dispatchers.IO) {
                        uploadStore.read(previous.owner).firstOrNull { it.id == id }
                    } ?: run {
                        failedUploads.remove(id)
                        removeUploadPreview(id)
                        _momentUploadFailures.update { rows -> rows.filterNot { it.id == id } }
                        return@operation
                    }
                    // An ambiguous restore may already have posted even if the
                    // streak has not advanced. Never replay it merely on user retry.
                    if (item.restoreDate != null && item.attemptedPost) {
                        val current = fetchServerStreak(item.owner)
                        if (!activeAccount(item.owner)) return@operation
                        _streakRecoveryRevision.update { it + 1 }
                        val day = java.time.LocalDate.parse(item.restoreDate.toString(), java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
                        val last = current.getOrNull()?.lastUpdated
                        val message = if (last != null && !last.isBefore(day))
                            "Chuỗi trên máy chủ đã cập nhật; không gửi lại ảnh khôi phục."
                        else "Chưa xác nhận được lần gửi trước; không gửi lại để tránh đăng trùng."
                        _momentUploadFailures.update { rows -> rows.map { if (it.id == id) it.copy(message = message, showBanner = true) else it } }
                        return@operation
                    }
                    if (item.attemptedPost) {
                        val result = apiClient.fetchHistoryPage(ownOnly = true)
                        if (!activeAccount(item.owner)) return@operation
                        val page = result.getOrNull()
                        if (page == null) {
                            _momentUploadFailures.update { rows -> rows.map { if (it.id == id) it.copy(message = "Không kiểm tra được lịch sử; hãy thử lại khi có mạng.", showBanner = true) else it } }
                            return@operation
                        }
                        val existing = page.moments.firstOrNull { it.userUid == item.owner && item.thumbnailUrl != null && it.thumbnailUrl == item.thumbnailUrl }
                        if (existing != null) {
                            item.confirmed = true
                            publishUploadPreview(item, UploadPreviewStatus.CONFIRMED, existing.id)
                            withContext(Dispatchers.IO) { uploadStore.save(item); uploadStore.remove(item) }
                            failedUploads.remove(id)
                            _momentUploadFailures.update { rows -> rows.filterNot { it.id == id } }
                            refreshFeed()
                            return@operation
                        }
                        // A missing recent page entry is not proof the mutation failed.
                        // Do not replay a potentially successful non-idempotent POST.
                        _momentUploadFailures.update { rows -> rows.map { if (it.id == id) it.copy(message = "Chưa xác nhận được lần gửi trước; không gửi lại để tránh đăng trùng.", showBanner = true) else it } }
                        return@operation
                    }
                    // A retry is explicit. Keep the attemptedPost marker until a
                    // successful server response, so a second interruption is safe.
                    try {
                        item.failure = null
                        withContext(Dispatchers.IO) { uploadStore.save(item) }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        item.failure = e.message ?: "Không lưu được trạng thái gửi lại"
                        _momentUploadFailures.update { rows -> rows.map { if (it.id == id) it.copy(message = item.failure!!, showBanner = true) else it } }
                        return@operation
                    }
                    if (!activeAccount(item.owner)) return@operation
                    failedUploads.remove(id)
                    _momentUploadFailures.update { list -> list.filterNot { it.id == id } }
                    MomentOutboxJob.claim(item.owner, item.id)
                    pendingUploads.addLast(item)
                    publishUploadPreview(item, UploadPreviewStatus.SENDING)
                    if (item.restoreDate == null) MomentOutboxJob.schedule(LocketXApplication.instance, item.owner, newJob = true)
                    drainMomentUploads()
                }
            }
        }
    }

    fun discardMomentUpload(id: Long) {
        scope.launch {
            uploadRestoreLock.withLock {
                MomentOutboxJob.gate.withLock operation@{
                    val item = failedUploads[id] ?: return@operation
                    if (!activeAccount(item.owner)) return@operation
                    val removed = withContext(Dispatchers.IO) { uploadStore.remove(item) }
                    if (removed) {
                        failedUploads.remove(id)
                        removeUploadPreview(id)
                        _momentUploadFailures.update { list -> list.filterNot { it.id == id } }
                    }
                }
            }
        }
    }

    private fun drainMomentUploads() {
        if (uploadJob?.isActive == true) return
        uploadJob = scope.launch {
            try {
                while (pendingUploads.isNotEmpty()) {
                    val queued = pendingUploads.removeFirst()
                    activeUpload = queued
                    var outcome = MomentSendOutcome.QUEUED
                    try {
                        MomentOutboxJob.gate.withLock {
                            if (!activeAccount(queued.owner)) return@withLock
                            val item = withContext(Dispatchers.IO) {
                                uploadStore.read(queued.owner).firstOrNull { it.id == queued.id }
                            } ?: run {
                                removeUploadPreview(queued.id)
                                return@withLock
                            }
                            activeUpload = item
                            if (item.attemptedPost) {
                                rememberQueuedUpload(item, "Chưa xác nhận lần đăng trước.")
                                return@withLock
                            }
                            try {
                                if (!hasRealtimeNetwork()) error("Không có mạng. Ảnh đang chờ gửi.")
                                val canonicalId = uploadQueuedMoment(item)
                                item.confirmed = true
                                outcome = MomentSendOutcome.SENT
                                // A real server acknowledgement ends the visible attempt.
                                val cleanup = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                                    runCatching {
                                        uploadStore.save(item)
                                        uploadStore.remove(item)
                                    }
                                }
                                if (cleanup.isFailure) android.util.Log.w("LocketXUpload", "Confirmed journal cleanup failed")
                                if (activeAccount(item.owner)) {
                                    failedUploads.remove(item.id)
                                    _momentUploadFailures.update { rows -> rows.filterNot { it.id == item.id } }
                                    publishUploadPreview(item, UploadPreviewStatus.CONFIRMED, canonicalId)
                                    refreshFeed()
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                if (item.confirmed) {
                                    if (activeAccount(item.owner)) refreshFeed()
                                } else {
                                    item.failure = com.locket.app.core.common.safeMomentDiagnostic(
                                        e.message ?: "Không gửi được khoảnh khắc")
                                    withContext(Dispatchers.IO) { runCatching { uploadStore.save(item) } }
                                    rememberQueuedUpload(item, checkNotNull(item.failure))
                                }
                            }
                        }
                    } finally {
                        activeUpload = null
                        MomentOutboxJob.finish(queued.owner, queued.id, outcome)
                    }
                }
            } finally {
                // Process/VM shutdown must not leave an in-memory claim blocking the outbox.
                pendingUploads.forEach { MomentOutboxJob.finish(it.owner, it.id, MomentSendOutcome.QUEUED) }
            }
        }
    }

    private suspend fun uploadQueuedMoment(item: StoredMomentUpload): String? {
        com.locket.app.core.network.MomentAudience.validate(item.owner, item.recipients, item.selfOnly, item.groupId)
        val caption = UploadCaption.validate(item.caption, item.overlaysJson)
        check(activeAccount(item.owner) && apiClient.ensureFreshToken() && activeAccount(item.owner)) { "Phiên đăng nhập không hợp lệ" }
        val recovery = item.restoreDate?.let { date ->
            // Preserve the reviewed audience (all friends or self-only).
            check(item.recipients.isEmpty() && item.groupId == null && !item.hasVideo) {
                "Yêu cầu khôi phục không hợp lệ; hãy hủy và chọn lại ảnh"
            }
            checkNotNull(fetchRecoveryCandidate(item.owner).getOrThrow()?.takeIf { it.date == date }) {
                "Ngày khôi phục không còn phù hợp"
            }
        }
        uploadMomentMedia(LocketXApplication.instance, apiClient, uploadStore, item) { activeAccount(item.owner) }
        check(activeAccount(item.owner)) { "Phiên đăng nhập đã thay đổi" }
        val today = todayYyyymmdd()
        val streak = today.takeIf { item.restoreDate == null && sessionManager.streakLastUpdatedYyyymmdd != it }
        check(apiClient.ensureFreshToken() && activeAccount(item.owner)) { "Phiên đăng nhập không hợp lệ" }
        if (recovery != null) {
            check(streakRecoveryDate(java.time.LocalDate.now(), recovery.count,
                java.time.LocalDate.parse(recovery.date.toString(), java.time.format.DateTimeFormatter.BASIC_ISO_DATE).minusDays(1)) == recovery.date) {
                "Ngày khôi phục không còn phù hợp"
            }
        }
        item.attemptedPost = true
        // Write-ahead marker: never blindly retry an ambiguous post after restart.
        withContext(Dispatchers.IO) { uploadStore.save(item) }
        check(activeAccount(item.owner)) { "Phiên đăng nhập đã thay đổi" }
        val post = apiClient.postMoment(
            thumbnailUrl = checkNotNull(item.thumbnailUrl),
            caption = caption,
            recipients = item.recipients,
            md5 = checkNotNull(item.md5),
            videoUrl = item.videoUrl,
            updateStreakForYyyymmdd = streak,
            expectedUid = item.owner,
            restoreStreakForYyyymmdd = item.restoreDate,
            selfOnly = item.selfOnly,
            groupId = item.groupId,
            recoveryPreviousCount = recovery?.count
        )
        if (recovery != null && activeAccount(item.owner)) {
            // Only an explicit rate-limit rejection permits a manual retry.
            if (post.restoreRateLimited) {
                item.attemptedPost = false
                withContext(Dispatchers.IO) { uploadStore.save(item) }
            }
            _streakRecoveryRevision.update { it + 1 }
            if (!post.success && !post.restoreRateLimited) {
                // Re-read the authoritative state, but absence of progress is
                // not evidence that the previous POST did not create a moment.
                fetchServerStreak(item.owner)
                if (activeAccount(item.owner)) _streakRecoveryRevision.update { it + 1 }
            }
        }
        check(post.success) { post.errorMessage ?: "Lỗi đăng khoảnh khắc" }
        if (activeAccount(item.owner) && (streak != null || recovery != null)) {
            if (streak != null) sessionManager.streakLastUpdatedYyyymmdd = streak
            // The successful upload changed the day/restore state. Do not retain
            // a pre-upload snapshot or wake a background app to refresh it.
            invalidateDisplayStreak(item.owner)
            refreshDisplayStreak(item.owner, true)
        }
        return post.momentId
    }

    internal fun clearMomentUploads() {
        uploadJob?.cancel()
        uploadJob = null
        activeUpload?.let { MomentOutboxJob.finish(it.owner, it.id, MomentSendOutcome.QUEUED) }
        pendingUploads.forEach { MomentOutboxJob.finish(it.owner, it.id, MomentSendOutcome.QUEUED) }
        activeUpload = null
        pendingUploads.clear()
        failedUploads.clear()
        restoredUploadOwner = null
        _momentUploadFailures.value = emptyList()
        _uploadPreviews.value = emptyList()
    }

    internal fun isUploadActive(): Boolean = uploadJob?.isActive == true

    internal fun currentUploadJob(): kotlinx.coroutines.Job? = uploadJob

    internal suspend fun clearStoredUploads(owner: String) {
        uploadRestoreLock.withLock {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { uploadStore.clear(owner) }
        }
    }
}

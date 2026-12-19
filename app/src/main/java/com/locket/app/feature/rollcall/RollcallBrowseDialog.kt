package com.locket.app.feature.rollcall

import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import android.view.WindowManager
import kotlin.math.sqrt
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.graphics.lerp
import android.content.Context
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.common.formatChatTimestamp
import com.locket.app.core.model.Friend
import com.locket.app.core.network.deleteRollcallComment
import com.locket.app.core.network.deleteRollcallPost
import com.locket.app.core.network.fetchSocialData
import com.locket.app.core.network.likeRollcallComment
import com.locket.app.core.network.postRollcallComment
import com.locket.app.core.network.postRollcallReaction
import com.locket.app.core.network.reportRollcallComment
import com.locket.app.core.network.reportRollcallPost
import com.locket.app.core.network.resolveUserNames
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.LocalAvatarFallbackBackground
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.motion.LocketXMicroMotion
import com.locket.app.designsystem.motion.LocketXSprings
import com.locket.app.designsystem.motion.locketXCenterPopupEntrance
import com.locket.app.designsystem.motion.locketXPagerFling
import com.locket.app.designsystem.motion.rememberLocketXPopupEntrance
import com.locket.app.designsystem.motion.rememberLocketXStateColor
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.ambientOverlayColor
import com.locket.app.core.common.long
import com.locket.app.core.common.obj
import com.locket.app.core.common.rows
import com.locket.app.core.common.string
import com.locket.app.core.common.stringList
import com.locket.app.feature.feed.prefetchDiskWindow
import com.locket.app.feature.feed.rollcallDiskPrefetchUrls
import com.locket.app.core.media.PhotoRequestPurpose
import com.locket.app.core.media.photoRequest
import com.locket.app.feature.history.rememberHistoryDate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RollcallBrowseDialog(viewModel: LocketXViewModel, owner: String, friends: List<Friend>,
    initialPostUid: String? = null, initialOpenComments: Boolean = false,
    initialOpenPicker: Boolean = false, ambientBase: Color? = null, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dialogBackground = ambientOverlayColor(ambientBase ?: LocalAvatarFallbackBackground.current, Color(0xFF202023), 0.05f)
    val (today, _) = rememberHistoryDate()
    // Rollcall weeks anchor on the most recent Sunday (see rollcallAnchorDate).
    val anchor = rollcallAnchorDate(today)
    val weekStart = anchor.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
    val week = anchor.get(WeekFields.ISO.weekOfWeekBasedYear())
    val year = anchor.get(WeekFields.ISO.weekBasedYear())
    val weekLabel = remember(weekStart) {
        val format = java.time.format.DateTimeFormatter.ofPattern("dd/MM")
        "${weekStart.format(format)} – ${weekStart.plusDays(6).format(format)}"
    }
    var pendingPost by remember(owner, initialPostUid, anchor) { mutableStateOf(initialPostUid) }
    var targetMissing by remember(owner, initialPostUid, anchor) { mutableStateOf(false) }
    var commentsOpenedForTarget by remember(owner, initialPostUid, anchor) { mutableStateOf(false) }
    var pickerOpenedForPrompt by remember(owner, initialOpenPicker, anchor) { mutableStateOf(false) }
    var refresh by remember(owner, anchor) { mutableIntStateOf(0) }
    var posts by remember(owner, anchor) { mutableStateOf<List<JsonObject>>(emptyList()) }
    val rollcallPager = key(owner, anchor) { rememberPagerState { posts.size } }
    var error by remember(owner, anchor) { mutableStateOf<String?>(null) }
    var loading by remember(owner, anchor) { mutableStateOf(true) }
    var ownPosted by remember(owner, anchor) { mutableStateOf(false) }
    var currentWeekOwnPostId by remember(owner, anchor) { mutableStateOf<String?>(null) }
    val names = remember(friends) { friends.associateBy { it.uid } }
    var resolvedNames by remember(owner, anchor) {
        mutableStateOf<Map<String, Pair<String, String>>>(emptyMap())
    }
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    var selectedPhotos by remember(owner, anchor) { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    var selectionError by remember(owner, anchor) { mutableStateOf<String?>(null) }
    var uploadMessage by remember(owner, anchor) { mutableStateOf<String?>(null) }
    var commentPost by remember(owner, anchor) { mutableStateOf<JsonObject?>(null) }
    var commentItemUid by remember(owner, anchor) { mutableStateOf<String?>(null) }
    var uploadJob by remember(owner, anchor) { mutableStateOf<RollcallUploadJob?>(null) }
    var uploadTask by remember(owner, anchor) { mutableStateOf<Job?>(null) }
    var uploading by remember(owner, anchor) { mutableStateOf(false) }
    var uploadStage by remember(owner, anchor) { mutableStateOf("") }
    var uploadProgress by remember(owner, anchor) { mutableFloatStateOf(0f) }
    var uploadError by remember(owner, anchor) { mutableStateOf<String?>(null) }
    var confirmDeletePost by remember(owner, anchor) { mutableStateOf<JsonObject?>(null) }
    var confirmReportPost by remember(owner, anchor) { mutableStateOf<JsonObject?>(null) }
    var postActionInFlight by remember(owner, anchor) { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(2)) { result ->
        if (result.isNotEmpty() && !uploading) {
            val distinct = result.distinct()
            if (result.size == 2 && distinct.size == 2) {
                selectedPhotos = distinct
                selectionError = null
                uploadError = null
                uploadProgress = 0f
                uploadStage = ""
            } else {
                selectedPhotos = emptyList()
                selectionError = "Vui lòng chọn đúng 2 ảnh."
            }
        }
    }
    fun pickPhotos() {
        if (uploading) return
        selectionError = null
        try {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: Exception) {
            selectionError = "Không mở được thư viện ảnh."
        }
    }

    suspend fun fetchWeek(anchorDate: LocalDate): List<JsonObject> {
        val args = JsonObject().apply {
            addProperty("week_of_year", anchorDate.get(WeekFields.ISO.weekOfWeekBasedYear()))
            addProperty("year", anchorDate.get(WeekFields.ISO.weekBasedYear()))
            addProperty("source", "feed")
        }
        return viewModel.apiClient.fetchSocialData("getRollcallPosts", args, owner)
            .getOrThrow().rows("posts")
    }

    fun updatePost(updated: JsonObject) {
        val uid = updated.string("uid") ?: return
        posts = posts.map { if (it.string("uid") == uid) updated else it }
        if (commentPost?.string("uid") == uid) commentPost = updated
    }

    LaunchedEffect(owner, anchor, refresh, initialPostUid) {
        loading = true
        error = null
        try {
            var rows = fetchWeek(anchor)
            ownPosted = rows.any { rollcallPostUser(it) == owner }
            currentWeekOwnPostId = rows.firstOrNull { rollcallPostUser(it) == owner }?.string("uid")
            val target = pendingPost
            if (target != null && rows.none { it.string("uid") == target }) {
                // A notification only carries post_uid, not its week. Search a
                // bounded number of earlier Rollcall weeks, only for this
                // deep link, and append the found post to the current list.
                for (weeksAgo in 1..4) {
                    val older = try {
                        fetchWeek(anchor.minusWeeks(weeksAgo.toLong()))
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { emptyList() }
                    val found = older.firstOrNull { it.string("uid") == target }
                    if (found != null) {
                        rows = rows + found
                        break
                    }
                }
            }
            posts = rows
            targetMissing = pendingPost != null && rows.none { it.string("uid") == pendingPost }
            if (initialOpenComments && !commentsOpenedForTarget && pendingPost != null) {
                rows.firstOrNull { it.string("uid") == pendingPost }?.let { post ->
                    commentsOpenedForTarget = true
                    commentItemUid = post.rows("items").firstOrNull()?.string("uid")
                    commentPost = post
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Không tải được Rollcall" }
        finally { loading = false }
    }
    val rollcallMedia = remember(posts) {
        posts.map { post -> post.rows("items").mapNotNull { item ->
            sequenceOf("main_url", "mainUrl", "thumbnail_url", "thumbnailUrl")
                .mapNotNull { item.string(it) }.firstOrNull { it.startsWith("https://") }
        } }
    }
    // The current week's own post is an independent candidate, not an
    // alias for the first visible list item. Never warm an older deep-link post as current.
    val currentRollcallMedia = remember(posts, rollcallMedia, currentWeekOwnPostId) {
        val id = currentWeekOwnPostId
        if (id == null) emptyList() else rollcallMedia.getOrNull(
            posts.indexOfFirst { it.string("uid") == id }
        ).orEmpty()
    }
    LaunchedEffect(owner, rollcallMedia, currentRollcallMedia, uploading, commentPost != null) {
        if (uploading || commentPost != null || rollcallMedia.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            val index = rollcallPager.currentPage
            rollcallDiskPrefetchUrls(rollcallMedia, index, index, currentRollcallMedia)
        }.collectLatest { urls -> viewModel.prefetchDiskWindow(urls) }
    }
    LaunchedEffect(posts, pendingPost) {
        val target = pendingPost ?: return@LaunchedEffect
        val index = posts.indexOfFirst { it.string("uid") == target }
        if (index >= 0) {
            rollcallPager.scrollToPage(index)
            pendingPost = null
            targetMissing = false
        }
    }
    LaunchedEffect(owner, posts) {
        val unknown = posts.flatMap { post ->
            listOf(rollcallPostUser(post)) + post.rows("comments").map(::rollcallCommentUser)
        }.filter {
            it.isNotBlank() && it != owner && names[it] == null && resolvedNames[it] == null
        }.distinct()
        if (unknown.isNotEmpty()) {
            val resolved = viewModel.apiClient.resolveUserNames(unknown)
            if (resolved.isNotEmpty()) resolvedNames = resolvedNames + resolved
        }
    }
    LaunchedEffect(initialOpenPicker, loading) {
        if (initialOpenPicker && !pickerOpenedForPrompt && !loading && owner.isNotBlank()) {
            pickerOpenedForPrompt = true
            pickPhotos()
        }
    }

    // Keep a write-ahead guard even if the dialog or process is closed.
    // The marker contains no media URL or authentication material.
    val rollcallPostGuard = remember(context) {
        context.getSharedPreferences("rollcall_post_guard", android.content.Context.MODE_PRIVATE)
    }
    val rollcallGuardKey = "$owner:$year:$week"
    suspend fun clearRollcallGuard() = withContext(Dispatchers.IO) {
        rollcallPostGuard.edit().remove(rollcallGuardKey).commit()
    }

    fun discardUpload(then: () -> Unit = {}) {
        val job = uploadJob
        uploadJob = null
        selectedPhotos = emptyList()
        uploadError = null
        uploadStage = ""
        uploadProgress = 0f
        scope.launch {
            job?.discard(viewModel.apiClient, owner)
            withContext(Dispatchers.Main) { then() }
        }
    }

    fun finishUploadSuccess(current: List<JsonObject>?) {
        uploadJob?.deleteFiles()
        uploadJob = null
        selectedPhotos = emptyList()
        uploadError = null
        uploadMessage = "Đã đăng Rollcall tuần này."
        ownPosted = true
        if (current != null) {
            posts = current
            ownPosted = true
        } else {
            refresh++
        }
    }

    suspend fun reconcileOwnPost(): List<JsonObject>? {
        val current = try {
            fetchWeek(anchor)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { return null }
        return current.takeIf { rows -> rows.any { rollcallPostUser(it) == owner } }
    }

    fun startUpload() {
        if (uploading || ownPosted || selectedPhotos.size != 2) return
        uploading = true
        uploadError = null
        uploadMessage = null
        uploadTask = scope.launch {
            try {
                if (rollcallPostGuard.getBoolean(rollcallGuardKey, false)) {
                    val current = reconcileOwnPost()
                    if (current != null) {
                        clearRollcallGuard()
                        finishUploadSuccess(current)
                    } else {
                        uploadError = "Chưa xác nhận lần đăng trước; không đăng lại để tránh trùng."
                    }
                    return@launch
                }
                val job = uploadJob ?: run {
                    val prepared = prepareRollcallPhotos(context, selectedPhotos) { label, fraction ->
                        uploadStage = label
                        uploadProgress = fraction * 0.25f
                    }
                    RollcallUploadJob(prepared).also { uploadJob = it }
                }
                // A previous attempt may have reached the server even though
                // its acknowledgement was lost. Reconcile before posting again
                // so a retry cannot create a duplicate Rollcall.
                if (job.postAttempted && !job.posted) {
                    reconcileOwnPost()?.let { current ->
                        finishUploadSuccess(current)
                        return@launch
                    }
                    uploadError = "Chưa xác nhận lần đăng trước; không đăng lại để tránh trùng."
                    return@launch
                }
                val result = job.upload(viewModel.apiClient, owner, week, year, beforePost = {
                    withContext(Dispatchers.IO) {
                        check(rollcallPostGuard.edit().putBoolean(rollcallGuardKey, true).commit()) {
                            "Không lưu được trạng thái đăng Rollcall"
                        }
                    }
                }) { label, fraction ->
                    uploadStage = label
                    uploadProgress = 0.25f + fraction * 0.75f
                }
                result.onSuccess {
                    clearRollcallGuard()
                    finishUploadSuccess(null)
                }.onFailure { failure ->
                    if (failure is com.locket.app.core.network.LocketXApiClient.RollcallPostRejected) {
                        if (clearRollcallGuard()) {
                            job.allowRetryAfterRejection(failure)
                            uploadError = failure.message ?: "Máy chủ từ chối Rollcall"
                        } else {
                            uploadError = "Không lưu được trạng thái từ chối. Hãy kiểm tra lại Rollcall."
                        }
                        return@launch
                    }
                    if (job.postAttempted) {
                        reconcileOwnPost()?.let { current ->
                            clearRollcallGuard()
                            finishUploadSuccess(current)
                            return@launch
                        }
                    }
                    uploadError = failure.message ?: "Không đăng được Rollcall"
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                uploadError = null
                uploadStage = ""
            } catch (e: Exception) {
                uploadError = e.message ?: "Không đăng được Rollcall"
            } finally {
                uploading = false
                uploadTask = null
            }
        }
    }

    fun cancelUpload() {
        val task = uploadTask
        scope.launch {
            task?.cancel()
            task?.join()
            uploading = false
            discardUpload()
        }
    }

    val dismissAlpha = remember { Animatable(1f) }
    var closingCard by remember { mutableStateOf(false) }
    val latestDismiss by rememberUpdatedState(onDismiss)
    fun closeCard() {
        if (uploading || closingCard) return
        closingCard = true
        scope.launch {
            dismissAlpha.animateTo(0f, tween(LocketXMicroMotion.POPUP_EXIT_MS))
            latestDismiss()
        }
    }
    val closeRequest by rememberUpdatedState<() -> Unit>({ closeCard() })
    Dialog(
        onDismissRequest = closeRequest,
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)
    ) {
        val entrance = rememberLocketXPopupEntrance()
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            onDispose { }
        }
        val allowed by rememberUpdatedState(!uploading && !closingCard)
        val dismiss by rememberUpdatedState(onDismiss)
        val dragScope = rememberCoroutineScope()
        var dragOffset by remember { mutableFloatStateOf(0f) }
        var settleJob by remember { mutableStateOf<Job?>(null) }
        var settling by remember { mutableStateOf(false) }
        LaunchedEffect(uploading) {
            if (uploading) {
                settleJob?.cancelAndJoin()
                dragOffset = 0f
            }
        }

        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // Match the ordinary one-post card: square photo plus fixed header/footer.
            val cardWidth = (maxWidth - 40.dp).coerceIn(0.dp, 480.dp)
            val dialogHeight = minOf(cardWidth + 140.dp, maxHeight * 0.86f, 680.dp)
            val density = LocalDensity.current
            val cardHeight = with(density) { dialogHeight.toPx() }.coerceAtLeast(1f)
            val closeDistance = (with(density) { maxHeight.toPx() } + cardHeight) / 2f
            val resistance = with(density) { 1.dp.toPx() }
            val drag = rememberDraggableState { delta ->
                dragOffset = (dragOffset + delta).coerceIn(-cardHeight, closeDistance)
            }
            Canvas(Modifier.matchParentSize().pointerInput(Unit) {
                detectTapGestures { closeRequest() }
            }) {
                val progress = (dragOffset / closeDistance).coerceIn(0f, 1f)
                drawRect(Color.Black, alpha = 0.50f * (1f - progress) * dismissAlpha.value)
            }
            Surface(
                modifier = Modifier.width(cardWidth).height(dialogHeight)
                    .draggable(
                        state = drag,
                        orientation = Orientation.Vertical,
                        enabled = !uploading && !closingCard,
                        startDragImmediately = settling,
                        onDragStarted = { settleJob?.cancelAndJoin() },
                        onDragStopped = { velocity ->
                            if (allowed) {
                                val close = dragOffset + 0.2f * velocity >= cardHeight / 2f
                                settleJob?.cancelAndJoin()
                                settling = true
                                settleJob = dragScope.launch {
                                    try {
                                        animate(
                                            initialValue = dragOffset,
                                            targetValue = if (close) closeDistance else 0f,
                                            initialVelocity = velocity,
                                            animationSpec = LocketXSprings.SheetSettle
                                        ) { value, _ -> dragOffset = value }
                                        if (close && allowed) dismiss()
                                    } finally {
                                        settling = false
                                    }
                                }
                            } else dragOffset = 0f
                        }
                    )
                    .graphicsLayer {
                        translationY = if (dragOffset >= 0f) dragOffset else -2.5f * sqrt(-dragOffset * resistance)
                        alpha = dismissAlpha.value
                    }
                    .locketXCenterPopupEntrance(entrance),
                shape = RoundedCornerShape(28.dp),
                color = dialogBackground,
                contentColor = Color.White
            ) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    val actionTint by rememberLocketXStateColor(Color.White.copy(alpha = if (uploading) 0.35f else 1f))
                    Box(Modifier.fillMaxWidth().height(54.dp)) {
                        IconButton(enabled = owner.isNotBlank() && !uploading, onClick = { pickPhotos() },
                            modifier = Modifier.align(Alignment.CenterStart).size(44.dp)) {
                            Icon(Icons.Default.FileUpload, "Đăng Rollcall",
                                tint = actionTint,
                                modifier = Modifier.size(24.dp))
                        }
                        Column(Modifier.align(Alignment.Center).padding(horizontal = 46.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Rollcall", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                            Text(weekLabel, color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(enabled = !uploading && !closingCard, onClick = closeRequest,
                            modifier = Modifier.align(Alignment.CenterEnd).size(44.dp)) {
                            Icon(Icons.Default.Close, "Đóng Rollcall",
                                tint = actionTint,
                                modifier = Modifier.size(24.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    selectionError?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    }
                    uploadMessage?.let { message ->
                        Text(message, color = Color.White.copy(alpha = 0.78f), fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    }
                    if (ownPosted && uploadMessage == null) {
                        Text("Bạn đã đăng Rollcall tuần này.", color = Color.White.copy(alpha = 0.55f),
                            fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    }
                    if (targetMissing && !loading && posts.isNotEmpty()) {
                        Text("Bài từ thông báo không còn trong các tuần gần đây.", color = Color.White.copy(alpha = 0.6f),
                            fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            textAlign = TextAlign.Center)
                    }
                    if (posts.isEmpty()) {
                        Box(Modifier.fillMaxWidth().weight(1f),
                            contentAlignment = Alignment.Center) {
                            when {
                                loading -> CircularProgressIndicator(Modifier.size(28.dp), color = LocketXYellow)
                                error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("Try again after a few minutes.",
                                        color = Color.White.copy(alpha = 0.75f), fontSize = 15.sp,
                                        textAlign = TextAlign.Center)
                                    TextButton(onClick = { refresh++ }) {
                                        Text("Thử lại", color = LocketXYellow)
                                    }
                                }
                                else -> Text("Chưa có Rollcall trong tuần này",
                                    color = Color.White.copy(alpha = 0.62f), fontSize = 15.sp,
                                    textAlign = TextAlign.Center)
                            }
                        }
                    } else {
                        if (error != null) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Try again after a few minutes.",
                                    modifier = Modifier.weight(1f), color = Color.White.copy(alpha = 0.75f),
                                    fontSize = 13.sp)
                                TextButton(onClick = { refresh++ }) { Text("Thử lại", color = LocketXYellow) }
                            }
                        }
                        HorizontalPager(
                            state = rollcallPager,
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            key = { index -> posts[index].string("uid") ?: "rollcall-$index" },
                            flingBehavior = locketXPagerFling(rollcallPager),
                            beyondViewportPageCount = 0,
                            overscrollEffect = null
                        ) { index ->
                            val post = posts.getOrNull(index)
                            if (post != null) {
                                val uid = rollcallPostUser(post)
                                val friend = names[uid]
                                val resolved = resolvedNames[uid]
                                val name = if (uid == owner) "Bạn"
                                    else friend?.displayName?.ifBlank { friend.username }
                                        ?: resolved?.first ?: "Bạn bè"
                                val avatar = if (uid == owner) currentUser.profilePictureUrl
                                    else friend?.avatarUrl?.takeIf { it.isNotBlank() }
                                        ?: resolved?.second.orEmpty()
                                RollcallFloatingCard(
                                        post = post,
                                        name = name,
                                        avatarUrl = avatar,
                                        uid = uid,
                                        owner = owner,
                                        actionInFlight = postActionInFlight == post.string("uid"),
                                        onComments = { itemUid ->
                                            commentItemUid = itemUid
                                            commentPost = post
                                        },
                                        onReaction = { itemUid, emoji ->
                                            val postUid = post.string("uid").orEmpty()
                                            if (postActionInFlight == null && itemUid.isNotBlank()) {
                                                postActionInFlight = postUid
                                                scope.launch {
                                                    val result = viewModel.apiClient.postRollcallReaction(
                                                        owner, itemUid, postUid, uid, emoji)
                                                    postActionInFlight = null
                                                    result.onSuccess { refresh++ }
                                                        .onFailure {
                                                            selectionError = it.message ?: "Không gửi được cảm xúc"
                                                        }
                                                }
                                            }
                                        },
                                        onDelete = { confirmDeletePost = post },
                                        onReport = { confirmReportPost = post }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (selectedPhotos.size == 2 && !closingCard) {
        RollcallUploadPreview(
            photos = selectedPhotos,
            uploading = uploading,
            stage = uploadStage,
            progress = uploadProgress,
            error = uploadError,
            alreadyPosted = ownPosted,
            retry = uploadJob != null,
            onConfirm = { startUpload() },
            onPickAgain = { discardUpload { pickPhotos() } },
            onDismiss = { if (uploading) cancelUpload() else discardUpload() }
        )
    }
    commentPost?.let { initial ->
        val post = initial.string("uid")?.let { id -> posts.firstOrNull { it.string("uid") == id } } ?: initial
        RollcallCommentsSheet(
            viewModel = viewModel,
            post = post,
            owner = owner,
            friends = friends,
            resolvedNames = resolvedNames,
            ownName = currentUser.displayName,
            ownAvatar = currentUser.profilePictureUrl,
            initialItemUid = commentItemUid,
            sheetColor = dialogBackground,
            onPostUpdated = { updated -> updatePost(updated) },
            onDismiss = { commentPost = null }
        )
    }
    confirmDeletePost?.let { post ->
        LocketXDialog(
            onDismissRequest = { if (postActionInFlight == null) confirmDeletePost = null },
            title = { Text("Xóa Rollcall?") },
            text = { Text("Bài Rollcall tuần này của bạn sẽ bị xóa khỏi máy chủ.") },
            confirmButton = {
                DialogAction(destructive = true,
                    enabled = postActionInFlight == null,
                    onClick = {
                        val postUid = post.string("uid").orEmpty()
                        postActionInFlight = postUid
                        scope.launch {
                            val result = viewModel.apiClient.deleteRollcallPost(owner, postUid)
                            postActionInFlight = null
                            confirmDeletePost = null
                            result.onSuccess {
                                posts = posts.filterNot { it.string("uid") == postUid }
                                uploadMessage = "Đã xóa Rollcall của bạn."
                                refresh++
                            }.onFailure {
                                selectionError = it.message ?: "Không xóa được Rollcall"
                            }
                        }
                    }
                ) { Text("Xóa") }
            },
            dismissButton = {
                DialogAction(secondary = true, enabled = postActionInFlight == null,
                    onClick = { confirmDeletePost = null }) { Text("Hủy") }
            }
        )
    }
    confirmReportPost?.let { post ->
        LocketXDialog(
            onDismissRequest = { if (postActionInFlight == null) confirmReportPost = null },
            title = { Text("Báo cáo Rollcall?") },
            text = { Text("Bài này sẽ được gửi tới Locket để kiểm tra.") },
            confirmButton = {
                DialogAction(destructive = true,
                    enabled = postActionInFlight == null,
                    onClick = {
                        val postUid = post.string("uid").orEmpty()
                        postActionInFlight = postUid
                        scope.launch {
                            val result = viewModel.apiClient.reportRollcallPost(
                                owner, postUid, rollcallPostUser(post))
                            postActionInFlight = null
                            confirmReportPost = null
                            result.onSuccess { uploadMessage = "Đã báo cáo Rollcall." }
                                .onFailure {
                                    selectionError = it.message ?: "Không báo cáo được Rollcall"
                                }
                        }
                    }
                ) { Text("Báo cáo") }
            },
            dismissButton = {
                DialogAction(secondary = true, enabled = postActionInFlight == null,
                    onClick = { confirmReportPost = null }) { Text("Hủy") }
            }
        )
    }
}

@Composable
internal fun RollcallFloatingCard(
    post: JsonObject, name: String, avatarUrl: String, uid: String, owner: String,
    actionInFlight: Boolean,
    onComments: (String?) -> Unit,
    onReaction: (String, String) -> Unit,
    onDelete: () -> Unit,
    onReport: () -> Unit
) {
    val items = remember(post) { post.rows("items") }
    val photos = remember(post) {
        items.mapNotNull { item ->
            val url = sequenceOf("main_url", "mainUrl", "thumbnail_url", "thumbnailUrl")
                .mapNotNull { item.string(it) }.firstOrNull { it.startsWith("https://") }
            url?.let { item to it }
        }
    }
    val comments = post.get("comments")?.takeIf { it.isJsonArray }?.asJsonArray?.size()
        ?: post.long("comment_count")?.toInt() ?: post.long("comments_count")?.toInt()
    val reactions = remember(post) {
        items.sumOf { item ->
            item.get("reactions")?.takeIf { it.isJsonArray }?.asJsonArray?.size() ?: 0
        }
    }
    val date = remember(post) {
        post.rollcallTimestampMs("created_at", "createdAt")?.let { ms ->
            runCatching {
                Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
            }.getOrNull()
        }
    }
    var selectedPhoto by rememberSaveable(post.string("uid")) { mutableIntStateOf(0) }
    val photoIndex = selectedPhoto.coerceIn(0, (photos.size - 1).coerceAtLeast(0))
    var reactionPickerOpen by remember(post.string("uid")) { mutableStateOf(false) }
    val photoInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (photos.isNotEmpty()) {
            val shape = RoundedCornerShape(28.dp)
            val currentItem = photos[photoIndex].first
            val currentReactions = remember(post, photoIndex) {
                currentItem.rows("reactions")
                    .mapNotNull { it.string("reaction") }
                    .groupingBy { it }.eachCount().entries.toList()
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp)
                .padding(top = 20.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                val photoSide = minOf(maxWidth, maxHeight)
                val imageContext = LocalContext.current
                val imagePx = with(LocalDensity.current) { photoSide.roundToPx().coerceAtLeast(1) }
                val frontUrl = photos[photoIndex].second
                val frontRequest = remember(imageContext, frontUrl, imagePx) {
                    photoRequest(imageContext, frontUrl, imagePx, PhotoRequestPurpose.Ui).build()
                }
                Box(Modifier.size(photoSide)) {
                if (photos.size > 1) {
                    val behind = (photoIndex + 1) % photos.size
                    val behindUrl = photos[behind].second
                    val behindRequest = remember(imageContext, behindUrl, imagePx) {
                        photoRequest(imageContext, behindUrl, imagePx, PhotoRequestPurpose.Ui).build()
                    }
                    MediaAsyncImage(behindRequest, null,
                        Modifier.fillMaxSize().padding(horizontal = 8.dp)
                            .offset(y = (-15).dp).rotate(-4f)
                            .clip(shape).background(LocketXAvatarBg),
                        contentScale = ContentScale.Crop)
                }
                Box(Modifier.fillMaxSize().shadow(8.dp, shape).clip(shape)
                    .background(LocketXAvatarBg).clickable(
                        enabled = photos.size > 1,
                        interactionSource = photoInteraction,
                        indication = null,
                        onClickLabel = "Xem ảnh tiếp theo"
                    ) {
                        reactionPickerOpen = false
                        selectedPhoto = (photoIndex + 1) % photos.size
                    }) {
                    MediaAsyncImage(frontRequest, "Ảnh ${photoIndex + 1} của $name",
                        Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Text("${photoIndex + 1} / ${photos.size}", color = Color.White,
                    fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = .42f)).padding(horizontal = 10.dp, vertical = 5.dp))
                if (currentReactions.isNotEmpty()) {
                    Row(
                        Modifier.align(Alignment.BottomStart).padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        currentReactions.take(4).forEach { (emoji, count) ->
                            Text(if (count > 1) "$emoji $count" else emoji, color = Color.White,
                                fontSize = 14.sp,
                                modifier = Modifier.clip(CircleShape)
                                    .background(Color.Black.copy(alpha = .42f))
                                    .padding(horizontal = 9.dp, vertical = 5.dp))
                        }
                    }
                }
                if (reactionPickerOpen) {
                    Row(
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 52.dp)
                            .clip(CircleShape).background(Color.Black.copy(alpha = .72f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        listOf("❤️", "😂", "😮", "😢", "🔥", "👍").forEach { emoji ->
                            TextButton(
                                enabled = !actionInFlight,
                                onClick = {
                                    reactionPickerOpen = false
                                    onReaction(currentItem.string("uid").orEmpty(), emoji)
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                            ) { Text(emoji, fontSize = 20.sp) }
                        }
                    }
                }
                IconButton(
                    enabled = !actionInFlight,
                    onClick = { reactionPickerOpen = !reactionPickerOpen },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).size(42.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = .42f))
                ) {
                    Icon(Icons.Outlined.AddReaction, "Thả cảm xúc vào ảnh này",
                        tint = Color.White, modifier = Modifier.size(22.dp))
                }
                if (photos.size > 1) {
                    Row(Modifier.align(Alignment.BottomCenter).padding(12.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = .38f)).padding(horizontal = 8.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        val first = (photoIndex - 2).coerceIn(0, (photos.size - 5).coerceAtLeast(0))
                        for (index in first until minOf(first + 5, photos.size)) {
                            Box(Modifier.size(if (index == photoIndex) 8.dp else 6.dp)
                                .clip(CircleShape).background(Color.White.copy(alpha = if (index == photoIndex) 1f else .48f)))
                        }
                    }
                }
                }
            }
        } else Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Text("Không có ảnh hiển thị", color = Color.White.copy(alpha = .62f))
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(LocketXAvatarBg)) {
                AvatarAsyncImage(avatarUrl, null, Modifier.fillMaxSize(), name = name, uid = uid)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                date?.let { Text(it, color = Color.White.copy(alpha = .55f), fontSize = 12.sp, maxLines = 1) }
            }
            if (reactions > 0) Text("$reactions cảm xúc · ", fontSize = 12.sp,
                color = Color.White.copy(alpha = .64f))
            val actionsEnabled = !actionInFlight && uid.isNotBlank()
            val actionTint = Color.White.copy(alpha = .88f)
            RollcallFooterAction(
                description = if (uid == owner) "Xóa Rollcall" else "Báo cáo Rollcall",
                enabled = actionsEnabled,
                onClick = { if (uid == owner) onDelete() else onReport() }
            ) {
                Icon(Icons.Default.MoreHoriz, null,
                    tint = if (actionsEnabled) actionTint else actionTint.copy(alpha = .38f),
                    modifier = Modifier.size(28.dp))
            }
            RollcallFooterAction(
                description = comments?.let { "$it bình luận" } ?: "Bình luận",
                onClick = {
                    // Keep the comment target tied to the currently displayed photo.
                    onComments(photos.getOrNull(photoIndex)?.first?.string("uid")
                        ?: items.firstOrNull()?.string("uid"))
                }
            ) {
                val tint = actionTint
                Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val w = size.width
                        val h = size.height
                        val outline = Path().apply {
                            moveTo(w * .15f, h * .65f)
                            cubicTo(w * -.01f, h * .38f, w * .20f, h * .07f, w * .51f, h * .07f)
                            cubicTo(w * .78f, h * .07f, w * .93f, h * .24f, w * .93f, h * .49f)
                            cubicTo(w * .93f, h * .75f, w * .73f, h * .89f, w * .49f, h * .87f)
                            lineTo(w * .34f, h * .84f)
                            quadraticTo(w * .17f, h * .95f, w * .08f, h * .92f)
                            close()
                        }
                        drawPath(outline, tint, style = Stroke(width = 1.9.dp.toPx(),
                            cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                    comments?.let { count ->
                        Text(if (count > 99) "99+" else count.toString(),
                            color = tint, fontWeight = FontWeight.Bold,
                            fontSize = if (count > 99) 8.sp else if (count > 9) 11.sp else 13.sp,
                            maxLines = 1, modifier = Modifier.offset(y = (-1).dp).clearAndSetSemantics {})
                    }
                }
            }
        }
    }
}

/** Keep both footer actions on the same 48 dp touch grid; only the glyph scales. */
@Composable
internal fun RollcallFooterAction(
    description: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed && enabled) .92f else 1f,
        animationSpec = tween(LocketXMicroMotion.STATE_MS),
        label = "rollcall-footer-press"
    )
    IconButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = Modifier.size(48.dp).semantics { contentDescription = description }
    ) {
        Box(Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }, contentAlignment = Alignment.Center) {
            content()
        }
    }
}

/** The picker enforces exactly two distinct images before entering this preview. */
@Composable
internal fun RollcallUploadPreview(
    photos: List<android.net.Uri>,
    uploading: Boolean,
    stage: String,
    progress: Float,
    error: String?,
    alreadyPosted: Boolean,
    retry: Boolean,
    onConfirm: () -> Unit,
    onPickAgain: () -> Unit,
    onDismiss: () -> Unit
) {
    LocketXDialog(
        onDismissRequest = onDismiss,
        title = { Text("Đăng Rollcall") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    photos.forEachIndexed { index, uri ->
                        MediaAsyncImage(uri, "Ảnh ${index + 1}",
                            Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(18.dp)),
                            contentScale = ContentScale.Crop)
                    }
                }
                when {
                    uploading -> {
                        Text(stage.ifBlank { "Đang đăng Rollcall…" },
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    error != null -> Text(error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    alreadyPosted -> Text(
                        "Bạn đã đăng Rollcall tuần này. Đăng lại có thể bị máy chủ từ chối; " +
                            "hãy xóa bài cũ trước nếu muốn thay ảnh.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    else -> Text("Đã chọn đúng 2 ảnh. Bấm Đăng để tải lên Rollcall tuần này.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text(if (uploading) "Hủy tải lên" else "Đóng")
                }
            }
        },
        confirmButton = {
            DialogAction(onClick = onConfirm, enabled = !uploading) {
                Text(if (retry && error != null) "Thử lại" else "Đăng")
            }
        },
        dismissButton = {
            DialogAction(secondary = true, onClick = onPickAgain, enabled = !uploading) { Text("Chọn lại") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RollcallCommentsSheet(
    viewModel: LocketXViewModel,
    post: JsonObject,
    owner: String,
    friends: List<Friend>,
    resolvedNames: Map<String, Pair<String, String>>,
    ownName: String,
    ownAvatar: String,
    initialItemUid: String?,
    sheetColor: Color,
    onPostUpdated: (JsonObject) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val postUid = post.string("uid").orEmpty()
    val postUserUid = rollcallPostUser(post)
    val rawComments = post.get("comments")?.takeIf { it.isJsonArray }?.asJsonArray
    var comments by remember(postUid) {
        mutableStateOf(
            post.rows("comments").sortedWith(
                compareBy { it.rollcallTimestampMs("created_at", "createdAt") ?: Long.MAX_VALUE }
            )
        )
    }
    val names = remember(friends) { friends.associateBy { it.uid } }
    var input by remember(postUid) { mutableStateOf("") }
    var sending by remember(postUid) { mutableStateOf(false) }
    var sheetError by remember(postUid) { mutableStateOf<String?>(null) }
    var sheetMessage by remember(postUid) { mutableStateOf<String?>(null) }
    var replyTo by remember(postUid) { mutableStateOf<JsonObject?>(null) }
    var likeInFlight by remember(postUid) { mutableStateOf<Set<String>>(emptySet()) }
    var menuCommentUid by remember(postUid) { mutableStateOf<String?>(null) }
    var expandedTimestampKey by remember(postUid) { mutableStateOf<String?>(null) }
    var confirmAction by remember(postUid) { mutableStateOf<Pair<JsonObject, String>?>(null) }
    var actionInFlight by remember(postUid) { mutableStateOf(false) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val composerColor = ambientOverlayColor(sheetColor, Color(0xFF333333), 0.075f)
    val commentAvatarColor = ambientOverlayColor(sheetColor, LocketXAvatarBg, 0.12f)
    val ownBubbleColor = lerp(sheetColor, LocketXYellow, 0.24f)
    val otherBubbleColor = lerp(sheetColor, Color.White, 0.13f)

    fun publishUpdated(newComments: List<JsonObject>) {
        comments = newComments
        val updated = post.deepCopy()
        updated.add("comments", JsonArray().apply {
            newComments.forEach { add(it.deepCopy()) }
        })
        onPostUpdated(updated)
    }

    fun displayName(uid: String): String = when {
        uid == owner -> ownName.ifBlank { "Bạn" }
        else -> names[uid]?.displayName?.ifBlank { names[uid]?.username }
            ?: resolvedNames[uid]?.first ?: "Không rõ người gửi"
    }

    fun sendComment() {
        val text = input.trim()
        if (text.isEmpty() || sending) return
        val itemUid = replyTo?.let(::rollcallCommentItemUid)
            ?: initialItemUid
            ?: post.rows("items").firstOrNull()?.string("uid")
        if (itemUid.isNullOrBlank() || postUid.isBlank() || postUserUid.isBlank()) {
            sheetError = "Bài này thiếu thông tin để bình luận."
            return
        }
        sending = true
        sheetError = null
        sheetMessage = null
        val replyUserUid = replyTo?.let(::rollcallCommentUser)?.takeIf { it.isNotBlank() }
        scope.launch {
            val result = viewModel.apiClient.postRollcallComment(
                owner = owner,
                body = text,
                postItemUid = itemUid,
                postUid = postUid,
                postUserUid = postUserUid,
                replyUserUid = replyUserUid
            )
            sending = false
            result.onSuccess { created ->
                val createdUid = created.string("uid")
                val merged = if (createdUid != null && comments.any { it.string("uid") == createdUid }) {
                    comments.map { if (it.string("uid") == createdUid) created else it }
                } else {
                    comments + created
                }
                publishUpdated(merged.sortedWith(
                    compareBy { it.rollcallTimestampMs("created_at", "createdAt") ?: Long.MAX_VALUE }
                ))
                input = ""
                replyTo = null
                scope.launch {
                    if (merged.isNotEmpty()) listState.animateScrollToItem(merged.lastIndex)
                }
            }.onFailure {
                sheetError = it.message ?: "Không gửi được bình luận"
            }
        }
    }

    LaunchedEffect(postUid) {
        if (comments.isNotEmpty()) listState.scrollToItem(comments.lastIndex)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = sheetColor,
        contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        dragHandle = {
            Box(Modifier.padding(vertical = 10.dp).size(width = 32.dp, height = 4.dp)
                .clip(CircleShape).background(Color.White.copy(alpha = .32f)))
        }
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.60f)
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${comments.size} bình luận",
                fontSize = 18.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = 4.dp))
            Spacer(Modifier.height(8.dp))
            if (comments.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(if (rawComments?.size() == 0 || rawComments == null) "Chưa có bình luận"
                        else "Chưa tải được nội dung bình luận",
                        color = Color.White.copy(alpha = .6f), fontSize = 14.sp)
                }
            } else {
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = listState,
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Bottom),
                    contentPadding = PaddingValues(vertical = 8.dp)) {
                    items(comments, key = { it.string("uid") ?: it.toString() }) { comment ->
                        val uid = rollcallCommentUser(comment)
                        val friend = names[uid]
                        val name = displayName(uid)
                        val avatar = if (uid == owner) ownAvatar
                            else friend?.avatarUrl?.takeIf { it.isNotBlank() }
                                ?: resolvedNames[uid]?.second.orEmpty()
                        val body = comment.string("body")
                        val commentUid = comment.string("uid").orEmpty()
                        val likes = comment.stringList("likes")
                        val liked = owner in likes
                        val timestamp = comment.rollcallTimestampMs("created_at", "createdAt")
                        val timestampKey = comment.string("uid") ?: comment.toString()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                            Box(Modifier.padding(top = 19.dp).size(36.dp).clip(CircleShape).background(commentAvatarColor)) {
                                CompositionLocalProvider(LocalAvatarFallbackBackground provides commentAvatarColor) {
                                    AvatarAsyncImage(avatar, null, Modifier.fillMaxSize(), name = name, uid = uid)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 10.dp))
                                Spacer(Modifier.height(4.dp))
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                        val bubble = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp,
                                            bottomStart = 6.dp, bottomEnd = 22.dp)
                                        Text(
                                            body ?: "Không đọc được bình luận",
                                            fontSize = 15.sp, lineHeight = 20.sp,
                                            color = Color.White.copy(alpha = .96f),
                                            modifier = Modifier.weight(1f, fill = false)
                                                .clip(bubble)
                                                .background(if (uid == owner) ownBubbleColor else otherBubbleColor)
                                                .clickable(enabled = timestamp != null, onClickLabel = "Hiện hoặc ẩn thời gian") {
                                                    expandedTimestampKey = if (expandedTimestampKey == timestampKey) null else timestampKey
                                                }
                                                .padding(horizontal = 12.dp, vertical = 9.dp)
                                        )
                                        Box {
                                            IconButton(
                                                enabled = commentUid.isNotBlank() && !actionInFlight,
                                                onClick = { menuCommentUid = commentUid },
                                                modifier = Modifier.size(40.dp)
                                            ) {
                                                Icon(Icons.Default.MoreHoriz, "Tùy chọn bình luận",
                                                    tint = Color.White.copy(alpha = .44f), modifier = Modifier.size(19.dp))
                                            }
                                            DropdownMenu(
                                                expanded = menuCommentUid == commentUid,
                                                onDismissRequest = { menuCommentUid = null }
                                            ) {
                                                DropdownMenuItem(
                                                    text = { Text("Trả lời") },
                                                    onClick = {
                                                        menuCommentUid = null
                                                        replyTo = comment
                                                    }
                                                )
                                                if (uid == owner) {
                                                    DropdownMenuItem(
                                                        text = { Text("Xóa bình luận") },
                                                        onClick = {
                                                            menuCommentUid = null
                                                            confirmAction = comment to "delete"
                                                        }
                                                    )
                                                } else {
                                                    DropdownMenuItem(
                                                        text = { Text("Báo cáo bình luận") },
                                                        onClick = {
                                                            menuCommentUid = null
                                                            confirmAction = comment to "report"
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            enabled = commentUid.isNotBlank() && commentUid !in likeInFlight,
                                            onClick = {
                                                likeInFlight = likeInFlight + commentUid
                                                sheetError = null
                                                scope.launch {
                                                    val result = viewModel.apiClient.likeRollcallComment(
                                                        owner, postUid, postUserUid, commentUid, !liked)
                                                    likeInFlight = likeInFlight - commentUid
                                                    result.onSuccess {
                                                        val updated = comment.deepCopy()
                                                        val newLikes = if (liked) likes - owner
                                                            else (likes + owner).distinct()
                                                        updated.add("likes", JsonArray().apply {
                                                            newLikes.forEach { add(it) }
                                                        })
                                                        publishUpdated(comments.map {
                                                            if (it.string("uid") == commentUid) updated else it
                                                        })
                                                    }.onFailure {
                                                        sheetError = it.message ?: "Không thích được bình luận"
                                                    }
                                                }
                                            },
                                            modifier = Modifier.size(40.dp)
                                        ) {
                                            Icon(
                                                if (liked) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                                                if (liked) "Bỏ thích bình luận" else "Thích bình luận",
                                                tint = if (liked) Color(0xFFFF4D67) else Color.White.copy(alpha = .58f),
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                        if (likes.isNotEmpty()) {
                                            Text("${likes.size}", fontSize = 12.sp,
                                                color = Color.White.copy(alpha = .6f))
                                        }
                                    }
                                }
                                if (timestamp != null) {
                                    val shown = expandedTimestampKey == timestampKey
                                    val timestampAlpha = animateFloatAsState(
                                        targetValue = if (shown) 1f else 0f,
                                        animationSpec = tween(if (shown) 140 else 0),
                                        label = "rollcall-comment-timestamp"
                                    )
                                    // Keep identical measured bounds in both states; animate only drawing.
                                    Text(formatChatTimestamp(timestamp), fontSize = 11.sp,
                                        color = Color.White.copy(alpha = .48f),
                                        modifier = Modifier.padding(start = 10.dp, top = 4.dp)
                                            .graphicsLayer { alpha = timestampAlpha.value }
                                            .then(if (shown) Modifier else Modifier.clearAndSetSemantics {}),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            sheetError?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
            sheetMessage?.let { message ->
                Text(message, color = Color.White.copy(alpha = .72f), fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
            replyTo?.let { target ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Đang trả lời ${displayName(rollcallCommentUser(target))}",
                        color = Color.White.copy(alpha = .65f), fontSize = 12.sp,
                        modifier = Modifier.weight(1f))
                    IconButton(onClick = { replyTo = null }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, "Hủy trả lời", tint = Color.White,
                            modifier = Modifier.size(18.dp))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(composerColor)
                .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = input,
                    onValueChange = { input = it.take(2000) },
                    enabled = !sending,
                    modifier = Modifier.weight(1f).padding(vertical = 11.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 15.sp),
                    cursorBrush = SolidColor(LocketXYellow),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { sendComment() }),
                    maxLines = 4,
                    decorationBox = { inner ->
                        Box {
                            if (input.isEmpty()) {
                                Text("Thêm bình luận...", color = Color.White.copy(alpha = .45f),
                                    fontSize = 15.sp)
                            }
                            inner()
                        }
                    }
                )
                IconButton(onClick = { sendComment() },
                    enabled = input.isNotBlank() && !sending,
                    modifier = Modifier.size(44.dp)) {
                    if (sending) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = LocketXYellow,
                            strokeWidth = 2.dp)
                    } else {
                        Box(Modifier.size(32.dp).clip(CircleShape).background(
                            if (input.isNotBlank()) LocketXYellow else Color.White.copy(alpha = .10f)
                        ), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.ArrowUpward, "Gửi bình luận",
                                tint = if (input.isNotBlank()) Color.Black else Color.White.copy(alpha = .4f),
                                modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    confirmAction?.let { (comment, action) ->
        val isDelete = action == "delete"
        LocketXDialog(
            onDismissRequest = { if (!actionInFlight) confirmAction = null },
            title = { Text(if (isDelete) "Xóa bình luận?" else "Báo cáo bình luận?") },
            text = {
                Text(if (isDelete) "Bình luận của bạn sẽ bị xóa khỏi máy chủ."
                    else "Bình luận này sẽ được gửi tới Locket để kiểm tra.")
            },
            confirmButton = {
                DialogAction(destructive = true,
                    enabled = !actionInFlight,
                    onClick = {
                        val commentUid = comment.string("uid").orEmpty()
                        actionInFlight = true
                        sheetError = null
                        scope.launch {
                            val result = if (isDelete) {
                                viewModel.apiClient.deleteRollcallComment(
                                    owner, postUid, postUserUid, commentUid)
                            } else {
                                viewModel.apiClient.reportRollcallComment(
                                    owner, postUid, postUserUid, commentUid)
                            }
                            actionInFlight = false
                            confirmAction = null
                            result.onSuccess {
                                if (isDelete) {
                                    publishUpdated(comments.filterNot {
                                        it.string("uid") == commentUid
                                    })
                                    sheetMessage = "Đã xóa bình luận."
                                } else {
                                    sheetMessage = "Đã báo cáo bình luận."
                                }
                            }.onFailure {
                                sheetError = it.message
                                    ?: if (isDelete) "Không xóa được bình luận"
                                    else "Không báo cáo được bình luận"
                            }
                        }
                    }
                ) { Text(if (isDelete) "Xóa" else "Báo cáo") }
            },
            dismissButton = {
                DialogAction(secondary = true, enabled = !actionInFlight,
                    onClick = { confirmAction = null }) { Text("Hủy") }
            }
        )
    }
}

/**
 * Rollcall week anchor: the most recent Sunday. The original client derives
 * isoWeek/isoYear and the picking window from getMostRecentSunday(now), so
 * Monday-Saturday still belong to the Rollcall week that ended on Sunday and
 * only Sunday itself starts the new week.
 */
internal fun rollcallAnchorDate(today: LocalDate): LocalDate =
    today.minusDays((today.dayOfWeek.value % 7).toLong())

internal fun rollcallPostUser(post: JsonObject): String =
    post.string("user") ?: post.string("user_id") ?: post.string("user_uid").orEmpty()

internal fun rollcallCommentUser(comment: JsonObject): String =
    comment.string("user") ?: comment.string("user_id") ?: comment.string("user_uid").orEmpty()

internal fun rollcallCommentItemUid(comment: JsonObject): String? =
    comment.string("post_item_uid") ?: comment.string("postItemUid") ?: comment.string("item_uid")

/** Firestore timestamps arrive as {_seconds,_nanoseconds} in the wire model;
 * accept the other shapes defensively without inventing a time. */
internal fun JsonObject.rollcallTimestampMs(vararg keys: String): Long? {
    for (key in keys) {
        val element = get(key) ?: continue
        val parsed = when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                val seconds = obj.long("_seconds") ?: obj.long("seconds")
                    ?: obj.string("_seconds")?.toLongOrNull() ?: obj.string("seconds")?.toLongOrNull()
                val nanos = obj.long("_nanoseconds") ?: obj.long("nanoseconds") ?: obj.long("nanos") ?: 0L
                seconds?.let { it * 1000 + nanos / 1_000_000 }
            }
            element.isJsonPrimitive && element.asJsonPrimitive.isNumber -> {
                val value = runCatching { element.asLong }.getOrNull()
                when {
                    value == null || value <= 0 -> null
                    value > 100_000_000_000L -> value
                    value > 100_000_000L -> value * 1000
                    else -> null
                }
            }
            element.isJsonPrimitive && element.asJsonPrimitive.isString -> {
                val text = element.asString.trim()
                text.toLongOrNull()?.let { value ->
                    if (value > 100_000_000_000L) value else value * 1000
                } ?: runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
            }
            else -> null
        }
        if (parsed != null && parsed > 0) return parsed
    }
    return null
}

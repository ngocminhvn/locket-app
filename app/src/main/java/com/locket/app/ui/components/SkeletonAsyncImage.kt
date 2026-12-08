package com.locket.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.nativeCanvas
import com.locket.app.model.AvatarFallback
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.painter.ColorPainter
import kotlinx.coroutines.delay
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.locket.app.storage.AvatarImages
import com.locket.app.storage.AvatarProfiles
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import com.locket.app.LocketApplication

/**
 * A cheap, static skeleton rather than an animated shimmer per row. No extra
 * network request and no synthetic photo. The existing parent clips its shape.
 */
private class ImageSkeletonPainter(private val visible: State<Boolean>) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified
    override fun DrawScope.onDraw() {
        if (!visible.value || size.width <= 0f || size.height <= 0f) return
        drawRect(Brush.horizontalGradient(
            colors = listOf(Color(0xFF252527), Color(0xFF38383A), Color(0xFF252527)),
            startX = 0f, endX = size.width
        ))
    }
}

@Composable
internal fun SkeletonAsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    placeholder: Painter? = null,
    error: Painter? = null,
    contentScale: ContentScale = ContentScale.Fit,
    onLoading: ((AsyncImagePainter.State.Loading) -> Unit)? = null,
    onSuccess: ((AsyncImagePainter.State.Success) -> Unit)? = null,
    onError: ((AsyncImagePainter.State.Error) -> Unit)? = null,
    showSkeleton: Boolean = true
) {
    val app = LocalContext.current.applicationContext as? LocketApplication
    // All friend/post images keep their normal Coil model and cache behavior.
    // Only a URL belonging to the signed-in user can resolve to the private file.
    val snapshot = if (app != null && model is String && app.sessionManager.isLoggedIn &&
        model == app.sessionManager.currentUser.profilePictureUrl) {
        val current by app.ownAvatarStore.snapshot.collectAsState()
        current
    } else null
    val actualModel = remember(model, snapshot, app) {
        if (app != null && model is String && snapshot != null && snapshot.requestedUrl == model &&
            app.sessionManager.isLoggedIn && snapshot.owner == app.sessionManager.currentUser.uid) {
            snapshot.file ?: if (snapshot.loading) null else model
        } else model
    }
    // Avoid a placeholder flash on a fast RAM/disk hit without restarting the request.
    val loading = remember(actualModel) { mutableStateOf(false) }
    val showLoading = remember(actualModel) { mutableStateOf(false) }
    LaunchedEffect(loading.value, showSkeleton, actualModel) {
        showLoading.value = false
        if (loading.value && showSkeleton) {
            delay(120)
            if (loading.value) showLoading.value = true
        }
    }
    val skeleton = remember(showLoading) { ImageSkeletonPainter(showLoading) }
    val unavailable = remember { ColorPainter(Color(0xFF252527)) }
    AsyncImage(
        model = actualModel,
        contentDescription = contentDescription,
        modifier = modifier,
        placeholder = placeholder ?: skeleton.takeIf { showSkeleton },
        error = error ?: unavailable.takeIf { showSkeleton },
        fallback = placeholder ?: unavailable.takeIf { showSkeleton },
        contentScale = contentScale,
        onLoading = { loading.value = true; onLoading?.invoke(it) },
        onSuccess = { loading.value = false; showLoading.value = false; onSuccess?.invoke(it) },
        onError = { loading.value = false; showLoading.value = false; onError?.invoke(it) }
    )
}

/** Retained tabs keep their layout and drawn image without starting new requests. */
internal val LocalTabMediaActive = staticCompositionLocalOf { true }

@Composable
internal fun MediaAsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    identity: Any? = (model as? ImageRequest)?.memoryCacheKey ?: model,
    onLoading: ((AsyncImagePainter.State.Loading) -> Unit)? = null,
    onSuccess: ((AsyncImagePainter.State.Success) -> Unit)? = null,
    onError: ((AsyncImagePainter.State.Error) -> Unit)? = null
) {
    val app = LocalContext.current.applicationContext as LocketApplication
    val account = app.avatarProfiles.account()
    key(account, identity) {
        var displayed by remember { mutableStateOf<Painter?>(null) }
        if (LocalTabMediaActive.current && model != null) {
            AsyncImage(
                model = model,
                contentDescription = contentDescription,
                modifier = modifier,
                contentScale = contentScale,
                transform = { state ->
                    when (state) {
                        is AsyncImagePainter.State.Loading -> state.copy(painter = displayed)
                        is AsyncImagePainter.State.Error -> state.copy(painter = displayed)
                        else -> state
                    }
                },
                onState = { state ->
                    when (state) {
                        is AsyncImagePainter.State.Loading -> onLoading?.invoke(state)
                        is AsyncImagePainter.State.Success -> {
                            displayed = state.painter
                            onSuccess?.invoke(state)
                        }
                        is AsyncImagePainter.State.Error -> onError?.invoke(state)
                        else -> Unit
                    }
                }
            )
        } else {
            displayed?.let { Image(it, contentDescription, modifier, contentScale = contentScale) }
        }
    }
}

/** The caller keeps its existing layout and chooses the large bucket for avatars above 64 dp. */
@Composable
internal fun AvatarAsyncImage(
    model: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    name: String = contentDescription.orEmpty(),
    uid: String,
    displayDp: Float = 64f,
    emptyAvatar: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val app = context.applicationContext as LocketApplication
    val profiles = app.avatarProfiles
    val account = profiles.account()
    val source = if (account != null) key(account, uid, model) {
        val updates = remember(account, uid, model) { profiles.observe(account, uid, model) }
        val current by updates.collectAsState(remember(account, uid, model) { profiles.source(account, uid, model) })
        current
    } else AvatarProfiles.Source("")
    if (source.url.isBlank() && emptyAvatar != null) {
        Box(modifier, contentAlignment = Alignment.Center) { emptyAvatar() }
        return
    }
    val ownSnapshot = if (uid.isNotBlank() && uid == account?.uid) {
        val current by app.ownAvatarStore.snapshot.collectAsState()
        current
    } else null
    val sizePx = AvatarImages.bucketPx(displayDp, LocalDensity.current.density)
    val request = remember(context, account, uid, source, ownSnapshot, sizePx) {
        val waitingForFile = ownSnapshot?.let {
            it.owner == account?.uid && it.requestedUrl == source.url && it.loading && it.file == null
        } == true
        account?.takeIf { source.url.isNotBlank() && !waitingForFile }?.let {
            AvatarImages.request(context, it, uid, source, sizePx)
        }
    }
    val initials = remember(name) { AvatarFallback.initials(name) }
    val fallback = remember(initials) { AvatarFallback.Drawing(initials) }
    Box(modifier.semantics {
        if (contentDescription != null) this.contentDescription = contentDescription
    }.drawBehind {
        val side = minOf(size.width, size.height)
        if (side > 0f) {
            val canvas = drawContext.canvas.nativeCanvas
            val save = canvas.save()
            canvas.translate((size.width - side) / 2f, (size.height - side) / 2f)
            fallback.draw(canvas, side)
            canvas.restoreToCount(save)
        }
    }) {
        MediaAsyncImage(
            model = request,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = contentScale,
            identity = Triple(uid, source.url, sizePx)
        )
    }
}

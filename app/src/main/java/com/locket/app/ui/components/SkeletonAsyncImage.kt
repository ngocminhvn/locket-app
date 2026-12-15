package com.locket.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.nativeCanvas
import com.locket.app.model.AvatarFallback
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.locket.app.storage.AvatarImages
import com.locket.app.storage.AvatarProfiles
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.decode.DataSource
import coil3.request.ImageRequest
import com.locket.app.LocketApplication
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Retained tabs keep their layout and drawn image without starting new requests. */
internal val LocalTabMediaActive = staticCompositionLocalOf { true }

/** Optional ambient tint for initials only; never filters an actual avatar image. */
internal val LocalAvatarFallbackBackground = compositionLocalOf<Color?> { null }

@Composable
internal fun MediaAsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    identity: Any? = (model as? ImageRequest)?.memoryCacheKey ?: model,
    fadeFirstLoad: Boolean = true,
    onLoading: ((AsyncImagePainter.State.Loading) -> Unit)? = null,
    onSuccess: ((AsyncImagePainter.State.Success) -> Unit)? = null,
    onError: ((AsyncImagePainter.State.Error) -> Unit)? = null
) {
    val app = LocalContext.current.applicationContext as LocketApplication
    val account = app.avatarProfiles.account()
    key(account, identity) {
        var displayed by remember { mutableStateOf<Painter?>(null) }
        // Fade in only the first image this slot ever shows, and only when it
        // came from the network. Memory/disk hits and retained-image
        // replacements appear instantly; avatars opt out entirely.
        var fadeIn by remember { mutableStateOf(false) }
        val fadeAlpha by animateFloatAsState(
            targetValue = if (fadeIn) 1f else 0f,
            animationSpec = tween(durationMillis = 180),
            label = "mediaFirstLoadFade"
        )
        val imageModifier = modifier.graphicsLayer { alpha = if (fadeIn) fadeAlpha else 1f }
        if (LocalTabMediaActive.current && model != null) {
            AsyncImage(
                model = model,
                contentDescription = contentDescription,
                modifier = imageModifier,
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
                            if (fadeFirstLoad && displayed == null &&
                                state.result.dataSource == DataSource.NETWORK) {
                                fadeIn = true
                            }
                            displayed = state.painter
                            onSuccess?.invoke(state)
                        }
                        is AsyncImagePainter.State.Error -> onError?.invoke(state)
                        else -> Unit
                    }
                }
            )
        } else {
            displayed?.let { Image(it, contentDescription, imageModifier, contentScale = contentScale) }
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
    hideWhenMissing: Boolean = false,
    emptyAvatar: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val app = context.applicationContext as LocketApplication
    val profiles = app.avatarProfiles
    val account = profiles.account()
    val source = if (account != null) key(account, uid, model) {
        val updates = remember(account, uid, model) { profiles.observe(account, uid, model) }
        val current by updates.collectAsStateWithLifecycle(remember(account, uid, model) { profiles.source(account, uid, model) })
        current
    } else AvatarProfiles.Source("")
    if (source.url.isBlank() && hideWhenMissing) return
    if (source.url.isBlank() && emptyAvatar != null) {
        Box(modifier, contentAlignment = Alignment.Center) { emptyAvatar() }
        return
    }
    val ownSnapshot = if (uid.isNotBlank() && uid == account?.uid) {
        val current by app.ownAvatarStore.snapshot.collectAsStateWithLifecycle()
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
    val fallbackBackground = LocalAvatarFallbackBackground.current?.toArgb()
    Box(modifier.semantics {
        if (contentDescription != null) this.contentDescription = contentDescription
    }.drawBehind {
        val side = minOf(size.width, size.height)
        if (side > 0f) {
            val canvas = drawContext.canvas.nativeCanvas
            val save = canvas.save()
            canvas.translate((size.width - side) / 2f, (size.height - side) / 2f)
            fallback.draw(canvas, side, fallbackBackground)
            canvas.restoreToCount(save)
        }
    }) {
        // Friend avatars already decoded once are drawn synchronously from the
        // retained cache: no async cache lookup, no initials flash on re-entry.
        // Keyed by uid, not URL: the same friend arrives with different signed
        // URL strings from different endpoints, and a URL-keyed lookup missed
        // on every screen change. A genuinely changed avatar is refreshed
        // into this cache by the friends-list prefetch, not by display loads.
        val retained = if (account != null && uid != account.uid) {
            AvatarImages.retainedBitmap(account, uid, sizePx)
        } else null
        if (retained != null) {
            Image(retained.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = contentScale)
        } else {
            MediaAsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                identity = Triple(uid, source.url, sizePx),
                fadeFirstLoad = false,
                onSuccess = { state ->
                    if (account != null && uid != account.uid) {
                        AvatarImages.retain(account, uid, source, sizePx, state.result)
                    }
                }
            )
        }
    }
}

package com.locket.app.designsystem.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.lerp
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
import androidx.compose.ui.graphics.painter.BitmapPainter
import coil3.BitmapImage
import coil3.imageLoader
import coil3.memory.MemoryCache
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.decode.DataSource
import coil3.request.ImageRequest
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXApplication
import com.locket.app.core.media.AvatarImages
import com.locket.app.core.model.AvatarFallback
import com.locket.app.core.model.Friend
import com.locket.app.core.storage.AvatarProfiles

/** Retained tabs keep their layout and drawn image without starting new requests. */
internal val LocalTabMediaActive = staticCompositionLocalOf { true }

/** Surface behind initials. Null keeps the fixed gray palette on neutral screens. */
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
    val app = LocalContext.current.applicationContext as LocketXApplication
    val account = app.avatarProfiles.account()
    key(account, identity) {
        // A memory hit can be displayed synchronously on a newly composed row.
        // Do not add another full-size photo cache or bypass disabled policies.
        var displayed by remember {
            val request = model as? ImageRequest
            val cached = request?.takeIf { it.memoryCachePolicy.readEnabled }?.memoryCacheKey?.let { key ->
                (app.imageLoader.memoryCache?.get(MemoryCache.Key(key))?.image as? BitmapImage)
                    ?.bitmap?.let { BitmapPainter(it.asImageBitmap()) }
            }
            mutableStateOf<Painter?>(cached)
        }
        // A memory-hit placeholder alone must not start a hidden request.
        var displayedModel by remember { mutableStateOf<Any?>(null) }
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
        // A hidden tab must not start a new request. Keep an already successful
        // painter attached with its last successful model instead of replacing
        // the AsyncImage node every time visibility changes.
        val active = LocalTabMediaActive.current
        val renderModel = if (active) model else displayedModel?.takeIf { it == model }
        if (renderModel != null) {
            AsyncImage(
                model = renderModel,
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
                            displayedModel = renderModel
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

@Composable
internal fun Modifier.avatarInitials(name: String, background: Color?, drawRing: Boolean): Modifier {
    val resources = LocalContext.current.resources
    val font = remember(resources) {
        val family = resources.getFont(com.locket.app.R.font.nunito_variable)
        if (android.os.Build.VERSION.SDK_INT >= 28) android.graphics.Typeface.create(family, 800, false)
        else android.graphics.Typeface.create(family, android.graphics.Typeface.BOLD)
    }
    val initials = remember(name) { AvatarFallback.initials(name) }
    val fallback = remember(initials, font) { AvatarFallback.Drawing(initials, font = font) }
    val fallbackBackground = background?.toArgb()
    return this.drawBehind {
        val side = minOf(size.width, size.height)
        if (side > 0f) {
            val canvas = drawContext.canvas.nativeCanvas
            val save = canvas.save()
            canvas.translate((size.width - side) / 2f, (size.height - side) / 2f)
            fallback.draw(canvas, side, fallbackBackground, drawRing)
            canvas.restoreToCount(save)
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
    showMissingAvatarRing: Boolean = false,
    avatarSurface: Color? = LocalAvatarFallbackBackground.current,
    emptyAvatar: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val app = context.applicationContext as LocketXApplication
    val profiles = app.avatarProfiles
    val account = profiles.account()
    val source = if (account != null) key(account, uid, model) {
        val updates = remember(account, uid, model) { profiles.observe(account, uid, model) }
        val current by updates.collectAsStateWithLifecycle(remember(account, uid, model) { profiles.source(account, uid, model) })
        current
    } else AvatarProfiles.Source("")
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
    val missing = source.url.isBlank()
    Box(modifier.semantics {
        if (contentDescription != null) this.contentDescription = contentDescription
    }.avatarInitials(
        name,
        if (missing) avatarSurface?.let { lerp(it, Color.White, 0.10f) } else LocalAvatarFallbackBackground.current,
        drawRing = missing && showMissingAvatarRing
    )) {
        // Friend avatars already decoded once are drawn synchronously from the
        // retained cache: no async cache lookup, no initials flash on re-entry.
        // Keyed by uid, not URL: the same friend arrives with different signed
        // URL strings from different endpoints, and a URL-keyed lookup missed
        // on every screen change. A genuinely changed avatar is refreshed
        // into this cache by the friends-list prefetch, not by display loads.
        // Own avatars use the immutable file/model key, so a newly uploaded
        // picture cannot accidentally reuse the old decoded bitmap.
        val cacheUid = if (uid == account?.uid) request?.memoryCacheKey?.let { "own:$it" } else uid
        val retained = if (account != null && !cacheUid.isNullOrBlank() && source.url.isNotBlank()) {
            val cachedUrl = AvatarImages.retainedUrl(account, cacheUid, sizePx)
            if (AvatarImages.sameAvatarAsset(cachedUrl, source.url)) {
                AvatarImages.retainedBitmap(account, cacheUid, sizePx)
            } else null
        } else null
        if (retained != null) {
            Image(retained.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = contentScale)
        } else {
            MediaAsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                identity = Triple(uid, if (uid == account?.uid) request?.memoryCacheKey ?: source.url else source.url, sizePx),
                fadeFirstLoad = false,
                onSuccess = { state ->
                    if (account != null && !cacheUid.isNullOrBlank() && profiles.isActive(account)) {
                        AvatarImages.retain(account, cacheUid, source, sizePx, state.result, validateProfile = uid != account.uid)
                    }
                }
            )
        }
    }
}

/** Group artwork is a small avatar, not an unbounded full-size photo. */
@Composable
internal fun CachedGroupAvatarImage(url: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext as LocketXApplication
    val account = app.avatarProfiles.account()
    val sizePx = AvatarImages.bucketPx(64f, LocalDensity.current.density)
    val cacheUid = "group-image:$url"
    val source = remember(url) { AvatarProfiles.Source(url) }
    val request = remember(context, account, url, sizePx) {
        account?.let { AvatarImages.request(context, it, cacheUid, source, sizePx) }
    }
    val bitmap = account?.let { AvatarImages.retainedBitmap(it, cacheUid, sizePx) }
    if (bitmap != null) {
        Image(bitmap.asImageBitmap(), null, modifier, contentScale = ContentScale.Crop)
    } else {
        MediaAsyncImage(
            model = request,
            contentDescription = null,
            modifier = modifier,
            identity = Triple(cacheUid, sizePx, account),
            fadeFirstLoad = false,
            onSuccess = { state ->
                if (account != null && app.avatarProfiles.isActive(account)) {
                    AvatarImages.retain(account, cacheUid, source, sizePx, state.result, validateProfile = false)
                }
            }
        )
    }
}

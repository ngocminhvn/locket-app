package com.locket.app.feature.chat

import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.locket.app.core.media.PhotoRequestPurpose
import com.locket.app.core.media.photoRequest
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.feature.moment.gestureModifier
import com.locket.app.feature.moment.imageModifier
import com.locket.app.feature.moment.rememberPhotoZoom

private data class CardPosition(val center: Offset, val width: Int)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun ChatPhotoCard(
    url: String,
    modifier: Modifier,
    radius: Dp,
    background: Color,
    onLongClick: () -> Unit,
    description: String = "Khoảnh khắc",
    fadeFirstLoad: Boolean = true,
    overlay: @Composable BoxScope.() -> Unit
): Unit = key(url) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    var position by remember { mutableStateOf<CardPosition?>(null) }
    var thumbnail by remember { mutableStateOf<Painter?>(null) }
    var open by remember { mutableStateOf(false) }
    val transition = if (open) remember { Animatable(0f) } else null
    BoxWithConstraints(
        modifier.aspectRatio(1f)
            // Only the open card needs a layer. Keep its list slot and source coordinates.
            .then(if (transition == null) Modifier else Modifier.graphicsLayer {
                alpha = if (transition.value > 0f && thumbnail != null) 0f else 1f
            })
            .onGloballyPositioned {
                val width = it.size.width
                position = CardPosition(it.localToScreen(Offset(width / 2f, it.size.height / 2f)), width)
            }
            .clip(RoundedCornerShape(radius))
            .background(background)
            .combinedClickable(
                interactionSource = null, indication = null,
                onClickLabel = "Xem nhanh ảnh",
                onClick = {
                    keyboard?.hide()
                    open = true
                },
                onLongClick = onLongClick
            )
    ) {
        val px = constraints.maxWidth
        val request = remember(context, url, px) {
            photoRequest(context, url, px, PhotoRequestPurpose.Ui).build()
        }
        MediaAsyncImage(request, description, Modifier.matchParentSize(),
            contentScale = ContentScale.Crop, fadeFirstLoad = fadeFirstLoad,
            onSuccess = { thumbnail = it.painter })
        overlay()
    }
    if (transition != null) {
        ChatPhotoPreview(url, thumbnail, position, transition) { open = false }
    }
}

@Composable
private fun ChatPhotoPreview(
    url: String, thumbnail: Painter?, source: CardPosition?,
    progress: Animatable<Float, AnimationVector1D>, onClosed: () -> Unit
) {
    var closing by remember { mutableStateOf(false) }
    Dialog(
        onDismissRequest = { closing = true },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val context = LocalContext.current
        val zoom = rememberPhotoZoom(url)
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val blurPx = with(LocalDensity.current) { 12.dp.roundToPx() }
        // Compose owns the whole transition, including the last frame on dismissal.
        DisposableEffect(window) {
            window?.setWindowAnimations(0)
            window?.setDimAmount(0f)
            onDispose { }
        }
        // Keep the original card sharp at both hand-offs. Only change window flags
        // when crossing the threshold, not on every animation frame.
        val blurBehind by remember(progress) { derivedStateOf { progress.value > 0.45f } }
        LaunchedEffect(window, blurBehind, blurPx) {
            if (window != null && Build.VERSION.SDK_INT >= 31) {
                if (blurBehind) {
                    window.attributes = window.attributes.apply {
                        flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                        setBlurBehindRadius(blurPx)
                    }
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                }
            }
        }
        var center by remember { mutableStateOf<Offset?>(null) }
        val positioned = center != null
        LaunchedEffect(closing, positioned) {
            if (closing) {
                zoom.release()
                progress.animateTo(0f, tween(190))
                onClosed()
            } else if (positioned) progress.animateTo(1f, tween(260))
        }
        BoxWithConstraints(
            Modifier.fillMaxSize().onGloballyPositioned {
                center = it.localToScreen(Offset(it.size.width / 2f, it.size.height / 2f))
            },
            contentAlignment = Alignment.Center
        ) {
            // Separate hit targets keep finger releases after a pinch off the backdrop.
            Box(Modifier.matchParentSize()
                .graphicsLayer { alpha = progress.value }
                .background(Color.Black.copy(alpha = 0.65f))
                .pointerInput(Unit) { detectTapGestures { closing = true } })
            val side = (minOf(maxWidth, maxHeight) - 20.dp).coerceAtLeast(1.dp)
            val px = with(LocalDensity.current) { side.roundToPx() }
            val request = remember(context, url, px) {
                photoRequest(context, url, px, PhotoRequestPurpose.Ui).build()
            }
            Box(Modifier.size(side)
                .graphicsLayer {
                    alpha = if (progress.value > 0f) 1f else 0f
                    val remaining = 1f - progress.value
                    val target = center
                    if (source != null && target != null && source.center.isSpecified && target.isSpecified) {
                        translationX = (source.center.x - target.x) * remaining
                        translationY = (source.center.y - target.y) * remaining
                        scaleX = 1f + (source.width / size.width - 1f) * remaining
                        scaleY = scaleX
                    }
                }
                .then(zoom.imageModifier(42.dp))
                .then(zoom.gestureModifier(!closing))
            ) {
                if (thumbnail != null) {
                    Image(thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                MediaAsyncImage(request, "Ảnh trong tin nhắn", Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop, fadeFirstLoad = false)
            }
        }
    }
}

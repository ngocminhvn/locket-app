package com.locket.app.designsystem.motion

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.runtime.Composable
import kotlin.math.abs
import kotlin.math.roundToInt

/** Keep native finger tracking and velocity-based fling. Only tune the final snap. */
@Composable
internal fun locketXPagerFling(state: PagerState) = PagerDefaults.flingBehavior(
    state = state,
    pagerSnapDistance = PagerSnapDistance.atMost(1),
    snapAnimationSpec = LocketXSprings.PagerSettle,
    snapPositionalThreshold = 0.40f
)

/** Short remaining distances settle faster; Compose cancels an older scroll on new input. */
internal suspend fun PagerState.animateLocketXPage(page: Int) {
    val distance = abs(page - (currentPage + currentPageOffsetFraction))
    val duration = (110 + 120 * distance.coerceIn(0f, 1f)).roundToInt()
    animateScrollToPage(page, animationSpec = tween(duration, easing = FastOutSlowInEasing))
}

/** Only custom camera pull-down needs explicit direction locking; native pagers arbitrate normal drags. */
internal enum class TouchAxis { Undecided, Horizontal, Vertical }

internal fun resolveTouchAxis(dx: Float, dy: Float, slop: Float): TouchAxis {
    if (maxOf(abs(dx), abs(dy)) < slop) return TouchAxis.Undecided
    return when {
        abs(dx) > abs(dy) * 1.3f -> TouchAxis.Horizontal
        abs(dy) > abs(dx) * 1.3f -> TouchAxis.Vertical
        else -> TouchAxis.Undecided
    }
}


/** Convert iOS-style (responseMs, damping) to Compose spring (VERIFIED_DEX cl2.d). */
internal fun locketXSpring(responseMs: Float, damping: Float, visibilityThreshold: Float = 0.001f) =
    spring<Float>(
        dampingRatio = damping,
        stiffness = ((6283.185307179586 / responseMs) * (6283.185307179586 / responseMs)).toFloat(),
        visibilityThreshold = visibilityThreshold
    )

internal object LocketXSprings {
    val ControlPresence = locketXSpring(responseMs = 340f, damping = 0.7f)
    val ControlAlpha = locketXSpring(responseMs = 300f, damping = 0.85f)
    val PressRelease = locketXSpring(responseMs = 220f, damping = 1f)
    val CaptionPress = spring<Float>(dampingRatio = 1f, stiffness = 1000f, visibilityThreshold = 0.0001f)
    val PagerSettle = spring<Float>(dampingRatio = 0.83f, stiffness = 438.649f)
    val RouteSettle = locketXSpring(responseMs = 270f, damping = 1f)
    val SheetSettle = spring<Float>(dampingRatio = 0.90f, stiffness = 700f)
}

/** Draw feedback only on the visible control; the caller keeps the full hit target. */
@Composable
internal fun Modifier.locketXPressScale(interaction: MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = LocketXSprings.PressRelease,
        label = "locket control press"
    )
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

@Composable
internal fun Modifier.locketXCaptionPress(interaction: MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val press = animateFloatAsState(if (pressed) 1f else 0f, LocketXSprings.CaptionPress, label = "caption press")
    return graphicsLayer {
        val fraction = press.value.coerceIn(0f, 1f)
        scaleX = 1f - 0.15f * fraction
        scaleY = scaleX
        alpha = 1f - 0.06f * fraction
    }
}

// New micro-motion uses bounded, one-shot tweens. Existing motion specs are
// deliberately unchanged; Android's Compose motion duration scale applies.
internal object LocketXMicroMotion {
    const val STATE_MS = 120
    const val SELECTION_MS = 140
    const val ENTER_MS = 140
    const val PLACEMENT_MS = 180
    const val POPUP_ENTER_MS = 200
    const val POPUP_EXIT_MS = 160
    const val REVIEW_MS = 180
    const val REVIEW_CHROME_MS = 150
    const val ROUTE_HORIZONTAL_MS = 260
    const val ROUTE_VERTICAL_MS = 300
    const val CONTENT_FADE_MS = 150
}

@Composable
internal fun rememberLocketXStateColor(target: Color): State<Color> =
    animateColorAsState(target, tween(LocketXMicroMotion.STATE_MS), label = "locket-state-color")

/** Selection animations keep layout and input bounds stable. */
@Composable
internal fun rememberLocketXSelection(selected: Boolean): State<Float> =
    animateFloatAsState(if (selected) 1f else 0f,
        tween(LocketXMicroMotion.SELECTION_MS), label = "locket-selection")

internal fun Modifier.locketXSelectionScale(progress: State<Float>, from: Float, to: Float): Modifier =
    graphicsLayer {
        val scale = from + (to - from) * progress.value
        scaleX = scale
        scaleY = scale
    }

internal fun Modifier.locketXSelectionPresence(progress: State<Float>): Modifier =
    graphicsLayer {
        val fraction = progress.value
        alpha = fraction
        scaleX = 0.8f + 0.2f * fraction
        scaleY = scaleX
    }

internal fun Modifier.locketXSelectionRing(progress: State<Float>, color: Color, width: Dp): Modifier =
    drawBehind {
        val fraction = progress.value
        if (fraction > 0f) {
            val stroke = width.toPx()
            val radius = size.minDimension / 2f - stroke / 2f
            if (radius > 0f) drawCircle(color, radius = radius, alpha = fraction, style = Stroke(stroke))
        }
    }

@Composable
internal fun Modifier.locketXSelectionBorder(
    selected: Boolean, shape: Shape, selectedColor: Color, normalColor: Color,
    selectedWidth: Dp, normalWidth: Dp
): Modifier {
    val width by animateDpAsState(if (selected) selectedWidth else normalWidth,
        tween(LocketXMicroMotion.SELECTION_MS), label = "locket-selection-width")
    val color by rememberLocketXStateColor(if (selected) selectedColor else normalColor)
    // A transparent hairline is used at the zero-width endpoint.
    return border(width, color, shape)
}

@Composable
internal fun rememberLocketXEntrance(): State<Float> {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(progress) {
        progress.animateTo(1f, tween(LocketXMicroMotion.ENTER_MS, easing = LinearOutSlowInEasing))
    }
    return progress.asState()
}

@Composable
internal fun rememberLocketXPopupEntrance(): State<Float> {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(progress) {
        progress.animateTo(1f, tween(LocketXMicroMotion.POPUP_ENTER_MS, easing = LinearOutSlowInEasing))
    }
    return progress.asState()
}

/** Keep the existing directional route motion shared by chat, friends and authentication. */
internal fun locketXHorizontalRoute(forward: Boolean): ContentTransform {
    val duration = LocketXMicroMotion.ROUTE_HORIZONTAL_MS
    return if (forward) {
        (slideInHorizontally(tween(duration, easing = FastOutSlowInEasing)) { it } +
            fadeIn(tween(200)) togetherWith
            (slideOutHorizontally(tween(duration, easing = FastOutSlowInEasing)) { -it / 5 } +
                fadeOut(tween(240)))).apply { targetContentZIndex = 1f }
    } else {
        (slideInHorizontally(tween(duration, easing = FastOutSlowInEasing)) { -it / 5 } +
            fadeIn(tween(240)) togetherWith
            (slideOutHorizontally(tween(duration, easing = FastOutSlowInEasing)) { it } +
                fadeOut(tween(200)))).apply { targetContentZIndex = -1f }
    }
}

/**
 * Chat push/pop slides adjacent full-width pages with an ease-out quad curve
 * whose duration scales with screen width (gm3.b in original).
 * Gesture completion scales with the remaining distance, not the full route.
 */
internal fun locketXChatRouteDurationMs(widthPixels: Int, densityDpi: Int): Int {
    if (widthPixels <= 0 || densityDpi <= 0) return 185
    val scaled = kotlin.math.ceil(widthPixels * 25.0 / densityDpi)
    return kotlin.math.ceil(scaled / 0.3356).toInt().coerceAtLeast(1)
}

internal fun locketXChatGestureFinishMs(
    remainingFraction: Float,
    fullDurationMs: Int,
    cancelled: Boolean
): Int {
    val fullDuration = if (cancelled) minOf(160, fullDurationMs) else fullDurationMs
    return (fullDuration * remainingFraction.coerceIn(0f, 1f)).toInt()
        .coerceIn(minOf(60, fullDuration), fullDuration)
}

internal val LocketXChatRouteEasing =
    androidx.compose.animation.core.Easing { t -> 1f - (1f - t) * (1f - t) }
/** One content entrance; never keep a second interactive form alive. */
@Composable
internal fun rememberLocketXContentEntrance(key: Any?): State<Float> {
    val progress = remember(key) { Animatable(0f) }
    LaunchedEffect(progress) {
        progress.animateTo(1f, tween(LocketXMicroMotion.CONTENT_FADE_MS, easing = LinearOutSlowInEasing))
    }
    return progress.asState()
}

/** Scale only the drawing layer, never the measured dialog bounds. */
internal fun Modifier.locketXCenterPopupEntrance(progress: State<Float>): Modifier = graphicsLayer {
    val fraction = progress.value
    transformOrigin = TransformOrigin(0.5f, 0.5f)
    alpha = fraction
    scaleX = 0.25f + 0.75f * fraction
    scaleY = scaleX
}

internal fun Modifier.locketXSmallEntrance(progress: State<Float>): Modifier = graphicsLayer {
    val fraction = progress.value
    alpha = fraction
    scaleX = 0.95f + 0.05f * fraction
    scaleY = scaleX
}

internal class LiveHeadMotion(
    private val key: State<String?>,
    private val progress: State<Float>
) {
    // Only the newest qualifying row owns a graphics layer; old rows do not.
    fun modifierFor(rowKey: String): Modifier = if (key.value == rowKey) {
        Modifier.graphicsLayer {
            val fraction = progress.value
            alpha = fraction
            translationY = 4.dp.toPx() * (1f - fraction)
        }
    } else Modifier
}

/** Baseline the first batch; only strictly newer head rows may animate.
 * A high-water timestamp prevents old pages, deletion and reorder from
 * replaying history. No timer, per-row state or offscreen animation.
 */
@Composable
internal fun rememberLiveHeadMotion(
    scopeKey: Any?,
    headKey: String?,
    headTimestamp: Long,
    eligible: Boolean,
    active: Boolean
): LiveHeadMotion {
    var watermark by remember(scopeKey) { mutableLongStateOf(Long.MIN_VALUE) }
    val animatedKey = remember(scopeKey) { mutableStateOf<String?>(null) }
    val progress = remember(scopeKey) { Animatable(1f) }
    LaunchedEffect(scopeKey, headKey, headTimestamp, eligible, active) {
        if (!active) {
            watermark = Long.MIN_VALUE
            return@LaunchedEffect
        }
        if (headKey.isNullOrBlank() || headTimestamp <= 0L || headTimestamp <= watermark) return@LaunchedEffect
        val animate = watermark != Long.MIN_VALUE && eligible
        watermark = headTimestamp
        if (animate) {
            progress.snapTo(0f)
            animatedKey.value = headKey
            try {
                progress.animateTo(1f, tween(LocketXMicroMotion.ENTER_MS, easing = LinearOutSlowInEasing))
            } finally {
                animatedKey.value = null
            }
        }
    }
    return remember(animatedKey, progress) { LiveHeadMotion(animatedKey, progress.asState()) }
}

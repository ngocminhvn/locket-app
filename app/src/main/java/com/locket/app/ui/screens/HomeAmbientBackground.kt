package com.locket.app.ui.screens

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.LocketApplication
import com.locket.app.storage.AvatarImages
import com.locket.app.storage.AvatarProfiles
import androidx.core.graphics.ColorUtils
import coil3.toBitmap
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import com.locket.app.ui.components.LocalAvatarFallbackBackground
import com.locket.app.ui.components.LocalTabMediaActive
import com.locket.app.ui.components.photoMemoryKey
import com.locket.app.ui.theme.LocketBlack
import com.locket.app.ui.theme.sampleMomentColors
import com.locket.app.ui.theme.sampleMomentColorsBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal data class AmbientPalette(val top: Color, val middle: Color, val bottom: Color) {
    fun brush(): Brush = Brush.verticalGradient(0f to top, 0.48f to middle, 1f to bottom)
}
// Only drawing and graphics layers read the moving values. Other UI receives a
// settled palette through LocalMainAmbient.
internal class HomeChromeMotion {
    var palette by mutableStateOf<(() -> AmbientPalette)?>(null)
    var progress by mutableStateOf<(() -> Float)?>(null)
    var feedFraction by mutableStateOf<(() -> Float)?>(null)
}

internal fun Modifier.ambientBackground(palette: () -> AmbientPalette): Modifier = drawWithCache {
    val brush = palette().brush()
    onDrawBehind { drawRect(brush) }
}

// The main pager owns the gradient. Side tabs only consume its already-computed colors.
internal val LocalMainAmbient = androidx.compose.runtime.compositionLocalOf<AmbientPalette?> { null }

// One palette for both moving layers. Navigation owns progress; the existing
// avatar tint loader supplies the target without a second route animation.
@Stable
internal class ChatRouteColors(
    private val source: () -> AmbientPalette,
    private val progress: () -> Float
) {
    var target by mutableStateOf<Color?>(null)

    fun palette(start: AmbientPalette = source()): AmbientPalette {
        val fraction = progress().coerceIn(0f, 1f)
        if (fraction <= 0f) return start
        val end = target ?: start.middle
        if (fraction >= 1f) return AmbientPalette(end, end, end)
        return AmbientPalette(
            lerp(start.top, end, fraction),
            lerp(start.middle, end, fraction),
            lerp(start.bottom, end, fraction)
        )
    }
}

internal val LocalChatRouteColors = compositionLocalOf<ChatRouteColors?> { null }

internal fun Modifier.chatRouteBackground(colors: ChatRouteColors): Modifier =
    ambientBackground { colors.palette() }

@Composable
internal fun chatRoutePalette(target: Color): AmbientPalette {
    val colors = LocalChatRouteColors.current
    if (colors == null) return AmbientPalette(target, target, target)
    // Publish only after successful composition. Both the list and the overlay
    // read the same target/progress, including on cancelled predictive back.
    SideEffect { colors.target = target }
    return colors.palette()
}

internal fun cameraAmbient(context: android.content.Context): AmbientPalette {
    val colors = AppearancePrefs.cameraColors(AppearancePrefs.cameraTheme(context))
    return AmbientPalette(colors.first(), androidx.compose.ui.graphics.lerp(colors.first(), colors.last(), 0.48f), colors.last())
}

private val neutral = AmbientPalette(LocketBlack, Color(0xFF19191B), LocketBlack)

private val ambientCubicOut = Easing { t ->
    val remaining = 1f - t
    1f - remaining * remaining * remaining
}
private val ambientQuadOut = Easing { t ->
    val remaining = 1f - t
    1f - remaining * remaining
}

/** Reference-derived timing; keep Locket's custom three-tone tint architecture. */
internal enum class AmbientMode(val strength: Float, val durationMs: Int, val easing: Easing) {
    HOME(1f, 300, ambientCubicOut),
    HISTORY(0.74f, 150, ambientCubicOut),
    MEMORY(1f, 150, ambientCubicOut),
    CONVERSATION(0.68f, 300, ambientQuadOut),
    ACTIVITY(0.74f, 220, ambientQuadOut)
}
private data class PhotoAmbient(
    val regional: AmbientPalette,
    val unified: AmbientPalette,
    val home: AmbientPalette = unified
)
private val paletteCache = LruCache<String, PhotoAmbient>(128)
private val chatAvatarTintCache = LruCache<String, Color>(128)

/**
 * One shared palette source for every page: the cache and the in-flight map
 * below are app-wide, so Home, History and Chat always derive their backdrop
 * from the same computed colors instead of sampling the photo separately.
 *
 * Signed thumbnail URLs rotate their query token between endpoints and
 * sessions, so the cache identity is the URL path, which names the stored
 * object. The fetch itself still uses the full signed URL.
 */
private fun paletteKey(url: String): String = url.substringBefore('?').substringBefore('#')

private val paletteScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private data class PaletteFlight(val task: Deferred<PhotoAmbient?>, var consumers: Int = 0)
private data class PaletteFlightKey(val account: AvatarProfiles.Account, val asset: String)
private val paletteFlightLock = Any()
private val paletteInFlight = mutableMapOf<PaletteFlightKey, PaletteFlight>()
private val palettePrefetchSlots = Semaphore(1)

private fun chatTintKey(url: String): String = "chat-tint:" + url

private suspend fun loadAmbientPalette(
    context: android.content.Context, url: String, chatTint: Boolean = false
): PhotoAmbient? {
    val key = if (chatTint) chatTintKey(url) else paletteKey(url)
    val profiles = (context.applicationContext as LocketApplication).avatarProfiles
    val account = profiles.account() ?: return null
    paletteCache.get(key)?.let { return it.takeIf { profiles.isActive(account) } }
    val flightKey = PaletteFlightKey(account, key)
    // A flight is owned by its current consumers. Cancellation by one page must
    // not remove a shared flight still awaited by another page.
    val flight = synchronized(paletteFlightLock) {
        paletteCache.get(key)?.let { return it.takeIf { profiles.isActive(account) } }
        paletteInFlight.getOrPut(flightKey) {
            PaletteFlight(paletteScope.async(start = CoroutineStart.LAZY) {
                if (!profiles.isActive(account)) null
                else fetchAmbientPalette(context, url, chatTint).takeIf { profiles.isActive(account) }
                    ?.also { paletteCache.put(key, it) }
            })
        }.also { it.consumers++ }
    }
    try {
        val result = flight.task.await()
        return result.takeIf { profiles.isActive(account) }
    } finally {
        synchronized(paletteFlightLock) {
            flight.consumers--
            if (flight.consumers == 0) {
                if (paletteInFlight[flightKey] === flight) paletteInFlight.remove(flightKey)
                flight.task.cancel()
            }
        }
    }
}

private suspend fun fetchAmbientPalette(
    context: android.content.Context, url: String, chatTint: Boolean
): PhotoAmbient? = try {
    val sampleSide = if (chatTint) 48 else 64
    // Reuse the grid-sized bitmap when it is already resident; otherwise
    // decode at sample size directly instead of through the 160 px photo
    // bucket. The disk entry is shared with the photo request (same signed
    // URL), and the sampled bitmap stays out of the photo memory cache.
    val resident = context.imageLoader.memoryCache
        ?.get(MemoryCache.Key(photoMemoryKey(url, 160)))?.image
    val bitmap = if (resident != null) {
        withContext(Dispatchers.Default) { resident.toBitmap(sampleSide, sampleSide, Bitmap.Config.ARGB_8888) }
    } else {
        val request = ImageRequest.Builder(context).data(url)
            .size(sampleSide, sampleSide)
            .precision(Precision.EXACT)
            .scale(Scale.FILL)
            .allowHardware(false)
            .crossfade(false)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .build()
        (context.imageLoader.execute(request) as? SuccessResult)
            ?.image?.toBitmap(sampleSide, sampleSide, Bitmap.Config.ARGB_8888)
    }
    withContext(Dispatchers.Default) {
        bitmap?.let {
            if (chatTint) {
                val color = makeChatPhotoTint(it)
                val flat = AmbientPalette(color, color, color)
                PhotoAmbient(flat, flat)
            } else makeAmbientPalette(it)
        }
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

/**
 * Warm the shared palette cache for the moments around the visible one, in
 * the caller's priority order, so the backdrop color is ready before the
 * swipe lands. Bounded and deduped; failures simply leave the cache cold.
 */
internal suspend fun prefetchAmbientPalettes(context: android.content.Context, urls: List<String>) {
    val appContext = context.applicationContext
    val profiles = (appContext as LocketApplication).avatarProfiles
    val account = profiles.account() ?: return
    for (url in urls.asSequence().filter(String::isNotBlank).distinctBy(::paletteKey).take(2)) {
        palettePrefetchSlots.withPermit {
            if (profiles.isActive(account) && paletteCache.get(paletteKey(url)) == null) {
                loadAmbientPalette(appContext, url)
            }
        }
    }
}

/**
 * Shared three-tone ambient gradient. Sample overlapping horizontal regions
 * of a thumbnail so the gradient follows the photo rather than a fixed theme.
 * Only three colors are rendered: no enlarged photo, no full-screen blur.
 */
@Composable
internal fun rememberAmbientPaletteTarget(url: String?, mode: AmbientMode): AmbientPalette {
    val context = LocalContext.current.applicationContext
    val profiles = (context as LocketApplication).avatarProfiles
    val account = profiles.account()
    val active = LocalTabMediaActive.current
    fun PhotoAmbient.forMode(): AmbientPalette = when (mode) {
        AmbientMode.HOME -> home
        // Memories use a single full-image hue instead of switching between
        // independent top/middle/bottom hue winners.
        AmbientMode.MEMORY -> AmbientPalette(unified.middle, unified.middle, unified.middle)
        else -> regional
    }
    var palette by remember(mode, account) { mutableStateOf(url?.let { paletteCache.get(paletteKey(it))?.forMode() } ?: neutral) }
    LaunchedEffect(context, account, url, active, mode) {
        if (!active) return@LaunchedEffect
        if (url.isNullOrBlank()) {
            palette = neutral
        } else {
            val next = loadAmbientPalette(context, url)
            if (next != null && account != null && profiles.isActive(account)) palette = next.forMode()
        }
    }
    fun tone(color: Color): Color = Color(
        red = LocketBlack.red + (color.red - LocketBlack.red) * mode.strength,
        green = LocketBlack.green + (color.green - LocketBlack.green) * mode.strength,
        blue = LocketBlack.blue + (color.blue - LocketBlack.blue) * mode.strength
    )
    return remember(palette, mode) { AmbientPalette(tone(palette.top), tone(palette.middle), tone(palette.bottom)) }
}

@Composable
internal fun rememberAnimatedAmbientPalette(target: AmbientPalette, mode: AmbientMode): State<AmbientPalette> {
    val spec = remember(mode) { tween<Color>(mode.durationMs, easing = mode.easing) }
    val top = animateColorAsState(target.top, spec, label = "ambient-top")
    val middle = animateColorAsState(target.middle, spec, label = "ambient-middle")
    val bottom = animateColorAsState(target.bottom, spec, label = "ambient-bottom")
    return remember(top, middle, bottom) {
        derivedStateOf { AmbientPalette(top.value, middle.value, bottom.value) }
    }
}

@Composable
internal fun rememberAmbientPalette(url: String?, mode: AmbientMode): AmbientPalette {
    val target = rememberAmbientPaletteTarget(url, mode)
    return rememberAnimatedAmbientPalette(target, mode).value
}

/** Chat uses the same avatar source and bucket as its header. Color results
 * are small, account-scoped and invalidated when the avatar URL changes. */
@Composable
internal fun rememberChatAvatarTint(uid: String?, avatarUrl: String?): Color {
    val context = LocalContext.current.applicationContext
    val app = context as LocketApplication
    val profiles = app.avatarProfiles
    val account = profiles.account()
    val active = LocalTabMediaActive.current
    val source = if (account != null && !uid.isNullOrBlank()) key(account, uid, avatarUrl) {
        val updates = remember(account, uid, avatarUrl) { profiles.observe(account, uid, avatarUrl.orEmpty()) }
        val value by updates.collectAsStateWithLifecycle(
            remember(account, uid, avatarUrl) { profiles.source(account, uid, avatarUrl.orEmpty()) }
        )
        value
    } else AvatarProfiles.Source(avatarUrl.orEmpty())
    val size = AvatarImages.bucketPx(64f, LocalDensity.current.density)
    val cacheKey = "chat-avatar:${account?.uid}:${account?.generation}:${uid.orEmpty()}:${source.url}"
    val entryTint = LocalAvatarFallbackBackground.current ?: LocketBlack
    var tint by remember(cacheKey) { mutableStateOf(chatAvatarTintCache.get(cacheKey) ?: entryTint) }
    LaunchedEffect(account, uid, source, size, active) {
        if (!active || account == null || !profiles.isActive(account) || !source.url.startsWith("https://")) return@LaunchedEffect
        if (chatAvatarTintCache.get(cacheKey) != null) return@LaunchedEffect
        val next = try {
            if (uid.isNullOrBlank()) {
                // Custom group images use the normal media image cache.
                loadAmbientPalette(context, source.url, chatTint = true)?.regional?.middle
            } else {
                val resident = AvatarImages.retainedBitmap(account, uid, size)
                    ?.takeIf { AvatarImages.sameAvatarAsset(AvatarImages.retainedUrl(account, uid, size), source.url) }
                val bitmap = resident ?: AvatarImages.bitmap(
                    app.imageLoader.execute(AvatarImages.request(context, account, uid, source, size))
                )
                withContext(Dispatchers.Default) {
                    bitmap?.let {
                        val sample = Bitmap.createScaledBitmap(it, 48, 48, true)
                        try { makeChatPhotoTint(sample) } finally { if (sample !== it) sample.recycle() }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
        if (next != null && profiles.isActive(account)) {
            chatAvatarTintCache.put(cacheKey, next)
            tint = next
        }
    }
    val animated by animateColorAsState(tint, tween(300, easing = ambientQuadOut), label = "chat-avatar-tint")
    return animated
}

internal fun chatComposerTintBrush(color: Color): Brush = Brush.verticalGradient(
    colors = listOf(
        lerp(color, Color.White, 0.135f).copy(alpha = 0.82f),
        lerp(color, Color.White, 0.085f).copy(alpha = 0.82f)
    )
)

internal fun chatTintChrome(color: Color, top: Boolean): Brush {
    val stops = floatArrayOf(0f, 0.2667f, 0.4667f, 0.6667f, 0.8667f, 1f)
    val alpha = if (top) floatArrayOf(1f, 0.823f, 0.676f, 0.52f, 0.18f, 0f)
        else floatArrayOf(0f, 0.04f, 0.10f, 0.18f, 0.28f, 0.42f)
    return Brush.verticalGradient(*Array(stops.size) { stops[it] to color.copy(alpha = alpha[it]) })
}

private fun makeChatPhotoTint(bitmap: Bitmap): Color {
    val width = bitmap.width
    val height = bitmap.height
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    var red = 0f
    var green = 0f
    var blue = 0f
    var total = 0f
    for (y in 0 until height step 2) {
        for (x in 0 until width step 2) {
            val pixel = pixels[y * width + x]
            val r = android.graphics.Color.red(pixel) / 255f
            val g = android.graphics.Color.green(pixel) / 255f
            val b = android.graphics.Color.blue(pixel) / 255f
            val weight = 0.15f + (maxOf(r, g, b) - minOf(r, g, b)) * 2f
            red += r * weight
            green += g * weight
            blue += b * weight
            total += weight
        }
    }
    if (total <= 0f) return LocketBlack
    val peak = maxOf(red, green, blue) / total
    if (peak < 0.04f) return LocketBlack
    val scale = 0.25f / (peak * total)
    return Color((red * scale).coerceIn(0f, 1f), (green * scale).coerceIn(0f, 1f), (blue * scale).coerceIn(0f, 1f))
}

@Composable
internal fun AmbientBackground(url: String?, mode: AmbientMode) {
    val target = rememberAmbientPaletteTarget(url, mode)
    val palette = rememberAnimatedAmbientPalette(target, mode)
    Box(Modifier.fillMaxSize().ambientBackground { palette.value })
}

private fun makeAmbientPalette(bitmap: Bitmap): PhotoAmbient {
    val width = bitmap.width
    val height = bitmap.height
    fun rows(start: Int, end: Int): IntRange {
        val from = start * height / 100
        val endExclusive = (end * height / 100).coerceAtLeast(from + 1)
        return from until endExclusive
    }
    val regions = listOf(0 until height, rows(0, 45), rows(25, 75), rows(55, 100))
    val (global, top, middle, bottom) = sampleMomentColorsBitmap(bitmap, regions)
        ?: run {
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            sampleMomentColors(pixels, width, height, regions)
        }
    fun band(local: Color, edge: Boolean, home: Boolean = false): Color {
        val hsl = FloatArray(3)
        fun channel(a: Float, b: Float) = ((a * 0.78f + b * 0.22f) * 255f).toInt().coerceIn(0, 255)
        ColorUtils.RGBToHSL(channel(local.red, global.red), channel(local.green, global.green),
            channel(local.blue, global.blue), hsl)
        // Preserve hue, tame very bright/saturated photos and keep white
        // navigation/text readable. Edges are slightly darker than center.
        val saturation = hsl[1]
        val lightness = hsl[2]
        val baseLightness = if (edge) 0.085f + 0.09f * lightness
                            else 0.115f + 0.12f * lightness
        // The Home reference is a deeper, more chromatic version of the
        // same hue. Do not change neutral photos or the other ambient modes.
        val colorWeight = if (home) ((saturation - 0.10f) / 0.40f).coerceIn(0f, 1f) else 0f
        hsl[1] = (saturation * (0.88f + 0.16f * colorWeight))
            .coerceAtMost(0.60f + 0.08f * colorWeight)
        hsl[2] = (baseLightness - 0.012f * colorWeight).coerceIn(0.085f, 0.235f)
        return Color(ColorUtils.HSLToColor(hsl))
    }
    val regional = AmbientPalette(band(top, true), band(middle, false), band(bottom, true))
    // Home uses the full-image winner for hue. Vary only lightness, never
    // independently select another hue for the upper or lower chrome.
    val edge = band(global, true)
    val center = band(global, false)
    val unified = AmbientPalette(edge, lerp(edge, center, 0.55f), edge)
    val homeEdge = band(global, true, home = true)
    val homeCenter = band(global, false, home = true)
    val home = AmbientPalette(homeEdge, lerp(homeEdge, homeCenter, 0.55f), homeEdge)
    return PhotoAmbient(regional, unified, home)
}

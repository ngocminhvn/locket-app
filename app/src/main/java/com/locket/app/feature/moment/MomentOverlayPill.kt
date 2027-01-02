package com.locket.app.feature.moment

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.remember
import kotlin.math.cos
import kotlin.math.sin
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.locketXCaptionPress
import com.locket.app.feature.caption.CaptionClockArtwork
import com.locket.app.core.model.CaptionOverlay
import com.locket.app.core.model.CaptionOverlays
import com.locket.app.feature.caption.CaptionVisualScale
import com.locket.app.feature.caption.RegularCaptionArgb
import com.locket.app.feature.caption.captionGlyph
import com.locket.app.feature.caption.musicFallbackGlyph
import androidx.compose.ui.draw.scale
import com.locket.app.feature.caption.CaptionWeatherArtwork
import com.locket.app.core.model.CaptionWeatherSymbol
import com.locket.app.feature.caption.MomentMusicPreviewSheet
import com.locket.app.feature.caption.SpotifyCaptionSource
import com.locket.app.feature.caption.captionClockTime
import com.locket.app.core.model.CaptionSymbol
import com.locket.app.core.model.captionSymbol
import com.locket.app.feature.caption.weatherDecoration
import com.locket.app.feature.caption.starSignDecoration

// Shared by picker chips, inline editing and rendered caption pills.
internal val CaptionPillHeight = 42.dp
internal val CaptionIconSize = 25.dp

@Composable
internal fun CaptionClockIcon(label: String, size: androidx.compose.ui.unit.TextUnit = 21.sp) {
    val time = remember(label) { captionClockTime(label) }
    if (time == null) {
        Text("🕒", fontSize = size, lineHeight = size, maxLines = 1)
        return
    }
    val side = with(LocalDensity.current) { size.toDp() }
    val pixels = with(LocalDensity.current) { side.roundToPx() }.coerceIn(1, 192)
    val artwork = remember(time, pixels) { CaptionClockArtwork.get(time, pixels).asImageBitmap() }
    Image(artwork, contentDescription = null, modifier = Modifier.size(side))
}
@Composable
internal fun CaptionWeatherIcon(symbol: CaptionWeatherSymbol, size: androidx.compose.ui.unit.Dp = 22.dp) {
    val pixels = with(LocalDensity.current) { size.roundToPx() }.coerceIn(1, 192)
    val artwork = remember(symbol, pixels) { CaptionWeatherArtwork.get(symbol, pixels).asImageBitmap() }
    Image(artwork, contentDescription = null, modifier = Modifier.size(size))
}

internal val CaptionReviewStarSize = 29.dp
internal val CaptionReviewHorizontalPadding = 10.dp
internal val CaptionReviewColor = Color(0xFFFFC107)
internal val CaptionReviewBackground = Color(0xB3000000)

// Neutral translucent material shared by text captions and video sound controls.
internal fun captionMaterialBackground(blur: String?): Color = when (blur) {
    "regular" -> Color(RegularCaptionArgb)
    "ultra_thin" -> Color(0x66333333)
    else -> Color.Black.copy(alpha = 0.40f)
}

@Composable
internal fun OverlayReviewStar(fill: Float, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val tint = CaptionReviewColor
        val radius = size.minDimension * 0.37f
        val points = List(10) { i ->
            val angle = -Math.PI / 2 + i * Math.PI / 5
            val r = radius * if (i % 2 == 0) 1f else 0.49f
            androidx.compose.ui.geometry.Offset(
                center.x + (cos(angle) * r).toFloat(),
                center.y + (sin(angle) * r).toFloat()
            )
        }
        val star = Path().apply {
            points.forEachIndexed { i, point ->
                val before = point + (points[(i + 9) % 10] - point) * 0.20f
                val after = point + (points[(i + 1) % 10] - point) * 0.20f
                if (i == 0) moveTo(before.x, before.y) else lineTo(before.x, before.y)
                quadraticBezierTo(point.x, point.y, after.x, after.y)
            }
            close()
        }
        drawPath(star, tint.copy(alpha = 0.38f))
        if (fill > 0f) clipRect(right = center.x - radius + 2 * radius * fill.coerceIn(0f, 1f)) { drawPath(star, tint) }
    }
}

@Composable
internal fun MomentCaption(moment: Moment, modifier: Modifier = Modifier, fallback: String = moment.caption,
    pollViewModel: com.locket.app.app.LocketXViewModel? = null, pollEnabled: Boolean = false,
    compactGroupCard: Boolean = false) {
    val data = moment.overlay
    val spotifyUrl = remember(data) {
        data?.takeIf { it.kind == "music" }?.let { SpotifyCaptionSource.canonicalTrack(it.spotifyUrl) }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    // Tap: music opens Spotify (Apple Music fallback), location opens Google
    // Maps with the address, link opens its URL.
    val targetUrl = spotifyUrl ?: data?.takeIf { it.kind in setOf("link", "music", "location") }
        ?.linkUrl?.takeIf { it.isNotBlank() }
    val press = remember { MutableInteractionSource() }
    var musicOpen by remember(moment.id, moment.overlaysJson) { mutableStateOf(false) }
    val action = if (targetUrl != null || data?.kind == "music") Modifier.locketXCaptionPress(press).clickable(
        interactionSource = press, indication = null
    ) {
        if (data?.kind == "music") musicOpen = true
        else if (targetUrl != null) runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(targetUrl))) }
            .onFailure { com.locket.app.designsystem.components.reportFailure("Không mở được liên kết") }
    } else Modifier
    val credits = remember(moment.overlaysJson, data?.kind) {
        if (data?.kind != "music") null else {
            val payload = CaptionOverlays.obj(CaptionOverlays.obj(CaptionOverlays.first(moment.overlaysJson), "data"), "payload")
            val song = CaptionOverlays.string(payload, "song_title").take(4096)
            val artist = CaptionOverlays.string(payload, "artist").take(4096)
            if (song.isNotBlank() && artist.isNotBlank()) song to artist else null
        }
    }
    val poll = remember(moment.id, moment.overlaysJson) { CaptionOverlays.pollOptions(moment) }
    if (poll != null) {
        if (pollViewModel != null) {
            val account by pollViewModel.currentUser.collectAsStateWithLifecycle()
            val votes by pollViewModel.pollVotes.collectAsStateWithLifecycle()
            val snapshots by pollViewModel.momentReactionSnapshots.collectAsStateWithLifecycle()
            val cached = remember(account.uid, moment.id) { pollViewModel.cachedPollVote(account.uid, moment.id) }
            val vote = votes[moment.id]
            val enabled = pollEnabled && account.uid.isNotBlank() && moment.userUid.isNotBlank() &&
                account.uid != moment.userUid && !moment.isLocal && vote?.pending != true
            val ownerVotes = if (account.uid == moment.userUid) snapshots[moment.id]?.filter { it.emoji in listOf(poll.first, poll.second) }
                ?.distinctBy { it.uid } else null
            val counts = ownerVotes?.let { listOf(it.count { row -> row.emoji == poll.first }, it.count { row -> row.emoji == poll.second }) }
            PollCaptionContent(data?.text.orEmpty(), poll, vote?.selected ?: cached, modifier,
                onVote = if (enabled) { emoji -> pollViewModel.voteMoment(moment, emoji) } else null, counts = counts,
                partialCounts = (snapshots[moment.id]?.size ?: 0) >= 100)
        } else PollCaptionContent(data?.text.orEmpty(), poll, null, modifier)
    } else if (compactGroupCard && data?.kind == "music") {
        val title = remember(moment.overlaysJson, data) {
            val payload = CaptionOverlays.obj(CaptionOverlays.obj(CaptionOverlays.first(moment.overlaysJson), "data"), "payload")
            CaptionOverlays.string(payload, "song_title").take(4096)
                .ifBlank { data.text.ifBlank { data.altText.ifBlank { fallback } } }
        }
        if (title.isNotBlank()) GroupCardMusicCaption(data, title, modifier.then(action))
    } else if (data != null || fallback.isNotBlank()) MomentOverlayPill(data, fallback, modifier.then(action), credits)
    if (musicOpen && data?.kind == "music") MomentMusicPreviewSheet(moment, onDismiss = { musicOpen = false })
}

// The group thumbnail has its own compact title-only music pill. The full
// Moment, preview and history music styles are deliberately untouched.
@Composable
private fun GroupCardMusicCaption(data: CaptionOverlay, title: String, modifier: Modifier) {
    val foreground = Color(data.foreground)
    Row(modifier.clip(RoundedCornerShape(18.dp))
        .background(captionMaterialBackground(data.blur.ifBlank { "ultra_thin" }))
        .heightIn(min = 34.dp).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (data.iconKind == "image" && data.iconData.startsWith("https://")) {
            MediaAsyncImage(data.iconData, null, Modifier.size(18.dp).clip(RoundedCornerShape(2.dp)),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        } else {
            Icon(Icons.Default.MusicNote, null, tint = foreground, modifier = Modifier.size(18.dp))
        }
        Text(title, color = foreground, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    }
}

@Composable
internal fun PollCaptionContent(question: String, options: Pair<String, String>, selected: String?,
    modifier: Modifier = Modifier, onVote: ((String) -> Unit)? = null, counts: List<Int>? = null, partialCounts: Boolean = false) {
    Column(modifier.widthIn(max = 315.dp).clip(RoundedCornerShape(20.dp))
        .background(Color(0xFF685AF7)).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (question.isNotBlank()) Text(question, color = Color(0xF0FFFFFF), fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(options.first, options.second).forEachIndexed { index, emoji ->
                val press = remember { MutableInteractionSource() }
                Box(Modifier.widthIn(min = 88.dp).height(35.dp).locketXCaptionPress(press).clip(RoundedCornerShape(18.dp))
                    .background(if (emoji == selected) Color.White else Color.White.copy(alpha = 0.18f))
                    .then(if (onVote != null) Modifier.clickable(interactionSource = press, indication = null) { onVote(emoji) } else Modifier)
                    .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(emoji, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        counts?.getOrNull(index)?.let { Text((if (partialCounts) "≥" else "") + it, color = Color.White, fontSize = 15.sp) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MomentOverlayPill(data: CaptionOverlay?, fallback: String, modifier: Modifier = Modifier, musicCredits: Pair<String, String>? = null,
    preserveMusicStyle: Boolean = false) {
    val type = data?.kind
    val label = data?.text.orEmpty().ifBlank { data?.altText.orEmpty() }.ifBlank { fallback }
    val colors = remember(data) { data?.colors?.map { Color(it) }.orEmpty() }
    if (type == "color_palette" && colors.isNotEmpty()) {
        Row(modifier.scale(CaptionVisualScale).widthIn(max = 315.dp).clip(RoundedCornerShape(20.dp))
            .background(captionMaterialBackground(data?.blur ?: "ultra_thin"))
            .padding(horizontal = 10.dp, vertical = 9.5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            colors.take(5).forEach { Box(Modifier.size(23.dp).background(it, CircleShape)) }
        }
        return
    }
    // Keep the newer music layout, including the empty music picker preview.
    val musicStyle = type == "music" || preserveMusicStyle
    val foreground = data?.let { Color(it.foreground) } ?: if (musicStyle) Color(0xE6FFFFFF) else Color.White
    val symbol = captionSymbol(type.orEmpty(), data?.iconKind.orEmpty(), data?.iconData.orEmpty())
    val clock = symbol == CaptionSymbol.CLOCK && data?.weatherSymbol == null
    val location = symbol == CaptionSymbol.LOCATION
    val shape = if (clock || type == "streak") CircleShape else RoundedCornerShape(21.dp)
    val contentPadding = if (musicStyle) Modifier.heightIn(min = CaptionPillHeight).padding(horizontal = 10.dp, vertical = 8.dp)
        else if (clock || location) Modifier.heightIn(min = CaptionPillHeight).padding(horizontal = 10.dp, vertical = 6.dp)
        else Modifier.heightIn(min = CaptionPillHeight).padding(horizontal = 12.dp, vertical = 5.dp)
    val review = type == "review"
    val rating = data?.rating ?: 0f
    if (label.isBlank() && !review) return
    val bounded = modifier.scale(CaptionVisualScale).widthIn(max = 315.dp)
    val surface = bounded.clip(shape).then(
        if (review) Modifier.background(CaptionReviewBackground)
        else if (colors.size >= 2) Modifier.background(Brush.verticalGradient(colors))
        else Modifier.background(colors.firstOrNull() ?: captionMaterialBackground(
            if (clock || location) "regular" else if (musicStyle) data?.blur?.takeIf { it.isNotBlank() } ?: "ultra_thin" else data?.blur))
    )
    if (review && rating > 0f) {
        Column(surface.padding(horizontal = CaptionReviewHorizontalPadding), horizontalAlignment = Alignment.CenterHorizontally) {
            BoxWithConstraints(Modifier.height(CaptionPillHeight), contentAlignment = Alignment.Center) {
                val starSize = minOf(CaptionReviewStarSize, maxWidth / 5)
                Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    repeat(5) { i -> OverlayReviewStar((rating - i).coerceIn(0f, 1f), Modifier.size(starSize)) }
                }
            }
            val comment = data?.comment.orEmpty()
            if (comment.isNotBlank()) Text("“$comment”", color = Color.White, fontSize = 17.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 8.dp))
        }
        return
    }
    val backgroundImage = data?.backgroundImage.orEmpty()
    if (backgroundImage.isNotBlank()) {
        Box(bounded.clip(shape)) {
            MediaAsyncImage(backgroundImage, null, Modifier.matchParentSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            PillContent(data, symbol, type, label, foreground, contentPadding, musicCredits, musicStyle)
        }
        return
    }
    PillContent(data, symbol, type, label, foreground,
        surface.starSignDecoration(type == "star_sign").weatherDecoration(data).then(contentPadding), musicCredits, musicStyle)
}

@Composable
private fun PillContent(data: CaptionOverlay?, symbol: CaptionSymbol?, type: String?, label: String, foreground: Color, modifier: Modifier,
    musicCredits: Pair<String, String>?, musicStyle: Boolean) {
    val iconSize = if (musicStyle) 24.dp else CaptionIconSize
    Row(modifier, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(when {
            musicStyle -> 4.dp
            symbol == CaptionSymbol.CLOCK -> 10.dp
            symbol == CaptionSymbol.LOCATION -> 5.dp
            else -> 8.dp
        })) {
        val name = data?.iconData.orEmpty()
        val iconColor = data?.let { Color(it.iconColor) } ?: foreground
        val weather = data?.weatherSymbol
        if (weather != null) {
            CaptionWeatherIcon(weather, iconSize)
        } else if (symbol != null) {
            val glyph = captionGlyph(symbol, foreground, iconColor)
            if (glyph == null) CaptionClockIcon(label)
            else Icon(glyph.vector, null, modifier = Modifier.size(iconSize), tint = glyph.tint)
        } else when (data?.iconKind) {
            "emoji" -> if (name.isNotBlank()) Text(name, fontSize = 21.sp)
            "image" -> if (name.startsWith("https://")) MediaAsyncImage(name, null, Modifier.size(iconSize).then(
                    if (type == "music") Modifier.clip(RoundedCornerShape(3.dp)) else Modifier),
                    contentScale = if (type == "music") androidx.compose.ui.layout.ContentScale.Crop else androidx.compose.ui.layout.ContentScale.Fit)
            else -> if (type == "music") Icon(musicFallbackGlyph.vector, null, tint = musicFallbackGlyph.tint, modifier = Modifier.size(iconSize))
        }
        if (type == "music" && musicCredits != null) {
            val styled = remember(musicCredits, foreground) {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = foreground, fontWeight = FontWeight.Bold)) { append(musicCredits.first) }
                    append("  ")
                    withStyle(SpanStyle(color = foreground.copy(alpha = 0.68f), fontWeight = FontWeight.SemiBold)) { append(musicCredits.second) }
                }
            }
            Text(styled, fontSize = 17.sp, lineHeight = 24.sp, maxLines = data?.maxLines ?: 1,
                overflow = TextOverflow.Ellipsis)
        } else Text(label, color = foreground, fontSize = 17.sp,
            lineHeight = if (musicStyle) 24.sp else androidx.compose.ui.unit.TextUnit.Unspecified,
            fontWeight = when {
                musicStyle -> FontWeight.SemiBold
                symbol == CaptionSymbol.CLOCK || symbol == CaptionSymbol.LOCATION -> FontWeight.ExtraBold
                else -> FontWeight.Bold
            },
            maxLines = data?.maxLines ?: 4,
            overflow = TextOverflow.Ellipsis)
    }
}

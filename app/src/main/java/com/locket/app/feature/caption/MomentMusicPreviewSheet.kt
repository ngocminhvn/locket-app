package com.locket.app.feature.caption

import com.locket.app.designsystem.motion.LocketXVerticalModalBottomSheet
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.rememberLocketXSheetExit
import com.locket.app.core.model.CaptionOverlays

private fun validMusicUrl(raw: String, providerHost: String? = null): String? {
    if (raw.length > 4096) return null
    val uri = runCatching { java.net.URI(raw) }.getOrNull() ?: return null
    val host = uri.host ?: return null
    return raw.takeIf { uri.scheme == "https" && uri.userInfo == null && uri.port == -1 &&
        (providerHost == null || host == providerHost || host.endsWith(".$providerHost")) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MomentMusicPreviewSheet(moment: Moment, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val overlay = moment.overlay ?: return
    val payload = remember(moment.overlaysJson) {
        CaptionOverlays.obj(CaptionOverlays.obj(CaptionOverlays.first(moment.overlaysJson), "data"), "payload")
    }
    val title = CaptionOverlays.string(payload, "song_title").ifBlank { overlay.text.ifBlank { overlay.altText } }
    val artist = CaptionOverlays.string(payload, "artist")
    val preview = validMusicUrl(CaptionOverlays.string(payload, "preview_url"))
    val spotify = SpotifyCaptionSource.canonicalTrack(overlay.spotifyUrl)
    val apple = validMusicUrl(overlay.linkUrl, "music.apple.com")
    val provider = spotify ?: apple
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var playRequested by remember(moment.id) { mutableStateOf(true) }
    var position by remember(moment.id) { mutableLongStateOf(0L) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberLocketXSheetExit(sheetState)
    LocketXVerticalModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (overlay.iconKind == "image" && overlay.iconData.startsWith("https://"))
                MediaAsyncImage(overlay.iconData, null, Modifier.size(112.dp).clip(RoundedCornerShape(16.dp)))
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (artist.isNotBlank()) Text(artist, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (preview != null && resumed) {
                PreviewPlayer(preview, playRequested, position, { playRequested = it }, { position = it })
            } else if (preview == null) Text("Không có bản nghe thử", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (provider != null) Button(
                onClick = {
                    playRequested = false
                    close {
                        onDismiss()
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(provider))) }
                                .onFailure { com.locket.app.designsystem.components.reportFailure("Không mở được liên kết") }
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = if (spotify != null) Color(0xFF1ED760) else Color(0xFFFA233B), contentColor = Color.Black),
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (spotify != null) "Mở Spotify" else "Mở Apple Music") }
        }
    }
}

@Composable
private fun PreviewPlayer(url: String, requested: Boolean, position: Long, onRequested: (Boolean) -> Unit, onPosition: (Long) -> Unit) {
    val context = LocalContext.current
    val player = remember(url) { ExoPlayer.Builder(context.applicationContext).build() }
    var state by remember(player) { mutableIntStateOf(Player.STATE_IDLE) }
    var failed by remember(player) { mutableStateOf(false) }
    var progress by remember(player) { mutableFloatStateOf(0f) }
    val latestRequested by rememberUpdatedState(onRequested)
    val latestPosition by rememberUpdatedState(onPosition)
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                state = playbackState
                if (playbackState == Player.STATE_ENDED) { player.seekTo(0); player.pause(); latestRequested(false) }
            }
            override fun onPlayerError(error: PlaybackException) { failed = true; latestRequested(false) }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) latestRequested(false)
            }
        }
        player.addListener(listener)
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        player.setMediaItem(MediaItem.fromUri(url))
        player.seekTo(position.coerceAtLeast(0L))
        player.prepare()
        onDispose { latestPosition(player.currentPosition); player.removeListener(listener); player.release() }
    }
    LaunchedEffect(player, requested) { player.playWhenReady = requested }
    LaunchedEffect(player, state, failed) {
        if (state == Player.STATE_BUFFERING && !failed) {
            delay(10_000)
            if (player.playbackState == Player.STATE_BUFFERING) { player.pause(); failed = true; latestRequested(false) }
        }
    }
    LaunchedEffect(player, requested) {
        while (requested) {
            val duration = player.duration
            val current = player.currentPosition
            latestPosition(current)
            progress = if (duration > 0) (current.toFloat() / duration).coerceIn(0f, 1f) else 0f
            delay(150)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = {
            if (failed) { failed = false; player.prepare(); onRequested(true) }
            else onRequested(!requested)
        }) {
            if (state == Player.STATE_BUFFERING && requested && !failed) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            else Icon(if (requested) Icons.Default.Stop else Icons.Default.PlayArrow, if (requested) "Dừng" else "Phát")
        }
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.weight(1f))
    }
    if (failed) Text("Không phát được bản nghe thử. Bấm phát để thử lại.", color = MaterialTheme.colorScheme.onSurfaceVariant)
}

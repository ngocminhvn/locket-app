package com.locket.app.ui

import android.content.Context
import android.os.SystemClock
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import com.locket.app.ui.screens.captionMaterialBackground
import com.locket.app.ui.screens.PhotoZoomState
import com.locket.app.ui.screens.VideoGestureControls

/** Shared, bounded progressive video cache. Prefetch writes the same cache as playback. */
@OptIn(UnstableApi::class)
internal object MomentVideoCache {
    private const val MAX_BYTES = 128L * 1024 * 1024
    private const val PREFETCH_BYTES = 4L * 1024 * 1024
    private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private var cache: SimpleCache? = null

    @Synchronized
    fun factory(context: Context): CacheDataSource.Factory {
        val app = context.applicationContext
        val shared = cache ?: SimpleCache(File(app.cacheDir, "moment_video"), LeastRecentlyUsedCacheEvictor(MAX_BYTES),
            StandaloneDatabaseProvider(app)).also { cache = it }
        return CacheDataSource.Factory().setCache(shared)
            .setUpstreamDataSourceFactory(DefaultDataSource.Factory(app))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    @Synchronized
    internal fun evict(url: String) {
        if (url.isNotBlank()) cache?.removeResource(url)
    }

    suspend fun prefetch(context: Context, url: String) {
        if (url.isBlank()) return
        val claimed = AtomicBoolean()
        val finished = CompletableDeferred<Unit>()
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                val task = try {
                    worker.submit {
                        if (!claimed.compareAndSet(false, true)) return@submit
                        try {
                            if (!continuation.isActive) return@submit
                            val source = factory(context).createDataSource()
                            val shared = checkNotNull(cache)
                            val length = ContentMetadata.getContentLength(shared.getContentMetadata(url))
                            val bytes = if (length >= 0) minOf(length, PREFETCH_BYTES) else PREFETCH_BYTES
                            if (bytes == 0L || shared.isCached(url, 0L, bytes) || !continuation.isActive) return@submit

                            // CacheWriter can reopen an unbounded request when its range fails.
                            val spec = DataSpec.Builder().setUri(url).setLength(bytes).build()
                            try {
                                source.open(spec)
                                val buffer = ByteArray(64 * 1024)
                                var remaining = bytes
                                while (continuation.isActive && remaining > 0) {
                                    val read = source.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                                    if (read == C.RESULT_END_OF_INPUT) break
                                    remaining -= read
                                }
                            } finally {
                                source.close()
                            }
                        } catch (_: Exception) {
                            // Playback can still fetch directly if prefetch fails.
                        } finally {
                            finished.complete(Unit)
                            if (continuation.isActive) continuation.resume(Unit)
                        }
                    }
                } catch (error: java.util.concurrent.RejectedExecutionException) {
                    finished.complete(Unit)
                    throw error
                }
                continuation.invokeOnCancellation {
                    task.cancel(true)
                    if (claimed.compareAndSet(false, true)) finished.complete(Unit)
                }
            }
        } finally {
            // The caller keeps its shared prefetch slot until the data source closes.
            withContext(NonCancellable) { finished.await() }
        }
    }
}

private object VideoSoundPreference {
    private const val KEY = "muted"
    private var initialized = false
    var muted by mutableStateOf(false)
        private set

    fun initialize(context: Context) {
        if (!initialized) {
            muted = context.getSharedPreferences("locket_video_playback", Context.MODE_PRIVATE).getBoolean(KEY, false)
            initialized = true
        }
    }

    fun toggle(context: Context) {
        initialize(context)
        muted = !muted
        context.getSharedPreferences("locket_video_playback", Context.MODE_PRIVATE).edit().putBoolean(KEY, muted).apply()
    }
}

/** Scrub the existing player, at most ten seeks per second plus the final position. */
private class MomentPlaybackGestures(private val player: ExoPlayer) : VideoGestureControls {
    private var disposed = false
    private var seeking = false
    private var resumePlayback = false
    private var startMs = 0L
    private var durationMs = 0L
    private var targetMs = 0L
    private var sentMs = 0L
    private var lastSeekAt = 0L

    override fun togglePlayback() {
        if (!disposed && player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
            player.playWhenReady = !player.playWhenReady
        }
    }

    override fun beginSeek(): Boolean {
        if (disposed || seeking ||
            !player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) ||
            !player.isCurrentMediaItemSeekable || player.duration <= 0L) return false
        durationMs = player.duration
        startMs = player.currentPosition.coerceIn(0L, durationMs - 1L)
        targetMs = startMs
        sentMs = startMs
        lastSeekAt = SystemClock.elapsedRealtime() - 100L
        resumePlayback = player.playWhenReady
        seeking = true
        player.pause()
        return true
    }

    override fun seekByFraction(fraction: Float) {
        if (disposed || !seeking || !fraction.isFinite()) return
        targetMs = (startMs + (fraction.coerceIn(-1f, 1f) * durationMs.toDouble()).toLong())
            .coerceIn(0L, durationMs - 1L)
        val now = SystemClock.elapsedRealtime()
        if (targetMs != sentMs && now - lastSeekAt >= 100L &&
            player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
            player.seekTo(targetMs)
            sentMs = targetMs
            lastSeekAt = now
        }
    }

    override fun endSeek() {
        if (disposed || !seeking) return
        seeking = false
        if (targetMs != sentMs && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
            player.seekTo(targetMs)
        }
        player.playWhenReady = resumePlayback
    }

    fun dispose() {
        disposed = true
        seeking = false
    }
}

/** Transparent TextureView until the decoder reports its first rendered frame.
 * The caller keeps the real thumbnail underneath throughout playback. */
@OptIn(UnstableApi::class)
@Composable
internal fun MomentVideo(url: String, modifier: Modifier = Modifier, autoPlay: Boolean = true,
    onFinished: (() -> Unit)? = null, onFailure: (() -> Unit)? = null, playbackSpeed: Float = 1f,
    captionBlur: String? = null, zoom: PhotoZoomState? = null) {
    val latestFinished by rememberUpdatedState(onFinished)
    val latestFailure by rememberUpdatedState(onFailure)
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(context) { VideoSoundPreference.initialize(context) }
    val muted = VideoSoundPreference.muted
    var foreground by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val factory by produceState<DataSource.Factory?>(null, url) {
        value = withContext(Dispatchers.IO) { runCatching { MomentVideoCache.factory(context) }.getOrElse { DefaultDataSource.Factory(context.applicationContext) } }
    }
    val cacheFactory = factory
    if (!foreground || cacheFactory == null) return
    key(url) {
        val player = remember(url, cacheFactory) {
            ExoPlayer.Builder(context.applicationContext)
                .setMediaSourceFactory(DefaultMediaSourceFactory(cacheFactory)).build()
        }
        val gestures = remember(player) { MomentPlaybackGestures(player) }
        var rendered by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        var videoSize by remember { mutableStateOf(VideoSize.UNKNOWN) }
        DisposableEffect(player) {
            val listener = object : Player.Listener {
                override fun onRenderedFirstFrame() { rendered = true }
                override fun onVideoSizeChanged(size: VideoSize) { videoSize = size }
                override fun onPlayerError(error: PlaybackException) { failed = true; rendered = false; latestFailure?.invoke() }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) latestFinished?.invoke()
                }
            }
            player.addListener(listener)
            player.setMediaItem(MediaItem.fromUri(url))
            player.repeatMode = if (onFinished == null) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            player.volume = if (muted) 0f else 1f
            player.playWhenReady = autoPlay
            player.prepare()
            onDispose { gestures.dispose(); player.removeListener(listener); player.release() }
        }
        LaunchedEffect(player, muted) { player.volume = if (muted) 0f else 1f }
        LaunchedEffect(player, autoPlay, playbackSpeed) {
            player.setPlaybackSpeed(playbackSpeed)
            player.playWhenReady = autoPlay
        }
        val videoAlpha by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (rendered && !failed) 1f else 0f,
            animationSpec = androidx.compose.animation.core.tween(150),
            label = "videoFirstFrame"
        )
        Box(modifier) {
            // Capture only the media layer; the existing sound control stays outside zoom/seek.
            Box(Modifier.fillMaxSize()
                .then(zoom?.gestureModifier(rendered && !failed, video = gestures) ?: Modifier)
                .then(if (zoom != null) zoom.imageModifier() else Modifier)) {
                AndroidView(factory = { ctx -> TextureView(ctx).apply {
                    alpha = 0f
                    player.setVideoTextureView(this)
                } }, modifier = Modifier.fillMaxSize(), update = { view ->
                    val width = view.width.toFloat()
                    val height = view.height.toFloat()
                    val vw = videoSize.width * videoSize.pixelWidthHeightRatio
                    val vh = videoSize.height.toFloat()
                    if (width > 0 && height > 0 && vw > 0 && vh > 0) {
                        val ratio = (vw / vh) / (width / height)
                        view.setTransform(android.graphics.Matrix().apply {
                            setScale(maxOf(1f, ratio), maxOf(1f, 1f / ratio), width / 2f, height / 2f)
                        })
                    }
                    view.alpha = videoAlpha
                })
            }
            if (failed) Text("Không tải được video", modifier = Modifier.align(Alignment.Center), color = Color.White)
            if (rendered && !failed) IconButton(
                onClick = { VideoSoundPreference.toggle(context) },
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 11.dp, end = 11.dp).size(48.dp)
            ) {
                Box(
                    modifier = Modifier.size(32.dp)
                        .background(captionMaterialBackground(captionBlur), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (muted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                        contentDescription = if (muted) "Bật tiếng" else "Tắt tiếng",
                        tint = Color.White,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
        }
    }
}

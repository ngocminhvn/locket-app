package com.locket.app.feature.moment
import com.locket.app.core.media.mediaBudget

import android.content.Context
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

/** Shared, bounded progressive video cache. Prefetch writes the same cache as playback. */
@OptIn(UnstableApi::class)
internal object MomentVideoCache {
    private const val PREFETCH_BYTES = 4L * 1024 * 1024
    private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private var cache: SimpleCache? = null
    private var sharedFactory: CacheDataSource.Factory? = null

    @Synchronized
    fun factory(context: Context): CacheDataSource.Factory {
        val existing = sharedFactory
        if (existing != null) return existing
        val app = context.applicationContext
        val shared = cache ?: SimpleCache(File(app.cacheDir, "moment_video"), LeastRecentlyUsedCacheEvictor(mediaBudget(app.cacheDir.usableSpace).videoBytes),
            StandaloneDatabaseProvider(app)).also { cache = it }
        return CacheDataSource.Factory().setCache(shared)
            .setUpstreamDataSourceFactory(DefaultDataSource.Factory(app))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR).also { sharedFactory = it }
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

/** Temporarily play at 2x while the viewer holds the lower edge. No seek or player restart. */
private class MomentPlaybackGestures(private val player: ExoPlayer) : VideoGestureControls {
    private var disposed = false
    private var fastForwarding = false
    private var resumePlayback = false
    private var originalSpeed = 1f

    override fun togglePlayback() {
        if (!disposed && !fastForwarding && player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
            player.playWhenReady = !player.playWhenReady
        }
    }

    override fun beginFastForward(): Boolean {
        if (disposed || fastForwarding ||
            !player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) ||
            !player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) return false
        resumePlayback = player.playWhenReady
        originalSpeed = player.playbackParameters.speed
        fastForwarding = true
        player.setPlaybackSpeed(2f)
        player.play()
        return true
    }

    override fun endFastForward() {
        if (disposed || !fastForwarding) return
        fastForwarding = false
        if (!resumePlayback) player.pause()
        if (player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
            player.setPlaybackSpeed(originalSpeed)
        }
    }

    fun dispose() {
        disposed = true
        fastForwarding = false
    }
}

/** Main-thread only. A settled feed page can borrow the last idle player. */
internal class FeedVideoPool {
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var idle: ExoPlayer? = null
    private var accepting = true
    private val expire = Runnable { idle?.release(); idle = null }

    fun take(): ExoPlayer? {
        handler.removeCallbacks(expire)
        return idle.also { idle = null }
    }

    fun giveBack(player: ExoPlayer) {
        if (!accepting || idle != null) {
            player.release()
            return
        }
        player.pause()
        player.clearVideoSurface()
        player.stop()
        player.clearMediaItems()
        player.setPlaybackSpeed(1f)
        idle = player
        handler.postDelayed(expire, 1800L)
    }

    fun setActive(active: Boolean) {
        accepting = active
        if (!active) {
            handler.removeCallbacks(expire)
            expire.run()
        }
    }
}

/** Transparent TextureView until the decoder reports its first rendered frame.
 * The caller keeps the real thumbnail underneath throughout playback. */
@OptIn(UnstableApi::class)
@Composable
internal fun MomentVideo(url: String, modifier: Modifier = Modifier, autoPlay: Boolean = true,
    onFinished: (() -> Unit)? = null, onFailure: (() -> Unit)? = null, playbackSpeed: Float = 1f,
    captionBlur: String? = null, zoom: PhotoZoomState? = null,
    feedPool: FeedVideoPool? = null,
    onLongPress: (() -> Unit)? = null, onFirstFrame: (() -> Unit)? = null) {
    val latestFirstFrame by rememberUpdatedState(onFirstFrame)
    val latestMenu by rememberUpdatedState(onLongPress)
    val menuGesture = remember { { latestMenu?.invoke(); Unit } }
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
    var borrowed by remember(url, cacheFactory, feedPool) { mutableStateOf<ExoPlayer?>(null) }
    DisposableEffect(url, cacheFactory, feedPool) {
        val instance = feedPool?.take() ?: ExoPlayer.Builder(context.applicationContext)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cacheFactory)).build()
        borrowed = instance
        onDispose { feedPool?.giveBack(instance) ?: instance.release() }
    }
    val player = borrowed ?: return
    key(url, player) {
        val gestures = remember(player) { MomentPlaybackGestures(player) }
        var rendered by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        var videoSize by remember { mutableStateOf(VideoSize.UNKNOWN) }
        DisposableEffect(player) {
            val started = android.os.SystemClock.elapsedRealtime()
            val listener = object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (!rendered && android.util.Log.isLoggable("LocketXPlayback", android.util.Log.DEBUG)) {
                        android.util.Log.d("LocketXPlayback", "firstFrameMs=" + (android.os.SystemClock.elapsedRealtime() - started))
                    }
                    rendered = true
                }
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
            onDispose { gestures.dispose(); player.removeListener(listener) }
        }
        if (onFirstFrame != null) LaunchedEffect(rendered, failed) {
            if (rendered && !failed) latestFirstFrame?.invoke()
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
            // Capture only the media layer; the existing sound control stays outside zoom/playback gestures.
            Box(Modifier.fillMaxSize()
                .then(zoom?.gestureModifier(rendered && !failed, video = gestures,
                    onVideoLongPress = if (onLongPress != null) menuGesture else null) ?: Modifier)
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

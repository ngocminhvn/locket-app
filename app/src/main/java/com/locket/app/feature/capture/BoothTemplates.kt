package com.locket.app.feature.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.locketXSelectionBorder
import com.locket.app.designsystem.theme.LocketXYellow

private const val FRAME_ROOT = "https://raw.githubusercontent.com/ngocminhvn/locket-app/main/assets/photobooth"

internal data class BoothTemplate(
    val id: String, val name: String, val cells: List<BoothCell>,
    val bytes: Long, val sha256: String, val remote: Boolean
) {
    val assetPath get() = "photobooth/frames/$id.webp"
    val previewPath get() = "photobooth/previews/$id.webp"
    fun localFile(context: Context) = File(context.filesDir, "photobooth/frames/$id-$sha256.webp")
    fun available(context: Context): Boolean =
        !remote || localFile(context).let { it.isFile && it.length() == bytes }

    fun decode(context: Context, sample: Int = 1): Bitmap {
        val input = if (remote) localFile(context).inputStream() else context.assets.open(assetPath)
        return input.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            })
        } ?: error("Không đọc được khung Photobooth")
    }
}

internal fun hasBoothCatalog(context: Context): Boolean =
    runCatching {
        context.assets.list("photobooth/previews")?.any { it.endsWith(".webp") } == true ||
            context.assets.list("photobooth/frames")?.any { it.endsWith(".webp") } == true
    }.getOrDefault(false)

private fun parseCatalog(json: String, remoteOnly: Boolean = false): List<BoothTemplate> {
    val data = JSONArray(json)
    require(data.length() in 1..1000)
    val ids = mutableSetOf<String>()
    return List(data.length()) { index ->
        val row = data.getJSONObject(index)
        val id = row.getString("id")
        require(id.matches(Regex("f_[a-f0-9]{24}")) && ids.add(id))
        require(!remoteOnly || row.optBoolean("remote", false))
        val bytes = row.getLong("bytes")
        val sha = row.getString("sha256")
        require(bytes in 1L..5_000_000L && sha.matches(Regex("[a-f0-9]{64}")))
        val cells = row.getJSONArray("cells")
        require(cells.length() in 2..4)
        BoothTemplate(id, row.getString("name"), List(cells.length()) { i ->
            val c = cells.getJSONObject(i)
            val x = c.getDouble("x").toFloat(); val y = c.getDouble("y").toFloat()
            val w = c.getDouble("w").toFloat(); val h = c.getDouble("h").toFloat()
            require(x >= 0f && y >= 0f && w > 0f && h > 0f && x+w <= 1.001f && y+h <= 1.001f)
            BoothCell(i, x, y, w.coerceAtMost(1f-x), h.coerceAtMost(1f-y))
        }, bytes, sha, row.optBoolean("remote", false))
    }
}

private fun builtinCatalog(context: Context): List<BoothTemplate> {
    val available = context.assets.list("photobooth/frames")?.toSet().orEmpty()
    val previews = context.assets.list("photobooth/previews")?.toSet().orEmpty()
    return parseCatalog(context.assets.open("photobooth/catalog.json").bufferedReader().use { it.readText() })
        .filter { if (it.remote) "${it.id}.webp" in previews else "${it.id}.webp" in available }
}

private fun catalogCache(context: Context) =
    AtomicFile(File(context.filesDir, "photobooth/catalog.json"))

private fun cachedCatalog(context: Context): List<BoothTemplate> =
    runCatching { parseCatalog(catalogCache(context).readFully().toString(Charsets.UTF_8), remoteOnly = true) }
        .getOrElse { builtinCatalog(context) }

private suspend fun remoteBytes(path: String, limit: Int): ByteArray = withContext(Dispatchers.IO) {
    val connection = URL("$FRAME_ROOT/$path").openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 8_000
        connection.readTimeout = 10_000
        connection.instanceFollowRedirects = false
        check(connection.responseCode == HttpURLConnection.HTTP_OK)
        check(connection.contentLength <= limit)
        val output = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                check(output.size() + count <= limit)
                output.write(buffer, 0, count)
            }
        }
        ensureActive()
        output.toByteArray()
    } finally {
        connection.disconnect()
    }
}

private suspend fun refreshCatalog(context: Context): List<BoothTemplate> = withContext(Dispatchers.IO) {
    val bytes = remoteBytes("catalog.json", 512_000)
    val fresh = parseCatalog(bytes.toString(Charsets.UTF_8), remoteOnly = true)
    val previous = cachedCatalog(context)
    val previousById = previous.associateBy { it.id }
    // IDs are immutable: reject accidental replacement of previously published frames.
    require(fresh.all { previousById[it.id]?.let { old -> old == it } ?: true })
    if (fresh == previous) return@withContext fresh
    val cache = catalogCache(context)
    cache.baseFile.parentFile?.mkdirs()
    val out = cache.startWrite()
    try {
        out.write(bytes)
        ensureActive()
        cache.finishWrite(out)
    } catch (e: Throwable) {
        cache.failWrite(out)
        throw e
    }
    fresh
}

private fun previewFile(context: Context, frame: BoothTemplate) =
    File(context.filesDir, "photobooth/previews/${frame.id}-${frame.sha256}.webp")

private suspend fun previewSource(context: Context, frame: BoothTemplate): Any? = withContext(Dispatchers.IO) {
    if (!frame.remote) return@withContext "file:///android_asset/" + frame.assetPath
    val dest = previewFile(context, frame)
    if (dest.isFile && dest.length() in 1L..100_000L) return@withContext dest
    val asset = runCatching { context.assets.open(frame.previewPath).use { true } }.getOrDefault(false)
    if (asset) return@withContext "file:///android_asset/" + frame.previewPath
    try {
        val data = remoteBytes("previews/${frame.id}.webp", 100_000)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        check(bounds.outWidth == 384 && bounds.outHeight == 384 && bounds.outMimeType == "image/webp")
        val dir = checkNotNull(dest.parentFile)
        dir.mkdirs()
        val tmp = File.createTempFile(frame.id, ".part", dir)
        try {
            tmp.writeBytes(data)
            ensureActive()
            check(tmp.renameTo(dest))
        } finally { tmp.delete() }
        dest
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { frame.localFile(context).takeIf { frame.available(context) } }
}

private suspend fun downloadFrame(context: Context, frame: BoothTemplate) = withContext(Dispatchers.IO) {
    if (frame.available(context)) return@withContext
    require(frame.remote)
    val dest = frame.localFile(context)
    val dir = checkNotNull(dest.parentFile)
    dir.mkdirs()
    check(dir.isDirectory) { "Không tạo được thư mục khung" }
    val tmp = File.createTempFile(frame.id, ".part", dir)
    val connection = URL("$FRAME_ROOT/frames/${frame.id}.webp").openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.instanceFollowRedirects = false
        check(connection.responseCode == HttpURLConnection.HTTP_OK) { "Không tải được khung" }
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        connection.inputStream.use { input ->
            tmp.outputStream().use { output ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    count += n
                    check(count <= frame.bytes) { "Sai kích thước khung" }
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                }
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        check(count == frame.bytes && hash == frame.sha256) { "Khung tải về không hợp lệ" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(tmp.absolutePath, bounds)
        check(bounds.outWidth == 1920 && bounds.outHeight == 1920 && bounds.outMimeType == "image/webp") {
            "Sai định dạng khung"
        }
        ensureActive()
        check(tmp.renameTo(dest)) { "Không lưu được khung" }
    } finally {
        connection.disconnect()
        tmp.delete()
    }
}

@Composable
internal fun BoothTemplatePicker(selected: BoothTemplate?, onSelect: (BoothTemplate?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var templates by remember { mutableStateOf<List<BoothTemplate>?>(null) }
    var error by remember { mutableStateOf(false) }
    val ready = remember { mutableStateMapOf<String, Boolean>() }
    val downloading = remember { mutableStateMapOf<String, Boolean>() }
    val previewSources = remember { mutableStateMapOf<String, Any>() }
    val rowState = rememberLazyListState()
    // Stable partition: preserve catalog order within each availability group.
    val orderedTemplates by remember {
        derivedStateOf { templates.orEmpty().sortedByDescending { ready[it.id] == true } }
    }
    LaunchedEffect(Unit) {
        try {
            val rows = withContext(Dispatchers.IO) {
                cachedCatalog(context).map { it to it.available(context) }
            }
            rows.forEach { (frame, exists) -> ready[frame.id] = exists }
            templates = rows.map { it.first }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = true; templates = emptyList() }
        // Only refresh while this picker is open; no service, scheduler or polling.
        try {
            val rows = withContext(Dispatchers.IO) {
                refreshCatalog(context).map { it to it.available(context) }
            }
            rows.forEach { (frame, exists) ->
                if (ready[frame.id] != true) ready[frame.id] = exists
            }
            val fresh = rows.map { it.first }
            if (templates != fresh) templates = fresh
            error = false
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Keep last valid catalog, including offline fallback. */ }
    }
    // Only the open picker owns preview requests. Reprioritize queued work on
    // scroll instead of restarting active requests; cap concurrent work at three.
    LaunchedEffect(rowState) {
        val inFlight = mutableSetOf<String>()
        val failed = mutableSetOf<String>()
        var window = emptyList<BoothTemplate>()
        var lastFirst: Int? = null
        var forward = true

        fun pump() {
            while (isActive && inFlight.size < 3) {
                val frame = window.firstOrNull {
                    it.id !in inFlight && it.id !in failed && previewSources[it.id] == null
                } ?: break
                inFlight.add(frame.id)
                launch {
                    try {
                        val source = previewSource(context, frame)
                        ensureActive()
                        if (source != null) {
                            previewSources[frame.id] = source
                        } else if (window.any { it.id == frame.id }) {
                            failed.add(frame.id)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (window.any { it.id == frame.id }) failed.add(frame.id)
                    } finally {
                        inFlight.remove(frame.id)
                        if (isActive) pump()
                    }
                }
            }
        }

        snapshotFlow {
            orderedTemplates to rowState.layoutInfo.visibleItemsInfo.map { it.index - 1 }
        }.collect { (frames, visible) ->
            window = if (visible.isEmpty()) emptyList() else {
                val first = visible.first()
                val last = visible.last()
                lastFirst?.let { previous -> if (first != previous) forward = first > previous }
                lastFirst = first
                val ahead = if (forward) (1..6).map { last + it } else (1..6).map { first - it }
                val behind = if (forward) (1..2).map { first - it } else (1..2).map { last + it }
                (visible + ahead + behind).distinct().mapNotNull { frames.getOrNull(it) }
            }
            // Drop stale queued work. A failed preview can retry when revisited,
            // but never loop while it remains in the current prefetch window.
            failed.retainAll(window.map { it.id }.toSet())
            pump()
        }
    }
    Text("Photobooth", style = MaterialTheme.typography.titleMedium,
        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
    val shape = RoundedCornerShape(10.dp)
    LazyRow(state = rowState, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "normal") {
            Column(horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.width(80.dp).clip(shape).clickable { onSelect(null) }) {
                Box(Modifier.size(80.dp).clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .locketXSelectionBorder(selected == null, shape,
                        com.locket.app.designsystem.theme.LocketXYellow, MaterialTheme.colorScheme.outlineVariant, 2.dp, 1.dp),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Block, contentDescription = "Không dùng khung", modifier = Modifier.size(30.dp))
                }
            }
        }
        items(orderedTemplates, key = { it.id }) { frame ->
            val isReady = ready[frame.id] == true
            val isDownloading = downloading[frame.id] == true
            BoothFrameItem(frame, previewSources[frame.id], isReady, isDownloading, selected?.id == frame.id,
                onSelect = { onSelect(frame) },
                onDownload = {
                    if (downloading[frame.id] != true && ready[frame.id] != true) {
                        downloading[frame.id] = true
                        scope.launch {
                            try {
                                downloadFrame(context, frame)
                                ready[frame.id] = true
                                if (previewSources[frame.id] == null) previewSources[frame.id] = frame.localFile(context)
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                com.locket.app.designsystem.components.reportFailure(e.message ?: "Không tải được khung")
                            } finally { downloading.remove(frame.id) }
                        }
                    }
                })
        }
    }
    if (error) Text("Không đọc được danh sách khung.", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error)
    else if (templates == null) Text("Đang tải khung…", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun BoothFrameItem(
    frame: BoothTemplate, source: Any?, ready: Boolean, downloading: Boolean, selected: Boolean,
    onSelect: () -> Unit, onDownload: () -> Unit
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.size(80.dp).clip(shape)
        .background(MaterialTheme.colorScheme.surfaceVariant)
        .then(if (ready) Modifier.clickable(onClick = onSelect) else Modifier)
        .locketXSelectionBorder(selected && ready, shape,
            com.locket.app.designsystem.theme.LocketXYellow, MaterialTheme.colorScheme.outlineVariant, 2.dp, 1.dp),
        contentAlignment = Alignment.Center) {
        if (source != null) {
            AsyncImage(model = remember(context, source) {
                ImageRequest.Builder(context).data(source).size(192).crossfade(false).build()
            }, contentDescription = frame.name, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
        if (!ready) {
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .40f)),
                contentAlignment = Alignment.Center) {
                if (downloading) CircularProgressIndicator(Modifier.size(24.dp), color = Color.White, strokeWidth = 2.dp)
                else IconButton(onClick = onDownload, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Download, contentDescription = "Tải khung ${frame.name}",
                        tint = Color.White, modifier = Modifier.size(25.dp))
                }
            }
        }
    }
}

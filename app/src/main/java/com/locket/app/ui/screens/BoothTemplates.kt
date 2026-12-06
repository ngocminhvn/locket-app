package com.locket.app.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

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

private fun builtinCatalog(context: Context): List<BoothTemplate> {
    val data = JSONArray(context.assets.open("photobooth/catalog.json").bufferedReader().use { it.readText() })
    val available = context.assets.list("photobooth/frames")?.toSet().orEmpty()
    val previews = context.assets.list("photobooth/previews")?.toSet().orEmpty()
    return List(data.length()) { index ->
        val row = data.getJSONObject(index)
        val id = row.getString("id")
        require(id.matches(Regex("f_[a-f0-9]{24}")))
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
    }.filter { if (it.remote) "${it.id}.webp" in previews else "${it.id}.webp" in available }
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
    LaunchedEffect(Unit) {
        try {
            val rows = withContext(Dispatchers.IO) {
                builtinCatalog(context).map { it to it.available(context) }
            }
            rows.forEach { (frame, exists) -> ready[frame.id] = exists }
            templates = rows.map { it.first }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = true; templates = emptyList() }
    }
    Text("Photobooth", style = MaterialTheme.typography.titleMedium,
        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
    val shape = RoundedCornerShape(10.dp)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "normal") {
            Column(horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.width(80.dp).clickable { onSelect(null) }) {
                Box(Modifier.size(80.dp).clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(if (selected == null) 2.dp else 1.dp,
                        if (selected == null) com.locket.app.ui.theme.LocketYellow else MaterialTheme.colorScheme.outlineVariant, shape),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Block, contentDescription = "Không dùng khung", modifier = Modifier.size(30.dp))
                }
            }
        }
        items(templates.orEmpty(), key = { it.id }) { frame ->
            val isReady = ready[frame.id] == true
            val isDownloading = downloading[frame.id] == true
            BoothFrameItem(frame, isReady, isDownloading, selected?.id == frame.id,
                onSelect = { onSelect(frame) },
                onDownload = {
                    if (downloading[frame.id] != true && ready[frame.id] != true) {
                        downloading[frame.id] = true
                        scope.launch {
                            try {
                                downloadFrame(context, frame)
                                ready[frame.id] = true
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                com.locket.app.ui.components.reportFailure(e.message ?: "Không tải được khung")
                            } finally { downloading.remove(frame.id) }
                        }
                    }
                })
        }
    }
    if (templates == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if (error) Text("Không đọc được danh sách khung.", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error)
}

@Composable
private fun BoothFrameItem(
    frame: BoothTemplate, ready: Boolean, downloading: Boolean, selected: Boolean,
    onSelect: () -> Unit, onDownload: () -> Unit
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.size(80.dp).clip(shape)
        .background(MaterialTheme.colorScheme.surfaceVariant)
        .then(if (ready) Modifier.clickable(onClick = onSelect) else Modifier)
        .border(if (selected && ready) 2.dp else 1.dp,
            if (selected && ready) com.locket.app.ui.theme.LocketYellow else MaterialTheme.colorScheme.outlineVariant, shape),
        contentAlignment = Alignment.Center) {
        AsyncImage(model = remember(frame.id, frame.remote) {
            ImageRequest.Builder(context).data("file:///android_asset/" +
                if (frame.remote) frame.previewPath else frame.assetPath).size(192).build()
        }, contentDescription = frame.name, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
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

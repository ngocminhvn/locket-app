package com.locket.app.feature.caption

import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.components.LocketXInputField
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.core.model.CaptionOverlays

internal data class CaptionMusic(
    val spotifyUrl: String,
    val title: String,
    val artist: String,
    val artwork: String?,
    val previewUrl: String? = null,
    val appleMusicUrl: String? = null,
    val isrc: String? = null
) {
    val selectionKey get() = spotifyUrl.ifBlank { appleMusicUrl.orEmpty() }
    val label get() = "$title $artist".trim()
    fun overlay() = CaptionOverlays.make("music", label, blur = "ultra_thin",
        icon = artwork?.let { CaptionOverlays.icon("image", it).apply { addProperty("source", "url") } },
        payload = JsonObject().apply {
            addProperty("song_title", title)
            addProperty("artist", artist)
            if (spotifyUrl.isNotBlank()) addProperty("spotify_url", spotifyUrl)
            previewUrl?.let { addProperty("preview_url", it) }
            appleMusicUrl?.let { addProperty("apple_music_url", it) }
            isrc?.let { addProperty("isrc", it) }
        })
}

/** Conservative cross-catalog match: never strip version qualifiers such as live/remix. */
internal fun sameCaptionTrack(
    title: String, artist: String, isrc: String?,
    candidateTitle: String, candidateArtist: String, candidateIsrc: String?
): Boolean {
    fun normalize(value: String) = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
        .trim().replace(Regex("\\s+"), " ").lowercase(java.util.Locale.ROOT)
    val originalIsrc = isrc?.replace("-", "")?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    val otherIsrc = candidateIsrc?.replace("-", "")?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
    if (originalIsrc.isNotBlank() && otherIsrc.isNotBlank()) return originalIsrc == otherIsrc
    return title.isNotBlank() && artist.isNotBlank() && candidateArtist.isNotBlank() &&
        normalize(title) == normalize(candidateTitle) && normalize(artist) == normalize(candidateArtist)
}

internal object SpotifyCaptionSource {
    private val client = OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS).build()
    private val trackId = Regex("^[A-Za-z0-9]{22}$")

    fun canonicalTrack(raw: String): String? {
        val value = raw.trim()
        val id = if (value.startsWith("spotify:track:")) value.removePrefix("spotify:track:") else {
            val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return null
            if (uri.scheme != "https" || uri.host != "open.spotify.com" || uri.userInfo != null || uri.port != -1) return null
            val parts = uri.path.orEmpty().trim('/').split('/')
            if (parts.size < 2 || parts[parts.size - 2] != "track" ||
                (parts.size != 2 && !(parts.size == 3 && parts.first().startsWith("intl-")))) return null
            parts.last()
        }
        return id.takeIf { trackId.matches(it) }?.let { "https://open.spotify.com/track/$it" }
    }

    suspend fun resolve(raw: String): CaptionMusic = withContext(Dispatchers.IO) {
        val url = canonicalTrack(raw) ?: error("Hãy dán liên kết bài hát Spotify, không phải album hoặc playlist.")
        val endpoint = "https://open.spotify.com/oembed".toHttpUrl().newBuilder().addQueryParameter("url", url).build()
        client.newCall(Request.Builder().url(endpoint).build()).awaitCaptionResponse { response ->
            check(response.isSuccessful) { "Spotify không trả thông tin bài hát (HTTP ${response.code})" }
            val data = JSONObject(response.body?.string() ?: error("Thiếu dữ liệu Spotify"))
            val title = data.optString("title").trim()
            check(title.isNotBlank()) { "Không tìm thấy tên bài hát" }
            val artist = data.optString("author_name").trim()
            val artwork = data.optString("thumbnail_url").takeIf { rawUrl ->
                val uri = runCatching { java.net.URI(rawUrl) }.getOrNull()
                uri?.scheme == "https" && uri.host?.let { it == "i.scdn.co" || it.endsWith(".scdn.co") || it.endsWith(".spotifycdn.com") } == true
            }
            CaptionMusic(url, title, artist, artwork)
        }
    }

    /** Fill missing artwork/artist (and preview/Apple link) instead of giving up:
     *  Spotify oEmbed first, then iTunes Search matched on title + artist. */
    suspend fun enrich(music: CaptionMusic): CaptionMusic = withContext(Dispatchers.IO) {
        var result = music
        if ((result.artwork == null || result.artist.isBlank()) && result.spotifyUrl.isNotBlank()) {
            optionalCaptionLookup { resolve(result.spotifyUrl) }?.let { oembed ->
                result = result.copy(
                    artwork = result.artwork ?: oembed.artwork,
                    artist = result.artist.ifBlank { oembed.artist }
                )
            }
        }
        if (result.artwork == null || result.artist.isBlank() || result.previewUrl == null) {
            optionalCaptionLookup { itunesLookup(result.title, result.artist, result.isrc) }?.let { hit ->
                result = result.copy(
                    artwork = result.artwork ?: hit.artwork,
                    artist = result.artist.ifBlank { hit.artist },
                    previewUrl = result.previewUrl ?: hit.previewUrl,
                    appleMusicUrl = result.appleMusicUrl ?: hit.appleMusicUrl
                )
            }
        }
        // Deezer (free, no key) is the only source here that carries ISRC.
        if (result.artwork == null || result.artist.isBlank() ||
            result.previewUrl == null || result.isrc == null) {
            optionalCaptionLookup { deezerLookup(result.title, result.artist, result.isrc) }?.let { hit ->
                result = result.copy(
                    artwork = result.artwork ?: hit.artwork,
                    artist = result.artist.ifBlank { hit.artist },
                    previewUrl = result.previewUrl ?: hit.previewUrl,
                    isrc = result.isrc ?: hit.isrc
                )
            }
        }
        result
    }

    private suspend fun deezerLookup(title: String, artist: String, isrc: String?): CaptionMusic? {
        val term = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
        if (term.isBlank()) return null
        val endpoint = "https://api.deezer.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", term)
            .addQueryParameter("limit", "5")
            .build()
        return client.newCall(Request.Builder().url(endpoint).build()).awaitCaptionResponse { response ->
            if (!response.isSuccessful) return@awaitCaptionResponse null
            val results = JSONObject(response.body?.string() ?: return@awaitCaptionResponse null)
                .optJSONArray("data") ?: return@awaitCaptionResponse null
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                if (!sameCaptionTrack(title, artist, isrc, item.optString("title"),
                        item.optJSONObject("artist")?.optString("name").orEmpty(), item.optString("isrc"))) continue
                return@awaitCaptionResponse CaptionMusic(
                    spotifyUrl = "",
                    title = item.optString("title").trim(),
                    artist = item.optJSONObject("artist")?.optString("name")?.trim().orEmpty(),
                    artwork = item.optJSONObject("album")?.optString("cover_xl")
                        ?.takeIf { it.startsWith("https://") },
                    previewUrl = item.optString("preview").takeIf { it.startsWith("https://") },
                    isrc = item.optString("isrc").trim().takeIf { it.isNotBlank() }
                )
            }
            return@awaitCaptionResponse null
        }
    }

    private suspend fun itunesLookup(title: String, artist: String, isrc: String?): CaptionMusic? {
        val term = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
        if (term.isBlank()) return null
        val endpoint = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", term)
            .addQueryParameter("entity", "song")
            .addQueryParameter("limit", "5")
            .build()
        return client.newCall(Request.Builder().url(endpoint).build()).awaitCaptionResponse { response ->
            if (!response.isSuccessful) return@awaitCaptionResponse null
            val results = JSONObject(response.body?.string() ?: return@awaitCaptionResponse null)
                .optJSONArray("results") ?: return@awaitCaptionResponse null
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                if (!sameCaptionTrack(title, artist, isrc, item.optString("trackName"),
                        item.optString("artistName"), null)) continue
                val artwork = item.optString("artworkUrl100")
                    .replace("100x100bb", "600x600bb")
                    .takeIf { it.startsWith("https://") }
                return@awaitCaptionResponse CaptionMusic(
                    spotifyUrl = "",
                    title = item.optString("trackName").trim(),
                    artist = item.optString("artistName").trim(),
                    artwork = artwork,
                    previewUrl = item.optString("previewUrl").takeIf { it.startsWith("https://") },
                    appleMusicUrl = item.optString("trackViewUrl").takeIf { it.startsWith("https://") }
                )
            }
            return@awaitCaptionResponse null
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun SpotifyLinkDialog(initial: CaptionMusic?, onDismiss: () -> Unit, onSelect: (CaptionMusic?) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var link by remember { mutableStateOf(initial?.spotifyUrl.orEmpty()) }
    var track by remember { mutableStateOf(initial) }
    var artist by remember { mutableStateOf(initial?.artist.orEmpty()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun setLink(value: String) {
        link = value.take(2048)
        if (SpotifyCaptionSource.canonicalTrack(link) != track?.spotifyUrl) {
            track = null
            artist = ""
        }
        error = null
    }

    LocketXDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chọn bài hát") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Sao chép liên kết bài hát từ Spotify rồi dán vào đây.")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search"))) }
                            .onFailure { error = "Không mở được Spotify" }
                    }) { Text("Mở Spotify") }
                    TextButton(enabled = !loading, onClick = { setLink(clipboard.getText()?.text.orEmpty()) }) { Text("Dán liên kết") }
                }
                LocketXInputField(value = link, onValueChange = ::setLink, label = { Text("Liên kết Spotify") },
                    enabled = !loading, singleLine = true, modifier = Modifier.fillMaxWidth())
                FilledTonalButton(enabled = !loading && link.isNotBlank(), onClick = {
                    val requested = link
                    loading = true
                    error = null
                    scope.launch {
                        try {
                            val result = SpotifyCaptionSource.resolve(requested)
                            track = result
                            artist = result.artist
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = e.message ?: "Không lấy được bài hát" }
                        finally { loading = false }
                    }
                }) {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Lấy thông tin bài hát")
                }
                track?.let { current ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        current.artwork?.let { MediaAsyncImage(it, null, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)),
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit) }
                        Text(current.title, fontWeight = FontWeight.Bold)
                    }
                    LocketXInputField(value = artist, onValueChange = { artist = it.take(160) }, label = { Text("Nghệ sĩ") },
                        supportingText = { Text("Kiểm tra hoặc nhập tên nghệ sĩ theo Spotify.") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                }
                error?.let { com.locket.app.designsystem.components.FailureDetails(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        extraButton = if (initial != null) {
            { DialogAction(secondary = true, onClick = { onSelect(null) }) { Text("Bỏ bài hát") } }
        } else null,
        confirmButton = {
            DialogAction(enabled = !loading && track != null && artist.isNotBlank() &&
                track?.spotifyUrl == SpotifyCaptionSource.canonicalTrack(link),
                onClick = { track?.let { onSelect(it.copy(artist = artist.trim())) } }) { Text("Chọn") }
        },
        dismissButton = { DialogAction(secondary = true, onClick = onDismiss) { Text("Hủy") } }
    )
}

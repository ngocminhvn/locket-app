package com.locket.app.integration.update

import android.content.Context
import android.content.ClipData
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import com.locket.app.core.nativebridge.RustLocketXCore
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXModalBg
import com.locket.app.designsystem.theme.LocketXYellow
import kotlinx.coroutines.ensureActive

internal val updateClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

internal data class UpdateRelease(val version: String, val build: Long, val url: String, val size: Long, val sha256: String?,
    val packageUrl: String = url, val packageSize: Long = size, val packageSha256: String? = sha256, val compressed: Boolean = false)

internal suspend fun downloadUpdate(context: Context, release: UpdateRelease, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    val packed = File(dir, "LocketX-${release.version}.part")
    val partial = File(dir, "LocketX-${release.version}.partial.apk")
    val apk = File(dir, "LocketX-${release.version}.apk")
    fun hex(digest: MessageDigest) = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        val request = Request.Builder().url(release.packageUrl + "?v=" + release.build)
            .header("Cache-Control", "no-cache").build()
        updateClient.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "Tải bản cập nhật thất bại (HTTP ${response.code})" }
            val body = response.body ?: error("Không nhận được gói cập nhật")
            body.byteStream().use { input ->
                packed.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    var received = 0L
                    var lastProgress = 0L
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        received += n
                        check(received <= release.packageSize) { "Gói cập nhật vượt kích thước" }
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastProgress >= 120L || received == release.packageSize) {
                            lastProgress = now
                            withContext(Dispatchers.Main) { progress((received.toFloat() / release.packageSize).coerceIn(0f, 1f)) }
                        }
                    }
                    check(received == release.packageSize) { "Gói cập nhật tải chưa đủ" }
                }
            }
        }
        check(release.packageSha256.equals(hex(digest), ignoreCase = true)) { "SHA-256 gói tải không khớp" }
        val apkDigest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        packed.inputStream().buffered().use { source ->
            val input = if (release.compressed) org.tukaani.xz.XZInputStream(source, 64 * 1024) else source
            input.use { stream ->
                partial.outputStream().buffered().use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val n = stream.read(buffer)
                        if (n < 0) break
                        size += n
                        check(size <= release.size) { "APK vượt kích thước đã khai báo" }
                        output.write(buffer, 0, n)
                        apkDigest.update(buffer, 0, n)
                    }
                }
            }
        }
        check(size == release.size && release.sha256.equals(hex(apkDigest), ignoreCase = true)) { "APK không khớp SHA-256 hoặc kích thước" }
        verifyUpdate(context, partial, release.build, release.version)
        apk.delete()
        check(partial.renameTo(apk)) { "Không lưu được APK" }
        apk
    } finally { packed.delete(); partial.delete() }
}

@Suppress("DEPRECATION")
internal fun installedBuild(context: Context): Long {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
}

internal const val REPO = "https://github.com/ngocminhvn/locket-app"

internal const val LOCKET_DOWNLOAD_URL = "https://ngocminhvn.github.io/locket-app/"

internal const val PAGES = "https://ngocminhvn.github.io/locket-app"

internal suspend fun latestRelease(channel: String): UpdateRelease? = withContext(Dispatchers.IO) {
    require(channel == "release" || channel == "dev")
    val prefix = "$PAGES/"
    val request = Request.Builder().url(prefix + "update.json?t=" + System.currentTimeMillis())
        .header("Cache-Control", "no-cache").build()
    updateClient.newCall(request).execute().use { response ->
        if (response.code == 404) return@withContext null
        check(response.isSuccessful) { "GitHub Pages HTTP ${response.code}" }
        val bytes = response.body?.bytes() ?: error("Thiếu update.json")
        val index = JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonObject
        check(index.get("schemaVersion").asInt == 1) { "Định dạng update.json không được hỗ trợ" }
        val entry = index.get(channel) ?: error("Thiếu trạng thái kênh cập nhật")
        if (entry.isJsonNull) return@withContext null
        val manifest = entry.asJsonObject
        val build = manifest.get("versionCode").asLong
        val version = manifest.get("versionName").asString
        val suffix = if (channel == "release") "R" else "dev"
        check(build > 0 && version == "1.0.$build$suffix" && manifest.get("status").asString == channel) { "Sai kênh hoặc phiên bản cập nhật" }
        val apkFile = manifest.get("apkFile").asString
        val xzFile = manifest.get("xzFile").asString
        check(apkFile == "LocketX-$version.apk" && xzFile == "$apkFile.xz") { "Tên tệp cập nhật không hợp lệ" }
        val url = prefix + apkFile
        val packageUrl = prefix + xzFile
        val size = manifest.get("sizeBytes").asLong
        val packageSize = manifest.get("packageSizeBytes").asLong
        check(size in 1L..200_000_000L && packageSize in 1L..200_000_000L && manifest.get("compression").asString == "xz") { "Kích thước hoặc định dạng không hợp lệ" }
        val hash = manifest.get("sha256").asString
        val packageHash = manifest.get("packageSha256").asString
        check(hash.matches(Regex("[0-9a-fA-F]{64}")) && packageHash.matches(Regex("[0-9a-fA-F]{64}"))) { "SHA-256 không hợp lệ" }
        if (RustLocketXCore.isAvailable) {
            // Existing Rust verifier validates a single entry with an absolute URL.
            val normalized = manifest.deepCopy().apply { addProperty("apkUrl", url) }
            val verified = RustLocketXCore.verifyUpdateManifest(normalized.toString().toByteArray(Charsets.UTF_8), build, version, url, size, null)
            check(verified.equals(hash, ignoreCase = true)) { "SHA-256 manifest không khớp" }
        }
        UpdateRelease(version, build, url, size, hash, packageUrl, packageSize, packageHash, true)
    }
}

@Suppress("DEPRECATION")
internal fun verifyUpdate(context: Context, apk: File, build: Long, version: String) {
    val pm = context.packageManager
    val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val archive = pm.getPackageArchiveInfo(apk.absolutePath, flag) ?: error("APK không hợp lệ")
    check(archive.packageName == context.packageName) { "Sai tên gói ứng dụng" }
    val code = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
    check(code == build && code > installedBuild(context) && archive.versionName == version) { "Sai phiên bản APK" }
    val newCerts = if (Build.VERSION.SDK_INT >= 28) archive.signingInfo?.apkContentsSigners else archive.signatures
    // Pin the actual CI release signer, rather than runtime package metadata.
    // Dev and Release share this signer. Fail closed if archive metadata is missing.
    val expectedSigner = "c25ce38e6273954f28a705843e6630cb67b70e39ba48e406a1ba9eca299c55e6"
    val signerDigests = newCerts.orEmpty().map { signature ->
        MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
    check(signerDigests.size == 1 && signerDigests.single() == expectedSigner) {
        "Chứng chỉ ký APK không khớp khóa phát hành của LocketX App."
    }
    // Android PackageInstaller independently verifies the APK and update identity.
}

internal fun installUpdate(context: Context, file: File) {
    if (!context.packageManager.canRequestPackageInstalls()) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
    val clip = ClipData.newUri(context.contentResolver, "LocketX update", uri)
    var lastError: Exception? = null
    for (action in listOf(Intent.ACTION_VIEW, Intent.ACTION_INSTALL_PACKAGE)) {
        try {
            context.startActivity(Intent(action).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                setClipData(clip)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            return
        } catch (e: ActivityNotFoundException) { lastError = e }
        catch (e: SecurityException) { lastError = e }
    }
    throw IllegalStateException("Không mở được trình cài đặt APK", lastError)
}

internal class UpdateActions(
    val canCheck: () -> Boolean,
    val check: (String) -> Unit
)

internal val LocalUpdateActions = compositionLocalOf<UpdateActions?> { null }

// One activity-root owner for both automatic and manual checks, downloads and dialogs.
@Composable
internal fun LocketXUpdateHost(loggedIn: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var release by remember { mutableStateOf<UpdateRelease?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var downloaded by remember { mutableStateOf<File?>(null) }
    var automaticChecked by remember { mutableStateOf(false) }
    val currentlyLoggedIn by rememberUpdatedState(loggedIn)

    fun checkChannel(channel: String, manual: Boolean) {
        if (busy || progress != null || release != null) return
        busy = true
        scope.launch {
            try {
                val latest = latestRelease(channel)
                if (latest != null && latest.build > installedBuild(context)) {
                    if (manual || currentlyLoggedIn) {
                        downloaded = null
                        release = latest
                    }
                } else if (manual) {
                    message = "Không có bản cập nhật mới."
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                if (manual) com.locket.app.designsystem.components.reportFailure("${e.javaClass.simpleName}: ${e.localizedMessage ?: "Không kiểm tra được cập nhật"}", "Kiểm tra cập nhật thất bại")
            } finally { busy = false }
        }
    }

    val actions = remember(context, scope) {
        UpdateActions(
            canCheck = { !busy && progress == null && release == null },
            check = { channel -> checkChannel(channel, manual = true) }
        )
    }
    // Like TKB SV: one silent check when entering the authenticated main UI.
    // No timer, wakeup, background service, automatic download or Dev fallback.
    LaunchedEffect(loggedIn) {
        if (loggedIn && !automaticChecked) {
            automaticChecked = true
            checkChannel("release", manual = false)
        }
    }
    CompositionLocalProvider(LocalUpdateActions provides actions) {
        content()
    }
    release?.let { update ->
        AlertDialog(onDismissRequest = { if (progress == null) { release = null; downloaded = null } },
            containerColor = LocketXModalBg,
            title = { Text(if (update.version.endsWith("dev")) "Có bản Dev mới" else "Có bản Release mới") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Phiên bản ${update.version}")
                    progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        Text("Đang tải ${(p * 100).toInt()}%") }
                    if (downloaded != null) Text("APK đã tải và kiểm tra. Nếu cần, cho phép cài ứng dụng từ nguồn này rồi nhấn Cài đặt lại.")
                }
            },
            confirmButton = {
                TextButton(enabled = progress == null, onClick = {
                    val file = downloaded
                    if (file != null) {
                        try { installUpdate(context, file) } catch (e: Exception) {
                            com.locket.app.designsystem.components.reportFailure("${e.javaClass.simpleName}: ${e.localizedMessage.orEmpty()}", "Cài đặt thất bại")
                        }
                    } else {
                        progress = 0f
                        scope.launch {
                            try {
                                val apk = downloadUpdate(context, update) { progress = it }
                                downloaded = apk
                                installUpdate(context, apk)
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (e: Exception) {
                                release = null
                                com.locket.app.designsystem.components.reportFailure("${e.javaClass.simpleName}: ${e.localizedMessage ?: "Không tải được bản cập nhật"}", "Cập nhật thất bại")
                            }
                            finally { progress = null }
                        }
                    }
                }) { Text(if (downloaded != null) "Cài đặt" else "Tải và cài đặt", color = LocketXYellow) }
            },
            dismissButton = { TextButton(enabled = progress == null, onClick = { release = null; downloaded = null }) { Text("Đóng") } }
        )
    }
    message?.let { value ->
        AlertDialog(onDismissRequest = { message = null }, title = { Text("Cập nhật") },
            text = { Text(value) }, confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } })
    }
}

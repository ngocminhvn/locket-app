package com.locket.app.ui.screens

import com.locket.app.ui.theme.*

import android.content.Context
import android.content.ClipData
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.DynamicRange
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Recorder
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.TextFields
import com.locket.app.widget.LocketWidgetUpdater
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.locket.app.ui.LocketViewModel
import com.locket.app.rust.RustLocketCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private const val REPO = "https://github.com/ngocminhvn/locket-app"
internal const val LOCKET_DOWNLOAD_URL = "https://ngocminhvn.github.io/locket-app/"
private val updateClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
private const val PAGES = "https://ngocminhvn.github.io/locket-app"
private data class UpdateRelease(val version: String, val build: Long, val url: String, val size: Long, val sha256: String?,
    val packageUrl: String = url, val packageSize: Long = size, val packageSha256: String? = sha256, val compressed: Boolean = false)


@Suppress("DEPRECATION")
private fun installedBuild(context: Context): Long {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
}

private suspend fun latestRelease(channel: String): UpdateRelease? = withContext(Dispatchers.IO) {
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
        check(apkFile == "Locket-$version.apk" && xzFile == "$apkFile.xz") { "Tên tệp cập nhật không hợp lệ" }
        val url = prefix + apkFile
        val packageUrl = prefix + xzFile
        val size = manifest.get("sizeBytes").asLong
        val packageSize = manifest.get("packageSizeBytes").asLong
        check(size in 1L..200_000_000L && packageSize in 1L..200_000_000L && manifest.get("compression").asString == "xz") { "Kích thước hoặc định dạng không hợp lệ" }
        val hash = manifest.get("sha256").asString
        val packageHash = manifest.get("packageSha256").asString
        check(hash.matches(Regex("[0-9a-fA-F]{64}")) && packageHash.matches(Regex("[0-9a-fA-F]{64}"))) { "SHA-256 không hợp lệ" }
        if (RustLocketCore.isAvailable) {
            // Existing Rust verifier validates a single entry with an absolute URL.
            val normalized = manifest.deepCopy().apply { addProperty("apkUrl", url) }
            val verified = RustLocketCore.verifyUpdateManifest(normalized.toString().toByteArray(Charsets.UTF_8), build, version, url, size, null)
            check(verified.equals(hash, ignoreCase = true)) { "SHA-256 manifest không khớp" }
        }
        UpdateRelease(version, build, url, size, hash, packageUrl, packageSize, packageHash, true)
    }
}

@Suppress("DEPRECATION")
private fun verifyUpdate(context: Context, apk: File, build: Long, version: String) {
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
        "Chứng chỉ ký APK không khớp khóa phát hành của Locket App."
    }
    // Android PackageInstaller independently verifies the APK and update identity.
}

private suspend fun downloadUpdate(context: Context, release: UpdateRelease, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    val packed = File(dir, "Locket-${release.version}.part")
    val partial = File(dir, "Locket-${release.version}.partial.apk")
    val apk = File(dir, "Locket-${release.version}.apk")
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

private fun installUpdate(context: Context, file: File) {
    if (!context.packageManager.canRequestPackageInstalls()) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
    val clip = ClipData.newUri(context.contentResolver, "Locket update", uri)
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

private class UpdateActions(
    val canCheck: () -> Boolean,
    val check: (String) -> Unit
)
private val LocalUpdateActions = compositionLocalOf<UpdateActions?> { null }

// One activity-root owner for both automatic and manual checks, downloads and dialogs.
@Composable
internal fun LocketUpdateHost(loggedIn: Boolean, content: @Composable () -> Unit) {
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
                if (manual) com.locket.app.ui.components.reportFailure("${e.javaClass.simpleName}: ${e.localizedMessage ?: "Không kiểm tra được cập nhật"}", "Kiểm tra cập nhật thất bại")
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
            containerColor = LocketModalBg,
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
                            com.locket.app.ui.components.reportFailure("${e.javaClass.simpleName}: ${e.localizedMessage.orEmpty()}", "Cài đặt thất bại")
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
                                com.locket.app.ui.components.reportFailure("${e.javaClass.simpleName}: ${e.localizedMessage ?: "Không tải được bản cập nhật"}", "Cập nhật thất bại")
                            }
                            finally { progress = null }
                        }
                    }
                }) { Text(if (downloaded != null) "Cài đặt" else "Tải và cài đặt", color = LocketYellow) }
            },
            dismissButton = { TextButton(enabled = progress == null, onClick = { release = null; downloaded = null }) { Text("Đóng") } }
        )
    }
    message?.let { value ->
        AlertDialog(onDismissRequest = { message = null }, title = { Text("Cập nhật") },
            text = { Text(value) }, confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } })
    }
}

@Composable
fun ModCenterSettings(viewModel: LocketViewModel) {
    val context = LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    val updateActions = LocalUpdateActions.current
    var showCameraSettings by remember { mutableStateOf(false) }
    ProfileSettingsRow(
        icon = { Icon(Icons.Default.Info, null, tint = Color.White) },
        title = "Phiên bản ứng dụng",
        subtitle = version,
        enabled = updateActions?.canCheck?.invoke() == true,
        onLongClick = { updateActions?.check?.invoke("dev") },
        onClick = { updateActions?.check?.invoke("release") }
    )
    ProfileSettingsRow(
        icon = { Icon(Icons.Default.CameraAlt, null, tint = Color(0xFFCCCCCC)) },
        title = "Cài đặt Camera",
        trailing = { Icon(Icons.Default.ChevronRight, null, tint = LocketTextDim) },
        onClick = { showCameraSettings = true }
    )
    if (showCameraSettings) CameraSettingsDialog { showCameraSettings = false }

    var showFontPicker by remember { mutableStateOf(false) }
    val fontStyle = LocalLocketFontStyle.current
    ProfileSettingsRow(
        icon = { Icon(Icons.Default.TextFields, null, tint = Color(0xFFCCCCCC)) },
        title = "Kiểu chữ",
        subtitle = fontStyle.description,
        trailing = { Icon(Icons.Default.ChevronRight, null, tint = LocketTextDim) },
        onClick = { showFontPicker = true }
    )
    if (showFontPicker) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showFontPicker = false }) {
            Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp), color = LocketModalBg) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Kiểu chữ", fontWeight = FontWeight.Bold, fontSize = 22.sp)
                    FontStyle.entries.forEach { style ->
                        val selected = style == fontStyle
                        Card(
                            onClick = {
                                FontStylePrefs.set(context, style)
                                LocketWidgetUpdater.updateAll(context.applicationContext)
                                showFontPicker = false
                            },
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = if (selected) LocketYellow.copy(alpha = 0.13f) else Color(0xFF29292B)),
                            border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) LocketYellow else Color.Transparent)
                        ) {
                            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(style.label + " · " + style.description, style = profileTextStyle(16.sp, 21.sp, FontWeight.Bold).copy(fontFamily = fontFamilyFor(style)),
                                        autoSize = compactLabelSize(16.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    Text("Chào bạn! Khoảnh khắc hôm nay", style = profileTextStyle(14.sp, 18.sp, FontWeight.Medium).copy(fontFamily = fontFamilyFor(style)), color = LocketTextDim)
                                }
                                RadioButton(selected = selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = LocketYellow))
                            }
                        }
                    }
                    TextButton(onClick = { showFontPicker = false }, modifier = Modifier.align(Alignment.End)) { Text("Đóng") }
                }
            }
        }
    }

    StreakRecoverySetting(viewModel)

    var showPrivacy by remember { mutableStateOf(false) }
    ProfileSettingsRow(
        icon = { Icon(Icons.Default.VisibilityOff, null, tint = Color(0xFFCCCCCC)) },
        title = "Riêng tư",
        trailing = { Icon(Icons.Default.ChevronRight, null, tint = LocketTextDim) },
        onClick = { showPrivacy = true }
    )
    if (showPrivacy) ModPrivacyDialog(viewModel) { showPrivacy = false }
}

@Composable
internal fun LocketAppInfoDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    fun open(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { com.locket.app.ui.components.reportFailure("Không mở được liên kết") }
    }
    fun share() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, LOCKET_DOWNLOAD_URL)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Chia sẻ ứng dụng")) }
            .onFailure { com.locket.app.ui.components.reportFailure("Không mở được chia sẻ") }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose) {
        Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
            color = LocketModalBg,
            contentColor = Color.White
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Locket App", modifier = Modifier.weight(1f), style = profileTextStyle(22.sp, 28.sp, FontWeight.Bold),
                        autoSize = compactLabelSize(22.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Close, "Đóng", tint = LocketTextDim)
                    }
                }
                Text("Ứng dụng Android mã nguồn mở để chia sẻ khoảnh khắc với bạn bè qua widget, ảnh, video và tin nhắn. Đây không phải ứng dụng Locket chính thức.", style = profileTextStyle(16.sp, 23.sp, FontWeight.Medium))
                val actions = listOf(
                    Triple(Icons.Default.Download, "Tải xuống", { open(LOCKET_DOWNLOAD_URL) }),
                    Triple(Icons.Default.Code, "GitHub", { open(REPO) }),
                    Triple(Icons.Default.Share, "Chia sẻ", { share() })
                )
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    val compactStyle = profileTextStyle(12.sp, 16.sp, FontWeight.SemiBold)
                        .copy(fontSize = 10.sp)
                    val widestLabel = actions.maxOf { (_, label, _) ->
                        with(density) {
                            measurer.measure(label, style = compactStyle, maxLines = 1, softWrap = false).size.width.toDp()
                        }
                    }
                    // Fit three equal pills without clipping Vietnamese labels.
                    // Narrow windows or enlarged system fonts use full-width pills.
                    val gap = 6.dp
                    val requiredWidth = (widestLabel + 34.dp) * 3 + gap * 2
                    if (maxWidth >= requiredWidth) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            actions.forEach { (icon, label, action) ->
                                AppInfoAction(icon, label, action, Modifier.weight(1f))
                            }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                            actions.forEach { (icon, label, action) ->
                                AppInfoAction(icon, label, action, Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppInfoAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    action: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = action,
        modifier = modifier.heightIn(min = 48.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(50),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, LocketYellow.copy(alpha = 0.55f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = androidx.compose.ui.graphics.lerp(LocketModalBg, LocketYellow, 0.05f),
            contentColor = LocketYellow
        )
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            label,
            modifier = Modifier.weight(1f, fill = false),
            style = profileTextStyle(12.sp, 16.sp, FontWeight.SemiBold),
            autoSize = compactLabelSize(12.sp),
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ModPrivacyDialog(viewModel: LocketViewModel, onClose: () -> Unit) {
    val user by viewModel.currentUser.collectAsState()
    val showViewCount by viewModel.showViewCount.collectAsState()
    var momentReceipt by remember(user.uid) { mutableStateOf(viewModel.sendsMomentViewReceipts(user.uid)) }
    var chatReceipt by remember(user.uid) { mutableStateOf(viewModel.sendsReadReceipts(user.uid)) }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = LocketModalBg,
        title = { Text("Riêng tư", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CameraOption("Hiện lượt xem Moment", "Hiển thị người đã xem Moment của bạn", showViewCount, true) {
                    viewModel.setShowViewCount(it)
                }
                CameraOption("Hiện trạng thái xem Moment", "Báo cho bạn bè khi bạn xem Moment của họ", momentReceipt, user.uid.isNotBlank()) {
                    viewModel.setSendsMomentViewReceipts(user.uid, it)
                    momentReceipt = it
                }
                CameraOption("Hiện trạng thái xem tin nhắn", "Gửi trạng thái đã đọc khi mở cuộc trò chuyện", chatReceipt, user.uid.isNotBlank()) {
                    viewModel.setSendsReadReceipts(user.uid, it)
                    chatReceipt = it
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Xong", color = LocketYellow) } }
    )
}

// Local camera preferences: independent of the authenticated account, with real
// device capability checks. Defaults preserve the existing capture behaviour.
internal data class CameraPreferences(
    val mirror: Boolean = true,
    val selfieFlash: Boolean = false,
    val lowLight: Boolean = false,
    val stabilization: Boolean = false,
    val videoHdr: Boolean = false,
    val extension: Int = ExtensionMode.NONE,
    val highQualityPhoto: Boolean = false,
    val showPhotoInfo: Boolean = false,
    val engine: CameraEnginePreference = CameraEnginePreference.AUTO
)
private fun cameraPrefs(context: Context) = context.applicationContext.getSharedPreferences("camera_settings", Context.MODE_PRIVATE)
private fun readCameraPreferences(context: Context): CameraPreferences {
    val p = cameraPrefs(context)
    return CameraPreferences(
        mirror = p.getBoolean("mirror", true),
        selfieFlash = p.getBoolean("selfie_flash", false),
        lowLight = p.getBoolean("low_light", false),
        stabilization = p.getBoolean("stabilization", false),
        videoHdr = p.getBoolean("video_hdr", false),
        extension = p.getInt("extension", ExtensionMode.NONE),
        highQualityPhoto = p.getBoolean("high_quality_photo", false),
        showPhotoInfo = p.getBoolean("show_photo_info", false),
        engine = CameraEnginePreference.fromStoredValue(
            runCatching { p.getString("camera_engine", null) }.getOrNull()
        )
    )
}
private fun saveCameraPreferences(context: Context, value: CameraPreferences) {
    cameraPrefs(context).edit().putBoolean("mirror", value.mirror)
        .putBoolean("selfie_flash", value.selfieFlash).remove("quality")
        .putBoolean("low_light", value.lowLight).putBoolean("stabilization", value.stabilization)
        .putBoolean("video_hdr", value.videoHdr).putInt("extension", value.extension)
        .putBoolean("high_quality_photo", value.highQualityPhoto)
        .putBoolean("show_photo_info", value.showPhotoInfo)
        .putString("camera_engine", value.engine.storedValue).apply()
}
@Composable
internal fun rememberCameraPreferences(): State<CameraPreferences> {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { cameraPrefs(context) }
    val state = remember(prefs) { mutableStateOf(readCameraPreferences(context)) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            state.value = readCameraPreferences(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        state.value = readCameraPreferences(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return state
}
private val cameraExtensionOptions = listOf(
    ExtensionMode.HDR to "HDR",
    ExtensionMode.NIGHT to "Chụp ban đêm",
    ExtensionMode.BOKEH to "Xóa phông",
    ExtensionMode.FACE_RETOUCH to "Làm đẹp khuôn mặt",
    ExtensionMode.AUTO to "Chế độ tự động"
)
private data class CameraFeatureSupport(
    val front: Boolean, val lowLight: Boolean, val stabilization: Boolean,
    val videoHdr: Boolean, val extensions: Set<Int>, val extensionQueryOk: Boolean
)
@Composable
private fun CameraSettingsDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val settings by rememberCameraPreferences()
    var experimentalVideo by remember { mutableStateOf(com.locket.app.ui.VideoUploadSettings.enabled(context)) }
    var support by remember { mutableStateOf<CameraFeatureSupport?>(null) }
    var nativeSupport by remember { mutableStateOf<NativeCameraSettingsSupport?>(null) }
    var nativeFailed by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            nativeSupport = withContext(Dispatchers.IO) { queryNativeCameraSettingsSupport(context) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { nativeFailed = true }
        try {
            val provider = withContext(Dispatchers.IO) { ProcessCameraProvider.getInstance(context).get() }
            val selectors = listOf(CameraSelector.DEFAULT_FRONT_CAMERA, CameraSelector.DEFAULT_BACK_CAMERA)
                .filter { provider.hasCamera(it) }
            val infos = selectors.map { provider.getCameraInfo(it) }
            val manager = try {
                withContext(Dispatchers.IO) { ExtensionsManager.getInstanceAsync(context, provider).get() }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
            support = CameraFeatureSupport(
                front = CameraSelector.DEFAULT_FRONT_CAMERA in selectors,
                lowLight = infos.any { it.isLowLightBoostSupported },
                stabilization = infos.any { Preview.getPreviewCapabilities(it).isStabilizationSupported },
                videoHdr = infos.any { DynamicRange.HLG_10_BIT in Recorder.getVideoCapabilities(it).supportedDynamicRanges },
                extensions = cameraExtensionOptions.map { it.first }.filter { mode ->
                    manager != null && selectors.any { selector -> manager.isExtensionAvailable(selector, mode) }
                }.toSet(),
                extensionQueryOk = manager != null
            )
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    fun save(value: CameraPreferences) = saveCameraPreferences(context, value)
    val caps = support
    val native = settings.engine == CameraEnginePreference.CAMERA2
    val frontSupported = if (native) nativeSupport?.front else caps?.front
    val lowLightSupported = if (native) nativeSupport?.lowLight else caps?.lowLight
    val stabilizationSupported = if (native) nativeSupport?.stabilization else caps?.stabilization
    // The stored OEM extension remains available on CameraX. Native Camera2
    // uses the ordinary photo mode until it has an extension-session backend.
    val effectiveExtension = if (native) ExtensionMode.NONE else settings.extension
    val unavailable = if (if (native) nativeFailed else failed) "Không kiểm tra được thiết bị" else "Đang kiểm tra thiết bị..."
    fun hint(supported: Boolean?, text: String): String = when (supported) {
        true -> text
        false -> "Thiết bị không hỗ trợ"
        null -> unavailable
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Cài đặt Camera", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CameraEngineOptions(settings.engine) {
                    save(settings.copy(engine = it))
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Color.White.copy(alpha = 0.15f))
                CameraOption("Hiển thị thông tin ảnh", "Xem thông tin ảnh sau xử lý ở màn hình gửi", settings.showPhotoInfo, true) {
                    save(settings.copy(showPhotoInfo = it))
                }
                CameraOption("Lật ảnh selfie", if (native) "Lưu ảnh giống khung xem trước; video Camera2 chưa hỗ trợ lật"
                    else "Lưu ảnh giống khung xem trước", settings.mirror, true) {
                    save(settings.copy(mirror = it))
                }
                CameraOption("Flash màn hình", hint(frontSupported, "Chiếu sáng khi chụp camera trước"), settings.selfieFlash,
                    frontSupported == true || settings.selfieFlash) { save(settings.copy(selfieFlash = it)) }
                CameraOption("Tăng sáng khi thiếu sáng",
                    hint(lowLightSupported, "Low Light Boost trên camera hỗ trợ (tối đa 30 FPS)"), settings.lowLight,
                    lowLightSupported == true || settings.lowLight) { save(settings.copy(lowLight = it)) }
                CameraOption("Chống rung xem trước", hint(stabilizationSupported, "Ổn định khung hình khi thiết bị hỗ trợ"), settings.stabilization,
                    stabilizationSupported == true || settings.stabilization) { save(settings.copy(stabilization = it)) }
                CameraOption("Video HDR",
                    if (settings.engine == CameraEnginePreference.CAMERA2) "Camera2 quay SDR; HDR chỉ có ở CameraX"
                    else hint(caps?.videoHdr, "HLG 10-bit khi quay video"), settings.videoHdr,
                    settings.engine != CameraEnginePreference.CAMERA2 &&
                        (caps?.videoHdr == true || settings.videoHdr)) { save(settings.copy(videoHdr = it)) }
                CameraOption("Tối ưu tải video (thử nghiệm)", "Nén thích ứng và tiếp tục tải khi mất mạng", experimentalVideo, true) {
                    com.locket.app.ui.VideoUploadSettings.set(context, it)
                    experimentalVideo = it
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Color.White.copy(alpha = 0.15f))
                Text("Chế độ xử lý ảnh", color = LocketYellow, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text("Chọn một chế độ. Áp dụng khi chụp ảnh; video dùng camera thường.", color = LocketTextDim, fontSize = 12.sp)
                CameraOption("Chụp nhanh", "Lấy khung xem trước, độ trễ thấp",
                    effectiveExtension == ExtensionMode.NONE && !settings.highQualityPhoto, true) { enabled ->
                    if (enabled) save(settings.copy(extension = ExtensionMode.NONE, highQualityPhoto = false))
                }
                CameraOption("Chất lượng cao", "Chụp ảnh tĩnh độ phân giải cao, không dùng Extension",
                    effectiveExtension == ExtensionMode.NONE && settings.highQualityPhoto, true) { enabled ->
                    save(settings.copy(extension = ExtensionMode.NONE, highQualityPhoto = enabled))
                }
                cameraExtensionOptions.forEach { (mode, title) ->
                    val supported = caps?.let { if (it.extensionQueryOk) mode in it.extensions else null }
                    val selected = effectiveExtension == mode
                    CameraOption(title,
                        if (settings.engine == CameraEnginePreference.CAMERA2) "Không áp dụng với engine Camera2"
                        else hint(supported, "Xử lý ảnh bằng camera của hãng"), selected,
                        settings.engine != CameraEnginePreference.CAMERA2 &&
                            (supported == true || selected)) { enabled ->
                        save(settings.copy(extension = if (enabled) mode else ExtensionMode.NONE, highQualityPhoto = false))
                    }
                }
                if (native && settings.extension != ExtensionMode.NONE) {
                    Text("Chế độ xử lý ảnh của hãng được giữ cho CameraX; Camera2 đang dùng chế độ thường.", color = LocketTextDim, fontSize = 12.sp)
                }
                Text("Tùy chọn chỉ áp dụng trên camera trước/sau và cấu hình được hỗ trợ. Nếu không tương thích, ứng dụng dùng camera thường.",
                    color = LocketTextDim, fontSize = 12.sp)
            }
        },
        containerColor = LocketModalBg,
        titleContentColor = Color.White,
        textContentColor = Color.White,
        confirmButton = { TextButton(onClick = onClose) { Text("Xong", color = LocketYellow) } }
    )
}
// Call from CameraSettingsDialog only when both production backends are wired.
@Composable
private fun CameraEngineOptions(
    selected: CameraEnginePreference,
    onSelect: (CameraEnginePreference) -> Unit
) {
    Text("Engine camera", color = LocketYellow, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    Text("Áp dụng khi mở lại camera.", color = LocketTextDim, fontSize = 12.sp)
    val options = listOf(
        Triple(CameraEnginePreference.AUTO, "Tự động (Khuyên dùng)", "Ưu tiên CameraX, chuyển sang Camera2 khi gặp lỗi khởi tạo phù hợp"),
        Triple(CameraEnginePreference.CAMERAX, "CameraX", "Chỉ sử dụng CameraX"),
        Triple(CameraEnginePreference.CAMERA2, "Camera2", "Sử dụng trực tiếp API Camera2 của Android")
    )
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        options.forEach { (engine, title, subtitle) ->
            Row(
                Modifier.fillMaxWidth().selectable(
                    selected = selected == engine,
                    onClick = { if (selected != engine) onSelect(engine) },
                    role = Role.RadioButton
                ).padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = selected == engine, onClick = null,
                    colors = RadioButtonDefaults.colors(selectedColor = LocketYellow))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(subtitle, color = LocketTextDim, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun CameraOption(title: String, subtitle: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = if (enabled) Color.White else LocketTextDim, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = LocketTextDim, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = LocketYellow))
    }
}

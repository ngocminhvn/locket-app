package com.locket.app.feature.profile

import com.locket.app.designsystem.motion.LocketXVerticalModalBottomSheet
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import com.locket.app.app.LocketXApplication
import com.locket.app.app.LocketXViewModel
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXSheetBg
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * QR hồ sơ theo đúng cơ chế của Locket gốc 2.4.1 (audit 2026-12-18,
 * đọc từ bytecode dex: xj1/tg3/yx9/w5c/zc8):
 * - Nội dung là dynamic link mời với type=QRCode; copy/share dùng type
 *   riêng từng kênh (CopyLink/Messenger/Zalo/InstagramStories/Link).
 * - ZXing EC level H, KHÔNG charset hint (không chèn segment ECI).
 * - Bitmap vuông cạnh clamp(density*320, 256, 2048); hai bản display
 *   (nền trong suốt) và share (lót #FFB800), cùng glow radial trắng.
 *   Chữ "Thêm mình trên Locket" là UI, không nướng vào bitmap.
 * - Module rounded-rect inset 0.08 module đồng nhất, finder 3 lớp bo
 *   0.28/0.26/0.32, avatar 0.36 bề rộng QR và module dưới avatar bị
 *   đục lỗ không vẽ; không có avatar thì logo 0.22.
 * - Cache đĩa display_<sha256>.png / share_<sha256>.png, khoá
 *   "2:{n}:{bit ma trận}:{size}:{avatarUrl}" như gốc.
 * Điểm repo giữ hơn gốc: giải mã kiểm chứng bitmap trước khi hiện/lưu,
 * chỉ thu nhỏ avatar khi bản gốc thật sự không quét được.
 */
internal class ProfileQrAssets(
    val display: Bitmap,
    val share: Bitmap,
    val shareFile: File?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QrShareBottomSheet(
    user: com.locket.app.core.model.User,
    viewModel: LocketXViewModel,
    openScanner: Boolean = false,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scanning by remember(user.uid) { mutableStateOf(openScanner) }
    val density = LocalDensity.current.density
    val sizePx = remember(density) { (320f * density).roundToInt().coerceIn(256, 2048) }
    val inviteLink by viewModel.inviteLink.collectAsStateWithLifecycle()
    val inviteLinkLoading by viewModel.inviteLinkLoading.collectAsStateWithLifecycle()
    var isSavingQr by remember { mutableStateOf(false) }
    var assets by remember(inviteLink, user.profilePictureUrl, sizePx) {
        mutableStateOf<ProfileQrAssets?>(null)
    }
    var rendering by remember(inviteLink, user.profilePictureUrl, sizePx) { mutableStateOf(false) }
    var renderError by remember(inviteLink, user.profilePictureUrl, sizePx) { mutableStateOf(false) }

    fun loadLink() = viewModel.loadInviteLink { err ->
        reportFailure("Lỗi tạo link mời: $err")
    }
    LaunchedEffect(scanning) { if (!scanning && inviteLink.isNullOrBlank()) loadLink() }
    LaunchedEffect(scanning, inviteLink, user.profilePictureUrl, sizePx) {
        if (scanning || assets != null) return@LaunchedEffect
        val link = inviteLink?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        rendering = true
        try {
            val avatar = if (user.profilePictureUrl.isNotBlank()) {
                try {
                    val result = context.imageLoader.execute(
                        ImageRequest.Builder(context)
                            .data(
                                (context.applicationContext as? LocketXApplication)
                                    ?.ownAvatarStore?.cachedFile(user.profilePictureUrl)
                                    ?: user.profilePictureUrl
                            )
                            .size(512).allowHardware(false).build()
                    )
                    (result as? SuccessResult)?.image?.let { it.toBitmap(it.width, it.height) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } else null
            assets = withContext(Dispatchers.Default) {
                generateProfileQrAssets(context, link, avatar, user.profilePictureUrl, sizePx)
            }
            renderError = assets == null
        } finally {
            rendering = false
        }
    }

    fun shareTo(type: String, packageName: String?, instagramStory: Boolean = false) {
        val current = assets ?: return
        scope.launch {
            val link = viewModel.inviteLinkForType(type).getOrElse { err ->
                reportFailure("Lỗi tạo link mời: ${err.message}")
                return@launch
            }
            val file = withContext(Dispatchers.IO) { ensureShareFile(context, current) }
            val uri = file?.let {
                runCatching {
                    FileProvider.getUriForFile(context, "${context.packageName}.updates", it)
                }.getOrNull()
            }
            if (uri == null) {
                reportFailure("Không tạo được ảnh QR để chia sẻ")
                return@launch
            }
            val intent = if (instagramStory) {
                Intent("com.instagram.share.ADD_TO_STORY")
                    .setDataAndType(uri, "image/png")
                    .putExtra("source_application", "236765262418534")
            } else {
                Intent(Intent.ACTION_SEND)
                    .setType("image/png")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_TEXT, link)
            }
            intent.clipData = ClipData.newRawUri("Locket QR", uri)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (packageName != null) intent.setPackage(packageName)
            try {
                if (packageName != null) context.startActivity(intent)
                else context.startActivity(Intent.createChooser(intent, "Chia sẻ hồ sơ"))
            } catch (_: android.content.ActivityNotFoundException) {
                try {
                    val fallback = Intent(Intent.ACTION_SEND)
                        .setType("image/png")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .putExtra(Intent.EXTRA_TEXT, link)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(fallback, "Chia sẻ hồ sơ"))
                } catch (_: android.content.ActivityNotFoundException) {
                    reportFailure("Không có ứng dụng chia sẻ")
                }
            }
        }
    }

    LocketXVerticalModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocketXSheetBg,
        scrimColor = Color.Black.copy(alpha = 0.65f),
        shape = RoundedCornerShape(topStart = 42.dp, topEnd = 42.dp)
    ) {
        if (scanning) {
            com.locket.app.feature.friends.InviteScanner(onBack = { scanning = false }) { link ->
                if (viewModel.sessionManager.currentUser.uid == user.uid) {
                    com.locket.app.feature.friends.InviteStore.receive(context, link, user.uid, "qrCodeScan")
                    onDismiss()
                }
            }
            return@LocketXVerticalModalBottomSheet
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(top = 22.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier.fillMaxWidth(0.75f).widthIn(max = 340.dp)
                    .shadow(
                        16.dp, RoundedCornerShape(32.dp),
                        ambientColor = Color(0xFFFFB800), spotColor = Color(0xFFFFB800)
                    )
                    .clip(RoundedCornerShape(32.dp))
                    .background(
                        Brush.verticalGradient(
                            0f to Color(0xFFFF9500),
                            0.33333334f to Color(0xFFFFB800),
                            0.6666667f to Color(0xFFFFB800),
                            1f to Color(0xFFFF9500)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                val current = assets
                if (current != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Image(
                            current.display.asImageBitmap(), "Mã QR mời bạn bè",
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp)
                                .padding(top = 10.dp).aspectRatio(1f),
                            contentScale = ContentScale.Fit
                        )
                        Row(
                            Modifier.padding(top = 2.dp, bottom = 18.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Thêm mình trên ", color = Color.Black,
                                fontSize = 17.sp, fontWeight = FontWeight.Bold
                            )
                            LocketLogoMark(Modifier.size(22.dp))
                            Text(
                                " Locket", color = Color.Black,
                                fontSize = 17.sp, fontWeight = FontWeight.Bold
                            )
                        }
                    }
                } else if (inviteLinkLoading || rendering) {
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(0.875f),
                        contentAlignment = Alignment.Center
                    ) { com.locket.app.designsystem.components.DelayedProgress(color = Color.Black) }
                } else {
                    Column(
                        Modifier.fillMaxWidth().aspectRatio(0.875f).padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            if (renderError) "Không tạo được mã QR" else "Chưa có link mời",
                            color = Color.Black
                        )
                        if (!renderError) {
                            TextButton(onClick = { loadLink() }) {
                                Text("Thử lại", color = Color.Black)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(22.dp))
            Text(
                "Chia sẻ hồ sơ của bạn!", color = Color.White,
                fontSize = 20.sp, fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(20.dp))

            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ShareActionItem("Quét QR", Icons.Default.QrCodeScanner) { scanning = true }
                ShareActionItem("Lưu QR", Icons.Default.Download) {
                    val bitmap = assets?.share ?: return@ShareActionItem
                    if (isSavingQr) return@ShareActionItem
                    isSavingQr = true
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) {
                                saveQrBitmapToGallery(context, bitmap)
                            }
                            saved.onSuccess {
                                Toast.makeText(
                                    context, "Đã lưu QR vào Thư viện", Toast.LENGTH_SHORT
                                ).show()
                            }.onFailure { err ->
                                reportFailure("Lỗi lưu mã QR: ${err.message}")
                            }
                        } finally {
                            isSavingQr = false
                        }
                    }
                }
                ShareActionItem("Sao chép liên kết", Icons.Default.Link) {
                    scope.launch {
                        val link = viewModel.inviteLinkForType("CopyLink").getOrElse { err ->
                            reportFailure("Lỗi tạo link mời: ${err.message}")
                            return@launch
                        }
                        val clipboard =
                            context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Locket invite link", link))
                        Toast.makeText(context, "Đã sao chép link mời", Toast.LENGTH_SHORT).show()
                    }
                }
                ShareActionItem("Messenger", Icons.Default.Chat, "com.facebook.orca") {
                    shareTo("Messenger", "com.facebook.orca")
                }
                ShareActionItem("Zalo", Icons.Default.Share, "com.zing.zalo") {
                    shareTo("Zalo", "com.zing.zalo")
                }
                ShareActionItem("Instagram", Icons.Default.CameraAlt, "com.instagram.android") {
                    shareTo("InstagramStories", "com.instagram.android", instagramStory = true)
                }
                ShareActionItem("Khác", Icons.Default.Share) { shareTo("Link", null) }
            }
        }
    }
}

@Composable
private fun LocketLogoMark(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        drawRoundRect(
            color = Color.Black,
            topLeft = Offset((size.width - s) / 2f, (size.height - s) / 2f),
            size = Size(s, s),
            cornerRadius = CornerRadius(s * 0.25f, s * 0.25f)
        )
        val heart = Path().apply {
            moveTo(size.width / 2f, size.height * 0.78f)
            cubicTo(
                size.width * 0.08f, size.height * 0.52f,
                size.width * 0.22f, size.height * 0.16f,
                size.width / 2f, size.height * 0.36f
            )
            cubicTo(
                size.width * 0.78f, size.height * 0.16f,
                size.width * 0.92f, size.height * 0.52f,
                size.width / 2f, size.height * 0.78f
            )
            close()
        }
        drawPath(heart, Color(0xFFFFB800))
    }
}

/** Ma trận QR EC H không charset hint, đúng encoder gốc (không ECI). */
internal fun profileQrMatrix(content: String): Pair<BooleanArray, Int>? {
    val code = Encoder.encode(content, ErrorCorrectionLevel.H)
    val matrix = code.matrix ?: return null
    val n = matrix.width
    val bits = BooleanArray(n * n)
    for (y in 0 until n) for (x in 0 until n) {
        bits[y * n + x] = matrix.get(x, y).toInt() == 1
    }
    return bits to n
}

internal fun generateProfileQrAssets(
    context: Context,
    content: String,
    avatar: Bitmap?,
    avatarUrl: String,
    sizePx: Int
): ProfileQrAssets? {
    return try {
        val (bits, n) = profileQrMatrix(content) ?: return null
        val keySource = buildString {
            append("2:").append(n).append(':')
            for (bit in bits) append(if (bit) '1' else '0')
            append(':').append(sizePx).append(':').append(avatarUrl)
        }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(keySource.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val dir = File(context.cacheDir, "qr-codes").apply { mkdirs() }
        val displayFile = File(dir, "display_$hash.png")
        val shareFile = File(dir, "share_$hash.png")
        if (displayFile.isFile && shareFile.isFile) {
            val display = BitmapFactory.decodeFile(displayFile.path)
            val share = BitmapFactory.decodeFile(shareFile.path)
            if (display != null && share != null) {
                return ProfileQrAssets(display, share, shareFile)
            }
        }

        // Gốc cố định avatar 0.36; repo chỉ thu nhỏ khi kiểm chứng quét fail.
        val fractions = if (avatar != null) listOf(0.36f, 0.30f, 0.24f, 0.17f, 0f)
        else listOf(0f)
        var chosen: Pair<Bitmap, Bitmap>? = null
        for (fraction in fractions) {
            val display = renderProfileQrBitmap(bits, n, sizePx, avatar, fraction, shareBg = false)
            val share = renderProfileQrBitmap(bits, n, sizePx, avatar, fraction, shareBg = true)
            if (qrDecodesTo(share, content)) {
                chosen = display to share
                break
            }
            display.recycle()
            share.recycle()
        }
        val (display, share) = chosen ?: return null

        var writtenShare: File? = null
        runCatching {
            FileOutputStream(displayFile).use {
                check(display.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            FileOutputStream(shareFile).use {
                check(share.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            writtenShare = shareFile
            // Dọn cache QR cũ như gốc, chỉ giữ cặp file hiện tại.
            dir.listFiles()?.forEach { file ->
                if (file != displayFile && file != shareFile) file.delete()
            }
        }
        ProfileQrAssets(display, share, writtenShare)
    } catch (_: Exception) {
        null
    }
}

private fun ensureShareFile(context: Context, assets: ProfileQrAssets): File? {
    assets.shareFile?.takeIf { it.isFile }?.let { return it }
    return runCatching {
        val dir = File(context.cacheDir, "qr-codes").apply { mkdirs() }
        val file = File(dir, "share_current.png")
        FileOutputStream(file).use {
            check(assets.share.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        file
    }.getOrNull()
}

private fun qrDecodesTo(bitmap: Bitmap, content: String): Boolean = try {
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    QRCodeReader().decode(
        BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width, bitmap.height, pixels)))
    ).text == content
} catch (_: Exception) {
    false
}

/**
 * Renderer theo số đo gốc (tg3.S): quiet zone 4 module, module
 * rounded-rect inset 0.08, finder lồng 0.28/0.26/0.32, avatar/logo
 * đục lỗ module, glow radial trắng alpha trên nền trong suốt (display)
 * hoặc #FFB800 (share).
 */
internal fun renderProfileQrBitmap(
    bits: BooleanArray,
    n: Int,
    sizePx: Int,
    avatar: Bitmap?,
    avatarFraction: Float,
    shareBg: Boolean
): Bitmap {
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    if (shareBg) canvas.drawColor(0xFFFFB800.toInt())

    val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            sizePx / 2f, sizePx * 0.45f, sizePx * 0.5f,
            intArrayOf(0x1FFFFFFF, 0x1BFFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.45f, 0.9f),
            Shader.TileMode.CLAMP
        )
    }
    canvas.drawRect(0f, 0f, sizePx.toFloat(), sizePx.toFloat(), glowPaint)

    val module = sizePx / (n + 8f)
    val qrSize = n * module
    val hasAvatar = avatar != null && avatarFraction > 0f
    val centerFraction = if (hasAvatar) avatarFraction else 0.22f
    val centerSize = qrSize * centerFraction
    val centerLeft = (sizePx - centerSize) / 2f
    val centerRect = RectF(centerLeft, centerLeft, centerLeft + centerSize, centerLeft + centerSize)
    val exclusion = RectF(centerRect).apply {
        val expand = if (hasAvatar) sizePx * 0.004f else sizePx * 0.05f
        inset(-expand, -expand)
    }

    val path = AndroidPath().apply { fillType = AndroidPath.FillType.EVEN_ODD }
    val inset = module * 0.08f
    val moduleRadius = (module - 2f * inset) * 0.45f
    val moduleRect = RectF()
    fun inFinder(x: Int, y: Int): Boolean =
        (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7)
    for (y in 0 until n) for (x in 0 until n) {
        if (!bits[y * n + x] || inFinder(x, y)) continue
        val left = (x + 4) * module
        val top = (y + 4) * module
        moduleRect.set(left, top, left + module, top + module)
        if (RectF.intersects(moduleRect, exclusion)) continue
        moduleRect.inset(inset, inset)
        path.addRoundRect(moduleRect, moduleRadius, moduleRadius, AndroidPath.Direction.CW)
    }
    for ((fx, fy) in listOf(0 to 0, (n - 7) to 0, 0 to (n - 7))) {
        val left = (fx + 4) * module
        val top = (fy + 4) * module
        val finder = RectF(left, top, left + 7 * module, top + 7 * module)
        addFinderLayer(path, finder, inset, 0.28f)
        addFinderLayer(path, finder, module, 0.26f)
        addFinderLayer(path, finder, 2 * module, 0.32f)
    }
    canvas.drawPath(
        path,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.BLACK }
    )

    if (hasAvatar && avatar != null) {
        val scale = max(centerSize / avatar.width, centerSize / avatar.height)
        val shader = BitmapShader(avatar, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(Matrix().apply {
            setScale(scale, scale)
            postTranslate(
                centerRect.centerX() - avatar.width * scale / 2f,
                centerRect.centerY() - avatar.height * scale / 2f
            )
        })
        canvas.drawOval(
            centerRect,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.shader = shader }
        )
    } else {
        drawCenterLogo(canvas, centerRect)
    }
    return bitmap
}

private fun addFinderLayer(path: AndroidPath, finder: RectF, inset: Float, radiusFactor: Float) {
    val rect = RectF(finder).apply { inset(inset, inset) }
    val radius = rect.width() * radiusFactor
    path.addRoundRect(rect, radius, radius, AndroidPath.Direction.CW)
}

private fun drawCenterLogo(canvas: AndroidCanvas, rect: RectF) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = android.graphics.Color.BLACK
    val radius = rect.width() * 0.25f
    canvas.drawRoundRect(rect, radius, radius, paint)
    paint.color = 0xFFFFB800.toInt()
    val heart = AndroidPath().apply {
        moveTo(rect.centerX(), rect.top + rect.height() * 0.78f)
        cubicTo(
            rect.left + rect.width() * 0.08f, rect.top + rect.height() * 0.52f,
            rect.left + rect.width() * 0.22f, rect.top + rect.height() * 0.16f,
            rect.centerX(), rect.top + rect.height() * 0.36f
        )
        cubicTo(
            rect.left + rect.width() * 0.78f, rect.top + rect.height() * 0.16f,
            rect.left + rect.width() * 0.92f, rect.top + rect.height() * 0.52f,
            rect.centerX(), rect.top + rect.height() * 0.78f
        )
        close()
    }
    canvas.drawPath(heart, paint)
}

/**
 * Lưu bản share vuông (không chữ) vào Thư viện, tên Locket-QR-<uuid>.png
 * như gốc; thư mục Pictures/LocketX theo quy tắc export của repo.
 */
internal fun saveQrBitmapToGallery(context: Context, bitmap: Bitmap): Result<String> {
    return try {
        val fileName = "Locket-QR-${UUID.randomUUID()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/LocketX"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ) ?: return Result.failure(Exception("Không tạo được file trong Thư viện"))
        context.contentResolver.openOutputStream(uri)?.use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                return Result.failure(Exception("Không ghi được ảnh QR"))
            }
        } ?: return Result.failure(Exception("Không mở được file trong Thư viện"))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val done = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            context.contentResolver.update(uri, done, null, null)
        }
        Result.success(fileName)
    } catch (e: Exception) {
        Result.failure(e)
    }
}

package com.locket.app.feature.profile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.Canvas as AndroidCanvas
import coil3.toBitmap
import coil3.imageLoader
import coil3.request.allowHardware
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.EncodeHintType
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.encoder.Encoder
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXApplication
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.model.AvatarFallback
import com.locket.app.core.model.User
import com.locket.app.core.network.createInviteLink
import com.locket.app.core.network.generateInviteToken
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXSheetBg
import com.locket.app.designsystem.theme.LocketXYellow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * QR moi THAT: ma QR ve tu link moi that (generateInviteToken +
 * createDynamicLink cua goc — xem ApiClient.createInviteLink), khong
 * phai icon tinh. Layout sheet giu nguyen nhu cu (nen vang + avatar
 * giua + 4 nut hanh dong). "Save QR" luu bitmap QR that vao Thu vien
 * qua MediaStore va bao ket qua that; "Sao chép" copy link moi that.
 * Messenger/Zalo van la Toast cho — ngoai pham vi batch nay.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QrShareBottomSheet(
    user: com.locket.app.core.model.User,
    viewModel: LocketXViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val inviteLink by viewModel.inviteLink.collectAsStateWithLifecycle()
    val inviteLinkLoading by viewModel.inviteLinkLoading.collectAsStateWithLifecycle()
    var isSavingQr by remember { mutableStateOf(false) }
    var qrBitmap by remember(inviteLink, user.profilePictureUrl) { mutableStateOf<Bitmap?>(null) }
    var rendering by remember(inviteLink, user.profilePictureUrl) { mutableStateOf(false) }
    var renderError by remember(inviteLink, user.profilePictureUrl) { mutableStateOf(false) }

    fun loadLink() = viewModel.loadInviteLink { err ->
        com.locket.app.designsystem.components.reportFailure("Lỗi tạo link mời: $err")
    }
    LaunchedEffect(Unit) { loadLink() }
    LaunchedEffect(inviteLink, user.profilePictureUrl) {
        val link = inviteLink?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        rendering = true
        try {
            val avatar = if (user.profilePictureUrl.isNotBlank()) {
                try {
                    val result = context.imageLoader.execute(ImageRequest.Builder(context)
                        .data((context.applicationContext as? com.locket.app.app.LocketXApplication)
                            ?.ownAvatarStore?.cachedFile(user.profilePictureUrl) ?: user.profilePictureUrl)
                        .size(320).allowHardware(false).build())
                    (result as? SuccessResult)?.image?.let { it.toBitmap(it.width, it.height) }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { null }
            } else null
            qrBitmap = withContext(Dispatchers.Default) { generateProfileQrCard(link, avatar ?: com.locket.app.core.model.AvatarFallback.bitmap(user.displayName.ifBlank { user.username })) }
            renderError = qrBitmap == null
        } finally { rendering = false }
    }

    fun shareLink(packageName: String?) {
        val link = inviteLink?.takeIf { it.isNotBlank() } ?: return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
        try {
            if (packageName != null) context.startActivity(Intent(send).setPackage(packageName))
            else context.startActivity(Intent.createChooser(send, "Chia sẻ hồ sơ"))
        } catch (_: android.content.ActivityNotFoundException) {
            try { context.startActivity(Intent.createChooser(send, "Chia sẻ hồ sơ")) }
            catch (_: android.content.ActivityNotFoundException) {
                com.locket.app.designsystem.components.reportFailure("Không có ứng dụng chia sẻ")
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocketXSheetBg,
        scrimColor = Color.Black.copy(alpha = 0.65f),
        shape = RoundedCornerShape(topStart = 42.dp, topEnd = 42.dp),
        dragHandle = {
            Box(Modifier.padding(vertical = 12.dp).size(width = 34.dp, height = 5.dp)
                .background(Color(0xFF666666), RoundedCornerShape(3.dp)))
        }
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 22.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier.fillMaxWidth(0.75f).widthIn(max = 340.dp).aspectRatio(0.875f)
                    .shadow(16.dp, RoundedCornerShape(32.dp), ambientColor = LocketXYellow, spotColor = LocketXYellow)
                    .clip(RoundedCornerShape(32.dp)).background(LocketXYellow),
                contentAlignment = Alignment.Center
            ) {
                val card = qrBitmap
                if (card != null) {
                    Image(card.asImageBitmap(), "Mã QR mời bạn bè", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } else if (inviteLinkLoading || rendering) {
                    CircularProgressIndicator(color = Color.Black)
                } else {
                    Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (renderError) "Không tạo được mã QR" else "Chưa có link mời", color = Color.Black)
                        if (!renderError) TextButton(onClick = { loadLink() }) { Text("Thử lại", color = Color.Black) }
                    }
                }
            }

            Spacer(Modifier.height(22.dp))
            Text("Share your profile!", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(24.dp))

            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ShareActionItem("Save QR", Icons.Default.Download) {
                    val bitmap = qrBitmap ?: return@ShareActionItem
                    if (isSavingQr) return@ShareActionItem
                    isSavingQr = true
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) { saveQrBitmapToGallery(context, bitmap) }
                            saved.onSuccess {
                                Toast.makeText(context, "Đã lưu QR vào Thư viện", Toast.LENGTH_SHORT).show()
                            }.onFailure { err ->
                                com.locket.app.designsystem.components.reportFailure("Lỗi lưu mã QR: ${err.message}")
                            }
                        } finally { isSavingQr = false }
                    }
                }
                ShareActionItem("Sao chép", Icons.Default.Link) {
                    val link = inviteLink?.takeIf { it.isNotBlank() } ?: return@ShareActionItem
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("LocketX invite link", link))
                    Toast.makeText(context, "Đã sao chép link mời", Toast.LENGTH_SHORT).show()
                }
                ShareActionItem("Messenger", Icons.Default.Chat, "com.facebook.orca") { shareLink("com.facebook.orca") }
                ShareActionItem("Zalo", Icons.Default.Share, "com.zing.zalo") { shareLink("com.zing.zalo") }
                ShareActionItem("Instagram", Icons.Default.CameraAlt, "com.instagram.android") { shareLink("com.instagram.android") }
                ShareActionItem("Khác", Icons.Default.Share) { shareLink(null) }
            }
        }
    }
}

/**
 * Render the real invite URL as a yellow QR card. Validate the rendered
 * artwork (including the avatar) with ZXing before showing or saving it.
 * If the avatar obscures too many modules, shrink it or use square modules.
 */
internal fun generateProfileQrCard(content: String, avatar: Bitmap?): Bitmap? {
    return try {
        val code = Encoder.encode(content, ErrorCorrectionLevel.H,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
        val matrix = code.matrix ?: return null
        val n = matrix.width
        val width = 840
        val height = 960
        val module = 700f / (n + 8)
        val qrSize = module * n
        val startX = (width - qrSize) / 2f
        val startY = 36f + 4 * module
        val black = android.graphics.Color.BLACK
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        fun render(dots: Boolean, avatarFraction: Float): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = AndroidCanvas(bitmap)
            paint.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(0xFFFF9C00.toInt(), 0xFFFFCF00.toInt(), 0xFFFFA000.toInt()), null, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            val background = paint.shader
            paint.shader = null
            paint.color = black
            fun inFinder(x: Int, y: Int): Boolean =
                (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7)

            for (y in 0 until n) for (x in 0 until n) {
                if (matrix.get(x, y).toInt() != 1 || (dots && inFinder(x, y))) continue
                val px = startX + x * module
                val py = startY + y * module
                // Timing and format information remain solid to preserve detection.
                if (!dots || x == 6 || y == 6 || x == 8 || y == 8) {
                    canvas.drawRect(px, py, px + module, py + module, paint)
                } else canvas.drawCircle(px + module / 2, py + module / 2, module * 0.46f, paint)
            }
            if (dots) {
                for ((x, y) in listOf(0 to 0, (n - 7) to 0, 0 to (n - 7))) {
                    val px = startX + x * module
                    val py = startY + y * module
                    paint.color = black
                    canvas.drawRoundRect(RectF(px, py, px + 7 * module, py + 7 * module), module * 1.7f, module * 1.7f, paint)
                    paint.shader = background
                    canvas.drawRoundRect(RectF(px + module, py + module, px + 6 * module, py + 6 * module), module, module, paint)
                    paint.shader = null
                    paint.color = black
                    canvas.drawRoundRect(RectF(px + 2 * module, py + 2 * module, px + 5 * module, py + 5 * module), module * 0.7f, module * 0.7f, paint)
                }
            }

            if (avatar != null && avatarFraction > 0f) {
                val cx = width / 2f
                val cy = startY + qrSize / 2f
                val radius = qrSize * avatarFraction / 2f
                paint.shader = background
                canvas.drawCircle(cx, cy, radius + module * 0.8f, paint)
                val shader = BitmapShader(avatar, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                val scale = (radius * 2f) / minOf(avatar.width, avatar.height)
                shader.setLocalMatrix(Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(cx - avatar.width * scale / 2f, cy - avatar.height * scale / 2f)
                })
                paint.shader = shader
                canvas.drawCircle(cx, cy, radius, paint)
                paint.shader = null
            }
            paint.color = black
            paint.textSize = 45f
            paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            paint.textAlign = Paint.Align.LEFT
            val left = "Add me on "
            val right = " LocketX"
            val iconSize = 52f
            val total = paint.measureText(left) + iconSize + paint.measureText(right)
            val x = (width - total) / 2
            val baseline = 874f
            canvas.drawText(left, x, baseline, paint)
            val iconX = x + paint.measureText(left)
            canvas.drawRoundRect(RectF(iconX, baseline - 43f, iconX + iconSize, baseline + 9f), 13f, 13f, paint)
            paint.color = 0xFFFFC000.toInt()
            val heart = android.graphics.Path().apply {
                moveTo(iconX + 26f, baseline - 3f)
                cubicTo(iconX - 5f, baseline - 24f, iconX + 15f, baseline - 44f, iconX + 26f, baseline - 28f)
                cubicTo(iconX + 37f, baseline - 44f, iconX + 57f, baseline - 24f, iconX + 26f, baseline - 3f)
                close()
            }
            canvas.drawPath(heart, paint)
            paint.color = black
            canvas.drawText(right, iconX + iconSize, baseline, paint)
            return bitmap
        }

        fun valid(bitmap: Bitmap): Boolean = try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(
                RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            ))).text == content
        } catch (_: Exception) { false }

        for ((dots, fraction) in listOf(true to 0.30f, true to 0.24f, true to 0.17f,
            true to 0f, false to 0.20f, false to 0f)) {
            val bitmap = render(dots, fraction)
            if (valid(bitmap)) return bitmap
            bitmap.recycle()
        }
        null
    } catch (_: Exception) { null }
}

/**
 * Luu bitmap QR that vao Thu vien (Pictures/LocketX) qua MediaStore.
 * Tra ve ten file that khi luu duoc, loi that khi khong luu duoc.
 */
internal fun saveQrBitmapToGallery(context: Context, bitmap: Bitmap): Result<String> {
    return try {
        val fileName = "locket-qr-${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/LocketX")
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

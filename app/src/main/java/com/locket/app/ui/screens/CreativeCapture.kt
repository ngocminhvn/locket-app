package com.locket.app.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.ui.graphics.Color
import com.locket.app.ui.theme.LocketYellow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal enum class CreativeCaptureMode(val label: String) {
    NORMAL("Thường"), BOOTH("Photobooth"), DUAL_PIP("Dual Camera"), DUAL_SPLIT("Dual chia đôi")
}
internal enum class BoothLayout(val label: String) {
    GRID("Lưới 2×2"), STRIPS("Dải đôi"), HERO("Nổi bật")
}

internal enum class PhotoEditorTool(val label: String) {
    FILTER("Bộ lọc"), ADJUST("Điều chỉnh"), FRAME("Khung ảnh"), STICKER("Sticker"),
    BEAUTY("Làm đẹp"), EFFECT("Hiệu ứng"), BACKGROUND("Phông nền"), AR("AR ảnh tĩnh")
}

@Composable
internal fun CreativeToolsButton(active: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier.size(42.dp)) {
        Icon(Icons.Default.AutoFixHigh, contentDescription = "Công cụ",
            tint = if (!enabled) Color.White.copy(alpha = .4f) else if (active) LocketYellow else Color.White,
            modifier = Modifier.size(25.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreativeCaptureDialog(mode: CreativeCaptureMode, layout: BoothLayout, timer: Int,
    nextTool: PhotoEditorTool?,
    onDismiss: () -> Unit, onApply: (CreativeCaptureMode, BoothLayout, Int, PhotoEditorTool?) -> Unit) {
    var selected by remember { mutableStateOf(mode) }
    var selectedLayout by remember { mutableStateOf(layout) }
    var seconds by remember { mutableIntStateOf(timer) }
    var tool by remember { mutableStateOf(nextTool) }
    ModalBottomSheet(onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(max = 510.dp)
            .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Công cụ", style = MaterialTheme.typography.titleLarge)
            Text("Chế độ chụp", style = MaterialTheme.typography.titleSmall)
            CreativeCaptureMode.entries.chunked(2).forEach { options ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { option ->
                        FilterChip(selected == option, { selected = option }, { Text(option.label) },
                            modifier = Modifier.weight(1f))
                    }
                }
            }
            if (selected == CreativeCaptureMode.BOOTH) {
                Text("Bố cục", style = MaterialTheme.typography.titleSmall)
                BoothLayout.entries.forEach { option ->
                    FilterChip(selectedLayout == option, { selectedLayout = option }, { Text(option.label) })
                }
            }
            Text("Hẹn giờ chụp", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0, 3, 5, 10).forEach { value ->
                    FilterChip(seconds == value, { seconds = value }, { Text(if (value == 0) "Tắt" else "${value}s") })
                }
            }
            HorizontalDivider()
            Text("Chỉnh sửa sau khi chụp", style = MaterialTheme.typography.titleSmall)
            PhotoEditorTool.entries.chunked(2).forEach { options ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { option ->
                        FilterChip(tool == option, { tool = if (tool == option) null else option }, { Text(option.label) },
                            modifier = Modifier.weight(1f))
                    }
                }
            }
            if (tool != null) Text("Công cụ đã chọn sẽ mở sau khi chụp ảnh.", style = MaterialTheme.typography.bodySmall)
            if (selected != CreativeCaptureMode.NORMAL) Text("Dùng khung xem trước, không dùng flash hoặc chế độ chụp tĩnh.",
                style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("Hủy") }
            TextButton(onClick = { onApply(selected, selectedLayout, seconds, tool) }) { Text("Xong") }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

internal fun creativeSquare(source: Bitmap, limit: Int, flip: Boolean): Bitmap {
    val side = minOf(source.width, source.height)
    val size = minOf(side, limit)
    val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    if (flip) { canvas.translate(size.toFloat(), 0f); canvas.scale(-1f, 1f) }
    drawCrop(canvas, source, RectF(0f, 0f, size.toFloat(), size.toFloat()))
    return out
}

private fun drawCrop(canvas: Canvas, bitmap: Bitmap, target: RectF, radius: Float = 0f) {
    val ratio = target.width() / target.height()
    val srcRatio = bitmap.width.toFloat() / bitmap.height
    val w = if (srcRatio > ratio) (bitmap.height * ratio).roundToInt() else bitmap.width
    val h = if (srcRatio < ratio) (bitmap.width / ratio).roundToInt() else bitmap.height
    val left = (bitmap.width - w) / 2
    val top = (bitmap.height - h) / 2
    canvas.save()
    if (radius > 0f) canvas.clipPath(Path().apply { addRoundRect(target, radius, radius, Path.Direction.CW) })
    canvas.drawBitmap(bitmap, Rect(left, top, left+w, top+h), target, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    canvas.restore()
}

internal fun composeBooth(frames: List<Bitmap>, layout: BoothLayout): Bitmap {
    require(frames.size == 4)
    val side = 1920f
    val out = Bitmap.createBitmap(1920, 1920, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(AColor.WHITE)
    fun cell(index: Int, x: Float, y: Float, w: Float, h: Float) =
        drawCrop(canvas, frames[index], RectF(x*side, y*side, (x+w)*side, (y+h)*side), 22f)
    when (layout) {
        BoothLayout.GRID -> repeat(4) { i -> cell(i, .04f + (i%2)*.47f, .04f+(i/2)*.4525f, .45f, .4325f) }
        BoothLayout.STRIPS -> repeat(2) { col -> repeat(4) { i -> cell(i, .035f+col*.5f, .035f+i*.22725f, .43f, .21325f) } }
        BoothLayout.HERO -> {
            cell(0, .04f, .04f, .92f, .571667f)
            repeat(3) { i -> cell(i+1, .04f+i*.313333f, .631667f, .293333f, .293333f) }
        }
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.DKGRAY; textSize = 48f; textAlign = Paint.Align.CENTER }
    canvas.drawText(java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.getDefault()).format(java.util.Date()), side/2, side*.977f, paint)
    return out
}

internal fun composeDual(frames: List<Bitmap>, split: Boolean): Bitmap {
    require(frames.size == 2)
    val side = 1920f
    val out = Bitmap.createBitmap(1920, 1920, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    if (split) {
        drawCrop(canvas, frames[0], RectF(0f,0f,side,side/2))
        drawCrop(canvas, frames[1], RectF(0f,side/2,side,side))
    } else {
        drawCrop(canvas, frames[0], RectF(0f,0f,side,side))
        val bounds = RectF(1240f, 70f, 1850f, 680f)
        canvas.drawCircle(bounds.centerX(), bounds.centerY(), 315f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.WHITE })
        drawCrop(canvas, frames[1], bounds, bounds.width()/2)
    }
    return out
}

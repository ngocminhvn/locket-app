package com.locket.app.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

internal enum class CreativeCaptureMode(val label: String) {
    NORMAL("Thường"), BOOTH("Photobooth")
}
internal enum class BoothLayout(val label: String) {
    GRID("Lưới 2×2"), STRIPS("Dải đôi"), HERO("Nổi bật")
}

internal enum class PhotoEditorTool(val label: String) {
    FILTER("Bộ lọc"), ADJUST("Điều chỉnh"), FRAME("Khung ảnh"), STICKER("Sticker"),
    EFFECT("Hiệu ứng")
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
    look: CameraLook, template: BoothTemplate?, onLookChange: (CameraLook) -> Unit,
    onDismiss: () -> Unit, onApply: (CreativeCaptureMode, BoothLayout, Int, BoothTemplate?) -> Unit) {
    var selected by remember { mutableStateOf(mode) }
    var selectedLayout by remember { mutableStateOf(layout) }
    var seconds by remember { mutableIntStateOf(timer) }
    val initialLook = remember { look }
    var colorTab by remember { mutableIntStateOf(0) }
    var adjustment by remember { mutableIntStateOf(0) }
    val dismiss = { onLookChange(initialLook); onDismiss() }
    var selectedTemplate by remember { mutableStateOf(template) }
    ModalBottomSheet(onDismissRequest = dismiss, scrimColor = Color.Transparent,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(max = 340.dp)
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
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BoothLayout.entries.forEach { option ->
                        FilterChip(selectedTemplate == null && selectedLayout == option,
                            { selectedLayout = option; selectedTemplate = null },
                            { Text(option.label, maxLines = 1, softWrap = false,
                                fontSize = 12.sp, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                            modifier = Modifier.weight(1f))
                    }
                }
                BoothTemplatePicker(selectedTemplate) { selectedTemplate = it }
            }
            Text("Hẹn giờ chụp", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0, 3, 5, 10).forEach { value ->
                    FilterChip(seconds == value, { seconds = value }, { Text(if (value == 0) "Tắt" else "${value}s") })
                }
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(colorTab == 0, { colorTab = 0 }, { Text("Bộ lọc") }, modifier = Modifier.weight(1f))
                FilterChip(colorTab == 1, { colorTab = 1 }, { Text("Điều chỉnh") }, modifier = Modifier.weight(1f))
                TextButton(onClick = { onLookChange(CameraLook()) }) { Text("Đặt lại") }
            }
            if (colorTab == 0) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(CameraColorPreset.entries.toList()) { preset ->
                        FilterChip(look.preset == preset, { onLookChange(look.copy(preset=preset)) }, { Text(preset.label) })
                    }
                }
            } else {
                val names=listOf("Độ sáng","Tương phản","Bão hòa","Nhiệt độ","Sắc thái")
                val values=listOf(look.exposure,look.contrast,look.saturation,look.warmth,look.tint)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(names.indices.toList()) { index ->
                        FilterChip(adjustment==index,{adjustment=index},{Text(names[index])})
                    }
                }
                Slider(values[adjustment], { value ->
                    onLookChange(when(adjustment){
                        0->look.copy(exposure=value)
                        1->look.copy(contrast=value)
                        2->look.copy(saturation=value)
                        3->look.copy(warmth=value)
                        else->look.copy(tint=value)
                    })
                },valueRange=-1f..1f)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = dismiss) { Text("Hủy") }
            TextButton(onClick = { onApply(selected, selectedLayout, seconds, selectedTemplate) }) { Text("Xong") }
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

// One normalized geometry for the empty guide, flight destination and final export.
internal data class BoothCell(val shot: Int, val x: Float, val y: Float, val w: Float, val h: Float) {
    fun rect(left: Float, top: Float, side: Float) =
        RectF(left+x*side, top+y*side, left+(x+w)*side, top+(y+h)*side)
}

private fun boothCells(layout: BoothLayout, template: BoothTemplate? = null): List<BoothCell> = template?.cells ?: when (layout) {
    BoothLayout.GRID -> List(4) { i ->
        BoothCell(i, .04f+(i%2)*.47f, .04f+(i/2)*.4525f, .45f, .4325f)
    }
    BoothLayout.STRIPS -> List(8) { index ->
        val col=index/4; val shot=index%4
        BoothCell(shot,.035f+col*.5f,.035f+shot*.22725f,.43f,.21325f)
    }
    BoothLayout.HERO -> listOf(BoothCell(0,.04f,.04f,.92f,.571667f)) +
        List(3) { i -> BoothCell(i+1,.04f+i*.313333f,.631667f,.293333f,.293333f) }
}

internal fun composeBooth(frames: List<Bitmap>, layout: BoothLayout, template: BoothTemplate? = null): Bitmap {
    require(frames.size == (template?.cells?.size ?: 4))
    val side = 1920f
    val out = Bitmap.createBitmap(1920, 1920, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(template?.paperColor ?: AColor.WHITE)
    boothCells(layout, template).forEach { cell ->
        val rect = cell.rect(0f,0f,side)
        // Layout-only templates use exactly the declared cell geometry.
        if (template != null && !template.layoutOnly) rect.inset(-2f,-2f)
        drawCrop(canvas, frames[cell.shot], rect, if (template == null) 22f else 0f)
    }
    if (template != null) {
        if (!template.layoutOnly) {
            val overlay = BitmapFactory.decodeFile(template.frame.absolutePath)
                ?: error("Không đọc được mẫu Photobooth")
            try { canvas.drawBitmap(overlay,null,RectF(0f,0f,side,side),Paint(Paint.FILTER_BITMAP_FLAG)) }
            finally { overlay.recycle() }
        }
        return out
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.DKGRAY; textSize = 48f; textAlign = Paint.Align.CENTER }
    canvas.drawText(java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.getDefault()).format(java.util.Date()), side/2, side*.977f, paint)
    return out
}

/** Passive overlay: no touch interception, no new camera stream or per-frame encoding. */
@Composable
internal fun BoothCaptureGuide(
    layout: BoothLayout,
    frames: List<Bitmap>,
    flying: Bitmap?,
    progress: () -> Float,
    modifier: Modifier = Modifier,
    template: BoothTemplate? = null,
    templatePreview: Bitmap? = null
) {
    val cells = remember(layout, template) { boothCells(layout, template) }
    val count = template?.cells?.size ?: 4
    val cardPaint = remember(template) { Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = template?.paperColor ?: AColor.WHITE
    } }
    val emptyPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffdddddd.toInt() } }
    val shadowPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 } }
    ComposeCanvas(modifier.semantics { contentDescription = "Photobooth: ${frames.size}/$count ảnh" }) {
        val side = minOf(112.dp.toPx(), size.width*.30f, size.height*.40f)
        if (side <= 1f) return@ComposeCanvas
        val left = size.width - side - 12.dp.toPx()
        // The guide is a sibling of the clipped viewfinder. Its lower edge
        // deliberately overlaps the space below the camera by 16 dp.
        val top = size.height - side + 16.dp.toPx()
        val radius = side*.012f
        drawIntoCanvas { target ->
            val canvas = target.nativeCanvas
            val shadowOffset = 3.dp.toPx()
            canvas.drawRoundRect(RectF(left-shadowOffset,top+shadowOffset,left+side+shadowOffset,top+side+shadowOffset*2),
                side*.07f,side*.07f,shadowPaint)
            canvas.drawRoundRect(RectF(left,top,left+side,top+side), side*.06f,side*.06f,cardPaint)
            cells.forEach { cell ->
                val rect = cell.rect(left,top,side)
                val image = frames.getOrNull(cell.shot)
                if (image != null) drawCrop(canvas,image,rect,if(template==null)radius else 0f)
                else canvas.drawRoundRect(rect,if(template==null)radius else 0f,if(template==null)radius else 0f,emptyPaint)
            }
            // For generated layouts, render the vector geometry directly, not
            // the small picker bitmap. The guide and full export use the same cells.
            if (template?.layoutOnly != true) templatePreview?.let {
                canvas.drawBitmap(it,null,RectF(left,top,left+side,top+side),Paint(Paint.FILTER_BITMAP_FLAG))
            }
            // The double-strip layout has two copies of each shot. Both fill
            // after the single flight reaches its primary slot.
            if (flying != null) {
                val t=progress().coerceIn(0f,1f)
                val destination=cells.firstOrNull { it.shot==frames.size }?.rect(left,top,side)
                if (destination != null) {
                    val startSide=minOf(size.width,size.height)*.78f
                    val from=RectF((size.width-startSide)/2f,(size.height-startSide)/2f,
                        (size.width+startSide)/2f,(size.height+startSide)/2f)
                    fun lerp(a:Float,b:Float)=a+(b-a)*t
                    val moving=RectF(lerp(from.left,destination.left),lerp(from.top,destination.top),
                        lerp(from.right,destination.right),lerp(from.bottom,destination.bottom))
                    val r=lerp(24.dp.toPx(),radius)
                    drawCrop(canvas,flying,moving,r)
                }
            }
        }
    }
}

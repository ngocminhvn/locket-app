package com.locket.app.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
internal fun CreativeCaptureDialog(timer: Int,
    look: CameraLook, template: BoothTemplate?, photoQuality: CameraToolQuality, videoQuality: CameraToolQuality,
    onLookChange: (CameraLook) -> Unit,
    onDismiss: () -> Unit, onApply: (Int, BoothTemplate?, CameraToolQuality, CameraToolQuality) -> Unit) {
    var seconds by remember { mutableIntStateOf(timer) }
    val initialLook = remember { look }
    var selectedPhotoQuality by remember { mutableStateOf(photoQuality) }
    var selectedVideoQuality by remember { mutableStateOf(videoQuality) }
    var adjustment by remember { mutableIntStateOf(0) }
    val dismiss = { onLookChange(initialLook); onDismiss() }
    val context=LocalContext.current
    val hasBoothFrames=remember(context) {
        runCatching { context.assets.list("photobooth/frames")?.any { it.endsWith(".webp") } == true }.getOrDefault(false)
    }
    var selectedTemplate by remember { mutableStateOf(template.takeIf { hasBoothFrames }) }
    ModalBottomSheet(onDismissRequest = dismiss, scrimColor = Color.Transparent,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(max = 340.dp)
            .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.SpaceBetween) {
                Text("Công cụ",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                TextButton(onClick={onLookChange(CameraLook())}) { Text("Đặt lại",color=LocketYellow) }
            }
            if(hasBoothFrames) {
                BoothTemplatePicker(selectedTemplate) { selectedTemplate = it }
                HorizontalDivider()
            }
            Text("Bộ lọc",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            val filterSymbols=listOf("◯","💎","☀️","❄️","🌤️","🌸","📷","🎞️","◐","◼")
            LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                items(CameraColorPreset.entries.toList()) { preset ->
                    CameraCircleOption(preset.label,filterSymbols[preset.ordinal],look.preset==preset) {
                        onLookChange(look.copy(preset=preset))
                    }
                }
            }
            HorizontalDivider()
            Text("Chỉnh sửa",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            val names=listOf("Độ sáng","Tương phản","Bão hòa","Nhiệt độ","Sắc thái")
            val symbols=listOf("☀️","◐","🎨","🌡️","💧")
            val values=listOf(look.exposure,look.contrast,look.saturation,look.warmth,look.tint)
            LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                items(names.indices.toList()) { index ->
                    CameraCircleOption(names[index],symbols[index],adjustment==index) { adjustment=index }
                }
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(names[adjustment],style=MaterialTheme.typography.bodySmall,maxLines=1,
                    overflow=TextOverflow.Ellipsis,modifier=Modifier.width(82.dp))
                Slider(values[adjustment],{ value ->
                    onLookChange(when(adjustment){
                        0->look.copy(exposure=value)
                        1->look.copy(contrast=value)
                        2->look.copy(saturation=value)
                        3->look.copy(warmth=value)
                        else->look.copy(tint=value)
                    })
                },valueRange=-1f..1f,modifier=Modifier.weight(1f),
                    colors=SliderDefaults.colors(thumbColor=Color.White,activeTrackColor=LocketYellow,
                        inactiveTrackColor=MaterialTheme.colorScheme.outlineVariant))
                Text((values[adjustment]*100).roundToInt().toString(),modifier=Modifier.width(34.dp),
                    textAlign=TextAlign.End,fontWeight=FontWeight.SemiBold)
            }
            HorizontalDivider()
            Text("Hiệu ứng",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                items(LiveCameraEffect.entries.toList()) { effect ->
                    CameraCircleOption(effect.label,effect.symbol,look.effect==effect) {
                        onLookChange(look.copy(effect=effect))
                    }
                }
            }
            HorizontalDivider()
            Text("Cấu hình camera",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            Text("⏱️ Hẹn giờ",style=MaterialTheme.typography.bodyMedium)
            LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                items(listOf(0,3,5,10)) { value ->
                    CameraConfigPill(if(value==0)"Tắt" else "${value} giây",seconds==value){seconds=value}
                }
            }
            Text("📷 Chất lượng ảnh",style=MaterialTheme.typography.bodyMedium)
            CameraQualityRow(selectedPhotoQuality){selectedPhotoQuality=it}
            Text("🎥 Chất lượng video",style=MaterialTheme.typography.bodyMedium)
            CameraQualityRow(selectedVideoQuality){selectedVideoQuality=it}
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = dismiss) { Text("Hủy") }
            TextButton(onClick = { onApply(seconds, selectedTemplate, selectedPhotoQuality, selectedVideoQuality) }) { Text("Xong") }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

@Composable
private fun CameraCircleOption(label:String,symbol:String,selected:Boolean,onClick:()->Unit) {
    val foreground=if(selected)LocketYellow else MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.width(74.dp).selectable(selected=selected,onClick=onClick),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(58.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
            .border(if(selected)2.dp else 0.dp,if(selected)LocketYellow else Color.Transparent,CircleShape),
            contentAlignment=Alignment.Center) {
            Text(symbol,fontSize=25.sp)
        }
        Text(label,color=foreground,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal,
            style=MaterialTheme.typography.labelSmall,maxLines=1,overflow=TextOverflow.Ellipsis,
            textAlign=TextAlign.Center)
    }
}

@Composable
private fun CameraConfigPill(label:String,selected:Boolean,onClick:()->Unit) {
    val fill=if(selected)MaterialTheme.colorScheme.onSurface else Color.Transparent
    Box(Modifier.clip(CircleShape).background(fill).border(1.dp,
        if(selected)fill else MaterialTheme.colorScheme.outlineVariant,CircleShape)
        .selectable(selected=selected,onClick=onClick).padding(horizontal=14.dp,vertical=9.dp),
        contentAlignment=Alignment.Center) {
        Text(label,color=if(selected)MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurfaceVariant,
            style=MaterialTheme.typography.labelLarge,maxLines=1)
    }
}

@Composable
private fun CameraQualityRow(selected:CameraToolQuality,onSelect:(CameraToolQuality)->Unit) {
    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        items(CameraToolQuality.entries.toList()) { q ->
            CameraConfigPill(q.label,q==selected){onSelect(q)}
        }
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

internal fun composeBooth(frames: List<Bitmap>, template: BoothTemplate, overlay: Bitmap): Bitmap {
    require(frames.size == template.cells.size)
    val side=1920f
    val out=Bitmap.createBitmap(1920,1920,Bitmap.Config.ARGB_8888)
    try {
        val canvas=Canvas(out)
        canvas.drawColor(AColor.WHITE)
        template.cells.forEach { cell ->
            val rect=cell.rect(0f,0f,side)
            canvas.save()
            canvas.clipRect(rect)
            drawCrop(canvas,frames[cell.shot],rect)
            canvas.restore()
        }
        canvas.drawBitmap(overlay,null,RectF(0f,0f,side,side),Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    } catch(e:Throwable){out.recycle();throw e}
}

/** Passive overlay: no touch interception, no new camera stream or per-frame encoding. */
@Composable
internal fun BoothCaptureGuide(
    template: BoothTemplate,
    frames: List<Bitmap>,
    flying: Bitmap?,
    progress: () -> Float,
    modifier: Modifier = Modifier,
    templatePreview: Bitmap? = null
) {
    val cells = template.cells
    val count = cells.size
    val cardPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { color=AColor.WHITE } }
    val overlayPaint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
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
                if (image != null) drawCrop(canvas,image,rect)
                else canvas.drawRect(rect,emptyPaint)
            }
            templatePreview?.let {
                canvas.drawBitmap(it,null,RectF(left,top,left+side,top+side),overlayPaint)
            }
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

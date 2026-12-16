package com.locket.app.ui.screens

import com.locket.app.ui.components.locketPressScale

import androidx.compose.foundation.interaction.MutableInteractionSource

import com.locket.app.ui.components.rememberLocketStateColor
import com.locket.app.ui.components.locketSelectionBorder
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.graphics.Color
import com.locket.app.ui.theme.LocketYellow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlin.math.roundToInt

internal enum class CreativeCaptureMode(val label: String) {
    NORMAL("Thường"), BOOTH("Photobooth")
}
internal enum class PhotoEditorTool(val label: String) {
    FILTER("Bộ lọc"), ADJUST("Điều chỉnh"), FRAME("Khung ảnh"), STICKER("Sticker"),
    EFFECT("Hiệu ứng")
}

/** Compact visual surface; callers keep their larger touch targets. */
@Composable
internal fun PreviewControlSurface(content: @Composable BoxScope.() -> Unit) {
    Box(
        Modifier.size(32.dp).background(Color.Black.copy(alpha = .20f), CircleShape),
        contentAlignment = Alignment.Center,
        content = content
    )
}

@Composable
internal fun CreativeToolsButton(active: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier.size(42.dp)) {
        PreviewControlSurface {
            Icon(Icons.Default.AutoFixHigh, contentDescription = "Công cụ",
                tint = if (!enabled) Color.White.copy(alpha = .4f) else if (active) LocketYellow else Color.White,
                modifier = Modifier.size(21.dp))
        }
    }
}

@Composable
internal fun BoothPreviewDialog(
    template: BoothTemplate,
    frames: List<Bitmap>,
    filling: Bitmap?,
    templatePreview: Bitmap?,
    onDismiss: () -> Unit
) {
    // Decode a sharper overlay only while the enlarged preview is visible.
    val context = LocalContext.current
    val detailedPreview by produceState<Bitmap?>(null, template) {
        value = null
        var unpublished: Bitmap? = null
        try {
            withContext(Dispatchers.IO) { unpublished = template.decode(context, 4) }
            value = unpublished
            unpublished = null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the already decoded guide if the detailed overlay is unavailable.
        } finally {
            unpublished?.recycle()
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Xem trước", style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold)
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Đóng")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Spacer(Modifier.fillMaxWidth().aspectRatio(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .semantics { contentDescription = "Xem trước Photobooth: ${frames.size}/${template.cells.size} ảnh" }
                    .boothPreview(template, frames, filling, { 1f }, detailedPreview ?: templatePreview))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreativeCaptureDialog(timer: Int,
    look: CameraLook, template: BoothTemplate?,
    onLookChange: (CameraLook) -> Unit,
    onTimerChange: (Int) -> Unit, onTemplateChange: (BoothTemplate?) -> Unit,
    onDismiss: () -> Unit) {
    var adjustment by remember { mutableIntStateOf(0) }
    val context=LocalContext.current
    val hasBoothFrames=remember(context) { hasBoothCatalog(context) }
    val maxToolsHeight = minOf(400.dp, (LocalConfiguration.current.screenHeightDp * .65f).dp)
    ModalBottomSheet(onDismissRequest = onDismiss, scrimColor = Color.Transparent,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(max = maxToolsHeight)
            .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.SpaceBetween) {
                Text("Công cụ",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                TextButton(onClick={onLookChange(CameraLook())}) { Text("Đặt lại",color=LocketYellow) }
            }
            if(hasBoothFrames) {
                BoothTemplatePicker(template, onTemplateChange)
                HorizontalDivider()
            }
            Text("Bộ lọc",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            val filterSymbols=remember { listOf("◯","💎","☀️","❄️","🌤️","🌸","📷","🎞️","◐","◼") }
            CameraOptionsRow {
                CameraColorPreset.entries.forEach { preset ->
                    CameraCircleOption(preset.label,filterSymbols[preset.ordinal],look.preset==preset) {
                        onLookChange(look.copy(preset=preset))
                    }
                }
            }
            HorizontalDivider()
            Text("Chỉnh sửa",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            val names=remember { listOf("Độ sáng","Tương phản","Bão hòa","Nhiệt độ","Sắc thái") }
            val symbols=remember { listOf("☀️","◐","🎨","🌡️","💧") }
            val values=listOf(look.exposure,look.contrast,look.saturation,look.warmth,look.tint)
            CameraOptionsRow {
                names.indices.forEach { index ->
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
            CameraOptionsRow {
                LiveCameraEffect.entries.forEach { effect ->
                    CameraCircleOption(effect.label,effect.symbol,look.effect==effect) {
                        onLookChange(look.copy(effect=effect))
                    }
                }
            }
            HorizontalDivider()
            Text("Hẹn giờ chụp",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            val timerOptions = remember { listOf(0,3,5,10) }
            CameraOptionsRow {
                timerOptions.forEach { value ->
                    CameraCircleOption(if(value==0)"Tắt" else "${value} giây",
                        if(value==0)"🚫" else "${value}s",timer==value) { onTimerChange(value) }
                }
            }
        }
        Spacer(Modifier.height(12.dp).navigationBarsPadding())
    }
}

// These groups are small and fixed; avoid nested lazy subcomposition on scroll.
@Composable
private fun CameraOptionsRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun CameraCircleOption(label:String,symbol:String,selected:Boolean,onClick:()->Unit) {
    val foreground by rememberLocketStateColor(if(selected)LocketYellow else MaterialTheme.colorScheme.onSurfaceVariant)
    val press = remember { MutableInteractionSource() }
    Column(Modifier.width(74.dp).selectable(selected=selected, interactionSource=press, indication=null, onClick=onClick),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(58.dp).locketPressScale(press).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
            .locketSelectionBorder(selected, CircleShape, LocketYellow, Color.Transparent, 2.dp, 0.dp),
            contentAlignment=Alignment.Center) {
            Text(symbol,fontSize=25.sp)
        }
        Text(label,color=foreground,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal,
            style=MaterialTheme.typography.labelSmall,maxLines=1,overflow=TextOverflow.Ellipsis,
            textAlign=TextAlign.Center)
    }
}

internal fun creativeSquare(source: Bitmap, limit: Int, flip: Boolean, look: CameraLook = CameraLook()): Bitmap {
    val side = minOf(source.width, source.height)
    val size = minOf(side, limit)
    val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (look.active) paint.colorFilter = look.colorFilter()
        canvas.save()
        if (flip) { canvas.translate(size.toFloat(), 0f); canvas.scale(-1f, 1f) }
        drawCrop(canvas, source, RectF(0f, 0f, size.toFloat(), size.toFloat()), Rect(), paint)
        canvas.restore()
        // Preserve the original output-space effect after crop/mirror.
        drawCameraEffectOverlay(canvas, size.toFloat(), size.toFloat(), look.effect)
        return out
    } catch (e: Throwable) { out.recycle(); throw e }
}

private fun drawCrop(canvas: Canvas, bitmap: Bitmap, target: RectF, source: Rect, paint: Paint) {
    val ratio = target.width() / target.height()
    val srcRatio = bitmap.width.toFloat() / bitmap.height
    val w = if (srcRatio > ratio) (bitmap.height * ratio).roundToInt() else bitmap.width
    val h = if (srcRatio < ratio) (bitmap.width / ratio).roundToInt() else bitmap.height
    val left = (bitmap.width - w) / 2
    val top = (bitmap.height - h) / 2
    source.set(left, top, left+w, top+h)
    canvas.drawBitmap(bitmap, source, target, paint)
}

// One normalized geometry for the empty guide and final export.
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
        val source = Rect()
        val rect = RectF()
        val photoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        template.cells.forEach { cell ->
            rect.set(cell.x*side, cell.y*side, (cell.x+cell.w)*side, (cell.y+cell.h)*side)
            canvas.save()
            canvas.clipRect(rect)
            drawCrop(canvas,frames[cell.shot],rect,source,photoPaint)
            canvas.restore()
        }
        rect.set(0f,0f,side,side)
        canvas.drawBitmap(overlay,null,rect,Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    } catch(e:Throwable){out.recycle();throw e}
}

/** Small interactive guide; only its card accepts taps, never the surrounding viewfinder. */
@Composable
internal fun BoothCaptureGuide(
    template: BoothTemplate,
    frames: List<Bitmap>,
    filling: Bitmap?,
    progress: () -> Float,
    modifier: Modifier = Modifier,
    templatePreview: Bitmap? = null,
    onPreview: (() -> Unit)? = null
) {
    BoxWithConstraints(modifier) {
        val sideDp = minOf(64.dp, maxWidth * .16f, maxHeight * .22f)
        Spacer(Modifier.align(Alignment.BottomStart)
            .padding(start = 20.dp, bottom = 20.dp)
            .size(sideDp)
            .clip(RoundedCornerShape(10.dp))
            .then(if (onPreview != null) Modifier.clickable(onClickLabel = "Xem trước Photobooth", onClick = onPreview) else Modifier)
            .semantics { contentDescription = "Photobooth: ${frames.size}/${template.cells.size} ảnh" }
            .boothPreview(template, frames, filling, progress, templatePreview))
    }
}

// Shared cached drawing geometry for the small guide and the enlarged dialog.
private fun Modifier.boothPreview(
    template: BoothTemplate,
    frames: List<Bitmap>,
    filling: Bitmap?,
    progress: () -> Float,
    templatePreview: Bitmap?
): Modifier = drawWithCache {
    val cells = template.cells
    val side = size.minDimension
    val left = 0f
    val top = 0f
    val card = RectF(left, top, left+side, top+side)
    val corner = 10.dp.toPx().coerceAtMost(side / 2f)
    val clip = Path().apply { addRoundRect(card, corner, corner, Path.Direction.CW) }
    val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.WHITE }
    val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffdddddd.toInt() }
    val overlayPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    val photoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    // Cache slot and crop geometry. During fill, only the new photo's opacity changes.
    val slots = cells.map { cell ->
        val rect = cell.rect(left, top, side)
        val image = frames.getOrNull(cell.shot) ?: filling.takeIf { cell.shot == frames.size }
        val crop = image?.let { bitmap ->
            val ratio = rect.width() / rect.height()
            val srcRatio = bitmap.width.toFloat() / bitmap.height
            val w = if (srcRatio > ratio) (bitmap.height * ratio).roundToInt() else bitmap.width
            val h = if (srcRatio < ratio) (bitmap.width / ratio).roundToInt() else bitmap.height
            val x = (bitmap.width - w) / 2
            val y = (bitmap.height - h) / 2
            Rect(x, y, x+w, y+h)
        }
        Triple(cell.shot, rect, image to crop)
    }
    onDrawBehind {
        if (side > 1f) drawIntoCanvas { target ->
            val canvas = target.nativeCanvas
            val t = if (filling != null) progress().coerceIn(0f, 1f) else 1f
            val fillAlpha = ((1f - (1f-t)*(1f-t))*255).roundToInt()
            canvas.save()
            canvas.clipPath(clip)
            canvas.drawRoundRect(card, corner, corner, cardPaint)
            slots.forEach { (shot, rect, photo) ->
                val (image, crop) = photo
                if (image != null && crop != null) {
                    val isFilling = filling != null && shot == frames.size
                    if (isFilling) canvas.drawRect(rect, emptyPaint)
                    photoPaint.alpha = if (isFilling) fillAlpha else 255
                    canvas.drawBitmap(image, crop, rect, photoPaint)
                } else canvas.drawRect(rect, emptyPaint)
            }
            templatePreview?.let { canvas.drawBitmap(it, null, card, overlayPaint) }
            canvas.restore()
        }
    }
}

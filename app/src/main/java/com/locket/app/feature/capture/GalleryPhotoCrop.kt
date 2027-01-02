package com.locket.app.feature.capture

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.theme.LocketXYellow

internal data class GalleryCropSource(val bitmap: Bitmap, val original: ByteArray?, val image: GalleryImage? = null)

internal data class SquareCrop(val x: Int, val y: Int, val side: Int)

internal fun squareCrop(bitmap: Bitmap, center: Offset, zoom: Float): SquareCrop {
    val side = (minOf(bitmap.width, bitmap.height) / zoom).roundToInt()
        .coerceIn(1, minOf(bitmap.width, bitmap.height))
    return SquareCrop(
        (center.x - side / 2f).roundToInt().coerceIn(0, bitmap.width - side),
        (center.y - side / 2f).roundToInt().coerceIn(0, bitmap.height - side),
        side
    )
}

/** Shared viewport for gallery review; coordinates stay in oriented editor pixels. */
internal class GalleryReviewCropState(val bitmap: Bitmap) {
    private val initialCenter = Offset(bitmap.width / 2f, bitmap.height / 2f)
    private val minSide = minOf(bitmap.width, bitmap.height).toFloat()
    private var center by mutableStateOf(initialCenter)
    private var zoom by mutableFloatStateOf(1f)
    val crop: SquareCrop get() = squareCrop(bitmap, center, zoom)
    var adjusting by mutableStateOf(false)
        private set

    fun gestures(enabled: Boolean): Modifier = if (!enabled) Modifier else Modifier.pointerInput(this) {
        try {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var pastSlop = false
                var panTotal = Offset.Zero
                var zoomTotal = 1f
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed }) break
                    val pan = event.calculatePan()
                    val factor = event.calculateZoom()
                    val centroid = event.calculateCentroid(useCurrent = false)
                    if (!pastSlop) {
                        panTotal += pan
                        zoomTotal *= factor
                        val zoomMotion = kotlin.math.abs(1f - zoomTotal) * event.calculateCentroidSize(useCurrent = false)
                        pastSlop = panTotal.getDistance() > viewConfiguration.touchSlop || zoomMotion > viewConfiguration.touchSlop
                    }
                    if (pastSlop) {
                        adjusting = true
                        val viewport = size.width.toFloat().coerceAtLeast(1f)
                        val next = (zoom * (factor.takeIf { it.isFinite() && it > 0f } ?: 1f)).coerceIn(1f, 5f)
                        val oldSide = minSide / zoom
                        val newSide = minSide / next
                        if (centroid.x.isFinite() && centroid.y.isFinite()) {
                            val focal = Offset(centroid.x / viewport - .5f, centroid.y / viewport - .5f)
                            val moved = center + focal * (oldSide - newSide) - pan * (newSide / viewport)
                            val half = newSide / 2f
                            center = Offset(moved.x.coerceIn(half, (bitmap.width - half).coerceAtLeast(half)),
                                moved.y.coerceIn(half, (bitmap.height - half).coerceAtLeast(half)))
                            zoom = next
                        }
                        event.changes.forEach { if (it.position != it.previousPosition) it.consume() }
                    }
                } while (event.changes.any { it.pressed })
                adjusting = false
            }
        } finally { adjusting = false }
    }

    fun reset() { center = initialCenter; zoom = 1f }
}

@Composable
internal fun GalleryReviewCropFrame(state: GalleryReviewCropState, prepared: Bitmap?, modifier: Modifier = Modifier) {
    val image = remember(state.bitmap) { state.bitmap.asImageBitmap() }
    val preparedImage = remember(prepared) { prepared?.asImageBitmap() }
    Canvas(modifier) {
        val crop = state.crop
        val dst = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))
        if (preparedImage != null && !state.adjusting) {
            drawImage(preparedImage, dstSize = dst)
        } else {
            drawImage(image, srcOffset = IntOffset(crop.x, crop.y), srcSize = IntSize(crop.side, crop.side), dstSize = dst)
        }
    }
}

/** The displayed square and the exported square use the same source-pixel rectangle. */
@Composable
internal fun GalleryPhotoCropDialog(
    source: GalleryCropSource,
    onDismiss: () -> Unit,
    onConfirm: (GalleryCropSource) -> Unit
) {
    val bitmap = source.bitmap
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val initialCenter = remember(bitmap) { Offset(bitmap.width / 2f, bitmap.height / 2f) }
    val minSide = minOf(bitmap.width, bitmap.height).toFloat()
    var center by remember(bitmap) { mutableStateOf(initialCenter) }
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var busy by remember(bitmap) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val currentCrop = squareCrop(bitmap, center, zoom)

    Dialog(onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding()) {
            val cropSize = minOf(maxWidth, (maxHeight - 150.dp).coerceAtLeast(1.dp))
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 18.dp)) {
                    IconButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.align(Alignment.CenterStart)) {
                        Icon(Icons.Default.Close, "Đóng", tint = Color.White)
                    }
                    Text("Chọn vùng ảnh", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.Center))
                    IconButton(onClick = { center = initialCenter; zoom = 1f }, enabled = !busy,
                        modifier = Modifier.align(Alignment.CenterEnd)) {
                        Icon(Icons.Default.Refresh, "Đặt lại", tint = Color.White)
                    }
                }
                Spacer(Modifier.weight(1f))
                Canvas(Modifier.size(cropSize).clip(RoundedCornerShape(46.dp)).background(Color(0xFF202023))
                    .pointerInput(bitmap, busy) {
                        if (busy) return@pointerInput
                        detectTransformGestures { centroid, pan, gestureZoom, _ ->
                            val viewport = size.width.toFloat().coerceAtLeast(1f)
                            val factor = gestureZoom.takeIf { it.isFinite() && it > 0f } ?: 1f
                            val next = (zoom * factor).coerceIn(1f, 5f)
                            val oldSide = minSide / zoom
                            val newSide = minSide / next
                            val focal = Offset(centroid.x / viewport - 0.5f, centroid.y / viewport - 0.5f)
                            val moved = center + focal * (oldSide - newSide) - pan * (newSide / viewport)
                            val half = newSide / 2f
                            center = Offset(moved.x.coerceIn(half, (bitmap.width - half).coerceAtLeast(half)),
                                moved.y.coerceIn(half, (bitmap.height - half).coerceAtLeast(half)))
                            zoom = next
                        }
                    }) {
                    val crop = squareCrop(bitmap, center, zoom)
                    drawImage(image, srcOffset = IntOffset(crop.x, crop.y), srcSize = IntSize(crop.side, crop.side),
                        dstOffset = IntOffset.Zero, dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1),
                            size.height.roundToInt().coerceAtLeast(1)))
                }
                Spacer(Modifier.height(14.dp))
                Text("Thu phóng và kéo để chọn vùng ảnh", fontSize = 14.sp, color = Color.White.copy(alpha = 0.55f))
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = {
                        val crop = currentCrop
                        busy = true
                        scope.launch {
                            try {
                                val unchanged = crop.x == 0 && crop.y == 0 && crop.side == bitmap.width && crop.side == bitmap.height
                                val result = if (unchanged) source else withContext(Dispatchers.Default) {
                                    GalleryCropSource(Bitmap.createBitmap(bitmap, crop.x, crop.y, crop.side, crop.side), null)
                                }
                                onConfirm(result)
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (e: Exception) {
                                com.locket.app.designsystem.components.reportFailure(e.message ?: "Không cắt được ảnh")
                            } finally { busy = false }
                        }
                    },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow, contentColor = Color.Black),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).height(48.dp)
                ) { Text("Tiếp tục", fontWeight = FontWeight.Bold, fontSize = 17.sp) }
            }
        }
    }
}

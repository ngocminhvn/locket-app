package com.locket.app.feature.friends

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Icon
import kotlinx.coroutines.delay
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.NotFoundException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.locket.app.core.network.InviteLink
import com.locket.app.designsystem.theme.LocketXYellow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun InviteScanner(onBack: () -> Unit, onLink: (InviteLink) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) permission.launch(Manifest.permission.CAMERA) }
    val deliver by rememberUpdatedState(onLink)
    var invalid by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(invalid) {
        if (invalid) {
            delay(1800)
            invalid = false
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text("Quét mã QR", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp)
        if (allowed && !failed) {
            val preview = remember { PreviewView(context).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
            } }
            Box(Modifier.widthIn(max = 380.dp).fillMaxWidth().aspectRatio(1f)
                .clip(RoundedCornerShape(32.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
                AndroidView(factory = { preview }, modifier = Modifier.matchParentSize())
                ScanFrame(Modifier.matchParentSize())
                if (!ready) CircularProgressIndicator(color = LocketXYellow)
                if (invalid) Text("Mã QR không hợp lệ", color = Color.White, fontSize = 16.sp,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.8f), RoundedCornerShape(24.dp))
                        .padding(horizontal = 16.dp, vertical = 10.dp))
            }
            DisposableEffect(lifecycle, preview) {
                val camera = LifecycleCameraController(context)
                val worker = Executors.newSingleThreadExecutor()
                val main = ContextCompat.getMainExecutor(context)
                val stopped = AtomicBoolean()
                var last = -1000L
                val reader = QRCodeReader()
                var pixels = ByteArray(0)
                var first = true
                camera.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
                camera.setImageAnalysisAnalyzer(worker) { frame ->
                    try {
                        val now = SystemClock.elapsedRealtime()
                        if (!stopped.get() && now - last >= 160L) {
                            last = now
                            if (first) {
                                first = false
                                main.execute { if (!stopped.get()) ready = true }
                            }
                            val side = minOf(frame.width, frame.height)
                            if (pixels.size != side * side) pixels = ByteArray(side * side)
                            val raw = reader.decodeFrame(frame, pixels, side)
                            val link = InviteLink.parse(raw, allowWrapper = false)
                            main.execute {
                                if (!stopped.get()) {
                                    if (link == null) invalid = true
                                    else if (stopped.compareAndSet(false, true)) deliver(link)
                                }
                            }
                        }
                    } catch (_: ReaderException) {
                        // No readable QR in this frame.
                    } finally {
                        frame.close()
                    }
                }
                try {
                    preview.controller = camera
                    camera.bindToLifecycle(lifecycle)
                } catch (_: IllegalStateException) {
                    failed = true
                }
                onDispose {
                    stopped.set(true)
                    camera.clearImageAnalysisAnalyzer()
                    preview.controller = null
                    camera.unbind()
                    worker.shutdown()
                }
            }
            LaunchedEffect(preview, ready) {
                if (!ready) {
                    delay(8000)
                    if (!ready) failed = true
                }
            }
        } else {
            TextButton(onClick = {
                if (failed) {
                    ready = false
                    failed = false
                } else permission.launch(Manifest.permission.CAMERA)
            }) {
                Text(if (failed) "Thử mở lại camera" else "Cho phép dùng camera", color = LocketXYellow)
            }
        }
        Button(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow, contentColor = Color.Black)) {
            Icon(Icons.Default.QrCode, null, Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text("Mã QR của tôi", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun ScanFrame(modifier: Modifier) {
    Canvas(modifier) {
        val edge = size.minDimension * 0.10f
        val radius = 22.dp.toPx().coerceAtMost(edge)
        val length = size.minDimension * 0.14f
        val stroke = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
        repeat(4) { index ->
            rotate(index * 90f) {
                drawRect(Color.Black.copy(alpha = 0.45f), Offset(edge, 0f), Size(size.width - edge, edge))
                drawArc(LocketXYellow, 180f, 90f, false, Offset(edge, edge),
                    Size(radius * 2, radius * 2), style = stroke)
                drawLine(LocketXYellow, Offset(edge + radius, edge), Offset(edge + length, edge), stroke.width, StrokeCap.Round)
                drawLine(LocketXYellow, Offset(edge, edge + radius), Offset(edge, edge + length), stroke.width, StrokeCap.Round)
            }
        }
    }
}

// Match the square FILL_CENTER preview. ZXing reads luminance directly and handles rotation.
private fun QRCodeReader.decodeFrame(frame: ImageProxy, bytes: ByteArray, side: Int): String {
    val y = frame.planes[0]
    val buffer = y.buffer.duplicate()
    val width = frame.width
    val height = frame.height
    if (y.pixelStride != 1 || y.rowStride < width || buffer.remaining() < (height - 1) * y.rowStride + width)
        throw NotFoundException.getNotFoundInstance()
    val start = buffer.position() + ((height - side) / 2) * y.rowStride + (width - side) / 2
    for (row in 0 until side) {
        buffer.position(start + row * y.rowStride)
        buffer.get(bytes, row * side, side)
    }
    val source = PlanarYUVLuminanceSource(bytes, side, side, 0, 0, side, side, false)
    return decode(BinaryBitmap(HybridBinarizer(source))).text
}

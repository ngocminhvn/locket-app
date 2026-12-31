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
    var hint by remember { mutableStateOf("Đưa mã QR Locket vào khung hình") }
    Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (allowed) {
            val preview = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
            AndroidView(factory = { preview }, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
            DisposableEffect(lifecycle, preview) {
                val camera = LifecycleCameraController(context)
                val worker = Executors.newSingleThreadExecutor()
                val main = ContextCompat.getMainExecutor(context)
                val stopped = AtomicBoolean()
                var last = -1000L
                val reader = QRCodeReader()
                camera.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
                camera.setImageAnalysisAnalyzer(worker) { frame ->
                    try {
                        val now = SystemClock.elapsedRealtime()
                        if (!stopped.get() && now - last >= 250L) {
                            last = now
                            val raw = reader.decodeFrame(frame)
                            val link = InviteLink.parse(raw, allowWrapper = false)
                            main.execute {
                                if (!stopped.get()) {
                                    if (link == null) hint = "Mã này không phải lời mời Locket"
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
                    hint = "Không mở được camera. Hãy thử lại."
                }
                onDispose {
                    stopped.set(true)
                    camera.clearImageAnalysisAnalyzer()
                    preview.controller = null
                    camera.unbind()
                    worker.shutdown()
                }
            }
            Text(hint, color = Color.White, modifier = Modifier.padding(top = 14.dp))
        } else {
            TextButton(onClick = { permission.launch(Manifest.permission.CAMERA) }) {
                Text("Cho phép dùng camera", color = LocketXYellow)
            }
        }
        TextButton(onClick = onBack) { Text("Mã QR của tôi", color = LocketXYellow) }
    }
}

private fun QRCodeReader.decodeFrame(frame: ImageProxy): String {
    val y = frame.planes[0]
    val buffer = y.buffer.duplicate()
    val width = frame.width
    val height = frame.height
    if (y.pixelStride != 1 || y.rowStride < width || buffer.remaining() < (height - 1) * y.rowStride + width)
        throw NotFoundException.getNotFoundInstance()
    val bytes = ByteArray(width * height)
    val start = buffer.position()
    for (row in 0 until height) {
        buffer.position(start + row * y.rowStride)
        buffer.get(bytes, row * width, width)
    }
    val source = PlanarYUVLuminanceSource(bytes, width, height, 0, 0, width, height, false)
    return decode(BinaryBitmap(HybridBinarizer(source))).text
}

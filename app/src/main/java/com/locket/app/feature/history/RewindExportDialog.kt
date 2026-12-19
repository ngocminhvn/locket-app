package com.locket.app.feature.history

import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.YearMonth
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.theme.LocketXYellow

@Composable
internal fun RewindExportDialog(moments: List<Moment>, month: YearMonth, speed: Float, imageDurationMs: Long, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selection = remember { moments.toList() }
    val rate = remember { speed }
    val duration = remember { imageDurationMs }
    val filename = "LocketX_Rewind_${month}.mp4"
    var output by remember { mutableStateOf<File?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val savePicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        val file = output
        if (uri != null && file != null) {
            saving = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            file.inputStream().use { it.copyTo(out) }
                        } ?: error("Không mở được tệp đích")
                    }
                    saved = true
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.localizedMessage ?: "Không lưu được video" }
                finally { saving = false }
            }
        }
    }
    LocketXDialog(
        onDismissRequest = { if (!busy && !saving) onDismiss() },
        title = { Text("Xuất Rewind") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${selection.size} Locket · ${(duration / 1000f).toString().replace('.', ',')}s/ảnh · video ${rate}×")
                Text("Video MP4 vuông 720p, không nhạc nền hoặc âm thanh gốc. Chỉ xuất nội dung ảnh/video, không ghép caption.")
                if (busy) {
                    LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(), color = LocketXYellow)
                    Text("Đang tạo video… ${(progress * 100).toInt()}%")
                }
                if (saving) Text("Đang lưu…")
                if (output != null) Text(if (saved) "Đã lưu video" else "Video đã sẵn sàng")
                error?.let { com.locket.app.designsystem.components.FailureDetails(it, color = MaterialTheme.colorScheme.error) }
                output?.let { file ->
                    TextButton(enabled = !saving, onClick = {
                        try {
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
                            val send = Intent(Intent.ACTION_SEND).setType("video/mp4")
                                .putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                .apply { clipData = ClipData.newUri(context.contentResolver, filename, uri) }
                            context.startActivity(Intent.createChooser(send, "Chia sẻ Rewind"))
                        } catch (e: Exception) { error = e.localizedMessage ?: "Không chia sẻ được video" }
                    }) { Text("Chia sẻ") }
                }
            }
        },
        confirmButton = {
            if (output != null) DialogAction(enabled = !saving, onClick = {
                error = null
                savePicker.launch(filename)
            }) { Text("Lưu video") }
            else DialogAction(enabled = !busy && selection.size >= 2, onClick = {
                busy = true
                error = null
                progress = 0f
                job = scope.launch {
                    try {
                        output = RewindVideoExporter.export(context, selection, rate, duration) { progress = it }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.localizedMessage ?: "Không tạo được video" }
                    finally { busy = false }
                }
            }) { Text("Tạo video") }
        },
        dismissButton = {
            DialogAction(secondary = true, enabled = !saving, onClick = {
                if (busy) job?.cancel() else onDismiss()
            }) { Text(if (busy) "Hủy xuất" else "Đóng") }
        }
    )
}

package com.locket.app.feature.camera

import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.DynamicRange
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Recorder
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.locket.app.designsystem.theme.LocketXOnYellow
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.feature.upload.VideoUploadSettings

// Local camera preferences: independent of the authenticated account, with real
// device capability checks. Defaults preserve the existing capture behaviour.
internal data class CameraPreferences(
    val mirror: Boolean = true,
    val selfieFlash: Boolean = false,
    val lowLight: Boolean = false,
    val stabilization: Boolean = false,
    val videoHdr: Boolean = false,
    val extension: Int = ExtensionMode.NONE,
    val highQualityPhoto: Boolean = false,
    val showPhotoInfo: Boolean = false,
    val engine: CameraEnginePreference = CameraEnginePreference.CAMERAX
)

internal fun cameraPrefs(context: Context) = context.applicationContext.getSharedPreferences("camera_settings", Context.MODE_PRIVATE)

internal fun readCameraPreferences(context: Context): CameraPreferences {
    val p = cameraPrefs(context)
    return CameraPreferences(
        mirror = p.getBoolean("mirror", true),
        selfieFlash = p.getBoolean("selfie_flash", false),
        lowLight = p.getBoolean("low_light", false),
        stabilization = p.getBoolean("stabilization", false),
        videoHdr = p.getBoolean("video_hdr", false),
        extension = p.getInt("extension", ExtensionMode.NONE),
        highQualityPhoto = p.getBoolean("high_quality_photo", false),
        showPhotoInfo = p.getBoolean("show_photo_info", false),
        engine = CameraEnginePreference.fromStoredValue(
            runCatching { p.getString("camera_engine", null) }.getOrNull()
        )
    )
}

internal fun saveCameraPreferences(context: Context, value: CameraPreferences) {
    cameraPrefs(context).edit().putBoolean("mirror", value.mirror)
        .putBoolean("selfie_flash", value.selfieFlash).remove("quality")
        .putBoolean("low_light", value.lowLight).putBoolean("stabilization", value.stabilization)
        .putBoolean("video_hdr", value.videoHdr).putInt("extension", value.extension)
        .putBoolean("high_quality_photo", value.highQualityPhoto)
        .putBoolean("show_photo_info", value.showPhotoInfo)
        .putString("camera_engine", value.engine.storedValue).apply()
}

@Composable
internal fun rememberCameraPreferences(): State<CameraPreferences> {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { cameraPrefs(context) }
    val state = remember(prefs) { mutableStateOf(readCameraPreferences(context)) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            state.value = readCameraPreferences(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        state.value = readCameraPreferences(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return state
}

internal val cameraExtensionOptions = listOf(
    ExtensionMode.HDR to "HDR",
    ExtensionMode.NIGHT to "Chụp ban đêm",
    ExtensionMode.BOKEH to "Xóa phông",
    ExtensionMode.FACE_RETOUCH to "Làm đẹp khuôn mặt",
    ExtensionMode.AUTO to "Chế độ tự động"
)

internal data class CameraFeatureSupport(
    val front: Boolean, val lowLight: Boolean, val stabilization: Boolean,
    val videoHdr: Boolean, val extensions: Set<Int>, val extensionQueryOk: Boolean
)

@Composable
internal fun CameraSettingsDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val settings by rememberCameraPreferences()
    var experimentalVideo by remember { mutableStateOf(com.locket.app.feature.upload.VideoUploadSettings.enabled(context)) }
    var support by remember { mutableStateOf<CameraFeatureSupport?>(null) }
    var nativeSupport by remember { mutableStateOf<NativeCameraSettingsSupport?>(null) }
    LaunchedEffect(Unit) {
        try {
            nativeSupport = withContext(Dispatchers.IO) { queryNativeCameraSettingsSupport(context) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { nativeSupport = null }
        try {
            val provider = withContext(Dispatchers.IO) { ProcessCameraProvider.getInstance(context).get() }
            val selectors = listOf(CameraSelector.DEFAULT_FRONT_CAMERA, CameraSelector.DEFAULT_BACK_CAMERA)
                .filter { provider.hasCamera(it) }
            val infos = selectors.map { provider.getCameraInfo(it) }
            val manager = try {
                withContext(Dispatchers.IO) { ExtensionsManager.getInstanceAsync(context, provider).get() }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
            support = CameraFeatureSupport(
                front = CameraSelector.DEFAULT_FRONT_CAMERA in selectors,
                lowLight = infos.any { it.isLowLightBoostSupported },
                stabilization = infos.any { Preview.getPreviewCapabilities(it).isStabilizationSupported },
                videoHdr = infos.any { DynamicRange.HLG_10_BIT in Recorder.getVideoCapabilities(it).supportedDynamicRanges },
                extensions = cameraExtensionOptions.map { it.first }.filter { mode ->
                    manager != null && selectors.any { selector -> manager.isExtensionAvailable(selector, mode) }
                }.toSet(),
                extensionQueryOk = manager != null
            )
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { support = null }
    }
    fun save(value: CameraPreferences) = saveCameraPreferences(context, value)
    val caps = support
    val native = settings.engine == CameraEnginePreference.CAMERA2
    val frontSupported = if (native) nativeSupport?.front else caps?.front
    val lowLightSupported = if (native) nativeSupport?.lowLight else caps?.lowLight
    val stabilizationSupported = if (native) nativeSupport?.stabilization else caps?.stabilization
    val effectiveExtension = if (native && nativeSupport?.extensions?.contains(settings.extension) != true)
        ExtensionMode.NONE else settings.extension
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val maxPanelHeight = if (screenHeight < 480.dp) screenHeight * 0.9f
        else minOf(600.dp, screenHeight * 0.72f)
    LocketXDialog(
        panelModifier = Modifier.heightIn(max = maxPanelHeight),
        onDismissRequest = onClose,
        title = { Text("Cài đặt Camera", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                CameraEngineOptions(settings.engine) {
                    save(settings.copy(engine = it))
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Color.White.copy(alpha = 0.15f))
                CameraOption("Hiển thị thông tin ảnh", null, settings.showPhotoInfo, true) {
                    save(settings.copy(showPhotoInfo = it))
                }
                CameraOption("Lật ảnh selfie", null, settings.mirror, true) {
                    save(settings.copy(mirror = it))
                }
                CameraOption("Flash màn hình", null, settings.selfieFlash, frontSupported == true) {
                    save(settings.copy(selfieFlash = it))
                }
                CameraOption("Tăng sáng khi thiếu sáng", null, settings.lowLight, lowLightSupported == true) {
                    save(settings.copy(lowLight = it))
                }
                CameraOption("Chống rung xem trước", null, settings.stabilization, stabilizationSupported == true) {
                    save(settings.copy(stabilization = it))
                }
                CameraOption("Video HDR", null, settings.videoHdr, !native && caps?.videoHdr == true) {
                    save(settings.copy(videoHdr = it))
                }
                CameraOption("Tối ưu tải video (thử nghiệm)", null, experimentalVideo, true) {
                    com.locket.app.feature.upload.VideoUploadSettings.set(context, it)
                    experimentalVideo = it
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Color.White.copy(alpha = 0.15f))
                Text("Chế độ xử lý ảnh", color = LocketXYellow, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                CameraOption("Chụp nhanh", null,
                    effectiveExtension == ExtensionMode.NONE && !settings.highQualityPhoto, true) { enabled ->
                    if (enabled) save(settings.copy(extension = ExtensionMode.NONE, highQualityPhoto = false))
                }
                CameraOption("Chất lượng cao", null,
                    effectiveExtension == ExtensionMode.NONE && settings.highQualityPhoto, true) { enabled ->
                    save(settings.copy(extension = ExtensionMode.NONE, highQualityPhoto = enabled))
                }
                cameraExtensionOptions.forEach { (mode, title) ->
                    val supported = if (native) nativeSupport?.extensions?.contains(mode) == true
                        else caps?.extensionQueryOk == true && mode in caps.extensions
                    CameraOption(title, null, effectiveExtension == mode, supported) { enabled ->
                        save(settings.copy(extension = if (enabled) mode else ExtensionMode.NONE, highQualityPhoto = false))
                    }
                }
            }
        },
        confirmButton = { DialogAction(onClick = onClose) { Text("Xong") } }
    )
}

// Call from CameraSettingsDialog only when both production backends are wired.
@Composable
internal fun CameraEngineOptions(
    selected: CameraEnginePreference,
    onSelect: (CameraEnginePreference) -> Unit
) {
    Text("Engine camera", color = LocketXYellow, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(CameraEnginePreference.CAMERAX to "CameraX", CameraEnginePreference.CAMERA2 to "Camera2")
            .forEach { (engine, title) ->
                Row(
                    Modifier.weight(1f).selectable(
                        interactionSource = null, indication = null,
                        selected = selected == engine,
                        onClick = { if (selected != engine) onSelect(engine) },
                        role = Role.RadioButton
                    ).heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = selected == engine, onClick = null,
                        colors = RadioButtonDefaults.colors(selectedColor = LocketXYellow))
                    Text(title, Modifier.padding(start = 8.dp), color = Color.White, fontSize = 15.sp)
                }
            }
    }
}

@Composable
internal fun CameraOption(title: String, subtitle: String?, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = if (subtitle == null) 0.dp else 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = if (enabled) Color.White else LocketXTextDim, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (subtitle != null) Text(subtitle, color = LocketXTextDim, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedThumbColor = LocketXOnYellow, checkedTrackColor = LocketXYellow))
    }
}

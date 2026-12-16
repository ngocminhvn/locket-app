package com.locket.app.ui.screens

import com.locket.app.ui.components.locketPressScale

import androidx.compose.foundation.interaction.MutableInteractionSource

import com.locket.app.ui.components.rememberLocketSelection
import com.locket.app.ui.components.locketSelectionPresence
import com.locket.app.ui.components.locketSelectionBorder
import com.locket.app.ui.components.LocketAnimatedScreenDialog
import com.locket.app.ui.components.LocketVerticalModalBottomSheet

import com.locket.app.ui.components.rememberLocketStateColor

import com.locket.app.ui.theme.*

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.core.graphics.drawable.toBitmap
import coil3.imageLoader
import coil3.request.allowHardware
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.locket.app.widget.WidgetFrameRenderer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.ui.components.MediaAsyncImage
import com.locket.app.R
import com.locket.app.ui.LocketViewModel
import com.locket.app.widget.LocketWidgetUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal object AppearancePrefs {
    val icons = intArrayOf(R.mipmap.ic_launcher, R.drawable.custom_icon_1, R.drawable.custom_icon_2, R.drawable.custom_icon_3, R.drawable.custom_icon_4, R.drawable.custom_icon_5, R.drawable.custom_icon_6, R.drawable.custom_icon_7, R.drawable.custom_icon_8, R.drawable.custom_icon_9, R.drawable.custom_icon_10, R.drawable.custom_icon_11, R.drawable.custom_icon_12, R.drawable.custom_icon_13, R.drawable.custom_icon_14, R.drawable.custom_icon_15, R.drawable.custom_icon_16, R.drawable.custom_icon_17, R.drawable.custom_icon_18, R.drawable.custom_icon_19, R.drawable.custom_icon_20, R.drawable.custom_icon_21, R.drawable.custom_icon_22, R.drawable.custom_icon_23, R.drawable.custom_icon_24, R.drawable.custom_icon_25, R.drawable.custom_icon_26, R.drawable.custom_icon_27, R.drawable.custom_icon_28, R.drawable.custom_icon_29, R.drawable.custom_icon_30, R.drawable.custom_icon_31, R.drawable.custom_icon_32, R.drawable.custom_icon_33, R.drawable.custom_icon_34, R.drawable.custom_icon_35, R.drawable.custom_icon_36, R.drawable.custom_icon_37, R.drawable.custom_icon_38, R.drawable.custom_icon_39, R.drawable.custom_icon_40, R.drawable.custom_icon_41, R.drawable.custom_icon_42, R.drawable.custom_icon_43, R.drawable.custom_icon_44, R.drawable.custom_icon_45, R.drawable.custom_icon_46, R.drawable.custom_icon_47, R.drawable.custom_icon_48, R.drawable.custom_icon_49, R.drawable.custom_icon_50, R.drawable.custom_icon_51, R.drawable.custom_icon_52, R.drawable.custom_icon_53, R.drawable.custom_icon_54, R.drawable.custom_icon_55, R.drawable.custom_icon_56, R.drawable.custom_icon_57, R.drawable.custom_icon_58, R.drawable.custom_icon_59, R.drawable.custom_icon_60, R.drawable.custom_icon_61, R.drawable.custom_icon_62, R.drawable.custom_icon_63, R.drawable.custom_icon_64, R.drawable.custom_icon_65, R.drawable.custom_icon_66, R.drawable.custom_icon_67, R.drawable.custom_icon_68, R.drawable.custom_icon_69, R.drawable.custom_icon_70, R.drawable.custom_icon_71, R.drawable.custom_icon_72, R.drawable.custom_icon_73, R.drawable.custom_icon_74, R.drawable.custom_icon_75, R.drawable.custom_icon_76, R.drawable.custom_icon_77)
    // Grid order sorted by icon colour (hue); index still maps to LauncherIcon<index>.
    val displayOrder = intArrayOf(0, 2, 76, 74, 47, 26, 48, 27, 57, 22, 41, 67, 42, 69, 20, 64, 36, 5, 14, 37, 56, 65, 6, 55, 46, 30, 21, 60, 1, 62, 40, 9, 17, 72, 75, 32, 8, 43, 24, 39, 66, 16, 61, 11, 71, 18, 13, 51, 53, 45, 33, 73, 25, 68, 54, 12, 63, 15, 49, 28, 44, 29, 31, 50, 7, 59, 38, 70, 23, 3, 4, 34, 35, 58, 52, 77, 10, 19)
    val frames = WidgetFrameRenderer.names
    val themes = listOf("Mặc định", "Vàng", "Hồng", "Xanh dương", "Tím", "Xanh lá")
    private fun prefs(c: Context) = c.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    fun icon(c: Context) = prefs(c).getInt("icon", 0).coerceIn(0, icons.lastIndex)
    fun frame(c: Context) = prefs(c).getInt("frame", 0).coerceIn(0, frames.lastIndex)
    fun cameraTheme(c: Context) = prefs(c).getInt("camera", 0).coerceIn(0, themes.lastIndex)
    fun badge(c: Context) = prefs(c).getBoolean("badge", true)
    fun setBadge(c: Context, v: Boolean) { prefs(c).edit().putBoolean("badge", v).apply() }
    fun setFrame(c: Context, v: Int) { prefs(c).edit().putInt("frame", v).apply(); LocketWidgetUpdater.updateAll(c) }
    fun setCameraTheme(c: Context, v: Int) { prefs(c).edit().putInt("camera", v).apply() }
    fun cameraColors(index: Int): List<Color> = when(index) {
        1 -> listOf(Color(0xFF080704), Color(0xFF241A00))
        2 -> listOf(Color(0xFF520B2B), Color(0xFF6B2115))
        3 -> listOf(Color(0xFF051327), Color(0xFF104165))
        4 -> listOf(Color(0xFF1B0D2C), Color(0xFF42165F))
        5 -> listOf(Color(0xFF061F17), Color(0xFF0D432E))
        else -> listOf(LocketBlack, LocketBlack)
    }
    fun cameraBrush(index: Int): Brush = Brush.verticalGradient(cameraColors(index))
    // Manifest component names use the namespace, not an overridden applicationId.
    private const val launcherPrefix = "com.locket.app.LauncherIcon"

    private fun component(c: Context, index: Int) =
        ComponentName(c.packageName, launcherPrefix + index)

    @Suppress("DEPRECATION")
    private fun enabledLauncherIcons(c: Context): Set<Int> =
        c.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(c.packageName),
            0
        ).mapNotNull { resolved ->
            val name = resolved.activityInfo.name
            if (!name.startsWith(launcherPrefix)) null
            else name.removePrefix(launcherPrefix).toIntOrNull()?.takeIf { it in icons.indices }
        }.toSet()

    // Called only from foreground entry points, off the UI thread.
    // Recover a missing launcher target or clean up duplicate enabled aliases.
    @Synchronized
    fun launcherIcon(c: Context): Int {
        val saved = icon(c)
        val enabled = enabledLauncherIcons(c)
        val actual = if (saved in enabled) saved else enabled.minOrNull() ?: saved
        applyIcon(c, actual, enabled)
        return actual
    }

    @Synchronized
    fun setIcon(c: Context, index: Int) {
        require(index in icons.indices)
        applyIcon(c, index, enabledLauncherIcons(c))
    }

    private fun applyIcon(c: Context, index: Int, enabled: Set<Int>) {
        val pm = c.packageManager
        val enableTarget = index !in enabled
        val disableOthers = enabled.filter { it != index }
        val flags = PackageManager.DONT_KILL_APP

        if (enableTarget || disableOthers.isNotEmpty()) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                val changes = buildList {
                    if (enableTarget) add(PackageManager.ComponentEnabledSetting(
                        component(c, index), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, flags
                    ))
                    disableOthers.forEach { other ->
                        add(PackageManager.ComponentEnabledSetting(
                            component(c, other), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, flags
                        ))
                    }
                }
                pm.setComponentEnabledSettings(changes)
            } else {
                // Older Android: enable first, so a launcher target always exists.
                if (enableTarget) pm.setComponentEnabledSetting(
                    component(c, index), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, flags
                )
                disableOthers.forEach { other ->
                    pm.setComponentEnabledSetting(
                        component(c, other), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, flags
                    )
                }
            }
        }
        if (icon(c) != index) prefs(c).edit().putInt("icon", index).apply()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppearanceSheet(page: String, viewModel: LocketViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    if (page == "subscription") {
        FreeFeaturesScreen(onDismiss)
        return
    }
    val appContext = context.applicationContext
    val iconScope = rememberCoroutineScope()
    var icon by remember(context, page) { mutableIntStateOf(AppearancePrefs.icon(context)) }
    var iconBusy by remember(context, page) { mutableStateOf(page == "icon") }
    var iconVerified by remember(context, page) { mutableStateOf(false) }
    LaunchedEffect(appContext, page) {
        if (page != "icon") return@LaunchedEffect
        try {
            icon = withContext(Dispatchers.IO) { AppearancePrefs.launcherIcon(appContext) }
            iconVerified = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the saved selection and allow a manual retry.
            iconVerified = false
        } finally {
            iconBusy = false
        }
    }
    var frame by remember { mutableIntStateOf(AppearancePrefs.frame(context)) }
    var theme by remember { mutableIntStateOf(AppearancePrefs.cameraTheme(context)) }
    val pager = rememberPagerState(initialPage = theme) { AppearancePrefs.themes.size }
    LocketVerticalModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocketSheetBg, shape = RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f).navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            when (page) {
                "icon" -> {
                    AppearanceTitle("Choose app icon", "Chọn một biểu tượng ứng dụng tùy chỉnh cho Màn hình chính của bạn")
                    LazyVerticalGrid(columns = GridCells.Fixed(6), modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(AppearancePrefs.displayOrder.size, key = { AppearancePrefs.displayOrder[it] }) { pos ->
                            val i = AppearancePrefs.displayOrder[pos]
                            val press = remember { MutableInteractionSource() }
                            Column(Modifier.clickable(enabled = !iconBusy, interactionSource = press, indication = null) {
                                if (!iconBusy && (!iconVerified || icon != i)) {
                                    iconBusy = true
                                    iconScope.launch {
                                        try {
                                            withContext(Dispatchers.IO) { AppearancePrefs.setIcon(appContext, i) }
                                            icon = i
                                            iconVerified = true
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            iconVerified = false
                                            com.locket.app.ui.components.reportFailure("Không đổi được icon")
                                        } finally {
                                            iconBusy = false
                                        }
                                    }
                                }
                            }, horizontalAlignment = Alignment.CenterHorizontally) {
                                val previewModifier = Modifier.fillMaxWidth().aspectRatio(1f).locketPressScale(press).clip(RoundedCornerShape(15.dp))
                                if (i == 0) {
                                    val bitmap = remember(context) { context.getDrawable(AppearancePrefs.icons[0])?.toBitmap(144, 144)?.asImageBitmap() }
                                    if (bitmap != null) Image(bitmap, "Biểu tượng mặc định", previewModifier)
                                    else Box(previewModifier.background(LocketYellow))
                                } else Image(painterResource(AppearancePrefs.icons[i]), "Biểu tượng ${i + 1}", previewModifier)
                                Spacer(Modifier.height(8.dp)); AppearanceCheck(i == icon)
                            }
                        }
                    }
                }
                "widget" -> {
                    val moments by viewModel.moments.collectAsStateWithLifecycle()
                    val photo = moments.firstOrNull()
                    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
                    val systemSettings = remember(context, configuration) { WidgetFrameRenderer.settings(context) }
                    var start by remember { mutableIntStateOf(systemSettings.start) }
                    var end by remember { mutableIntStateOf(systemSettings.end) }
                    var thickness by remember { mutableIntStateOf(systemSettings.thickness) }
                    val settings = systemSettings.copy(start = start, end = end, thickness = thickness)
                    val previewPhoto by produceState<android.graphics.Bitmap?>(null, photo?.thumbnailUrl) {
                        value = null
                        val url = photo?.thumbnailUrl
                        if (!url.isNullOrBlank()) {
                            val request = coil3.request.ImageRequest.Builder(context)
                                .data(url).size(128, 128).allowHardware(false).build()
                            val result = context.imageLoader.execute(request)
                            value = (result.image as? coil3.BitmapImage)?.bitmap
                        }
                    }
                    Box(Modifier.padding(top = 12.dp).size(146.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xFF303030))) {
                        if (photo != null && photo.thumbnailUrl.isNotBlank()) MediaAsyncImage(photo.thumbnailUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        if (frame != 0) WidgetFramePreview(frame, 24.dp, null, settings, previewPhoto)
                    }
                    Text("Mọi người", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(12.dp))
                    if (frame == WidgetFrameRenderer.CUSTOM) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Màu đầu", color = Color.White, modifier = Modifier.width(72.dp), fontSize = 14.sp,
                                    autoSize = compactLabelSize(14.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                FrameColorOptions(start) { start = it; WidgetFrameRenderer.setCustom(context, start, end, thickness) }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Màu cuối", color = Color.White, modifier = Modifier.width(72.dp), fontSize = 14.sp,
                                    autoSize = compactLabelSize(14.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                FrameColorOptions(end) { end = it; WidgetFrameRenderer.setCustom(context, start, end, thickness) }
                            }
                            Text("Độ dày", color = Color.White)
                            Slider(value = thickness.toFloat(), onValueChange = { thickness = it.toInt() },
                                valueRange = 1f..5f, steps = 3,
                                onValueChangeFinished = { WidgetFrameRenderer.setCustom(context, start, end, thickness) })
                        }
                    }
                    LazyVerticalGrid(columns = GridCells.Fixed(3), modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        items(AppearancePrefs.frames.size) { i ->
                            val press = remember { MutableInteractionSource() }
                            Column(Modifier.clickable(interactionSource = press, indication = null) { frame = i; AppearancePrefs.setFrame(context, i) }, horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.fillMaxWidth().aspectRatio(1f).locketPressScale(press).clip(RoundedCornerShape(22.dp)).background(LocketSheetSurface), contentAlignment = Alignment.Center) {
                                    if (i == 0) Text("Không có", color = Color.White, fontWeight = FontWeight.Bold)
                                    else WidgetFramePreview(i, 22.dp, AppearancePrefs.frames[i], settings,
                                        if (i == WidgetFrameRenderer.ADAPTIVE) previewPhoto else null)
                                }
                                Text(AppearancePrefs.frames[i], color = Color.White, fontSize = 12.sp,
                                    autoSize = compactLabelSize(12.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 6.dp))
                                Spacer(Modifier.height(4.dp)); AppearanceCheck(frame == i)
                            }
                        }
                    }
                }
                "camera" -> {
                    val moments by viewModel.moments.collectAsStateWithLifecycle()
                    val photo = moments.firstOrNull()
                    AppearanceTitle("Choose camera theme", "Chọn một chủ đề để trang trí máy ảnh của bạn")
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val width = maxWidth * 0.64f
                        val height = minOf(maxHeight - 24.dp, width * 2.05f)
                        HorizontalPager(state = pager, pageSize = PageSize.Fixed(width), contentPadding = PaddingValues(horizontal = (maxWidth - width) / 2), pageSpacing = 24.dp) { i ->
                            Column(Modifier.width(width).height(height).clip(RoundedCornerShape(34.dp)).background(AppearancePrefs.cameraBrush(i)),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Box(Modifier.size(28.dp).background(Color.White.copy(alpha = 0.23f), CircleShape))
                                    Box(Modifier.size(72.dp, 28.dp).background(Color.White.copy(alpha = 0.23f), CircleShape))
                                    Box(Modifier.size(28.dp).background(Color.White.copy(alpha = 0.23f), CircleShape))
                                }
                                Box(Modifier.fillMaxWidth().height(width.coerceAtMost(height * 0.46f)).clip(RoundedCornerShape(24.dp)).background(Color(0xFF303030))) {
                                    if (photo != null && photo.thumbnailUrl.isNotBlank()) MediaAsyncImage(photo.thumbnailUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                }
                                Box(Modifier.size(56.dp).border(3.dp, LocketYellow, CircleShape).padding(5.dp).background(Color.White, CircleShape))
                                Text(AppearancePrefs.themes[i], color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Button(onClick = { theme = pager.settledPage; AppearancePrefs.setCameraTheme(context, theme) }, modifier = Modifier.fillMaxWidth().padding(20.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LocketYellow, contentColor = LocketOnYellow)) {
                        Text(if (theme == pager.settledPage) "Đang sử dụng" else "Áp dụng")
                    }
                }

            }
        }
    }
}
@Composable
private fun AppearanceTitle(title: String, subtitle: String) {
    Text(title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
    Text(subtitle, color = Color.White.copy(alpha = 0.45f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 38.dp, vertical = 12.dp))
}
@Composable
private fun AppearanceCheck(selected: Boolean) {
    val progress = rememberLocketSelection(selected)
    val fill by rememberLocketStateColor(if (selected) LocketYellow else Color.Transparent)
    val ring by rememberLocketStateColor(if (selected) LocketYellow else Color(0xFF555555))
    Box(Modifier.size(28.dp).clip(CircleShape).background(fill)
        .border(2.dp, ring, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Check, if (selected) "Đang sử dụng" else null, tint = Color.Black,
            modifier = Modifier.size(20.dp).locketSelectionPresence(progress))
    }
}


@Composable
private fun FreeFeaturesScreen(onDismiss: () -> Unit) {
    val context = LocalContext.current
    // Repository created_at: 2026-11-27T09:10:35Z (GitHub).
    val features = listOf(
        Triple("🚫", "Không có quảng cáo!", "Không chèn quảng cáo trong ứng dụng"),
        Triple("🎥", "Video Lockets", "Ghi lại các video clip ngắn!"),
        Triple("👀", "Lượt xem Locket", "Xem hoạt động trên ảnh của bạn khi máy chủ cung cấp dữ liệu"),
        Triple("🖼️", "Tải lên từ cuộn camera", "Chia sẻ các kỷ niệm từ thư viện của bạn"),
        Triple("❤️‍🔥", "Thêm bạn bè", "Kết bạn theo giới hạn của máy chủ Locket"),
        Triple("💛", "Biểu tượng ứng dụng tùy chỉnh", "Trang trí Màn hình chính của bạn"),
        Triple("💬", "Gửi phụ đề", "Thêm nội dung trên các ảnh của bạn"),
        Triple("🎨", "Khung widget", "Trang trí widget của bạn"),
        Triple("🖌️", "Chủ đề máy ảnh", "Tùy chỉnh màu sắc giao diện camera")
    )
    LocketAnimatedScreenDialog(onDismiss = onDismiss) { close, _ ->
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF050403), Color(0xFF181306), Color(0xFF4A3504))))) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                        IconButton(onClick = close, modifier = Modifier.align(Alignment.TopEnd)) {
                            Icon(Icons.Default.Close, "Đóng", tint = Color.White.copy(alpha = 0.65f))
                        }
                        Box(Modifier.align(Alignment.Center).padding(top = 18.dp).size(76.dp)
                            .clip(RoundedCornerShape(22.dp)).background(LocketGoldBanner)
                            .border(4.dp, Color(0xFF494125), RoundedCornerShape(22.dp)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Favorite, null, tint = LocketGold, modifier = Modifier.size(48.dp))
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Text("Locket Gold", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = LocketGoldHighlightStart)
                    Text("Miễn phí", fontSize = 21.sp, fontWeight = FontWeight.Bold, color = LocketGold,
                        modifier = Modifier.padding(top = 10.dp))
                    Text("Dự án ra đời ngày 27/11/2026", color = Color(0xFFC8B98B), fontSize = 15.sp,
                        modifier = Modifier.padding(top = 8.dp, bottom = 36.dp))
                    features.forEachIndexed { i, (emoji, title, description) ->
                        val shape = RoundedCornerShape(
                            topStart = if (i == 0) 24.dp else 5.dp,
                            topEnd = if (i == 0) 24.dp else 5.dp,
                            bottomStart = if (i == features.lastIndex) 24.dp else 5.dp,
                            bottomEnd = if (i == features.lastIndex) 24.dp else 5.dp)
                        Row(Modifier.fillMaxWidth().clip(shape).background(Color.White.copy(alpha = 0.09f))
                            .padding(horizontal = 16.dp, vertical = 11.dp).heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                            Text(emoji, fontSize = 32.sp, modifier = Modifier.width(38.dp), textAlign = TextAlign.Center)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color(0xFFF3EFE6))
                                Text(description, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = Color(0xFFB6AD98))
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                    Text("Và nhiều tính năng khác nữa...", fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFC8B98B), modifier = Modifier.padding(vertical = 18.dp))
                    Text("Bản tùy chỉnh miễn phí; không phải gói thuê bao Gold chính thức.", color = Color(0xFFB6AD98),
                        fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 12.dp))
                }
                Button(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ngocminhvn/locket-app/issues/new"))) }
                        .onFailure { com.locket.app.ui.components.reportFailure("Không mở được GitHub") }
                }, modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 6.dp).height(56.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = LocketGold, contentColor = LocketOnYellow),
                    shape = CircleShape) {
                    Text("Yêu cầu một tính năng", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ngocminhvn/locket-app"))) }
                        .onFailure { com.locket.app.ui.components.reportFailure("Không mở được GitHub") }
                }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("GitHub · Miễn phí", color = Color(0xFFC8B98B), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun WidgetFramePreview(frame: Int, cornerRadius: androidx.compose.ui.unit.Dp, description: String?,
    settings: WidgetFrameRenderer.Settings, photo: android.graphics.Bitmap?) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val sidePx = with(density) { minOf(maxWidth, maxHeight).toPx() }
        val radiusPx = with(density) { cornerRadius.toPx() }
        if (sidePx > 0f) {
            val bitmap = remember(frame, sidePx, radiusPx, settings, photo) {
                WidgetFrameRenderer.render(frame, sidePx, radiusPx, settings, photo).asImageBitmap()
            }
            Image(bitmap, description, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        }
    }
}

@Composable
private fun FrameColorOptions(selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().then(Modifier.horizontalScroll(rememberScrollState())),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        WidgetFrameRenderer.swatches.forEach { color ->
            Box(Modifier.size(30.dp).clip(CircleShape).background(Color(color))
                .locketSelectionBorder(color == selected, CircleShape, Color.White, Color.White, 3.dp, 1.dp)
                .clickable { onSelect(color) })
        }
    }
}

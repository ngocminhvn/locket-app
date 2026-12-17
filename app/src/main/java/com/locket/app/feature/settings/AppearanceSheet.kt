package com.locket.app.feature.settings


import androidx.compose.foundation.interaction.MutableInteractionSource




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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.LocketXVerticalModalBottomSheet
import com.locket.app.designsystem.motion.locketXPressScale
import com.locket.app.designsystem.motion.locketXSelectionPresence
import com.locket.app.designsystem.motion.rememberLocketXSelection
import com.locket.app.designsystem.motion.rememberLocketXStateColor
import com.locket.app.designsystem.theme.LocketXOnYellow
import com.locket.app.designsystem.theme.LocketXSheetBg
import com.locket.app.designsystem.theme.LocketXSheetSurface
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.compactLabelSize
import com.locket.app.integration.widget.WidgetFrameRenderer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppearanceSheet(page: String, viewModel: LocketXViewModel, onDismiss: () -> Unit) {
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
    LocketXVerticalModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocketXSheetBg, shape = RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp)) {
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
                                            com.locket.app.designsystem.components.reportFailure("Không đổi được icon")
                                        } finally {
                                            iconBusy = false
                                        }
                                    }
                                }
                            }, horizontalAlignment = Alignment.CenterHorizontally) {
                                val previewModifier = Modifier.fillMaxWidth().aspectRatio(1f).locketXPressScale(press).clip(RoundedCornerShape(15.dp))
                                if (i == 0) {
                                    val bitmap = remember(context) { context.getDrawable(AppearancePrefs.icons[0])?.toBitmap(144, 144)?.asImageBitmap() }
                                    if (bitmap != null) Image(bitmap, "Biểu tượng mặc định", previewModifier)
                                    else Box(previewModifier.background(LocketXYellow))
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
                                Box(Modifier.fillMaxWidth().aspectRatio(1f).locketXPressScale(press).clip(RoundedCornerShape(22.dp)).background(LocketXSheetSurface), contentAlignment = Alignment.Center) {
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
                                Box(Modifier.size(56.dp).border(3.dp, LocketXYellow, CircleShape).padding(5.dp).background(Color.White, CircleShape))
                                Text(AppearancePrefs.themes[i], color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Button(onClick = { theme = pager.settledPage; AppearancePrefs.setCameraTheme(context, theme) }, modifier = Modifier.fillMaxWidth().padding(20.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow, contentColor = LocketXOnYellow)) {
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
    val progress = rememberLocketXSelection(selected)
    val fill by rememberLocketXStateColor(if (selected) LocketXYellow else Color.Transparent)
    val ring by rememberLocketXStateColor(if (selected) LocketXYellow else Color(0xFF555555))
    Box(Modifier.size(28.dp).clip(CircleShape).background(fill)
        .border(2.dp, ring, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Check, if (selected) "Đang sử dụng" else null, tint = Color.Black,
            modifier = Modifier.size(20.dp).locketXSelectionPresence(progress))
    }
}

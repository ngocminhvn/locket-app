package com.locket.app.feature.settings


import androidx.compose.foundation.interaction.MutableInteractionSource




import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.core.graphics.drawable.toBitmap
import coil3.imageLoader
import coil3.request.allowHardware
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.GridItemSpan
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
        Column(Modifier.fillMaxWidth()
            .then(if (page == "icon") Modifier else Modifier.fillMaxHeight(0.94f))
            .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            when (page) {
                "icon" -> {
                    LauncherIconPicker(icon, iconBusy) { i ->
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
                    }
                }
                "widget" -> {
                    val moments by viewModel.moments.collectAsStateWithLifecycle()
                    val photo = moments.firstOrNull { it.thumbnailUrl.isNotBlank() }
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
                    Box(Modifier.padding(top = 6.dp).sizeIn(maxWidth = 146.dp, maxHeight = 146.dp).aspectRatio(1f).clip(RoundedCornerShape(24.dp)).background(Color(0xFF303030))) {
                        if (photo != null) MediaAsyncImage(photo.thumbnailUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        if (frame != 0) WidgetFramePreview(frame, 24.dp, null, settings, previewPhoto)
                    }
                    Text("Mọi người", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp, bottom = 16.dp))
                    val frames = rememberLazyGridState()
                    LaunchedEffect(frame == WidgetFrameRenderer.CUSTOM) {
                        if (frame == WidgetFrameRenderer.CUSTOM) frames.scrollToItem(0)
                    }
                    LazyVerticalGrid(
                        state = frames,
                        columns = GridCells.Fixed(3), modifier = Modifier.widthIn(max = 480.dp).weight(1f),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        if (frame == WidgetFrameRenderer.CUSTOM) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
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
                        }
                        items(AppearancePrefs.frames.size) { i ->
                            val press = remember { MutableInteractionSource() }
                            Column(
                                Modifier.semantics { selected = frame == i }
                                    .clickable(interactionSource = press, indication = null) {
                                        if (frame != i) {
                                            frame = i
                                            AppearancePrefs.setFrame(context, i)
                                        }
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(Modifier.fillMaxWidth().aspectRatio(1f).locketXPressScale(press).clip(RoundedCornerShape(22.dp)).background(LocketXSheetSurface), contentAlignment = Alignment.Center) {
                                    if (i == 0) Text("Không có", color = Color.White, fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold, maxLines = 1, autoSize = compactLabelSize(16.sp))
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
                    val photo = moments.firstOrNull { it.thumbnailUrl.isNotBlank() }
                    AppearanceTitle("Choose camera theme", "Chọn một chủ đề để trang trí máy ảnh của bạn")
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val height = (maxHeight - 24.dp).coerceAtLeast(1.dp).coerceAtMost(maxWidth * 1.31f)
                        val width = minOf(maxWidth * 0.64f, height * 0.56f)
                        val unit = width / 246f
                        HorizontalPager(state = pager, pageSize = PageSize.Fixed(width), contentPadding = PaddingValues(horizontal = (maxWidth - width) / 2), pageSpacing = unit * 24f) { i ->
                            Column(Modifier.width(width).height(height).clip(RoundedCornerShape(unit * 34f)).background(AppearancePrefs.cameraBrush(i)),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = unit * 18f), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Box(Modifier.size(unit * 28f).background(Color.White.copy(alpha = 0.23f), CircleShape))
                                    Box(Modifier.size(unit * 72f, unit * 28f).background(Color.White.copy(alpha = 0.23f), CircleShape))
                                    Box(Modifier.size(unit * 28f).background(Color.White.copy(alpha = 0.23f), CircleShape))
                                }
                                Box(Modifier.fillMaxWidth().height(width.coerceAtMost(height * 0.46f)).clip(RoundedCornerShape(unit * 24f)).background(Color(0xFF303030))) {
                                    if (photo != null) MediaAsyncImage(photo.thumbnailUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                }
                                Box(Modifier.size(unit * 56f).border(unit * 3f, LocketXYellow, CircleShape).padding(unit * 5f).background(Color.White, CircleShape))
                                Text(AppearancePrefs.themes[i], color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                                    maxLines = 1, autoSize = compactLabelSize(16.sp))
                            }
                        }
                    }
                    val applied = theme == pager.settledPage
                    Button(
                        onClick = {
                            theme = pager.settledPage
                            AppearancePrefs.setCameraTheme(context, theme)
                        },
                        enabled = !applied && !pager.isScrollInProgress,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)
                            .heightIn(min = 42.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LocketXYellow, contentColor = LocketXOnYellow,
                            disabledContainerColor = LocketXYellow, disabledContentColor = LocketXOnYellow
                        )
                    ) {
                        Text(if (applied) "Đang sử dụng" else "Áp dụng")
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

@Composable
private fun LauncherIconPicker(currentIcon: Int, busy: Boolean, onSelect: (Int) -> Unit) {
    val context = LocalContext.current
    val columns = 5
    val rows = remember { AppearancePrefs.approvedIcons.toList().chunked(columns) }
    Column(
        Modifier.widthIn(max = 430.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "Chọn biểu tượng ứng dụng", color = Color.White, fontSize = 23.sp,
            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(18.dp))
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                val sideWeight = (columns - row.size) / 2f
                if (sideWeight > 0f) Spacer(Modifier.weight(sideWeight))
                row.forEach { id ->
                    val press = remember { MutableInteractionSource() }
                    val active = currentIcon == id
                    Box(
                        Modifier.weight(1f).aspectRatio(1f)
                            .semantics { selected = active }
                            .clickable(enabled = !busy, interactionSource = press, indication = null) {
                                onSelect(id)
                            }
                            .locketXPressScale(press)
                            .padding(4.dp)
                    ) {
                        val ring = if (active) {
                            Modifier.border(2.5.dp, LocketXYellow, RoundedCornerShape(30))
                        } else Modifier
                        val preview = Modifier.fillMaxSize().then(ring).padding(5.dp)
                            .clip(RoundedCornerShape(29))
                        if (id == 0) {
                            val bitmap = remember(context) {
                                context.getDrawable(AppearancePrefs.icons[0])?.toBitmap(144, 144)?.asImageBitmap()
                            }
                            if (bitmap != null) Image(bitmap, "Biểu tượng mặc định", preview)
                            else Box(preview.background(LocketXYellow))
                        } else {
                            Image(painterResource(AppearancePrefs.icons[id]), "Biểu tượng ${id + 1}", preview)
                        }
                        if (active) {
                            Box(
                                Modifier.align(Alignment.BottomEnd).offset(x = 2.dp, y = 2.dp)
                                    .size(23.dp).background(LocketXSheetBg, CircleShape)
                                    .padding(2.dp).background(LocketXYellow, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Check, null, Modifier.size(15.dp), tint = Color.Black)
                            }
                        }
                    }
                }
                if (sideWeight > 0f) Spacer(Modifier.weight(sideWeight))
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

package com.locket.app.feature.history
import com.locket.app.designsystem.components.mediaDescription

import com.locket.app.designsystem.components.skeleton

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material.icons.filled.Share
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.first
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import coil3.request.ImageRequest
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.PopupPositionProvider
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.media.AvatarImages
import com.locket.app.feature.moment.MomentVideo
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.ambient.AmbientBackground
import com.locket.app.designsystem.ambient.AmbientMode
import com.locket.app.designsystem.ambient.ambientBackground
import com.locket.app.designsystem.ambient.rememberAmbientPaletteTarget
import com.locket.app.designsystem.ambient.rememberAnimatedAmbientPalette
import com.locket.app.designsystem.components.LocalTabMediaActive
import com.locket.app.designsystem.components.LocketXProfileAvatar
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.motion.LocketXMicroMotion
import com.locket.app.designsystem.theme.LocketXSheetBg
import com.locket.app.feature.moment.MomentDeletion
import com.locket.app.feature.moment.deleteMoment
import com.locket.app.designsystem.theme.ambientOverlayColor
import com.locket.app.designsystem.theme.compactLabelSize
import com.locket.app.feature.feed.momentPrefetchWindow
import com.locket.app.feature.feed.prefetchHistoryActivity
import com.locket.app.feature.feed.prefetchMomentWindow
import com.locket.app.core.media.PhotoRequestPurpose
import com.locket.app.core.media.photoRequest
import com.locket.app.feature.moment.DeleteMomentDialog
import com.locket.app.feature.moment.MomentActionsSheet
import com.locket.app.feature.moment.MomentActivityBarHeight
import com.locket.app.feature.moment.MomentCaption
import com.locket.app.feature.moment.OwnMomentActivityBar
import com.locket.app.feature.moment.PhotoZoomHost
import com.locket.app.feature.moment.refreshMomentViews
import com.locket.app.feature.moment.gestureModifier
import com.locket.app.feature.moment.imageModifier
import com.locket.app.feature.moment.rememberPhotoZoom
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

data class CalendarMonthData(
    val year: Int,
    val month: Int,
    val monthTitle: String,
    val daysCount: Int
)

@Composable
internal fun MonthCardDynamic(
    monthData: CalendarMonthData,
    historyIndex: HistoryIndex,
    birthdays: Map<Int, List<CalendarBirthday>>,
    today: java.time.LocalDate,
    streak: LocketXViewModel.OwnStreakDisplay?,
    isLoading: Boolean = false,
    shimmer: androidx.compose.runtime.State<Float>? = null,
    onMomentClick: (Moment, Rect?) -> Unit,
    onTodayAddClick: () -> Unit,
    onRewindPlay: (() -> Unit)? = null,
    rewindEnabled: Boolean = true,
    ambientBase: Color
) {
    val cardColor = Color.White.copy(alpha = 0.07f)
    val headerColor = Color.White.copy(alpha = 0.08f)
    val dayColor = Color.White.copy(alpha = 0.09f)
    val dotColor = dayColor
    val todayColor = Color(0xFFFFDE83)
    val isCurrentMonth = today.year == monthData.year && today.monthValue == monthData.month
    val todayDay = today.dayOfMonth

    val firstDate = java.time.LocalDate.of(monthData.year, monthData.month, 1)
    // Sunday-first calendar, as in the reference (Sunday = 0, Saturday = 6).
    val offset = firstDate.dayOfWeek.value % 7
    val rows = (offset + monthData.daysCount + 6) / 7
    val holidays = remember(firstDate) { MemoryCalendarHolidays.forMonth(firstDate) }
    var selectedEvent by remember(firstDate) { mutableStateOf<CalendarEventInfo?>(null) }
    var eventClosing by remember(firstDate) { mutableStateOf(false) }
    val eventAlpha = remember(firstDate) { Animatable(0f) }
    LaunchedEffect(selectedEvent, eventClosing) {
        if (selectedEvent == null) {
            eventAlpha.snapTo(0f)
        } else if (eventClosing) {
            eventAlpha.animateTo(0f, tween(LocketXMicroMotion.POPUP_EXIT_MS))
            selectedEvent = null
            eventClosing = false
        } else {
            eventAlpha.animateTo(1f, tween(LocketXMicroMotion.ENTER_MS))
            delay(2600L - LocketXMicroMotion.ENTER_MS)
            eventClosing = true
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp)
            .clip(RoundedCornerShape(24.dp)).background(cardColor)
    ) {
        Row(Modifier.fillMaxWidth().background(headerColor).heightIn(min = 52.dp)
            .padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(monthData.monthTitle, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f))
            if (onRewindPlay != null) {
                IconButton(onClick = onRewindPlay, enabled = rewindEnabled, modifier = Modifier.size(48.dp)) {
                    Box(Modifier.size(32.dp).background(Color.White.copy(alpha = 0.13f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.PlayArrow, "Phát Rewind ${monthData.monthTitle}",
                            tint = Color.White.copy(alpha = if (rewindEnabled) 1f else 0.38f),
                            modifier = Modifier.size(21.dp))
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 16.dp).fillMaxWidth()) {
            val gridWidthPx = constraints.maxWidth
            val gridDensity = LocalDensity.current
            val gapPx = with(gridDensity) { 6.dp.roundToPx() }
            // Match Row's equal-weight pixel distribution, including its rounding remainder.
            val cellSpace = (gridWidthPx - gapPx * 6).coerceAtLeast(7)
            val roundedCell = (cellSpace / 7f).roundToInt()
            val remainder = cellSpace - roundedCell * 7
            val cellWidths = remember(cellSpace) {
                List(7) { index ->
                    roundedCell + if (index < kotlin.math.abs(remainder)) remainder.compareTo(0) else 0
                }
            }
            val cellHeightPx = cellWidths.maxOrNull() ?: roundedCell
            val rowGap = 12.dp
            val rowGapPx = with(gridDensity) { rowGap.roundToPx() }
            val segment = remember(firstDate, streak) {
                streak?.end?.let { calendarSegment(firstDate, it, streak.count) }
            }
            Column(
                Modifier.fillMaxWidth().calendarStreak(segment, cellWidths, gapPx, rowGapPx),
                verticalArrangement = Arrangement.spacedBy(rowGap)
            ) {
            repeat(rows) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(7) { col ->
                        val day = row * 7 + col - offset + 1
                        val valid = day in 1..monthData.daysCount
                        val ownMoment = if (valid) historyIndex.moment(monthData.year, monthData.month, day) else null
                        val isToday = isCurrentMonth && day == todayDay
                        val future = isCurrentMonth && day > todayDay
                        val holiday = if (valid) holidays[day] else null
                        val dayBirthdays = if (valid) birthdays[day].orEmpty() else emptyList()
                        val birthday = dayBirthdays.isNotEmpty()
                        val ownBirthday = dayBirthdays.any { it.own }
                        val primaryEmoji = if (birthday) "🎂" else holiday?.emoji
                        val birthdayTitle = dayBirthdays.takeIf { it.isNotEmpty() }?.joinToString {
                            if (it.own) "Sinh nhật của bạn" else "Sinh nhật của ${it.name}"
                        }
                        val eventTitle = listOfNotNull(birthdayTitle, holiday?.name).joinToString(" · ")
                        val eventEmoji = if (birthday) "🎂" else holiday?.emoji
                        val eventInfo = eventEmoji?.let { emoji ->
                            CalendarEventInfo(emoji, eventTitle, monthData.monthTitle + " · ngày $day")
                        }
                        val eventDescription = eventTitle
                        Box(
                            Modifier.weight(1f).aspectRatio(1f)
                                .zIndex(if (eventInfo != null && selectedEvent == eventInfo) 2f else 0f),
                            contentAlignment = Alignment.Center
                        ) {
                            val shape = RoundedCornerShape(11.dp)
                            when {
                                !valid -> Unit
                                ownMoment != null -> {
                                    val bounds = remember(ownMoment.id) { arrayOfNulls<Rect>(1) }
                                    MediaAsyncImage(rememberCalendarPhotoRequest(ownMoment.thumbnailUrl),
                                        eventDescription.takeIf { it.isNotBlank() },
                                        Modifier.fillMaxSize().clip(shape).background(dayColor)
                                            .onGloballyPositioned { coordinates ->
                                                val origin = coordinates.localToScreen(Offset.Zero)
                                                bounds[0] = if (origin.x.isFinite() && origin.y.isFinite())
                                                    Rect(origin.x, origin.y, origin.x + coordinates.size.width,
                                                        origin.y + coordinates.size.height) else null
                                            }
                                            .clickable { onMomentClick(ownMoment, bounds[0]) }, contentScale = ContentScale.Crop)
                                }
                                isToday -> Box(Modifier.fillMaxSize().clip(shape)
                                    .background(todayColor.copy(alpha = 0.12f)).border(3.dp, todayColor, shape)
                                    .clickable(
                                        onClickLabel = if (eventInfo != null) "Xem sự kiện: $eventTitle" else "Thêm khoảnh khắc",
                                        onClick = { if (eventInfo != null) selectedEvent = eventInfo else onTodayAddClick() }
                                    ),
                                    contentAlignment = Alignment.Center) {
                                    if (primaryEmoji != null) {
                                        CalendarEventEmoji(primaryEmoji, eventDescription, compact = false)
                                    } else Icon(Icons.Default.Add, "Thêm khoảnh khắc", tint = todayColor, modifier = Modifier.size(24.dp))
                                }
                                primaryEmoji != null -> Box(
                                    Modifier.fillMaxSize().clip(shape).then(
                                        if (ownBirthday) Modifier.background(todayColor.copy(alpha = 0.10f))
                                            .border(1.dp, todayColor.copy(alpha = 0.65f), shape)
                                        else Modifier
                                    ).clickable { eventInfo?.let { selectedEvent = it } }, contentAlignment = Alignment.Center
                                ) {
                                    CalendarEventEmoji(primaryEmoji, eventDescription, compact = false)
                                }
                                future -> Box(Modifier.fillMaxSize().clip(shape).background(dayColor))
                                isLoading -> Box(Modifier.fillMaxSize().clip(shape).skeleton(shimmer))
                                else -> Box(Modifier.size(12.dp).background(dotColor, CircleShape))
                            }
                            // Decoration only: never intercept the Moment or capture tap.
                            if (ownMoment != null && primaryEmoji != null) {
                                CalendarEventEmoji(primaryEmoji, null, compact = true,
                                    modifier = Modifier.align(Alignment.TopEnd).offset(x = 2.dp, y = (-2).dp)
                                        .clickable { eventInfo?.let { selectedEvent = it } })
                            }
                            // Snap to the previous calendar row rather than floating at an arbitrary offset.
                            val activeEvent = selectedEvent?.takeIf { eventInfo != null && it.subtitle == eventInfo.subtitle }
                            if (activeEvent != null) {
                                val density = LocalDensity.current
                                val direction = LocalLayoutDirection.current
                                val measurer = rememberTextMeasurer()
                                val textStyle = LocalTextStyle.current.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                val emojiStyle = LocalTextStyle.current.copy(fontSize = 19.sp)
                                val titleWidth = measurer.measure(AnnotatedString(activeEvent.title),
                                    style = textStyle, maxLines = 1, softWrap = false).size.width
                                val emojiWidth = measurer.measure(AnnotatedString(activeEvent.emoji),
                                    style = emojiStyle, maxLines = 1, softWrap = false).size.width
                                val requiredWidth = titleWidth + emojiWidth + with(density) { 17.dp.roundToPx() }
                                fun spanWidth(first: Int, count: Int): Int =
                                    (first until first + count).sumOf { cellWidths[it] } + gapPx * (count - 1)
                                // Find the smallest contiguous span that actually fits. Prefer its
                                // center over the event, then slide within the seven-column grid.
                                val placement = (1..7).firstNotNullOfOrNull { count ->
                                    val starts = (0..7 - count).filter { first ->
                                        col in first until first + count && spanWidth(first, count) >= requiredWidth
                                    }
                                    starts.minByOrNull { first -> kotlin.math.abs(first + (count - 1) / 2f - col) }
                                        ?.let { first -> first to count }
                                } ?: (0 to 7)
                                val first = placement.first
                                val count = placement.second
                                val bodyWidthPx = spanWidth(first, count)
                                val bodyWidth = with(density) { bodyWidthPx.toDp() }
                                val bodyHeight = with(density) { cellHeightPx.toDp() }
                                val arrowHeight = rowGap
                                val fromStart = (first until col).sumOf { cellWidths[it] + gapPx }
                                val cellCenter = fromStart + cellWidths[col] / 2f
                                val arrowCenter = if (direction == LayoutDirection.Ltr) cellCenter else bodyWidthPx - cellCenter
                                // The first calendar row has no row above it; use the next row instead.
                                val below = row == 0
                                val positionProvider = remember(first, col, bodyWidthPx, cellHeightPx, rowGapPx, direction, below, cellWidths) {
                                    object : PopupPositionProvider {
                                        override fun calculatePosition(
                                            anchorBounds: IntRect,
                                            windowSize: IntSize,
                                            layoutDirection: LayoutDirection,
                                            popupContentSize: IntSize
                                        ): IntOffset {
                                            val x = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.left - fromStart
                                                else anchorBounds.right + fromStart - bodyWidthPx
                                            val y = if (below) anchorBounds.top + cellHeightPx
                                                else anchorBounds.top - cellHeightPx - rowGapPx
                                            return IntOffset(x, y)
                                        }
                                    }
                                }
                                Popup(
                                    popupPositionProvider = positionProvider,
                                    onDismissRequest = { eventClosing = true },
                                    properties = PopupProperties(focusable = true, dismissOnClickOutside = true,
                                        usePlatformDefaultWidth = false)
                                ) {
                                    val popupBackground = ambientOverlayColor(ambientBase, LocketXSheetBg, 0.10f)
                                    val arrow: @Composable () -> Unit = {
                                        Box(Modifier.fillMaxWidth().height(arrowHeight).drawWithCache {
                                            val half = 6.dp.toPx().coerceAtMost(size.width / 2f)
                                            val center = arrowCenter.coerceIn(half, (size.width - half).coerceAtLeast(half))
                                            val baseY = if (below) size.height else 0f
                                            val tipY = if (below) 0f else size.height
                                            val path = Path().apply {
                                                moveTo(center - half, baseY)
                                                lineTo(center + half, baseY)
                                                lineTo(center, tipY)
                                                close()
                                            }
                                            onDrawBehind { drawPath(path, popupBackground) }
                                        })
                                    }
                                    Column(Modifier.width(bodyWidth).graphicsLayer { alpha = eventAlpha.value },
                                        horizontalAlignment = Alignment.CenterHorizontally) {
                                        if (below) arrow()
                                        Row(
                                            Modifier.fillMaxWidth().height(bodyHeight)
                                                .clip(RoundedCornerShape(11.dp))
                                                .background(popupBackground)
                                                .clickable(enabled = !eventClosing) { eventClosing = true }
                                                .padding(horizontal = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)
                                        ) {
                                            Text(activeEvent.emoji, style = emojiStyle, maxLines = 1, softWrap = false)
                                            Text(activeEvent.title, color = Color.White, style = textStyle,
                                                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        }
                                        if (!below) arrow()
                                    }
                                }
                            }
                            // Keep the holiday visible even when a birthday falls on the same day.
                            if (birthday && holiday != null) {
                                CalendarEventEmoji(holiday.emoji, null, compact = true,
                                    modifier = Modifier.align(Alignment.BottomEnd)
                                        .clickable { eventInfo?.let { selectedEvent = it.copy(emoji = holiday.emoji, title = holiday.name) } })
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

internal data class CalendarEventInfo(val emoji: String, val title: String, val subtitle: String)

internal data class CalendarBirthday(
    val name: String, val avatar: String, val date: java.time.MonthDay, val own: Boolean = false, val uid: String = ""
)

@Composable
internal fun CalendarEventEmoji(
    emoji: String,
    description: String?,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    val accessibility = if (description.isNullOrBlank()) {
        Modifier.clearAndSetSemantics { }
    } else {
        Modifier.clearAndSetSemantics { contentDescription = description }
    }
    Box(
        modifier.then(accessibility).then(
            if (compact) Modifier.size(21.dp).background(Color(0xFF242424), CircleShape)
                .border(1.dp, Color.White.copy(alpha = 0.85f), CircleShape)
            else Modifier
        ), contentAlignment = Alignment.Center
    ) {
        Text(emoji, fontSize = if (compact) 14.sp else 21.sp,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Default,
            maxLines = 1, softWrap = false)
    }
}

/** Local calendar decorations, independent of network, Moment cache and device locale. */
internal object MemoryCalendarHolidays {
    data class Holiday(val emoji: String, val name: String)

    private val fixed = mapOf(
        java.time.MonthDay.of(1, 1) to Holiday("🎆", "Tết Dương lịch"),
        java.time.MonthDay.of(2, 14) to Holiday("💝", "Valentine"),
        java.time.MonthDay.of(3, 8) to Holiday("💐", "Quốc tế Phụ nữ"),
        java.time.MonthDay.of(4, 1) to Holiday("🤡", "Cá tháng Tư"),
        java.time.MonthDay.of(4, 22) to Holiday("🌍", "Ngày Trái Đất"),
        java.time.MonthDay.of(4, 30) to Holiday("🇻🇳", "Ngày Giải phóng miền Nam"),
        java.time.MonthDay.of(5, 1) to Holiday("🛠️", "Quốc tế Lao động"),
        java.time.MonthDay.of(5, 19) to Holiday("🌻", "Sinh nhật Chủ tịch Hồ Chí Minh"),
        java.time.MonthDay.of(6, 1) to Holiday("🎈", "Quốc tế Thiếu nhi"),
        java.time.MonthDay.of(6, 28) to Holiday("🏡", "Ngày Gia đình Việt Nam"),
        java.time.MonthDay.of(7, 27) to Holiday("🕯️", "Ngày Thương binh Liệt sĩ"),
        java.time.MonthDay.of(9, 2) to Holiday("🇻🇳", "Quốc khánh Việt Nam"),
        java.time.MonthDay.of(10, 20) to Holiday("💐", "Ngày Phụ nữ Việt Nam"),
        java.time.MonthDay.of(10, 31) to Holiday("🎃", "Halloween"),
        java.time.MonthDay.of(11, 20) to Holiday("📚", "Ngày Nhà giáo Việt Nam"),
        java.time.MonthDay.of(12, 22) to Holiday("🎖️", "Ngày thành lập Quân đội nhân dân Việt Nam"),
        java.time.MonthDay.of(12, 24) to Holiday("🎄", "Đêm Giáng sinh"),
        java.time.MonthDay.of(12, 25) to Holiday("🎁", "Giáng sinh"),
        java.time.MonthDay.of(12, 31) to Holiday("🎇", "Giao thừa Dương lịch")
    )

    fun forMonth(first: java.time.LocalDate): Map<Int, Holiday> = buildMap {
        val easter = easter(first.year)
        for (day in 1..first.lengthOfMonth()) {
            val date = first.withDayOfMonth(day)
            val holiday = lunarHoliday(date) ?: fixed[java.time.MonthDay.from(date)] ?: when {
                date == easter -> Holiday("🐣", "Lễ Phục sinh")
                date.monthValue == 5 && date.dayOfWeek == java.time.DayOfWeek.SUNDAY && day in 8..14 ->
                    Holiday("💗", "Ngày của Mẹ")
                date.monthValue == 6 && date.dayOfWeek == java.time.DayOfWeek.SUNDAY && day in 15..21 ->
                    Holiday("💙", "Ngày của Cha")
                date.monthValue == 11 && date.dayOfWeek == java.time.DayOfWeek.THURSDAY && day in 22..28 ->
                    Holiday("🦃", "Lễ Tạ ơn")
                else -> null
            }
            if (holiday != null) put(day, holiday)
        }
    }

    private fun easter(year: Int): java.time.LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val n = h + l - 7 * m + 114
        return java.time.LocalDate.of(year, n / 31, n % 31 + 1)
    }

    private fun lunarHoliday(date: java.time.LocalDate): Holiday? {
        val lunar = vietnameseLunar(date)
        if (lunar.leap) return null
        return when {
            lunar.month == 1 && lunar.day in 1..3 -> Holiday("🧧", "Tết Nguyên đán")
            lunar.month == 1 && lunar.day == 15 -> Holiday("🏮", "Tết Nguyên tiêu")
            lunar.month == 3 && lunar.day == 10 -> Holiday("🇻🇳", "Giỗ Tổ Hùng Vương")
            lunar.month == 4 && lunar.day == 15 -> Holiday("🪷", "Lễ Phật đản")
            lunar.month == 5 && lunar.day == 5 -> Holiday("🍉", "Tết Đoan ngọ")
            lunar.month == 7 && lunar.day == 15 -> Holiday("🪷", "Lễ Vu lan")
            lunar.month == 8 && lunar.day == 15 -> Holiday("🏮", "Tết Trung thu")
            lunar.month == 12 && lunar.day == 23 -> Holiday("🐟", "Ông Công Ông Táo")
            lunar.month == 12 && lunar.day >= 29 && vietnameseLunar(date.plusDays(1)).let {
                !it.leap && it.month == 1 && it.day == 1
            } -> Holiday("🎆", "Giao thừa Âm lịch")
            else -> null
        }
    }

    private data class Lunar(val day: Int, val month: Int, val leap: Boolean)
    private const val SYNODIC_MONTH = 29.530588853
    private const val EPOCH = 2415021.076998695
    private const val VN_ZONE = 7.0 / 24.0
    private fun intFloor(n: Double) = kotlin.math.floor(n).toInt()
    private fun sinDeg(n: Double) = kotlin.math.sin(Math.toRadians(n))
    private fun julianDay(date: java.time.LocalDate) = date.toEpochDay().toInt() + 2440588

    // Astronomical Vietnamese lunar calendar rules (Hồ Ngọc Đức; UTC+7).
    // https://www.informatik.uni-leipzig.de/~duc/amlich/calrules.html
    private fun newMoon(k: Int): Int {
        val t = k / 1236.85
        val t2 = t * t
        val t3 = t2 * t
        val mean = 2415020.75933 + SYNODIC_MONTH * k + 0.0001178 * t2 - 0.000000155 * t3 +
            0.00033 * sinDeg(166.56 + 132.87 * t - 0.009173 * t2)
        val sun = 359.2242 + 29.10535608 * k - 0.0000333 * t2 - 0.00000347 * t3
        val moon = 306.0253 + 385.81691806 * k + 0.0107306 * t2 + 0.00001236 * t3
        val latitude = 21.2964 + 390.67050646 * k - 0.0016528 * t2 - 0.00000239 * t3
        val correction = (0.1734 - 0.000393 * t) * sinDeg(sun) + 0.0021 * sinDeg(2 * sun) -
            0.4068 * sinDeg(moon) + 0.0161 * sinDeg(2 * moon) - 0.0004 * sinDeg(3 * moon) +
            0.0104 * sinDeg(2 * latitude) - 0.0051 * sinDeg(sun + moon) -
            0.0074 * sinDeg(sun - moon) + 0.0004 * sinDeg(2 * latitude + sun) -
            0.0004 * sinDeg(2 * latitude - sun) - 0.0006 * sinDeg(2 * latitude + moon) +
            0.0010 * sinDeg(2 * latitude - moon) + 0.0005 * sinDeg(2 * moon + sun)
        val deltaT = if (t < -11) 0.001 + 0.000839 * t + 0.0002261 * t2 -
            0.00000845 * t3 - 0.000000081 * t * t3
        else -0.000278 + 0.000265 * t + 0.000262 * t2
        return intFloor(mean + correction - deltaT + 0.5 + VN_ZONE)
    }

    private fun solarSector(day: Int): Int {
        val t = (day - 2451545.5 - VN_ZONE) / 36525.0
        val t2 = t * t
        val m = 357.52910 + 35999.05030 * t - 0.0001559 * t2 - 0.00000048 * t * t2
        val mean = 280.46645 + 36000.76983 * t + 0.0003032 * t2
        val longitude = mean + (1.914600 - 0.004817 * t - 0.000014 * t2) * sinDeg(m) +
            (0.019993 - 0.000101 * t) * sinDeg(2 * m) + 0.000290 * sinDeg(3 * m)
        return intFloor(((longitude % 360 + 360) % 360) / 30.0)
    }

    private fun monthEleven(year: Int): Int {
        val k = intFloor((julianDay(java.time.LocalDate.of(year, 12, 31)) - 2415021) / SYNODIC_MONTH)
        val start = newMoon(k)
        return if (solarSector(start) >= 9) newMoon(k - 1) else start
    }

    private fun leapOffset(anchor: Int): Int {
        val k = intFloor((anchor - EPOCH) / SYNODIC_MONTH + 0.5)
        var previous = solarSector(newMoon(k + 1))
        for (i in 2..14) {
            val sector = solarSector(newMoon(k + i))
            if (sector == previous) return i - 1
            previous = sector
        }
        return 13
    }

    private fun vietnameseLunar(date: java.time.LocalDate): Lunar {
        val day = julianDay(date)
        val k = intFloor((day - EPOCH) / SYNODIC_MONTH)
        val next = newMoon(k + 1)
        val start = if (next <= day) next else newMoon(k)
        val anchor = monthEleven(date.year)
        val a = if (anchor >= start) monthEleven(date.year - 1) else anchor
        val b = if (anchor >= start) anchor else monthEleven(date.year + 1)
        val diff = (start - a) / 29
        val leapAt = if (b - a > 365) leapOffset(a) else Int.MAX_VALUE
        val month = diff + if (diff >= leapAt) 10 else 11
        return Lunar(day - start + 1, (month - 1) % 12 + 1, diff == leapAt)
    }
}

internal fun monthStart(month: CalendarMonthData, zone: java.time.ZoneId): Long =
    java.time.LocalDate.of(month.year, month.month, 1).atStartOfDay(zone).toEpochSecond()

@Composable
internal fun rememberHistoryDate(active: Boolean = true): Pair<java.time.LocalDate, java.time.ZoneId> {
    val context = androidx.compose.ui.platform.LocalContext.current
    fun currentDate(): Pair<java.time.LocalDate, java.time.ZoneId> {
        val zone = java.time.ZoneId.systemDefault()
        return java.time.LocalDate.now(zone) to zone
    }
    var date by remember { mutableStateOf(currentDate()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    if (active) androidx.compose.runtime.DisposableEffect(context, lifecycle) {
        date = currentDate()
        val lifecycleObserver = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) date = currentDate()
        }
        lifecycle.addObserver(lifecycleObserver)
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                date = currentDate()
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_DATE_CHANGED)
            addAction(android.content.Intent.ACTION_TIMEZONE_CHANGED)
            addAction(android.content.Intent.ACTION_TIME_CHANGED)
        }
        androidx.core.content.ContextCompat.registerReceiver(
            context, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose {
            lifecycle.removeObserver(lifecycleObserver)
            context.unregisterReceiver(receiver)
        }
    }
    return date
}

@Composable
internal fun MemoryConnector() {
    val connectorColor = Color(0xFF595046)
    Canvas(Modifier.padding(vertical = 8.dp).size(width = 46.dp, height = 16.dp)) {
        val line = Path().apply {
            moveTo(0f, size.height * 0.15f)
            cubicTo(size.width * 0.25f, size.height, size.width * 0.75f, 0f, size.width, size.height * 0.85f)
        }
        drawPath(line, connectorColor, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()))))
    }
}

@Composable
fun MemoryDetailDialog(
    viewModel: LocketXViewModel,
    moment: Moment,
    onDismiss: () -> Unit,
    historyMoments: List<Moment>,
    hasMore: Boolean = false,
    loadingOlder: Boolean = false,
    historyError: String? = null,
    onLoadOlder: () -> Unit = {},
    sourceBounds: Rect? = null
) {
    val deletion = remember(moment.id) { MomentDeletion() }
    val livePhotos = remember(historyMoments) { historyPhotos(historyMoments) }
    val photos = deletion.pages(livePhotos)
    if (photos.isEmpty()) {
        if (!hasMore && !loadingOlder) {
            LaunchedEffect(Unit) { onDismiss() }
        } else {
            HistoryViewerLayer(onDismiss = onDismiss) { _, _ ->
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    if (historyError != null) {
                        TextButton(onClick = onLoadOlder) { Text("Thử tải ảnh cũ", color = Color.White) }
                    } else {
                        com.locket.app.designsystem.components.DelayedProgress(color = Color.White)
                    }
                }
            }
        }
        return
    }
    val initialPage = remember(photos, moment.id) { photos.indexOfFirst { it.id == moment.id }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = initialPage) { photos.size }
    deletion.FollowDeletion(pager, livePhotos, offset = 0)
    val scope = rememberCoroutineScope()
    val active = photos[pager.settledPage.coerceIn(0, photos.lastIndex)]
    val showViewCount by viewModel.showViewCount.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    // Reserve geometry for the whole viewer, not for the currently settled photo.
    val reserveActivitySlot = showViewCount && currentUser.uid.isNotBlank()
    val canShowActivity = reserveActivitySlot && active.userUid == currentUser.uid
    // The settled card owns live data; neighbouring cards use bounded snapshots.
    val mediaActive = LocalTabMediaActive.current
    LaunchedEffect(active.id, canShowActivity, mediaActive) {
        if (mediaActive && canShowActivity && viewModel.momentViewers.value[active.id] == null) {
            // A cancelled neighbour prefetch may still be releasing its in-flight flag.
            viewModel.momentViewsLoading.first { active.id !in it }
            if (viewModel.momentViewers.value[active.id] == null) viewModel.refreshMomentViews(active)
        }
    }
    val settledIndex = pager.settledPage.coerceIn(0, photos.lastIndex)
    val activityNeighbours = remember(photos, settledIndex) {
        listOfNotNull(photos.getOrNull(settledIndex + 1), photos.getOrNull(settledIndex - 1))
    }
    val avatarPx = com.locket.app.core.media.AvatarImages.bucketPx(32f, androidx.compose.ui.platform.LocalDensity.current.density)
    LaunchedEffect(activityNeighbours, currentUser.uid, reserveActivitySlot, mediaActive, avatarPx) {
        if (mediaActive && reserveActivitySlot) viewModel.prefetchHistoryActivity(activityNeighbours, avatarPx)
    }
    val date = remember(active.timestampSeconds) {
        Calendar.getInstance().apply { timeInMillis = active.timestampSeconds * 1000 }
    }
    val time = remember(active.timestampSeconds) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(active.timestampSeconds * 1000))
    }
    var share by remember(active.id) { mutableStateOf(false) }
    var delete by remember(active.id) { mutableStateOf(false) }
    var deleting by remember(active.id) { mutableStateOf(false) }
    val photoZoom = rememberPhotoZoom(active.id, mediaActive)
    val zoomActive = photoZoom.active
    val controlsAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (zoomActive) 0f else 1f,
        animationSpec = tween(300),
        label = "memory zoom controls"
    )
    val cardShape = remember { RoundedCornerShape(46.dp) }
    var thumbDragging by remember { mutableStateOf(false) }
    val moving = pager.isScrollInProgress || thumbDragging || kotlin.math.abs(pager.currentPageOffsetFraction) > 0.001f
    LaunchedEffect(pager.currentPage, photos.size, hasMore, loadingOlder, historyError, mediaActive) {
        if (mediaActive && hasMore && !loadingOlder && historyError == null && pager.currentPage >= (photos.size - 5).coerceAtLeast(0)) onLoadOlder()
    }

    HistoryViewerLayer(
        onDismiss = onDismiss,
        interceptDismiss = { if (zoomActive) { photoZoom.release(); true } else false }
    ) { close, transition ->
        val motionSettled by remember(transition) { derivedStateOf { transition.value >= 1f } }
        // Pause on exit but retain the decoded frame through the shrink, instead of
        // replacing it with the poster as soon as progress drops below one.
        var entered by remember(transition) { mutableStateOf(false) }
        if (motionSettled && !entered) SideEffect { entered = true }
        PhotoZoomHost(Modifier.fillMaxSize().clipToBounds()) {
            val momentPalette = rememberAmbientPaletteTarget(active.thumbnailUrl, AmbientMode.MEMORY)
            val movingPalette = rememberAnimatedAmbientPalette(momentPalette, AmbientMode.MEMORY)
            Box(Modifier.fillMaxSize().ambientBackground { movingPalette.value })
            BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                val viewportWidth = maxWidth
                val viewportHeight = maxHeight
                // Reserve space for the activity chip above the filmstrip on compact displays.
                val activityLimit = if (reserveActivitySlot) (maxHeight - 320.dp).coerceAtLeast(1.dp) else maxHeight
                val photoSize = minOf(minOf(viewportWidth - 48.dp, 600.dp), maxHeight * 0.48f, activityLimit).coerceAtLeast(1.dp)
                val imagePx = with(androidx.compose.ui.platform.LocalDensity.current) { minOf(viewportWidth, 600.dp).roundToPx().coerceAtLeast(1) }
                val thumbnailPx = with(androidx.compose.ui.platform.LocalDensity.current) { 60.dp.roundToPx() }
                val imageContext = androidx.compose.ui.platform.LocalContext.current
                var previousPage by remember(pager) { mutableIntStateOf(pager.currentPage) }
                var forward by remember(pager) { mutableStateOf(true) }
                val current = pager.currentPage
                val target = pager.targetPage
                val direction = if (target != current) target - current else current - previousPage
                val window = momentPrefetchWindow(photos, current, target, if (direction == 0) forward else direction > 0)
                SideEffect {
                    if (direction != 0) forward = direction > 0
                    previousPage = current
                }
                LaunchedEffect(window, imagePx, mediaActive) {
                    if (mediaActive) viewModel.prefetchMomentWindow(window, imagePx)
                }
                Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp).height(58.dp)
                    .graphicsLayer { alpha = controlsAlpha }) {
                    IconButton(onClick = close, enabled = !zoomActive, modifier = Modifier.align(Alignment.CenterStart).size(48.dp)) {
                        Icon(Icons.Default.Close, "Đóng", tint = Color.White, modifier = Modifier.size(32.dp))
                    }
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(date.get(Calendar.YEAR).toString(),
                            color = Color.White.copy(alpha = 0.60f),
                            fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text("${date.get(Calendar.DAY_OF_MONTH)} tháng ${date.get(Calendar.MONTH) + 1}",
                            color = Color.White.copy(alpha = 0.90f), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    }
                    IconButton(onClick = { share = true }, enabled = !deletion.busy && !moving && !zoomActive, modifier = Modifier.align(Alignment.CenterEnd).size(48.dp)) {
                        Icon(Icons.Default.Share, "Chia sẻ", tint = Color.White.copy(alpha = 0.90f), modifier = Modifier.size(26.dp))
                    }
                }

                Column(Modifier.align(Alignment.Center).zIndex(if (zoomActive) 1f else 0f)
                    .offset(y = (if (reserveActivitySlot) -3 else -31).dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    var destinationBounds by remember { mutableStateOf<Rect?>(null) }
                    Box(Modifier.fillMaxWidth().height(photoSize).zIndex(if (zoomActive) 1f else 0f).onGloballyPositioned { coordinates ->
                        val origin = coordinates.localToScreen(Offset.Zero)
                        if (origin.x.isFinite() && origin.y.isFinite()) {
                            destinationBounds = Rect(origin.x, origin.y,
                                origin.x + coordinates.size.width, origin.y + coordinates.size.height)
                        }
                    }) {
                    // Keep the square layout slot and gesture node stable. During pinch and
                    // spring-back, extend the pager's clip above and below its centered page.
                    HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth()
                        .requiredHeight(if (zoomActive) viewportHeight * 2 else photoSize)
                        .graphicsLayer {
                            val fraction = transition.value
                            val source = sourceBounds
                            val destination = destinationBounds
                            if (fraction < 1f && active.id == moment.id && source != null &&
                                destination != null && destination.height > 0f && source.width > 0f) {
                                val initialScale = (source.width / destination.height).coerceIn(0.05f, 1f)
                                scaleX = initialScale + (1f - initialScale) * fraction
                                scaleY = scaleX
                                translationX = (source.center.x - destination.center.x) * (1f - fraction)
                                translationY = (source.center.y - destination.center.y) * (1f - fraction)
                            }
                        },
                        verticalAlignment = Alignment.CenterVertically,
                        pageSize = PageSize.Fixed(photoSize),
                        reverseLayout = true,
                        contentPadding = PaddingValues(horizontal = (viewportWidth - photoSize) / 2),
                        pageSpacing = 16.dp,
                        beyondViewportPageCount = 1,
                        key = { photos[it].id },
                        userScrollEnabled = !deletion.busy && motionSettled && !zoomActive && !share && !delete && !thumbDragging) { page ->
                        val photo = photos[page]
                        val selected = page == pager.settledPage
                        val canZoomPhoto = selected && mediaActive && photo.videoUrl.isNullOrBlank()
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(photoSize).graphicsLayer {
                                val distance = kotlin.math.abs((pager.currentPage - page) + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                                scaleY = 1f - 0.28f * distance
                                if (active.id == moment.id && sourceBounds != null && page != pager.settledPage) alpha = transition.value.coerceIn(0f, 1f)
                                if (zoomActive && !selected) alpha = 0f
                            }.background(Color(0xFF1E1E20), cardShape)) {
                                var posterLoading by remember(photo.thumbnailUrl) { mutableStateOf(true) }
                                MediaAsyncImage(remember(photo.thumbnailUrl, imagePx) { photoRequest(imageContext, photo.thumbnailUrl, imagePx, PhotoRequestPurpose.Ui).build() }, remember(photo) { photo.mediaDescription() },
                                    Modifier.fillMaxSize()
                                        .then(
                                            if (canZoomPhoto) photoZoom.gestureModifier(true).then(photoZoom.imageModifier())
                                            else Modifier.clip(cardShape)
                                        ),
                                    contentScale = ContentScale.Crop,
                                    onLoading = { posterLoading = true },
                                    onSuccess = { posterLoading = false },
                                    onError = { posterLoading = false })
                                if (selected && entered && !moving && !posterLoading && !photo.videoUrl.isNullOrBlank()) {
                                    MomentVideo(photo.videoUrl, Modifier.fillMaxSize(), autoPlay = motionSettled, captionBlur = photo.overlay?.blur,
                                        zoom = if (mediaActive) photoZoom else null)
                                }
                                // Only render captions actually attached to the Moment.
                                // The timestamp below the photo is metadata, not an overlay.
                                if (photo.overlay != null || photo.caption.isNotBlank()) {
                                    androidx.compose.animation.AnimatedVisibility(
                                        visible = !zoomActive || !selected,
                                        modifier = Modifier.align(Alignment.BottomCenter),
                                        enter = androidx.compose.animation.fadeIn(tween(300)),
                                        exit = androidx.compose.animation.fadeOut(tween(300))
                                    ) {
                                        MomentCaption(photo, Modifier.padding(20.dp), pollViewModel = viewModel,
                                            pollEnabled = selected && mediaActive && motionSettled && !moving && !zoomActive)
                                    }
                                }
                            }
                        }
                    }
                    }
                    Spacer(Modifier.height(16.dp))
                    // History uses the same capture-time row for every Moment audience.
                    // Group identity and music attribution belong to Feed, not this viewer.
                    Text(time, modifier = Modifier.graphicsLayer { alpha = controlsAlpha }, color = Color.White.copy(alpha = 0.62f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    if (reserveActivitySlot) {
                        // Do not remove the bar or change its height during a swipe.
                        // Keep the old chip visible until settledPage changes, then
                        // use the new card's own cached snapshot. Never flash it out on drag.
                        Box(Modifier.fillMaxWidth().height(MomentActivityBarHeight),
                            contentAlignment = Alignment.Center) {
                            if (canShowActivity) {
                                OwnMomentActivityBar(viewModel, active, momentPalette,
                                    visible = !zoomActive && !share && !delete,
                                    interactionEnabled = !moving && !zoomActive && !share && !delete)
                            }
                        }
                    }
                }

                if (historyError != null && pager.currentPage >= (photos.size - 3).coerceAtLeast(0)) {
                    TextButton(onClick = onLoadOlder, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 86.dp)) { Text("Thử tải ảnh cũ", color = Color.White) }
                }
                // One scroll position drives both carousels. The outline is
                // a stationary overlay, not a border attached to a moving item.
                val slotWidth = viewportWidth / 5
                val dragRatio = (photoSize + 16.dp) / slotWidth
                val dragState = rememberDraggableState { delta ->
                    pager.dispatchRawDelta(delta * dragRatio)
                }
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 23.dp)
                    .height(60.dp).clipToBounds().graphicsLayer { alpha = controlsAlpha }
                    .draggable(
                        state = dragState,
                        orientation = Orientation.Horizontal,
                        enabled = !deletion.busy && photos.size > 1 && !zoomActive && !share && !delete,
                        onDragStarted = {
                            pager.stopScroll()
                            thumbDragging = true
                        },
                        onDragStopped = { velocity ->
                            try {
                                val direction = when {
                                    velocity < -600f -> -1
                                    velocity > 600f -> 1
                                    else -> 0
                                }
                                val target = (pager.currentPage + direction).coerceIn(0, photos.lastIndex)
                                pager.animateScrollToPage(target)
                            } finally {
                                thumbDragging = false
                            }
                        }
                    ), contentAlignment = Alignment.Center) {
                    val first = (pager.currentPage - 3).coerceAtLeast(0)
                    val last = (pager.currentPage + 3).coerceAtMost(photos.lastIndex)
                    for (index in first..last) {
                        val photo = photos[index]
                        key(photo.id) {
                            val position = index - pager.currentPage - pager.currentPageOffsetFraction
                            val distance = kotlin.math.abs(position)
                            val thumbSize = when {
                                distance < 1f -> (50f - 9f * distance).dp
                                distance < 2f -> (41f - 9f * (distance - 1f)).dp
                                else -> 32.dp
                            }
                            Box(Modifier.offset(x = -slotWidth * position).size(60.dp),
                                contentAlignment = Alignment.Center) {
                                MediaAsyncImage(remember(photo.thumbnailUrl, thumbnailPx) { photoRequest(imageContext, photo.thumbnailUrl, thumbnailPx, PhotoRequestPurpose.Ui).build() }, "Ảnh kỷ niệm",
                                    Modifier.size(thumbSize).clip(RoundedCornerShape(if (distance < 0.5f) 12.dp else 9.dp))
                                        .clickable(enabled = !deletion.busy && !zoomActive && !share && !delete) {
                                            photoZoom.reset()
                                            scope.launch { pager.animateScrollToPage(index) }
                                        }, contentScale = ContentScale.Crop)
                            }
                        }
                    }
                    Box(Modifier.size(60.dp)
                        .border(3.dp, Color.White.copy(alpha = 0.90f), RoundedCornerShape(18.dp)))
                }
            }
        }

        if (share) {
            MomentActionsSheet(active, own = true, onDismiss = { share = false },
                onAction = { action -> share = false; if (action == "delete") delete = true },
                shareOnly = false, compact = true)
        }
        if (delete) {
            DeleteMomentDialog(
                title = if (active.videoUrl.isNullOrBlank()) "Xóa ảnh?" else "Xóa video?",
                busy = deleting,
                onDismiss = { delete = false }
            ) { globally ->
                deleting = true
                deletion.begin(photos)
                viewModel.deleteMoment(active, globally, onSuccess = {
                    deleting = false
                    delete = false
                    deletion.success(active.id)
                }, onError = { error ->
                    deletion.clear()
                    deleting = false
                    delete = false
                    com.locket.app.designsystem.components.reportFailure(error)
                })
            }
        }
    }
}

@Composable
internal fun MemoryBackdrop(url: String) {
    AmbientBackground(url, AmbientMode.MEMORY)
}

@Composable
internal fun rememberCalendarPhotoRequest(url: String): ImageRequest {
    val context = androidx.compose.ui.platform.LocalContext.current
    val size = (context.resources.displayMetrics.widthPixels / 8).coerceAtLeast(1)
    return remember(context, url, size) { photoRequest(context, url, size, PhotoRequestPurpose.Ui).build() }
}

/** The original Memories scroll-under header geometry, also used by Conversations. */
internal val ScrollUnderTabHeaderTopPadding = 96.dp

@Composable
internal fun BoxScope.ScrollUnderTabHeader(
    title: String,
    topRampColor: Color,
    avatarUrl: String,
    onOpenProfile: () -> Unit,
    sharedProfileAvatar: Boolean
) {
    // Always draw the page-local ramp; the persistent scaffold draws the
    // shared title and avatar above it when running inside the main pager.
    Box(Modifier.fillMaxWidth().align(Alignment.TopCenter)
        .background(Brush.verticalGradient(listOf(topRampColor, topRampColor.copy(alpha = 0.88f), Color.Transparent)))
        .statusBarsPadding().padding(horizontal = 24.dp, vertical = 10.dp).height(46.dp)) {
        if (!sharedProfileAvatar) {
            Text(title, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold,
                autoSize = compactLabelSize(21.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 48.dp))
            LocketXProfileAvatar(avatarUrl, onOpenProfile, Modifier.align(Alignment.CenterEnd))
        }
    }
}

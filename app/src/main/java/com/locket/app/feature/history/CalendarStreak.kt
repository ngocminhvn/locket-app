package com.locket.app.feature.history

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.time.LocalDate

internal data class CalendarSegment(val first: Int, val last: Int, val count: Int, val showBadge: Boolean)

// Month cards have separate headers. Clip to real dates, but keep the full streak count.
internal fun calendarSegment(monthStart: LocalDate, end: LocalDate, count: Int): CalendarSegment? {
    if (count <= 0 || end < monthStart) return null
    val start = end.minusDays(count - 1L)
    val monthEnd = monthStart.withDayOfMonth(monthStart.lengthOfMonth())
    if (start > monthEnd) return null
    val offset = monthStart.dayOfWeek.value % 7
    return CalendarSegment(
        offset + maxOf(start, monthStart).dayOfMonth - 1,
        offset + minOf(end, monthEnd).dayOfMonth - 1,
        count, end <= monthEnd
    )
}

private fun streakColor(count: Int) = when {
    count >= 100 -> Color(0xFFEC9AFF)
    count >= 60 -> Color(0xFFBB9CFF)
    count >= 30 -> Color(0xFFFF7869)
    count >= 14 -> Color(0xFFFF9E51)
    count >= 7 -> Color(0xFFFFB83E)
    else -> Color(0xFFFFCD48)
}

@Composable
internal fun Modifier.calendarStreak(
    segment: CalendarSegment?,
    widths: List<Int>,
    gap: Int,
    rowGap: Int
): Modifier {
    if (segment == null) return this
    val measurer = rememberTextMeasurer()
    val color = streakColor(segment.count)
    val ink = Color(0xFF241C10)
    return drawWithCache {
        val rtl = layoutDirection == LayoutDirection.Rtl
        val pitch = widths.maxOrNull()!! + rowGap
        val pad = gap * 0.4f
        fun left(index: Int) = (0 until index % 7).sumOf { widths[it] + gap } - pad
        fun right(index: Int) = left(index) + widths[index % 7] + 2 * pad
        val first = segment.first
        val last = segment.last
        val top = first / 7 * pitch - pad
        val bottom = (last / 7 + 1) * pitch - rowGap + pad
        val start = left(first)
        val end = right(last)
        fun x(v: Float) = if (rtl) size.width - v else v
        val outline = Path().apply {
            moveTo(x(start), top)
            if (first / 7 == last / 7) {
                lineTo(x(end), top)
                lineTo(x(end), bottom)
                lineTo(x(start), bottom)
            } else {
                // A short wrap (e.g. Sat–Sun) needs a narrow bridge in the row gap.
                // Overlapping weeks share their whole inner edge without a seam.
                val bridge = if (last / 7 == first / 7 + 1 && start >= end) rowGap * 0.23f else 0f
                val upper = (first / 7 + 1) * pitch - rowGap / 2f - bridge
                val lower = last / 7 * pitch - rowGap / 2f + bridge
                lineTo(x(right(6)), top)
                if (last % 7 != 6) {
                    lineTo(x(right(6)), lower)
                    lineTo(x(end), lower)
                }
                lineTo(x(end), bottom)
                lineTo(x(left(0)), bottom)
                if (first % 7 != 0) {
                    lineTo(x(left(0)), upper)
                    lineTo(x(start), upper)
                }
            }
            close()
        }
        val stroke = Stroke(2.5.dp.toPx(), pathEffect = PathEffect.cornerPathEffect(14.dp.toPx()))
        val label = if (segment.showBadge) measurer.measure(
            segment.count.toString(), TextStyle(color = ink, fontWeight = FontWeight.ExtraBold, fontSize = 11.dp.toSp()),
            maxLines = 1, softWrap = false
        ) else null
        val h = 17.dp.toPx()
        val w = 21.dp.toPx() + (label?.size?.width ?: 0)
        val badgeX = (if (rtl) size.width - end else end - w).coerceIn(0f, (size.width - w).coerceAtLeast(0f))
        val flame = Path().apply {
            moveTo(0.28f * h, 0.15f * h)
            cubicTo(0.31f * h, 0.4f * h, 0f, 0.42f * h, 0f, 0.63f * h)
            cubicTo(0f, 0.94f * h, 0.55f * h, 0.93f * h, 0.5f * h, 0.53f * h)
            lineTo(0.42f * h, 0.36f * h)
            lineTo(0.32f * h, 0.53f * h)
            close()
        }
        onDrawWithContent {
            drawContent()
            drawPath(outline, color, style = stroke)
            if (label != null) {
                translate(badgeX, bottom - h / 2f) {
                    drawRoundRect(color, size = Size(w, h), cornerRadius = CornerRadius(h / 2f))
                    translate(5.dp.toPx(), 0f) { drawPath(flame, ink) }
                    drawText(label, topLeft = Offset(16.dp.toPx(), (h - label.size.height) / 2f))
                }
            }
        }
    }
}

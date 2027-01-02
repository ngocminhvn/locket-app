package com.locket.app.feature.caption

import android.content.Context
import androidx.compose.ui.graphics.Color
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.RectF
import android.graphics.Paint
import android.graphics.Path
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.cos
import kotlin.math.sin
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.theme.FontStylePrefs
import com.locket.app.core.model.CaptionOverlays
import com.locket.app.core.model.CaptionSymbol
import com.locket.app.core.model.captionSymbol

internal object WidgetCaptionRenderer {
    const val RENDER_VERSION = 25
    fun render(
        context: Context, moment: Moment, maxWidth: Float, widgetScale: Float,
        captionIcon: Bitmap? = null, captionBackground: Bitmap? = null
    ): Bitmap? {
        val data = moment.overlay
        val type = data?.kind.orEmpty()
        val colors = data?.colors.orEmpty()
        if (type == "color_palette" && colors.isNotEmpty()) {
            val scale = context.resources.displayMetrics.density * widgetScale
            val swatches = colors.take(5)
            val width = minOf(maxWidth * context.resources.displayMetrics.density, (14f + swatches.size * 17f) * scale).toInt().coerceAtLeast(1)
            val height = (32f * scale).toInt().coerceAtLeast(1)
            val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = RegularCaptionArgb.toInt()
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), height / 2f, height / 2f, paint)
            val spacing = width.toFloat() / swatches.size
            swatches.forEachIndexed { i, tint -> paint.color = tint; canvas.drawCircle(spacing * (i + 0.5f), height / 2f, minOf(6.5f * scale, spacing * 0.4f), paint) }
            return output
        }
        val rating = data?.rating ?: 0f
        val review = type == "review" && rating > 0f
        val comment = data?.comment.orEmpty()
        val symbol = data?.iconData.orEmpty()
        val captionSymbol = captionSymbol(type, data?.iconKind.orEmpty(), symbol)
        val clockLabel = data?.text.orEmpty().ifBlank { data?.altText.orEmpty() }.ifBlank { moment.caption }
        val clock = if (captionSymbol == CaptionSymbol.CLOCK) captionClockTime(clockLabel) else null
        val weather = data?.weatherSymbol
        val foreground = data?.let { Color(it.foreground) } ?: Color.White
        val glyph = when {
            weather != null || clock != null || review -> null
            captionSymbol != null -> captionGlyph(captionSymbol, foreground, data?.let { Color(it.iconColor) } ?: foreground)
            type == "music" && data?.iconKind != "image" && data?.iconKind != "emoji" -> musicFallbackGlyph
            else -> null
        }
        val prefix = when {
            weather != null || glyph != null || clock != null -> ""
            captionSymbol == CaptionSymbol.CLOCK -> "🕒"
            data?.iconKind == "emoji" -> symbol
            else -> ""
        }
        // The accessibility label includes both answers. They get their own visual slot.
        val options = if (type == "poll") CaptionOverlays.pollOptions(moment) else null
        val question = data?.text.orEmpty().trim().replace('\n', ' ')
        val badge = options?.takeIf { question.isNotEmpty() }
        val label = if (badge != null) question else if (type == "poll") CaptionOverlays.label(moment) else if (review) comment.takeIf { it.isNotBlank() }?.let { "“$it”" }.orEmpty() else if (clock != null || weather != null || glyph != null) clockLabel.ifBlank { CaptionOverlays.label(moment) } else listOf(prefix, data?.text.orEmpty()).filter { it.isNotBlank() }.joinToString(" ")
            .ifBlank { CaptionOverlays.label(moment) }
        if (!review && label.isBlank()) return null
        val newerStyle = type == "music" || type == "poll" || type == "color_palette"
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 13f
            typeface = FontStylePrefs.widgetTypeface(context, bold = type == "poll" || type == "streak")
            this.color = data?.foreground ?: if (newerStyle) 0xE6FFFFFF.toInt() else 0xFFFFFFFF.toInt()
        }
        val available = maxWidth / widgetScale
        // Wrap at word boundaries, keeping short captions compact. Preserve explicit line breaks.
        val glyphSize = paint.textSize * (if (clock != null || type == "music") 21f else 22f) / 17f
        // StaticLayout takes integer widths. Reserve whole units so subtracting the icon
        // cannot turn a measured width of 35 into 34.999996 and truncate the label.
        val iconSpace = when {
            available < 44f || review -> 0f
            clock != null || glyph != null || weather != null || captionIcon != null || (data?.iconKind == "image" && symbol.isNotBlank()) -> kotlin.math.ceil(glyphSize + 4f)
            else -> 0f
        }
        val padding = 7f
        val desiredWidth = kotlin.math.ceil(Layout.getDesiredWidth(label, paint)).coerceAtLeast(1f) + 2 * padding + iconSpace
        val preferredWidth = when {
            review -> maxOf(100f, desiredWidth)
            badge != null -> maxOf(48f, desiredWidth)
            else -> desiredWidth
        }
        val width = minOf(preferredWidth, available).coerceAtLeast(12f)
        val scale = context.resources.displayMetrics.density * widgetScale
        val horizontalPadding = minOf(padding, (width - 1f) / 2f)
        val drawnIconSpace = if (width >= 44f) iconSpace else 0f
        val textWidth = (width - 2 * horizontalPadding - drawnIconSpace).toInt().coerceAtLeast(1)
        val wraps = label.contains('\n') || Layout.getDesiredWidth(label, paint) > textWidth
        val textLayout = if (label.isNotBlank()) StaticLayout.Builder.obtain(label, 0, label.length, paint, textWidth)
            .setAlignment(if (review) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            // Compact baseline spacing for long plain captions; retain the existing review layout.
            .setLineSpacing(if (wraps && !review) -2f else 0f, 1f)
            .setMaxLines(if (review || type == "poll") 1 else data?.maxLines ?: 4)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build() else null
        val multiline = (textLayout?.lineCount ?: 0) > 1
        val textHeight = (textLayout?.height ?: 0).toFloat()
        val height = when {
            review && comment.isNotBlank() -> maxOf(42f, 26f + textHeight + 6f)
            review -> 30f
            else -> maxOf(32f, textHeight + 14f)
        }
        val cornerRadius = minOf(17f, height / 2f)
        val headroom = if (badge != null) 18f else 0f
        val bitmap = Bitmap.createBitmap(kotlin.math.ceil(width * scale).toInt().coerceAtLeast(1),
            kotlin.math.ceil((height + headroom) * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bitmap.density = context.resources.displayMetrics.densityDpi
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        canvas.translate(0f, headroom)
        // Draw only the translucent pill; never resample/blur the photo under it.
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                review -> 0xB3000000.toInt()
                clock != null || data?.blur == "regular" -> RegularCaptionArgb.toInt()
                !newerStyle && multiline -> 0x59000000.toInt()
                data?.blur == "ultra_thin" -> 0x66333333.toInt()
                else -> if (newerStyle) 0x66333333.toInt() else 0x40000000.toInt()
            }
            if (colors.size >= 2) {
                // Gradient stops already carry their own alpha.
                alpha = 255
                shader = LinearGradient(0f, 0f, 0f, height, colors.toIntArray(), null, Shader.TileMode.CLAMP)
            } else if (colors.isNotEmpty()) color = colors.first()
        }
        canvas.drawRoundRect(0f, 0f, width, height, cornerRadius, cornerRadius, bg)
        if (type == "star_sign" && captionBackground == null) {
            val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xA6FFFFFF.toInt() }
            forEachCaptionStar(width, height) { x, y, radius ->
                canvas.drawCircle(x, y, radius * 0.55f, star)
                if (radius > height * 0.02f) {
                    star.strokeWidth = radius * 0.4f
                    canvas.drawLine(x - radius, y, x + radius, y, star)
                    canvas.drawLine(x, y - radius, x, y + radius, star)
                }
            }
        }
        if (captionBackground != null) {
            val save = canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, width, height), cornerRadius, cornerRadius, Path.Direction.CW) })
            canvas.drawBitmap(captionBackground, null, RectF(0f, 0f, width, height), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            canvas.restoreToCount(save)
        }
        if (clock != null && drawnIconSpace > 0f) {
            val dial = glyphSize
            CaptionClockFace(clock).draw(canvas, horizontalPadding, (height - dial) / 2f, dial)
        } else if (weather != null && drawnIconSpace > 0f) {
            CaptionWeatherFace(weather).draw(canvas, horizontalPadding, (height - glyphSize) / 2f, glyphSize)
        } else if (glyph != null && drawnIconSpace > 0f) {
            glyph.draw(canvas, horizontalPadding, (height - glyphSize) / 2f, glyphSize)
        } else if (captionIcon != null && drawnIconSpace > 0f) {
            val top = (height - glyphSize) / 2f
            val bounds = RectF(horizontalPadding, top, horizontalPadding + glyphSize, top + glyphSize)
            val save = canvas.save()
            val fitX = glyphSize / captionIcon.width
            val fitY = glyphSize / captionIcon.height
            val fit = if (type == "music") {
                val r = glyphSize * 3f / 21f
                canvas.clipPath(Path().apply { addRoundRect(bounds, r, r, Path.Direction.CW) })
                maxOf(fitX, fitY)
            } else minOf(fitX, fitY)
            canvas.translate(bounds.centerX(), bounds.centerY())
            canvas.scale(fit, fit)
            val halfW = captionIcon.width / 2f
            val halfH = captionIcon.height / 2f
            canvas.drawBitmap(captionIcon, null, RectF(-halfW, -halfH, halfW, halfH),
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            canvas.restoreToCount(save)
        }
        if (type == "weather" && data != null) {
            val save = canvas.save()
            val clip = Path().apply { addRoundRect(RectF(0f, 0f, width, height), cornerRadius, cornerRadius, Path.Direction.CW) }
            canvas.clipPath(clip)
            val cover = data.cloudCover ?: 0f
            if (cover > 0f) {
                val cloud = Paint(Paint.ANTI_ALIAS_FLAG)
                for (i in 0..3) {
                    val x = width * (0.16f + i * 0.25f)
                    val y = height * (0.8f + (i % 2) * 0.12f)
                    val radius = height * 0.65f
                    cloud.shader = RadialGradient(x, y, radius, ((cover * 0.24f * 255).toInt() shl 24) or 0xFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
                    canvas.drawCircle(x, y, radius, cloud)
                }
            }
            if (data.snow) {
                val snow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt(); textSize = 6f }
                for (i in 0..5) canvas.drawText("❄", width * (i + 0.5f) / 6f, if (i % 2 == 0) 6f else height - 1f, snow)
            }
            canvas.restoreToCount(save)
        }
        if (review) {
            val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = 0xFFFFC107.toInt()
            }
            repeat(5) { i ->
                val spacing = minOf(26f * 30f / 36f, (width - 13.33f).coerceAtLeast(1f) / 5f)
                val radiusOuter = spacing * 0.37f
                val cx = width / 2f + (i - 2) * spacing
                val cy = if (comment.isBlank()) height / 2f else 15f
                val points = List(10) { j ->
                    val angle = -Math.PI / 2 + j * Math.PI / 5
                    val radius = radiusOuter * if (j % 2 == 0) 1f else 0.49f
                    android.graphics.PointF(cx + (cos(angle) * radius).toFloat(), cy + (sin(angle) * radius).toFloat())
                }
                val path = Path().apply {
                    points.forEachIndexed { j, point ->
                        val previous = points[(j + 9) % 10]
                        val next = points[(j + 1) % 10]
                        val beforeX = point.x + (previous.x - point.x) * 0.20f
                        val beforeY = point.y + (previous.y - point.y) * 0.20f
                        val afterX = point.x + (next.x - point.x) * 0.20f
                        val afterY = point.y + (next.y - point.y) * 0.20f
                        if (j == 0) moveTo(beforeX, beforeY) else lineTo(beforeX, beforeY)
                        quadTo(point.x, point.y, afterX, afterY)
                    }
                    close()
                }
                val filled = (rating - i).coerceIn(0f, 1f)
                starPaint.style = Paint.Style.FILL
                starPaint.alpha = 97
                canvas.drawPath(path, starPaint)
                starPaint.alpha = 255
                if (filled > 0f) {
                    val save = canvas.save()
                    canvas.clipRect(cx - radiusOuter, cy - radiusOuter, cx - radiusOuter + 2f * radiusOuter * filled, cy + radiusOuter)
                    starPaint.style = Paint.Style.FILL
                    canvas.drawPath(path, starPaint)
                    canvas.restoreToCount(save)
                }
            }
        }
        if (textLayout != null) {
            val top = if (review) 26f + (height - 26f - textHeight) / 2f
                else (height - textHeight) / 2f
            val save = canvas.save()
            canvas.translate(horizontalPadding + drawnIconSpace, top)
            textLayout.draw(canvas)
            canvas.restoreToCount(save)
        }
        if (badge != null) {
            drawPollBadge(canvas, width, badge, colors.firstOrNull() ?: 0xFF685AF7.toInt())
        }
        return bitmap
    }

    private fun drawPollBadge(canvas: Canvas, width: Float, answers: Pair<String, String>, tint: Int) {
        val save = canvas.save()
        // The rotated 42 x 20 badge overlaps the pill by 5 units, clear of the text.
        canvas.translate(width - 23f, -5f)
        canvas.rotate(6f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint }
        canvas.drawRoundRect(-21f, -10f, 21f, 10f, 10f, 10f, paint)
        paint.color = android.graphics.Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        fun answer(value: String, x: Float) {
            paint.textSize = 13f
            val measured = paint.measureText(value)
            if (measured > 17f) paint.textSize *= 17f / measured
            canvas.drawText(value, x, -(paint.ascent() + paint.descent()) / 2f, paint)
        }
        answer(answers.first, -9.5f)
        answer(answers.second, 9.5f)
        canvas.restoreToCount(save)
    }
}

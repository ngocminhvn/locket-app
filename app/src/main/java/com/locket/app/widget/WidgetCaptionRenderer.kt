package com.locket.app.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.RectF
import android.graphics.Paint
import android.graphics.Path
import com.locket.app.ui.theme.FontStylePrefs
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.locket.app.model.Moment
import com.locket.app.model.CaptionOverlays
import com.locket.app.model.CaptionSymbol
import com.locket.app.model.captionSymbol
import kotlin.math.cos
import kotlin.math.sin

internal object WidgetCaptionRenderer {
    const val RENDER_VERSION = 9
    fun render(
        context: Context, moment: Moment, maxWidth: Float, widgetScale: Float,
        photo: Bitmap? = null, photoSide: Float = 0f, left: Float = 0f,
        bottom: Float = 0f, avatarSize: Float = 0f
    ): Bitmap? {
        val data = moment.overlay
        val type = data?.kind.orEmpty()
        val styledCaption = type == "standard" || type == "static_content"
        val colors = if (styledCaption || type == "weather") data?.colors.orEmpty() else emptyList()
        val rating = data?.rating ?: 0f
        val review = type == "review" && rating > 0f
        val comment = data?.comment.orEmpty()
        val symbol = data?.iconData.orEmpty()
        val prefix = when (captionSymbol(type, data?.iconKind.orEmpty(), symbol)) {
            CaptionSymbol.LOCATION -> "📍"
            CaptionSymbol.CLOCK -> "🕒"
            CaptionSymbol.FLAME -> "🔥"
            CaptionSymbol.SUN -> "☀"
            CaptionSymbol.MOON -> "☾"
            CaptionSymbol.PARTLY_CLOUDY -> "🌤"
            CaptionSymbol.SNOW -> "❄"
            CaptionSymbol.RAIN -> "☂"
            CaptionSymbol.THUNDER -> "⛈"
            CaptionSymbol.CLOUD -> "☁"
            CaptionSymbol.WIND -> "💨"
            CaptionSymbol.FOG -> "🌫"
            CaptionSymbol.SLEET -> "🌨"
            null -> if (data?.iconKind == "emoji") symbol else ""
        }
        val label = if (review) comment else listOf(prefix, data?.text.orEmpty()).filter { it.isNotBlank() }.joinToString(" ")
            .ifBlank { CaptionOverlays.label(moment) }
        if (!review && label.isBlank()) return null
        // Slightly smaller caption pill and text at every widget size; leave the avatar unchanged.
        val captionScale = widgetScale * 0.89f
        val scale = context.resources.displayMetrics.density * captionScale
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 14f
            typeface = FontStylePrefs.widgetTypeface(context, bold = true)
            this.color = data?.foreground?.takeIf { styledCaption } ?: 0xFFFFFFFF.toInt()
        }
        val limit = (maxWidth / captionScale).coerceAtLeast(12f)
        // Wrap at word boundaries, keeping short captions compact. Preserve explicit line breaks.
        val desiredWidth = kotlin.math.ceil(Layout.getDesiredWidth(label, paint)).coerceAtLeast(1f) + 16f
        // The reference uses a compact, left-aligned multiline card, roughly 60% of the photo.
        val multilineCandidate = !review && (label.contains('\n') || desiredWidth > limit)
        val widthLimit = if (multilineCandidate && photoSide > 0f)
            minOf(limit, (photoSide * .60f / captionScale).coerceAtLeast(12f)) else limit
        val width = (if (review) maxOf(100f, desiredWidth) else desiredWidth).coerceIn(12f, widthLimit)
        val horizontalPadding = minOf(8f, (width - 1f) / 2f)
        val textWidth = (width - 2 * horizontalPadding).toInt().coerceAtLeast(1)
        val wraps = label.contains('\n') || Layout.getDesiredWidth(label, paint) > textWidth
        val textLayout = if (label.isNotBlank()) StaticLayout.Builder.obtain(label, 0, label.length, paint, textWidth)
            .setAlignment(if (wraps) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            // Compact baseline spacing for long plain captions; retain the existing review layout.
            .setLineSpacing(if (wraps && !review) -2f else 0f, 1f)
            .setMaxLines(3)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build() else null
        val multiline = (textLayout?.lineCount ?: 0) > 1
        val textHeight = (textLayout?.height ?: 0).toFloat()
        val height = when {
            review && comment.isNotBlank() -> maxOf(42f, 26f + textHeight + 6f)
            review -> 30f
            multiline -> maxOf(30f, textHeight + 14f)
            else -> maxOf(30f, textHeight + 16f)
        }
        val cornerRadius = if (multiline) minOf(18f, height / 2f) else height / 2f
        val bitmap = Bitmap.createBitmap((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bitmap.density = context.resources.displayMetrics.densityDpi
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        // The sample's long text card is translucent, not a pixelated resampling of the photo.
        if (photo != null && photoSide > 0f && !multiline && (!styledCaption || colors.isEmpty())) {
            val captionHeight = height * captionScale
            val top = photoSide - bottom - (maxOf(avatarSize, captionHeight) + captionHeight) / 2f
            drawBackdrop(canvas, photo, photoSide, left, top, width, height, captionScale, cornerRadius)
        }
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                review -> 0xB3000000.toInt()
                multiline -> 0x59000000.toInt()
                // Original material blur: regular rgba(51,51,51,0.8), ultra_thin rgba(51,51,51,0.4).
                data?.blur == "regular" -> 0xCC333333.toInt()
                data?.blur == "ultra_thin" -> 0x66333333.toInt()
                else -> 0x40000000.toInt()
            }
            if (colors.size >= 2) {
                shader = LinearGradient(0f, 0f, 0f, height, colors.toIntArray(), null, Shader.TileMode.CLAMP)
            } else if (colors.isNotEmpty()) color = colors.first()
        }
        canvas.drawRoundRect(0f, 0f, width, height, cornerRadius, cornerRadius, bg)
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
            canvas.translate(horizontalPadding, top)
            textLayout.draw(canvas)
            canvas.restoreToCount(save)
        }
        return bitmap
    }

    /** Sample the same center-cropped photo under the pill; blur only the sampled backdrop.
     *  A tiny intermediate bitmap provides inexpensive soft filtering on older Android versions.
     */
    private fun drawBackdrop(
        canvas: Canvas, photo: Bitmap, photoSide: Float, left: Float, top: Float,
        width: Float, height: Float, widgetScale: Float, cornerRadius: Float
    ) {
        val cropSide = minOf(photo.width, photo.height).toFloat()
        val originX = (photo.width - cropSide) / 2f
        val originY = (photo.height - cropSide) / 2f
        val factor = cropSide / photoSide
        val x0 = (originX + left * factor).toInt().coerceIn(0, photo.width - 1)
        val y0 = (originY + top * factor).toInt().coerceIn(0, photo.height - 1)
        val x1 = (originX + (left + width * widgetScale) * factor).toInt().coerceIn(x0 + 1, photo.width)
        val y1 = (originY + (top + height * widgetScale) * factor).toInt().coerceIn(y0 + 1, photo.height)
        val tiny = Bitmap.createBitmap(
            (width / 3.5f).toInt().coerceAtLeast(1),
            (height / 3.5f).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        val filter = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        Canvas(tiny).drawBitmap(photo, android.graphics.Rect(x0, y0, x1, y1),
            RectF(0f, 0f, tiny.width.toFloat(), tiny.height.toFloat()), filter)
        val save = canvas.save()
        val clip = Path().apply {
            addRoundRect(RectF(0f, 0f, width, height), cornerRadius, cornerRadius, Path.Direction.CW)
        }
        canvas.clipPath(clip)
        canvas.drawBitmap(tiny, null, RectF(0f, 0f, width, height), filter)
        canvas.restoreToCount(save)
        tiny.recycle()
    }

}

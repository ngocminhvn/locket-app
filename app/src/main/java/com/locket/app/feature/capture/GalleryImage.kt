package com.locket.app.feature.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import com.locket.app.core.media.readSmallMomentOriginal
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Crop coordinates are in the oriented editor. Always reopen the source for final pixels. */
internal class GalleryImage(private val open: () -> InputStream) {
    private var bytes: ByteArray? = null
    private var width = 0
    private var height = 0
    private var orientation = 1
    private fun stream() = bytes?.inputStream() ?: open()

    fun editor(screenSide: Int): GalleryCropSource {
        bytes = open().use(::readSmallMomentOriginal)
        orientation = try {
            stream().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
        } catch (_: java.io.IOException) { 1 }
        val limit = screenSide.coerceIn(720, 2048)
        val bitmap = if (Build.VERSION.SDK_INT >= 28) {
            decodeModern(null, limit)
        } else {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            stream().use { BitmapFactory.decodeStream(it, null, options) }
            require(options.outWidth > 0 && options.outHeight > 0)
            width = if (orientation in 5..8) options.outHeight else options.outWidth
            height = if (orientation in 5..8) options.outWidth else options.outHeight
            options.inJustDecodeBounds = false
            options.inSampleSize = sample(maxOf(width, height), limit)
            if (maxOf(width, height) / options.inSampleSize > limit) options.inSampleSize *= 2
            orient(checkNotNull(stream().use { BitmapFactory.decodeStream(it, null, options) }))
        }
        return GalleryCropSource(bitmap, bytes?.takeIf { width == height && orientation in 0..1 }, this)
    }

    fun select(editor: Bitmap, crop: SquareCrop): GalleryCropSource {
        val full = width == height && crop.x == 0 && crop.y == 0 &&
            crop.side == editor.width && crop.side == editor.height
        val original = bytes?.takeIf { full && orientation in 0..1 }
        if (full && width == editor.width) return GalleryCropSource(editor, original)
        val side = (crop.side * (minOf(width, height).toDouble() / minOf(editor.width, editor.height)))
            .roundToInt().coerceIn(1, minOf(width, height))
        val x = (crop.x.toDouble() * width / editor.width).roundToInt().coerceIn(0, width - side)
        val y = (crop.y.toDouble() * height / editor.height).roundToInt().coerceIn(0, height - side)
        val region = Rect(x, y, x + side, y + side)
        val bitmap = if (Build.VERSION.SDK_INT >= 28) decodeModern(region, 4096) else decodeLegacy(region)
        return GalleryCropSource(bitmap, original)
    }

    @androidx.annotation.RequiresApi(28)
    private fun decodeModern(region: Rect?, limit: Int): Bitmap {
        val source = bytes?.let { ImageDecoder.createSource(ByteBuffer.wrap(it)) }
            ?: checkNotNull(uriSource).invoke()
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (region == null) {
                width = info.size.width
                height = info.size.height
            } else check(width == info.size.width && height == info.size.height)
            val scale = minOf(1.0, limit.toDouble() / (region?.width() ?: maxOf(width, height)))
            val w = (width * scale).roundToInt().coerceAtLeast(1)
            val h = (height * scale).roundToInt().coerceAtLeast(1)
            if (scale < 1.0) decoder.setTargetSize(w, h)
            if (region != null) {
                val side = minOf(region.width(), limit)
                val left = (region.left * scale).roundToInt().coerceIn(0, w - side)
                val top = (region.top * scale).roundToInt().coerceIn(0, h - side)
                decoder.setCrop(Rect(left, top, left + side, top + side))
            }
        }
    }

    private fun sample(side: Int, limit: Int): Int {
        var factor = 1
        while (side / (factor * 2) >= limit) factor *= 2
        return factor
    }

    private fun orient(bitmap: Bitmap): Bitmap {
        if (orientation !in 2..8) return bitmap
        val transform = Matrix().apply {
            when (orientation) {
                2 -> setScale(-1f, 1f)
                3 -> setRotate(180f)
                4 -> setScale(1f, -1f)
                5 -> { setRotate(90f); postScale(-1f, 1f) }
                6 -> setRotate(90f)
                7 -> { setRotate(-90f); postScale(-1f, 1f) }
                8 -> setRotate(-90f)
                else -> Unit
            }
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, false)
            .also { if (it !== bitmap) bitmap.recycle() }
    }

    @Suppress("DEPRECATION")
    private fun decodeLegacy(r: Rect): Bitmap = stream().use { input ->
        val decoder = checkNotNull(BitmapRegionDecoder.newInstance(input, false))
        try {
            val x = if (orientation in listOf(2, 3, 6, 7)) width - r.right else r.left
            val y = if (orientation in listOf(3, 4, 7, 8)) height - r.bottom else r.top
            val left = if (orientation in 5..8) y else x
            val top = if (orientation in 5..8) x else y
            val raw = Rect(left, top, left + r.width(), top + r.width())
            val opts = BitmapFactory.Options().apply { inSampleSize = sample(r.width(), 4096) }
            orient(checkNotNull(decoder.decodeRegion(raw, opts)))
        } finally { decoder.recycle() }
    }

    private var uriSource: (() -> ImageDecoder.Source)? = null

    companion object {
        fun from(context: Context, uri: Uri): GalleryImage {
            val resolver = context.applicationContext.contentResolver
            return GalleryImage { checkNotNull(resolver.openInputStream(uri)) }.apply {
                if (Build.VERSION.SDK_INT >= 28) uriSource = { ImageDecoder.createSource(resolver, uri) }
            }
        }
    }
}

package com.locket.app.feature.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** Only bytes already prepared for the outbox are eligible for the final review. */
internal fun decodePostedPhoto(bytes: ByteArray, displaySide: Int): Bitmap {
    require(displaySide > 0)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= displaySide) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        ?: error("Không giải mã được ảnh chuẩn bị gửi")
}

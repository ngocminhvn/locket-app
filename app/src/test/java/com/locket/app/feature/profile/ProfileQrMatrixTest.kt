package com.locket.app.feature.profile

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class ProfileQrMatrixTest {
    private val link = "https://locket.camera/links/C1cNEAfcFX6dB3CZA"

    @Test fun matrixMatchesOriginalEncoderWithoutCharsetHint() {
        val (bits, n) = profileQrMatrix(link)!!
        // 45 ký tự ở EC H = version 6 (41x41), khớp QR gốc đã giải mã.
        assertEquals(41, n)

        val plain = Encoder.encode(link, ErrorCorrectionLevel.H).matrix!!
        for (y in 0 until n) for (x in 0 until n) {
            assertEquals("module $x,$y", plain.get(x, y).toInt() == 1, bits[y * n + x])
        }

        // Hint UTF-8 chèn segment ECI làm ma trận khác gốc; không được quay lại.
        val withEci = Encoder.encode(
            link, ErrorCorrectionLevel.H,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")
        ).matrix!!
        var differs = withEci.width != n
        if (!differs) {
            outer@ for (y in 0 until n) for (x in 0 until n) {
                if ((withEci.get(x, y).toInt() == 1) != bits[y * n + x]) {
                    differs = true
                    break@outer
                }
            }
        }
        assertFalse("matrix must not contain the ECI segment", !differs)
        assertNotNull(bits)
    }
}

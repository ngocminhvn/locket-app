package com.locket.app.feature.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PasswordChangeValidationTest {
    @Test fun validChangePasses() {
        assertNull(passwordChangeError("old-pass", "new-pass", "new-pass"))
    }

    @Test fun emptyCurrentRejected() {
        assertEquals("Nhập mật khẩu hiện tại", passwordChangeError("", "new-pass", "new-pass"))
    }

    @Test fun shortNewRejected() {
        assertEquals(
            "Mật khẩu mới cần ít nhất 6 ký tự",
            passwordChangeError("old-pass", "12345", "12345")
        )
    }

    @Test fun sameAsCurrentRejected() {
        assertEquals(
            "Mật khẩu mới phải khác mật khẩu hiện tại",
            passwordChangeError("same-pass", "same-pass", "same-pass")
        )
    }

    @Test fun mismatchedConfirmRejected() {
        assertEquals(
            "Mật khẩu xác nhận chưa khớp",
            passwordChangeError("old-pass", "new-pass", "other-pass")
        )
    }
}

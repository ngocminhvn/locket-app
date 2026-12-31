package com.locket.app.core.network

import org.junit.Assert.*
import org.junit.Test

class InviteLinkTest {
    private val base = "https://locket.camera"
    private val long = "$base/invites/A_b-c9"
    private val short = "$base/links/0123456789abcdefG"
    private val wrapper = "https://locket.page.link/?link=https%3A%2F%2Flocket.camera%2Finvites%2FA_b-c9%3Ftype%3DQRCode"

    @Test fun canonicalLinks() {
        assertEquals("$long?type=QRCode", InviteLink.parse(wrapper)?.url)
        assertEquals("$long?type=CopyLink", InviteLink.parse("$long/?other=1&type=CopyLink")?.url)
        assertEquals(long, InviteLink.parse("$long?type=bad%2Ftype")?.url)
        assertEquals(short, InviteLink.parse("$short/?tracking=1")?.url)
        assertEquals(short, InviteLink.fromShare("Thêm bạn\n$short")?.url)
        assertNull(InviteLink.fromShare("$short $long"))
        assertNull(InviteLink.parse(wrapper, allowWrapper = false))
        assertFalse(InviteLink.parse(long).toString().contains("A_b-c9"))
    }

    @Test fun rejectInvalidTargets() {
        listOf("$base/invites", "$base/referrals/A", "$long#abc", "$long%2Fa", "$long%5Ca",
            "$base/invites/../A", "$base/invites/" + "a".repeat(257), "$short!", short.dropLast(1),
            "$wrapper&link=$long", "$wrapper&%6cink=$short", "https://locket.page.link/?link=https://bad.example/",
            "http://locket.camera/invites/A", "https://locket.camera:443/invites/A",
            "https://me@locket.camera/invites/A", "https://locket.camera.evil/invites/A",
            " $long", "$long?x=" + "x".repeat(4096)).forEach { assertNull(it, InviteLink.parse(it)) }
    }

    @Test fun pendingFollowsFirstAccountOnly() {
        val item = PendingInvite(InviteLink.parse(long)!!, "view", 100, "")
        val bound = item.forAccount("one", 101)!!
        assertEquals("one", bound.owner)
        assertNull(bound.forAccount("two", 102))
        assertNull(bound.forAccount("", 102))
        assertNull(bound.forAccount("one", 99))
        assertSame(bound, bound.forAccount("one", 99 + PendingInvite.TTL))
        assertNull(bound.forAccount("one", 100 + PendingInvite.TTL))
        assertFalse(bound.toString().contains("A_b-c9"))
    }

    @Test fun duplicateDoesNotRefreshExpiryOrDismissNewLink() {
        val first = PendingInvite(InviteLink.parse(long)!!, "view", 100, "one")
        val duplicate = PendingInvite(InviteLink.parse(long)!!, "paste", 200, "one")
        assertSame(first, first.replace(duplicate))
        val next = PendingInvite(InviteLink.parse(short)!!, "qrCodeScan", 300, "one")
        assertSame(next, first.replace(next).dismiss(first.version))
        assertNull(next.dismiss(next.version))
    }
}

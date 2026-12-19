package com.locket.app.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfilePictureRemovalTest {
    private val base = "https://firebasestorage.googleapis.com/v0/b/locket-img/o/"
    private val objectUrl = base + "users%2Fme%2Fpublic%2Fprofile_pic.jpg"

    @Test fun explicitNullIsPreservedOnTheWire() {
        assertEquals("""{"data":{"profile_picture_url":null}}""", profilePicturePayload(null).toString())
        assertEquals("""{"data":{"profile_picture_url":"$objectUrl"}}""", profilePicturePayload(objectUrl).toString())
    }

    @Test fun onlyCanonicalTargetsAreReturned() {
        for (extension in listOf("jpg", "jpeg", "webp")) {
            val target = objectUrl.removeSuffix("jpg") + extension
            assertEquals(target, ownedAvatarObject("me", "$target?alt=media&token=ignored"))
            assertEquals(target, ownedAvatarObject("me", "gs://locket-img/users/me/public/profile_pic.$extension"))
            assertEquals(target, ownedAvatarObject("me", target.replace("%2F", "%2f")))
        }
    }

    @Test fun unrelatedObjectsAreNeverDeleted() {
        for (url in listOf(
            objectUrl.replace("locket-img", "other"),
            objectUrl.replace("googleapis.com", "example.org"),
            objectUrl.replace("public", "private"),
            objectUrl.replace("profile_pic", "other"),
            objectUrl.replace("jpg", "png"),
            "${objectUrl}%2Fextra", objectUrl.replace("%2F", "%252F"),
            "https://example.org/?url=$objectUrl"
        )) assertNull(ownedAvatarObject("me", url))
        assertNull(ownedAvatarObject("other", objectUrl))
        assertNull(ownedAvatarObject("", objectUrl))
    }
}

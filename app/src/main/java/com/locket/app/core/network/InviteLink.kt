package com.locket.app.core.network

import java.net.URI
import java.net.URLDecoder

internal class InviteLink private constructor(val url: String, val token: String?) {
    override fun toString() = "InviteLink(<redacted>)"

    companion object {
        private val invite = Regex("/invites/([A-Za-z0-9_-]{1,256})/?")
        private val short = Regex("/links/([A-Za-z0-9]{17})/?")
        private val channel = Regex("[A-Za-z0-9_-]{1,64}")

        fun fromShare(text: String): InviteLink? {
            if (text.length > 4096) return null
            val value = text.trim()
            if (value.startsWith("locket.camera/") && value.none { it.isWhitespace() })
                return parse("https://$value")
            return value.split(Regex("""\s+""")).mapNotNull { parse(it) }.singleOrNull()
        }

        fun parse(raw: String, allowWrapper: Boolean = true): InviteLink? {
            if (raw.length !in 1..4096) return null
            val uri = runCatching { URI(raw) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", true) || uri.rawFragment != null ||
                uri.host == null || uri.rawAuthority != uri.host) return null
            fun values(key: String) = uri.rawQuery.orEmpty().split('&').mapNotNull {
                if (URLDecoder.decode(it.substringBefore('='), "UTF-8") == key)
                    URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") else null
            }
            if (allowWrapper && uri.host.equals("locket.page.link", true) && uri.rawPath in listOf("", "/")) {
                return parse(values("link").singleOrNull() ?: return null, false)
            }
            if (!uri.host.equals("locket.camera", true)) return null
            short.matchEntire(uri.rawPath)?.let {
                return InviteLink("https://locket.camera/links/" + it.groupValues[1], null)
            }
            val token = invite.matchEntire(uri.rawPath)?.groupValues?.get(1) ?: return null
            val type = values("type").singleOrNull()?.takeIf(channel::matches)
            return InviteLink("https://locket.camera/invites/" + token + (type?.let { "?type=$it" } ?: ""), token)
        }
    }
}

internal data class PendingInvite(
    val link: InviteLink, val source: String, val received: Long,
    val owner: String, val version: String = java.util.UUID.randomUUID().toString()
) {
    fun forAccount(uid: String, now: Long): PendingInvite? = when {
        now < received || now - received >= TTL -> null
        owner == uid -> this
        owner.isEmpty() -> copy(owner = uid)
        else -> null
    }

    fun replace(next: PendingInvite): PendingInvite =
        forAccount(next.owner, next.received)?.takeIf { it.link.url == next.link.url } ?: next

    fun dismiss(id: String) = takeUnless { version == id }

    companion object { const val TTL = 86_400_000L }
}

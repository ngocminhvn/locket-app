package com.locket.app.core.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only explicit public LocketX profile/invitation links; no discovery or enumeration. */
internal object PublicLocketXInvite {
    private val usernamePattern = Regex("[A-Za-z0-9._]{1,64}")
    private val embeddedToken = Regex("(?:invites/|invites%2[Ff])([A-Za-z0-9]{28}[A-Fa-f0-9]{16})(?![A-Za-z0-9])")
    class Target(val username: String)

    fun parse(input: String): Target? {
        val value = input.trim()
        val bare = value.removePrefix("@")
        if (usernamePattern.matches(bare)) return Target(username = bare)
        val url = (if (value.startsWith("locket.cam/"))
            "https://$value" else value).toHttpUrlOrNull() ?: return null
        if (url.scheme != "https" || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        val segments = url.pathSegments.filter { it.isNotEmpty() }
        return when {
            url.host == "locket.cam" && segments.size == 1 && usernamePattern.matches(segments[0]) ->
                Target(username = segments[0])
            else -> null
        }
    }

    fun profileUrl(username: String): HttpUrl {
        require(usernamePattern.matches(username))
        return HttpUrl.Builder().scheme("https").host("locket.cam").addPathSegment(username).build()
    }

    fun extractToken(html: String): String {
        val tokens = embeddedToken.findAll(html).map { it.groupValues[1] }.toSet()
        check(tokens.size == 1) { "Trang Locket không chứa một lời mời hợp lệ" }
        return tokens.single()
    }

    fun officialUrl(input: String): String? =
        InviteLink.parse(input)?.url ?: parse(input)?.let { profileUrl(it.username).toString() }
}

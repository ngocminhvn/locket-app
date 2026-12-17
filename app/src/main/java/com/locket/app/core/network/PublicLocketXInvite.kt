package com.locket.app.core.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only explicit public LocketX profile/invitation links; no discovery or enumeration. */
internal object PublicLocketXInvite {
    private val usernamePattern = Regex("[A-Za-z0-9._]{1,64}")
    private val tokenPattern = Regex("[A-Za-z0-9]{28}[A-Fa-f0-9]{16}")
    private val embeddedToken = Regex("(?:invites/|invites%2[Ff])([A-Za-z0-9]{28}[A-Fa-f0-9]{16})(?![A-Za-z0-9])")
    private val avatarUid = Regex("users(?:/|%2[Ff])([A-Za-z0-9]{28})(?:/|%2[Ff])public")
    data class Target(val username: String? = null, val inviteToken: String? = null)

    fun parse(input: String): Target? {
        val value = input.trim()
        val bare = value.removePrefix("@")
        if (usernamePattern.matches(bare)) return Target(username = bare)
        val url = (if (value.startsWith("locket.cam/") || value.startsWith("locket.camera/"))
            "https://$value" else value).toHttpUrlOrNull() ?: return null
        if (url.scheme != "https" || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        val segments = url.pathSegments.filter { it.isNotEmpty() }
        return when {
            url.host == "locket.cam" && segments.size == 1 && usernamePattern.matches(segments[0]) ->
                Target(username = segments[0])
            url.host == "locket.camera" && segments.size == 2 && segments[0] == "invites" && tokenPattern.matches(segments[1]) ->
                Target(inviteToken = segments[1])
            else -> null
        }
    }

    fun profileUrl(username: String): HttpUrl {
        require(usernamePattern.matches(username))
        return HttpUrl.Builder().scheme("https").host("locket.cam").addPathSegment(username).build()
    }

    fun extractToken(html: String): String {
        val tokens = embeddedToken.findAll(html).map { it.groupValues[1] }.toSet()
        check(tokens.size == 1) { "Trang LocketX không chứa một lời mời hợp lệ" }
        val token = tokens.single()
        val avatars = avatarUid.findAll(html).map { it.groupValues[1] }.toSet()
        check(avatars.isEmpty() || avatars == setOf(uid(token))) { "Thông tin lời mời không khớp" }
        return token
    }

    fun uid(token: String): String {
        require(tokenPattern.matches(token)) { "Link lời mời không hợp lệ" }
        return token.take(28)
    }

    fun officialUrl(input: String): String? {
        val target = parse(input) ?: return null
        return target.username?.let { profileUrl(it).toString() }
            ?: target.inviteToken?.let {
                HttpUrl.Builder().scheme("https").host("locket.camera")
                    .addPathSegment("invites").addPathSegment(it)
                    .addQueryParameter("type", "UsernameLink").build().toString()
            }
    }
}

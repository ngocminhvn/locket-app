package com.locket.app.core.common

private const val MAX_DIAGNOSTIC = 16_384

// Never expose bearer credentials, token query strings or common secret keys.
internal fun safeMomentDiagnostic(text: String): String {
    val safe = text
        .replace(Regex("(?i)Bearer\\s+[^\\s\"]+"), "Bearer [REDACTED]")
        .replace(Regex("(?i)([?&](?:token|access_token|id_token|refresh_token|key|signature|sig|x-goog-signature)=)[^&\\s\"]+"), "$1[REDACTED]")
        .replace(Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"), "[REDACTED]")
        .replace(Regex("(?i)(\"(?:[^\"]*token[^\"]*|authorization|password|api[_-]?key|secret|cookie)\"\\s*:\\s*)\"(?:\\\\.|[^\"\\\\])*\""), "$1\"[REDACTED]\"")
    val redacted = safe.replace(Regex("(?i)(locket\\.camera/invites/)[^?&\\s\"]+"), "$1[REDACTED]")
    return if (redacted.length <= MAX_DIAGNOSTIC) redacted else redacted.take(MAX_DIAGNOSTIC) + "\n[Phản hồi vượt giới hạn 16 KiB ký tự]"
}

package com.locket.app.integration.push

/** Android notification type/field names verified in original NotificationProvider.
 * Unknown types must never invent a destination or trigger an inbox read. */
internal data class PushRoute(val type: String, val target: String? = null) {
    companion object {
        fun parse(type: String?, conversationId: String?, moment: String?, groupId: String?, postUid: String? = null): PushRoute? =
            when (type) {
                "friend-request" -> PushRoute(type)
                "chat-message", "chat-reaction" -> PushRoute(type, conversationId?.takeIf { it.isNotBlank() })
                "moment" -> if (!groupId.isNullOrBlank()) PushRoute("group-moment", groupId)
                    else PushRoute(type, moment?.takeIf { it.isNotBlank() })
                "moment-reaction" -> if (!groupId.isNullOrBlank()) PushRoute("group-moment-reaction", groupId)
                    else PushRoute(type, moment?.takeIf { it.isNotBlank() })
                "group-chat-message", "group-chat-reaction", "group-user-added", "group-user-removed" ->
                    PushRoute(type, groupId?.takeIf { it.isNotBlank() })
                "rollcall-post", "rollcall-prompt", "rollcall-comment", "rollcall-comment-like", "rollcall-reaction" ->
                    PushRoute(type, postUid?.takeIf { it.isNotBlank() })
                "monthly-rewind", "upload-failure", "paywall", "rewarded-referral" -> PushRoute(type)
                else -> null
            }
    }
}

/** Only the currently visible group dialog owns this process-local marker. */
internal object ActivePushGroup {
    data class Entry(val owner: String, val groupId: String)
    @Volatile var current: Entry? = null
}

/** Process-local marker for an exact foreground chat with a ready listener. */
internal object ActivePushChat {
    class Entry(val owner: String, val conversationId: String)
    @Volatile private var current: Entry? = null
    @Synchronized fun set(entry: Entry) { current = entry }
    @Synchronized fun clear(entry: Entry? = null) {
        if (entry == null || current === entry) current = null
    }
    fun matches(owner: String, conversationId: String): Boolean =
        current?.let { it.owner == owner && it.conversationId == conversationId } == true
}

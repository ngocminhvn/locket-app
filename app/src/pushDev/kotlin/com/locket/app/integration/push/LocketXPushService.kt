package com.locket.app.integration.push

import android.util.Log
import coil3.imageLoader
import coil3.request.allowHardware
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.locket.app.MainActivity
import com.locket.app.app.LocketXApplication
import com.locket.app.core.media.AvatarImages
import com.locket.app.core.model.AvatarFallback
import com.locket.app.core.model.Friend
import com.locket.app.integration.widget.WidgetRefreshJob

/**
 * FCM is a signal only. Chat content and widget images are always fetched from
 * the authenticated LocketX API; the payload never becomes authoritative data.
 *
 * The original LocketX sender is only reachable when this build uses the
 * original Firebase project (and the original package/certificate identity).
 * The private-project widget topic mode still works unchanged.
 */
class LocketXPushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        if (!PushBridge.isPushAllowed(applicationContext)) {
            PushBridge.logPushIsolation(applicationContext); return
        }
        Log.i(PushBridge.TAG, "FCM token refresh callback")
        PushBridge.reconcileWidgetTopic(applicationContext, tokenChanged = true)
        PushBridge.schedule(applicationContext)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (!PushBridge.isPushAllowed(applicationContext)) {
            PushBridge.logPushIsolation(applicationContext); return
        }
        val app = application as LocketXApplication
        val session = app.sessionManager
        if (!session.isLoggedIn || session.currentUser.uid.isBlank()) {
            Log.i(PushBridge.TAG, "FCM ignored: no active session")
            return
        }
        if (PushBridge.loggingOut) {
            Log.i(PushBridge.TAG, "FCM ignored: logout in progress")
            return
        }
        val owner = session.currentUser.uid
        val key = message.messageId?.takeIf { it.isNotBlank() }?.let {
            java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8))
                .take(16).joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        }
        // The messaging service serializes onMessageReceived callbacks. Record
        // after dispatch, so a failed dispatch does not suppress redelivery.
        if (key != null && recentPushIds(app, owner).any { it.substringAfter(':') == key }) return
        dispatchMessage(app, message)
        if (key != null && session.isLoggedIn && session.currentUser.uid == owner && !PushBridge.loggingOut) {
            synchronized(session) {
                val ids = recentPushIds(app, owner)
                session.writeAux(owner, "fcm_delivered_v1", (ids +
                    "${System.currentTimeMillis()}:$key").takeLast(64).joinToString(";"))
            }
        }
    }

    private fun recentPushIds(app: LocketXApplication, owner: String): List<String> {
        val now = System.currentTimeMillis()
        return app.sessionManager.readAux(owner, "fcm_delivered_v1").orEmpty().split(';').filter {
            val at = it.substringBefore(':').toLongOrNull()
            at != null && now - at in 0L..600_000L
        }.takeLast(64)
    }

    private fun dispatchMessage(app: LocketXApplication, message: RemoteMessage) {
        val session = app.sessionManager
        val data = message.data
        val type = data["type"]
        val route = PushRoute.parse(type, data["conversationId"], data["moment"], data["groupId"], data["post_uid"])
        // Never log payload, sender, tokens or raw IDs; only allowlisted types.
        Log.i(PushBridge.TAG, "FCM received; type=${route?.type ?: type ?: "unknown"}; notification=${message.notification != null}; priority=${message.priority}; originalPriority=${message.originalPriority}")

        if (route?.type == "chat-message") {
            val conversationId = route.target
            if (conversationId.isNullOrBlank()) {
                Log.w(PushBridge.TAG, "Chat push without conversationId")
                return
            }
            if (isAppInForeground(app) && ActivePushChat.matches(session.currentUser.uid, conversationId)) return
            // Realtime only runs while the app is foreground. A background chat
            // signal becomes a notification backed by a fresh API read. Post a
            // provisional alert immediately so a slow or failed API read cannot
            // swallow the notification; the job replaces it with real content.
            if (!isAppInForeground(app)) {
                val notification = message.notification
                app.notifyChatMessage(conversationId, notification?.title, notification?.body)
            }
            ChatNotificationJob.schedule(app, conversationId)
            Log.i(PushBridge.TAG, "Chat notification job enqueued")
            return
        }
        if (route?.type == "chat-reaction") {
            val conversationId = route.target
            if (conversationId.isNullOrBlank()) {
                Log.w(PushBridge.TAG, "Chat reaction push without conversationId")
                return
            }
            if (isAppInForeground(app) && ActivePushChat.matches(session.currentUser.uid, conversationId)) return
            postEventNotification(app, route, message.notification, message.messageId, type, data)
            ChatNotificationJob.schedule(app, conversationId, prefetchOnly = true)
            Log.i(PushBridge.TAG, "Chat reaction notification posted; prefetch enqueued")
            return
        }
        if (route?.type == "friend-request") {
            FriendRequestPushJob.schedule(app)
            Log.i(PushBridge.TAG, "Friend request refresh enqueued")
            return
        }
        val notification = message.notification
        if (route?.type == "group-moment" || route?.type == "group-moment-reaction" ||
            type in GROUP_CHAT_TYPES || type in ROLLCALL_TYPES) {
            if (route?.type == "group-moment") {
                // Feed includes group moments; trigger the same one-shot refresh.
                WidgetRefreshJob.schedule(app, immediate = true, automatic = true)
            }
            val group = route?.takeIf { it.type == "group-moment" || it.type == "group-moment-reaction" ||
                type in GROUP_CHAT_TYPES }?.target
            if (group != null && isAppInForeground(app) &&
                ActivePushGroup.current == ActivePushGroup.Entry(session.currentUser.uid, group)) {
                Log.i(PushBridge.TAG, "Group push suppressed: conversation already visible")
                return
            }
            postEventNotification(app, route, notification, message.messageId, type, data)
            return
        }
        if (type == "moment" || type == "moment-reaction") {
            // New moments and silent invalidations affect the widget; a
            // visible reaction alone does not warrant fetching the feed.
            if (type == "moment" || notification == null) {
                WidgetRefreshJob.schedule(app, immediate = true, automatic = true)
                Log.i(PushBridge.TAG, "Widget refresh enqueued from moment push")
            }
            // New data-only text must not duplicate the visible feed; the
            // notification-payload path keeps its existing behaviour.
            if (notification != null ||
                (!isAppInForeground(app) && (hasDataText(data) || type == "moment-reaction"))) {
                postEventNotification(app, route, notification, message.messageId, type, data)
            }
            return
        }
        if (notification != null || (route != null && hasDataText(data))) {
            // Data-only pushes carry title/body in data keys, like the
            // original parser reads; unknown types display only supplied
            // text, without inventing a route.
            postEventNotification(app, route, notification, message.messageId, type, data)
        } else if (route == null) {
            // Original client's silent data-only widget invalidation.
            WidgetRefreshJob.schedule(app, immediate = true, automatic = true)
        }
    }

    private fun postEventNotification(
        app: LocketXApplication,
        route: PushRoute?,
        notification: RemoteMessage.Notification?,
        messageId: String?,
        type: String?,
        data: Map<String, String>
    ) {
        // Detailed notification toggles filter display only; data refresh
        // (widget, inbox) already happened in dispatch and is unaffected.
        if (!NotificationPreferences.allows(app, app.sessionManager.currentUser.uid, type)) {
            Log.i(PushBridge.TAG, "FCM notification suppressed by user preference; type=${type ?: "unknown"}")
            return
        }
        val manager = app.getSystemService(android.app.NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(app, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val channel = when {
            type == "group-user-added" || type == "group-user-removed" -> "group-membership" to "Thành viên nhóm"
            type in GROUP_CHAT_TYPES || route?.type == "group-moment" || route?.type == "group-moment-reaction" ->
                "group-chat" to "Thông báo nhóm"
            type == "rollcall-post" -> "rollcall-post" to "Bài Rollcall"
            type == "rollcall-comment" -> "rollcall-comment" to "Bình luận Rollcall"
            type == "rollcall-reaction" -> "rollcall-reaction" to "Cảm xúc Rollcall"
            type == "rollcall-comment-like" -> "rollcall-comment-like" to "Lượt thích bình luận Rollcall"
            type == "rollcall-prompt" -> "rollcall" to "Rollcall"
            type == "moment" -> "moment_notifications" to "Khoảnh khắc mới"
            else -> "high-priority" to "Thông báo LocketX"
        }
        // New channels inherit the existing parent channel settings once. Do
        // not recreate or change a channel that the user has already configured.
        if (manager.getNotificationChannel(channel.first) == null) {
            val legacyId = when (channel.first) {
                "moment_notifications" -> "high-priority"
                "rollcall-post", "rollcall-comment", "rollcall-reaction", "rollcall-comment-like" -> "rollcall"
                else -> null
            }
            val legacy = legacyId?.let(manager::getNotificationChannel)
            val created = android.app.NotificationChannel(channel.first, channel.second,
                legacy?.importance ?: android.app.NotificationManager.IMPORTANCE_HIGH)
            if (legacy != null) {
                created.setSound(legacy.sound, legacy.audioAttributes)
                created.vibrationPattern = legacy.vibrationPattern
                created.enableVibration(legacy.shouldVibrate())
                created.enableLights(legacy.shouldShowLights())
                created.lightColor = legacy.lightColor
                created.setShowBadge(legacy.canShowBadge())
                created.lockscreenVisibility = legacy.lockscreenVisibility
            }
            manager.createNotificationChannel(created)
        }
        val fallback = when (type) {
            "chat-reaction" -> "Cảm xúc tin nhắn mới"
            "moment-reaction" -> if (route?.type == "group-moment-reaction") "Cảm xúc khoảnh khắc nhóm" else "Cảm xúc khoảnh khắc mới"
            "group-chat-message" -> "Tin nhắn nhóm mới"
            "group-chat-reaction" -> "Cảm xúc tin nhắn nhóm"
            "group-user-added", "group-user-removed" -> "Thay đổi thành viên nhóm"
            "rollcall-post" -> "Rollcall mới"
            "rollcall-prompt" -> "Nhắc Rollcall"
            "rollcall-comment" -> "Bình luận Rollcall"
            "rollcall-comment-like", "rollcall-reaction" -> "Tương tác Rollcall"
            "moment" -> if (route?.type == "group-moment") "Ảnh mới trong nhóm" else null
            else -> null
        }
        // Data-only pushes carry text in data keys (original parser reads
        // notification_title/body, then title/body/message); only supplied
        // text or an event fallback may become a notification.
        val body = notification?.body?.takeIf { it.isNotBlank() }
            ?: data["notification_body"]?.takeIf { it.isNotBlank() }
            ?: data["body"]?.takeIf { it.isNotBlank() }
            ?: data["message"]?.takeIf { it.isNotBlank() }
        val title = notification?.title?.takeIf { it.isNotBlank() }
            ?: data["notification_title"]?.takeIf { it.isNotBlank() }
            ?: data["title"]?.takeIf { it.isNotBlank() }
            ?: fallback
            ?: if (!body.isNullOrBlank()) "LocketX" else return
        val intent = android.content.Intent(app, com.locket.app.MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (route != null) {
            // Use the original verified event type for reparsing on tap.
            intent.putExtra("type", type)
            if (route.type == "group-moment" || route.type == "group-moment-reaction" || type in GROUP_CHAT_TYPES)
                intent.putExtra("groupId", route.target)
            else if (type == "chat-reaction") intent.putExtra("conversationId", route.target)
            else if (type == "moment" || type == "moment-reaction") intent.putExtra("moment", route.target)
            else if (type in ROLLCALL_TYPES) intent.putExtra("post_uid", route.target)
        }
        val groupId = route?.takeIf { it.type == "group-moment" || it.type == "group-moment-reaction" ||
            type in GROUP_CHAT_TYPES }?.target
        val owner = app.sessionManager.currentUser.uid
        val reactionConversation = route?.takeIf { it.type == "chat-reaction" }?.target
        val tag = when {
            groupId != null -> "fcm-group:$owner:$groupId:${channel.first}"
            reactionConversation != null -> "fcm-chat-reaction:$owner:$reactionConversation"
            else -> "fcm-event"
        }
        val id = when {
            groupId != null -> groupId.hashCode()
            reactionConversation != null -> reactionConversation.hashCode()
            else -> messageId?.hashCode() ?: System.nanoTime().hashCode()
        }
        val pending = android.app.PendingIntent.getActivity(app, id, intent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationAppearance.apply(app, androidx.core.app.NotificationCompat.Builder(app, channel.first))
            .setContentTitle(title)
            .setContentText(body).setAutoCancel(true).setContentIntent(pending)
            .setVisibility(androidx.core.app.NotificationCompat.VISIBILITY_PRIVATE)
        if (groupId != null) {
            // Bounded cache-only lookup. Never wake the radio for notification artwork.
            val artwork = runCatching {
                kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                    kotlinx.coroutines.withTimeoutOrNull(450L) { cachedGroupArtwork(app, owner, groupId, data) }
                }
            }.getOrNull()
            artwork?.first?.let { builder.setLargeIcon(it) }
            artwork?.second?.let { picture ->
                builder.setStyle(androidx.core.app.NotificationCompat.BigPictureStyle()
                    .bigPicture(picture).setSummaryText(body))
            }
            if (app.sessionManager.currentUser.uid != owner || !app.sessionManager.isLoggedIn ||
                PushBridge.loggingOut) return
            if (isAppInForeground(app) && ActivePushGroup.current == ActivePushGroup.Entry(owner, groupId)) return
        }
        try { manager.notify(tag, id, builder.build()) } catch (_: SecurityException) { }
    }

    private suspend fun cachedGroupArtwork(
        app: LocketXApplication, owner: String, groupId: String, data: Map<String, String>
    ): Pair<android.graphics.Bitmap?, android.graphics.Bitmap?> {
        val account = app.avatarProfiles.account()?.takeIf { it.uid == owner } ?: return null to null
        fun active() = app.avatarProfiles.isActive(account)
        fun string(row: com.google.gson.JsonObject?, key: String): String? =
            row?.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        val groups = runCatching {
            com.google.gson.JsonParser.parseString(app.sessionManager.readAux(owner, "groups") ?: "[]").asJsonArray
        }.getOrNull()
        val group = groups?.firstOrNull { it.isJsonObject && string(it.asJsonObject, "id") == groupId }?.asJsonObject
        suspend fun cached(url: String?, size: Int): android.graphics.Bitmap? {
            if (url?.startsWith("https://") != true || !active()) return null
            val request = coil3.request.ImageRequest.Builder(app).data(url).size(size, size)
                .allowHardware(false).networkCachePolicy(coil3.request.CachePolicy.DISABLED).build()
            return com.locket.app.core.media.AvatarImages.bitmap(app.imageLoader.execute(request)).takeIf { active() }
        }
        var avatar = cached(string(group, "image_url"), 128)
        if (avatar == null) {
            val members = group?.get("users")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { if (it.isJsonObject) string(it.asJsonObject, "user_id") else null }.orEmpty()
            val sender = data["userId"]?.takeIf { it in members && it != owner }
                ?: members.firstOrNull { it != owner }
            val friend = app.sessionManager.getFriends().firstOrNull { it.uid == sender }
            if (friend != null) {
                val source = app.avatarProfiles.source(account, friend.uid, friend.avatarUrl)
                val size = com.locket.app.core.media.AvatarImages.bucketPx(64f, app.resources.displayMetrics.density)
                if (source.url.isNotBlank()) {
                    avatar = com.locket.app.core.media.AvatarImages.bitmap(app.imageLoader.execute(
                        com.locket.app.core.media.AvatarImages.request(app, account, friend.uid, source, size, network = false)))
                }
                if (avatar == null) avatar = com.locket.app.core.model.AvatarFallback.bitmap(
                    friend.displayName.ifBlank { friend.username }, size)
            }
        }
        if (!active()) return null to null
        val picture = cached(data["momentThumbnailUrl"] ?: data["thumbnailUrl"], 384)
        return if (active()) avatar to picture else null to null
    }

    private companion object {
        fun hasDataText(data: Map<String, String>): Boolean =
            listOf("notification_title", "notification_body", "title", "body", "message")
                .any { !data[it].isNullOrBlank() }

        val GROUP_CHAT_TYPES = setOf(
            "group-chat-message", "group-chat-reaction", "group-user-added", "group-user-removed"
        )
        val ROLLCALL_TYPES = setOf(
            "rollcall-post", "rollcall-prompt", "rollcall-comment", "rollcall-comment-like", "rollcall-reaction"
        )
    }

    override fun onDeletedMessages() {
        val app = application as LocketXApplication
        if (app.sessionManager.isLoggedIn && !PushBridge.loggingOut) {
            Log.i(PushBridge.TAG, "FCM deleted messages; reconcile inbox and eligible widget")
            WidgetRefreshJob.schedule(app, immediate = true, automatic = true)
            FriendRequestPushJob.schedule(app)
        }
    }
}

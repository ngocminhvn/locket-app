package com.locket.app.integration.push

import android.app.ActivityManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.app.job.JobWorkItem
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.locket.app.app.LocketXApplication
import com.locket.app.core.network.LocketXApiClient
import com.locket.app.core.network.ensureFreshToken
import com.locket.app.core.network.fetchChatMessages
import com.locket.app.core.network.fetchConversations

/**
 * A background chat push is only an invalidation signal. This job re-reads the
 * conversation from the authenticated API, so the notification never trusts
 * payload text and never marks anything read.
 *
 * Foreground delivery stays with the existing Firestore realtime notifier; the
 * job only posts when the app is not visible to avoid a duplicate system alert.
 */
class ChatNotificationJob : JobService() {
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = CoroutineScope(Dispatchers.Main).launch {
            var retry = false
            try {
                var work = params.dequeueWork()
                while (work != null) {
                    if (!handle(work.intent.getStringExtra(EXTRA_OWNER),
                            work.intent.getStringExtra(EXTRA_CONVERSATION),
                            work.intent.getBooleanExtra(EXTRA_PREFETCH_ONLY, false))) {
                        retry = true
                        break
                    }
                    params.completeWork(work)
                    work = params.dequeueWork()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                retry = true
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        running = null
        return true
    }

    override fun onDestroy() {
        running?.cancel()
        super.onDestroy()
    }

    private suspend fun handle(expectedOwner: String?, conversationId: String?, prefetchOnly: Boolean = false): Boolean {
        if (conversationId.isNullOrBlank()) return true
        val app = application as LocketXApplication
        val session = app.sessionManager
        val owner = session.currentUser.uid
        val generation = session.avatarGeneration
        fun active() = session.isLoggedIn && !session.roomCacheClearPending &&
            owner.isNotBlank() && session.currentUser.uid == owner && session.avatarGeneration == generation
        if (!active() || owner != expectedOwner) return true
        if (isAppInForeground(app) && ActivePushChat.matches(owner, conversationId)) {
            app.cancelChatMessage(conversationId)
            return true
        }
        val api = LocketXApiClient(
            getToken = { session.idToken.takeIf { active() } },
            getUid = { owner.takeIf { active() } },
            getRefreshToken = { session.refreshToken.takeIf { active() } },
            isTokenStale = { session.isTokenStale },
            tokenRefreshLock = session.tokenRefreshLock,
            replaceTokens = session::replaceTokens
        )
        if (!api.ensureFreshToken()) return !active()
        if (!active()) return true
        if (prefetchOnly) {
            // chat-reaction: warm the cache like the original DIRECT prefetch,
            // without posting a message notification or touching dedup state.
            prefetchMessages(app, api, owner, conversationId) { active() }
            return true
        }
        val conversations = api.fetchConversations(owner).getOrNull() ?: return !active()
        if (!active()) return true
        val conversation = conversations.firstOrNull { it.id == conversationId }
        if (conversation == null) {
            // The list may still be stale; keep the provisional alert instead of
            // deleting a notification the user may not have seen yet. Still
            // warm the message cache so opening the chat is instant.
            android.util.Log.i(TAG, "Chat push deferred: conversation not in list")
            prefetchMessages(app, api, owner, conversationId) { active() }
            return true
        }
        val lastMessageAt = conversation.lastMessageAtMs
        if (lastMessageAt == null) {
            android.util.Log.i(TAG, "Chat push deferred: conversation has no timestamp")
            prefetchMessages(app, api, owner, conversationId) { active() }
            return true
        }
        val key = "$SEEN_PREFIX$conversationId"
        val previous = session.readAux(owner, key)?.toLongOrNull() ?: 0L
        if (lastMessageAt <= previous) {
            // A duplicate signal for an already-notified message. Leave any
            // existing notification untouched rather than cancelling it.
            android.util.Log.i(TAG, "Chat push skipped: already notified")
            return true
        }

        // is_read is the primary signal, but some server writes leave it true
        // even when a new incoming message exists. In that case inspect the
        // latest message sender instead of dropping the notification.
        var incoming = conversation.unreadCount > 0
        if (!incoming) {
            val latestIncoming = latestMessageIsIncoming(api, conversationId, owner)
            if (!active()) return true
            when (latestIncoming) {
                true -> incoming = true
                false -> {
                    app.cancelChatMessage(conversationId)
                    android.util.Log.i(TAG, "Chat push skipped: latest message is own")
                    prefetchMessages(app, api, owner, conversationId) { active() }
                    return true
                }
                null -> {
                    // Keep the provisional alert. The API read was inconclusive,
                    // so a second notification would risk a duplicate.
                    android.util.Log.i(TAG, "Chat push deferred: latest message unknown")
                    prefetchMessages(app, api, owner, conversationId) { active() }
                    return true
                }
            }
        }
        if (!active()) return true
        if (!isAppInForeground(app)) {
            app.notifyNewMessage(conversation, openConversation = true)
            android.util.Log.i(TAG, "Chat notification posted from background push")
        } else {
            // The foreground realtime notifier owns the alert; remove the
            // provisional notification posted by the FCM service.
            app.cancelChatMessage(conversationId)
        }
        // Record even while visible: the realtime notifier owns that case, and
        // the same message must not alert again after the app is backgrounded.
        if (active()) session.writeAux(owner, key, lastMessageAt.toString())
        // Notification is already posted; warm the cache afterwards so the
        // tap opens an already-loaded conversation, like the original app's
        // push-prefetch syncConversation.
        prefetchMessages(app, api, owner, conversationId) { active() }
        return true
    }

    /** Fetch the latest page into Room without marking anything read. */
    private suspend fun prefetchMessages(
        app: LocketXApplication,
        api: LocketXApiClient,
        owner: String,
        conversationId: String,
        active: () -> Boolean
    ) {
        if (!active()) return
        val page = api.fetchChatMessages(conversationId, pageSize = 50).getOrNull() ?: return
        if (!active() || page.messages.isEmpty()) return
        app.cache.applyChatChanges(owner, conversationId, page.messages)
    }

    private suspend fun latestMessageIsIncoming(
        api: LocketXApiClient,
        conversationId: String,
        owner: String
    ): Boolean? {
        val page = api.fetchChatMessages(conversationId, pageSize = 1).getOrNull() ?: return null
        val latest = page.messages.lastOrNull() ?: return null
        if (latest.senderUid.isBlank()) return null
        return latest.senderUid != owner
    }

    companion object {
        private const val TAG = "LocketXPush"
        private const val JOB_ID = 41206
        private const val EXTRA_OWNER = "owner"
        private const val EXTRA_CONVERSATION = "conversationId"
        private const val EXTRA_PREFETCH_ONLY = "prefetchOnly"
        private const val SEEN_PREFIX = "chat_notified:"

        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        }

        fun schedule(context: Context, conversationId: String?, prefetchOnly: Boolean = false) {
            if (conversationId.isNullOrBlank()) return
            val app = context.applicationContext as LocketXApplication
            val owner = app.sessionManager.currentUser.uid
            if (!app.sessionManager.isLoggedIn || owner.isBlank()) return
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            val builder = JobInfo.Builder(JOB_ID, ComponentName(context, ChatNotificationJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                builder.setExpedited(true)
            } else {
                @Suppress("DEPRECATION")
                builder.setPriority(JobInfo.PRIORITY_HIGH)
            }
            val info = builder.build()
            val result = scheduler.enqueue(info, JobWorkItem(Intent()
                .putExtra(EXTRA_OWNER, owner)
                .putExtra(EXTRA_CONVERSATION, conversationId)
                .putExtra(EXTRA_PREFETCH_ONLY, prefetchOnly)))
            if (result != JobScheduler.RESULT_SUCCESS) {
                android.util.Log.w(TAG, "Chat notification job not scheduled")
            }
        }
    }
}

/** True when this process owns a foreground or visible activity. */
internal fun isAppInForeground(context: Context): Boolean {
    if (context.getSystemService(android.os.PowerManager::class.java)?.isInteractive == false) return false
    val manager = context.getSystemService(ActivityManager::class.java) ?: return false
    val process = manager.runningAppProcesses?.firstOrNull { it.pid == Process.myPid() } ?: return false
    return process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
}

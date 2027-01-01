// github: ngocminhvn
package com.locket.app.app

import android.app.Application
import android.app.Activity
import android.app.ActivityManager
import android.os.Bundle
import coil3.memory.MemoryCache
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import okio.Path.Companion.toOkioPath
import coil3.disk.DiskCache
import com.locket.app.MainActivity
import com.locket.app.core.storage.SessionManager
import com.locket.app.core.database.LocketXCache
import com.locket.app.core.database.LocketXDatabase
import com.locket.app.core.media.AvatarImages
import com.locket.app.core.model.Conversation
import com.locket.app.core.storage.AvatarProfiles
import com.locket.app.core.storage.OwnAvatarStore
import com.locket.app.feature.upload.MomentOutboxJob
import com.locket.app.integration.push.FriendRequestPushJob
import com.locket.app.integration.push.NotificationAppearance
import com.locket.app.integration.widget.LocketXWidgetProvider
import com.locket.app.integration.widget.MomentBadgeStore
import com.locket.app.integration.widget.WidgetRefreshJob

class LocketXApplication : Application(), SingletonImageLoader.Factory {
    internal val momentBadgeStore by lazy { com.locket.app.integration.widget.MomentBadgeStore(sessionManager) }
    lateinit var sessionManager: SessionManager
        private set

    internal lateinit var ownAvatarStore: com.locket.app.core.storage.OwnAvatarStore
        private set

    internal lateinit var avatarProfiles: com.locket.app.core.storage.AvatarProfiles
        private set

    // Push-only process starts need not construct the database unless they use it.
    // Synchronized lazy keeps a single Room instance across concurrent callers.
    val database: LocketXDatabase by lazy {
        Room.databaseBuilder(this, LocketXDatabase::class.java, "locket_cache.db")
            // DB moi lap lan dau (version 1); xoa + tao lai neu schema doi
            // o ban phat trien sau — cache chi la ban sao du lieu API nen
            // xoa khong mat du lieu that (sync lai la co).
            .addMigrations(object : Migration(2, 3) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE conversations ADD COLUMN lastMessageAtMs INTEGER")
                }
            })
            .addMigrations(object : Migration(3, 4) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE moments ADD COLUMN overlaysJson TEXT NOT NULL DEFAULT '[]'")
                }
            })
            .addMigrations(object : Migration(4, 5) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE INDEX index_moments_timestampSeconds_id ON moments(timestampSeconds, id)")
                    db.execSQL("CREATE INDEX index_moments_userUid_timestampSeconds_id ON moments(userUid, timestampSeconds, id)")
                    db.execSQL("CREATE INDEX index_chat_messages_conversationId_createdAtMs_id ON chat_messages(conversationId, createdAtMs, id)")
                }
            })
            .addMigrations(object : Migration(5, 6) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS rewind_picks (owner TEXT NOT NULL, eventKey TEXT NOT NULL, id TEXT NOT NULL, senderUid TEXT NOT NULL, thumbnailUrl TEXT NOT NULL, videoUrl TEXT, caption TEXT NOT NULL, timestampSeconds INTEGER NOT NULL, overlaysJson TEXT NOT NULL, PRIMARY KEY(owner, eventKey, id))")
                }
            })
            .addMigrations(object : Migration(6, 7) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS paging_state (owner TEXT NOT NULL, feedKey TEXT NOT NULL, exhausted INTEGER NOT NULL, lastFetchedAtMs INTEGER NOT NULL, payloadVersion INTEGER NOT NULL, PRIMARY KEY(owner, feedKey))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS profile_access (uid TEXT NOT NULL, owner TEXT NOT NULL, lastAccessAtMs INTEGER NOT NULL, payloadVersion INTEGER NOT NULL, PRIMARY KEY(uid))")
                    db.execSQL("CREATE INDEX index_profile_access_owner_lastAccessAtMs ON profile_access(owner, lastAccessAtMs)")
                }
            })
            .addMigrations(object : Migration(7, 8) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    for (table in listOf("moments", "rewind_picks")) {
                        db.execSQL("ALTER TABLE $table ADD COLUMN groupId TEXT")
                        db.execSQL("ALTER TABLE $table ADD COLUMN groupConversationOnly INTEGER NOT NULL DEFAULT 0")
                        db.execSQL("ALTER TABLE $table ADD COLUMN groupMetadataKnown INTEGER NOT NULL DEFAULT 0")
                    }
                }
            })
            .fallbackToDestructiveMigration()
            .build()
    }

    // Cache that Room — nguon hien thi chinh cua app (xem LocketXCache).
    val cache: LocketXCache by lazy { LocketXCache(database, sessionManager) }

    // All activities count, including widget configuration. A background FCM
    // worker can read the warm RAM cache, but must not repopulate it.
    private val photoMemoryLock = Any()
    private var visibleActivities = 0
    // Shared lock for moment cache writes.
    internal val momentCacheWriteLock = kotlinx.coroutines.sync.Mutex()

    private var photoMemoryCache: MemoryCache? = null

    private val photoLifecycle = object : ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            synchronized(photoMemoryLock) { visibleActivities++ }
        }
        override fun onActivityStopped(activity: Activity) {
            synchronized(photoMemoryLock) {
                visibleActivities = (visibleActivities - 1).coerceAtLeast(0)
                if (visibleActivities == 0 && !activity.isChangingConfigurations) {
                    // Coil trims its strong LRU to half its current size
                    // at RUNNING_LOW. Weak references and disk cache stay intact.
                    photoMemoryCache?.let { it.trimToSize(it.size / 2) }
                }
            }
        }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        registerActivityLifecycleCallbacks(photoLifecycle)
        createMessageChannel()
        com.locket.app.integration.push.FriendRequestPushJob.createChannel(this)
        getSystemService(android.app.NotificationManager::class.java)?.createNotificationChannel(
            android.app.NotificationChannel("high-priority", "Thông báo LocketX", android.app.NotificationManager.IMPORTANCE_HIGH)
        )
        sessionManager = SessionManager(this)
        avatarProfiles = com.locket.app.core.storage.AvatarProfiles(sessionManager)
        ownAvatarStore = com.locket.app.core.storage.OwnAvatarStore(this, sessionManager)
        if (sessionManager.isLoggedIn && sessionManager.currentUser.uid.isNotBlank()) {
            com.locket.app.feature.upload.MomentOutboxJob.schedule(this, sessionManager.currentUser.uid)
        }
        val widgetManager = android.appwidget.AppWidgetManager.getInstance(this)
        if (widgetManager.getAppWidgetIds(android.content.ComponentName(this,
                com.locket.app.integration.widget.LocketXWidgetProvider::class.java)).isNotEmpty()) {
            com.locket.app.integration.widget.WidgetRefreshJob.schedule(this)
        }
    }

    /**
     * Coil dung chung 1 ImageLoader cho ca app (ke ca widget) voi disk
     * cache theo dung lượng trống, tối đa 250 MiB. Header behavior follows Coil 3 defaults;
     * cache-control and token rotation have not been measured on device.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                val manager = getSystemService(ActivityManager::class.java)
                val memoryFraction = when {
                    manager == null || manager.isLowRamDevice -> 0.12
                    manager.memoryClass < 256 -> 0.20
                    else -> 0.25
                }
                val backing = MemoryCache.Builder().maxSizePercent(this, memoryFraction).build()
                synchronized(photoMemoryLock) { photoMemoryCache = backing }
                object : MemoryCache by backing {
                    override fun set(key: MemoryCache.Key, value: MemoryCache.Value) {
                        synchronized(photoMemoryLock) {
                            if (visibleActivities > 0) backing[key] = value
                        }
                    }
                }
            }
            .components { add(com.locket.app.core.media.AvatarImages.SingleFlight(avatarProfiles)) }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil3").toOkioPath()) // Coil 3 cache format; do not reuse the Coil 2 directory.
                    .maxSizeBytes(com.locket.app.core.media.mediaBudget(cacheDir.usableSpace).imageBytes)
                    .build()
            }
            .build()
    }

    private fun createMessageChannel() {
        val manager = getSystemService(android.app.NotificationManager::class.java) ?: return
        manager.createNotificationChannel(android.app.NotificationChannel(
            MESSAGE_CHANNEL, "Tin nhắn", android.app.NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Thông báo tin nhắn LocketX mới"
            enableVibration(true)
        })
    }

    fun notifyNewMessage(conversation: com.locket.app.core.model.Conversation, openConversation: Boolean = false) {
        val name = conversation.friend.displayName.takeIf { it.isNotBlank() && it != conversation.friend.uid }
        notifyChatMessage(
            conversation.id,
            name ?: "LocketX",
            conversation.lastMessage.ifBlank { "Tin nhắn mới" },
            openConversation
        )
    }

    /**
     * Posts a chat notification keyed by conversation. The FCM service uses
     * this as a provisional alert as soon as a data-only chat push arrives, so
     * the user is notified even if the follow-up API read is slow or fails.
     * The background job replaces it with the fetched conversation content.
     */
    fun notifyChatMessage(
        conversationId: String,
        title: String?,
        text: String?,
        openConversation: Boolean = true
    ) {
        if (conversationId.isBlank() || !sessionManager.isLoggedIn) {
            android.util.Log.i("LocketXPush", "Chat notification skipped: no active session")
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            android.util.Log.i("LocketXPush", "Chat notification skipped: POST_NOTIFICATIONS denied")
            return
        }
        val manager = getSystemService(android.app.NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) {
            android.util.Log.i("LocketXPush", "Chat notification skipped: notifications disabled")
            return
        }
        val launch = android.content.Intent(this, MainActivity::class.java)
            .putExtra("open_chat", true)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (openConversation) {
            launch.putExtra("type", "chat-message").putExtra("conversationId", conversationId)
        }
        // Per-conversation request code keeps each notification's deep link
        // intact instead of letting FLAG_UPDATE_CURRENT overwrite them all.
        val requestCode = if (openConversation) conversationId.hashCode() else 0
        val pending = android.app.PendingIntent.getActivity(this, requestCode, launch,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val notification = androidx.core.app.NotificationCompat.Builder(this, MESSAGE_CHANNEL)
            .let { com.locket.app.integration.push.NotificationAppearance.apply(this, it) }
            .setContentTitle(title?.takeIf { it.isNotBlank() } ?: "LocketX")
            .setContentText(text?.takeIf { it.isNotBlank() } ?: "Tin nhắn mới")
            .setContentIntent(pending)
            .setCategory(androidx.core.app.NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
            .setVisibility(androidx.core.app.NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
        try {
            manager.notify("chat:" + conversationId, 1, notification)
            android.util.Log.i("LocketXPush", "Chat notification posted")
        } catch (_: SecurityException) {
            // Permission may have been revoked since the check.
            android.util.Log.w("LocketXPush", "Chat notification blocked by permission")
        }
    }

    /** Removes the provisional FCM alert when the API says it is not a new message. */
    fun cancelChatMessage(conversationId: String) {
        if (conversationId.isBlank()) return
        getSystemService(android.app.NotificationManager::class.java)
            ?.cancel("chat:" + conversationId, 1)
    }

    fun clearMessageNotifications() {
        getSystemService(android.app.NotificationManager::class.java)?.cancelAll()
    }

    companion object {
        private const val MESSAGE_CHANNEL = "chat_messages"

        lateinit var instance: LocketXApplication
            private set
    }
}

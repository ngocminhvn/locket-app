package com.locket.app.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

/**
 * Cache that tren may (Room/SQLite) cho moments, ban be, tro chuyen.
 *
 * Thay the cache JSON trong SharedPreferences lam nguon hien thi chinh:
 * mo app la doc duoc ngay tu DB, khong cho mang. Du lieu trong nay chi la
 * ban sao cua du lieu that da lay tu API (xem LocketXCache) — khong co du
 * lieu gia/mock.
 *
 * Token/email van luu trong SharedPreferences (SessionManager), KHONG
 * chuyen sang Room.
 */

// ---------------------------------------------------------------------------
// Database
// ---------------------------------------------------------------------------

@Database(
    entities = [MomentEntity::class, FriendEntity::class, ConversationEntity::class, ChatMessageEntity::class, RewindPickEntity::class, PagingStateEntity::class, ProfileAccessEntity::class],
    version = 8,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class LocketXDatabase : RoomDatabase() {
    abstract fun dao(): LocketXDao
}

package com.locket.app.core.storage

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import com.locket.app.core.storage.SessionManager

/** Android Keystore-backed, versioned authenticated storage. No plaintext writes. */
internal object SecureSessionTokens {
    private const val ALIAS = "locket_session_tokens_v1"
    private const val PREFIX = "enc:v1:"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    // All SessionManager instances use the same preferences and key.
    val lock = Any()
    private val decoded = mutableMapOf<String, Pair<String, String>>()
    private val failed = mutableMapOf<String, Pair<String, Long>>()
    private const val RETRY_MS = 60_000L

    private fun key(create: Boolean): SecretKey = synchronized(lock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return@synchronized it }
        check(create) { "Session key unavailable" }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    fun encode(name: String, value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    fun remember(name: String, stored: String?, plain: String?) = synchronized(lock) {
        if (stored != null && plain != null) {
            decoded[name] = stored to plain
            failed.remove(name)
        } else {
            decoded.remove(name)
            if (stored == null) failed.remove(name)
        }
        Unit
    }

    fun read(prefs: SharedPreferences, name: String): String? = synchronized(lock) {
        val stored = prefs.getString(name, null) ?: run {
            decoded.remove(name)
            failed.remove(name)
            return@synchronized null
        }
        decoded[name]?.takeIf { it.first == stored }?.let { return@synchronized it.second }
        val now = android.os.SystemClock.elapsedRealtime()
        if (failed[name]?.let { it.first == stored &&
                (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() ||
                    now - it.second in 0L until RETRY_MS) } == true) {
            return@synchronized if (stored.startsWith(PREFIX)) null else stored
        }
        if (!stored.startsWith(PREFIX)) {
            // Existing sessions are migrated in place. If the keystore is
            // temporarily unavailable, keep the old token for this session and
            // retry on the next read rather than silently logging the user out.
            val migrated = runCatching {
                val encrypted = encode(name, stored)
                check(prefs.edit().putString(name, encrypted).commit())
                remember(name, encrypted, stored)
            }.isSuccess
            if (!migrated) failed[name] = stored to now
            return@synchronized stored
        }
        val plain = runCatching {
            val parts = stored.removePrefix(PREFIX).split(':', limit = 2)
            require(parts.size == 2)
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val encrypted = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, iv))
            cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            cipher.doFinal(encrypted).toString(Charsets.UTF_8)
        }.getOrNull()
        remember(name, stored, plain)
        if (plain == null) failed[name] = stored to now
        plain
    }

    fun hasEncryptedValue(prefs: SharedPreferences, name: String): Boolean = synchronized(lock) {
        prefs.getString(name, null)?.startsWith(PREFIX) == true
    }

    fun clearMemory() = synchronized(lock) { decoded.clear(); failed.clear() }
}

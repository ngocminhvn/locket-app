package com.locket.app.core.network

import android.app.Application
import android.content.Context
import com.google.android.recaptcha.Recaptcha
import com.google.android.recaptcha.RecaptchaAction
import com.google.android.recaptcha.RecaptchaClient
import com.google.android.recaptcha.RecaptchaException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.locket.app.app.LocketXApplication

/**
 * reCAPTCHA Enterprise tokens for the callables whose original client sends a
 * body `recaptcha_token` when Firebase App Check is unavailable.
 *
 * Mirrors the original bundle: one client per process
 * (`Recaptcha.fetchClient(application, siteKey)`), one custom action per call,
 * and the token is used immediately. Tokens are short-lived and single-use, so
 * nothing is cached. This build has no Play Integrity App Check provider, which
 * makes the reCAPTCHA branch the only working one for these endpoints.
 *
 * Android reCAPTCHA keys are bound to the calling package. The original site
 * key was registered for `com.locket.Locket`, so a `com.locket.app` build gets
 * `INVALID_PACKAGE_NAME` even though the key itself is valid. The SDK builds
 * its request from `application.getPackageName()`, so when the original
 * package is also installed we hand it a thin `Application` wrapper that
 * reports `com.locket.Locket`. This keeps the installed app's identity as
 * `com.locket.app` while presenting the package the key expects. Fallbacks are
 * logged and callers keep the original V1/optional-token behavior.
 */
internal object RecaptchaTokens {
    // Public Android site key from the original app's assets/app.config
    // (extra.recaptcha.siteKey). Not a secret.
    private const val SITE_KEY = "6LfXB8UqAAAAAGkhgypErb_dWRQxdHSrUfUs172Y"
    private const val ORIGINAL_PACKAGE = "com.locket.Locket"
    private const val EXECUTE_TIMEOUT_MS = 10_000L
    private const val RETRY_AFTER_FAILURE_MS = 5 * 60_000L

    private val clientLock = Mutex()

    @Volatile
    private var client: RecaptchaClient? = null

    @Volatile
    private var aliasApplication: Application? = null

    @Volatile
    private var retryAt = 0L

    /**
     * The site key is bound to the original package name, so the SDK has to see
     * that name. `PackageManager` visibility is handled by the `<queries>`
     * entry in the manifest; no installation check is needed here because the
     * alias only changes the string the SDK sends, and missing metadata lookups
     * are caught by the SDK.
     */
    private fun recaptchaApplication(base: Application): Application {
        if (base.packageName == ORIGINAL_PACKAGE) return base
        aliasApplication?.let { return it }
        return synchronized(this) {
            aliasApplication ?: AliasApplication(base).also {
                aliasApplication = it
                android.util.Log.i("LocketXRecaptcha", "Using $ORIGINAL_PACKAGE alias for reCAPTCHA")
            }
        }
    }

    /** Reports the original package while delegating everything else to the app. */
    private class AliasApplication(base: Application) : Application() {
        init {
            attachBaseContext(base)
        }

        override fun getPackageName(): String = ORIGINAL_PACKAGE
        override fun getOpPackageName(): String = ORIGINAL_PACKAGE
        override fun getApplicationContext(): Context = this
    }

    private suspend fun client(): RecaptchaClient? {
        client?.let { return it }
        if (System.currentTimeMillis() < retryAt) return null
        return clientLock.withLock {
            client?.let { return@withLock it }
            if (System.currentTimeMillis() < retryAt) return@withLock null
            try {
                val application = recaptchaApplication(LocketXApplication.instance)
                withContext(Dispatchers.IO) {
                    Recaptcha.fetchClient(application, SITE_KEY)
                }.also { client = it }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                retryAt = System.currentTimeMillis() + RETRY_AFTER_FAILURE_MS
                android.util.Log.w("LocketXRecaptcha", "Client unavailable: ${describe(e)}")
                null
            }
        }
    }

    /**
     * Returns a fresh token for [action], or null when reCAPTCHA cannot run on
     * this device/build. Callers use the original V1/optional-token fallback.
     */
    suspend fun token(action: String): String? {
        val current = client() ?: run {
            android.util.Log.w("LocketXRecaptcha", "No client for $action")
            return null
        }
        return try {
            val result = withContext(Dispatchers.IO) {
                current.execute(RecaptchaAction.custom(action), EXECUTE_TIMEOUT_MS)
            }
            // execute() reports failures through Result, not by throwing.
            result.exceptionOrNull()?.let {
                android.util.Log.w("LocketXRecaptcha", "Token failed for $action: ${describe(it)}")
            }
            result.getOrNull()?.takeIf(String::isNotBlank)?.also {
                android.util.Log.i("LocketXRecaptcha", "Token acquired for $action length=${it.length}")
            } ?: run {
                android.util.Log.w("LocketXRecaptcha", "Token empty for $action")
                null
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("LocketXRecaptcha", "Token threw for $action: ${describe(e)}")
            null
        }
    }

    private fun describe(e: Throwable): String =
        if (e is RecaptchaException) "${e.javaClass.simpleName}:${e.errorCode.name}"
        else "${e.javaClass.simpleName}:${e.message.orEmpty().take(120)}"
}

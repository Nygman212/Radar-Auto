package com.example.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"
private const val TOKEN_FETCH_TIMEOUT_MS = 10_000L

private val appCheckInitialized = AtomicBoolean(false)

/**
 * Configures Firebase App Check before any Compose UI, ViewModel, or Firebase AI call.
 * - Uses synchronous SharedPreferences.commit() in debug builds so any preview/emulator debug
 *   token is persisted before DebugAppCheckProviderFactory initializes.
 * - Supports re-configuration via Activity.onNewIntent when a browser/preview session rotates
 *   the debug token.
 * - Enables automatic token refresh and proactively primes an initial token.
 */
fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        val appContext = context.applicationContext ?: context
        if (FirebaseApp.getApps(appContext).isEmpty()) {
            FirebaseApp.initializeApp(appContext)
        }
        if (FirebaseApp.getApps(appContext).isEmpty()) {
            Log.w(TAG, "FirebaseApp is not initialized in this process; skipping App Check setup.")
            return
        }

        val appCheck = FirebaseAppCheck.getInstance()
        var newDebugTokenPersisted = false

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.trim()
            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = FirebaseApp.getInstance().persistenceKey
                val prefs = appContext.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                val existing = prefs.getString(DEBUG_SECRET_KEY, null)
                if (existing != debugToken) {
                    prefs.edit()
                        .putString(DEBUG_SECRET_KEY, debugToken)
                        .commit()
                    newDebugTokenPersisted = true
                    Log.d(TAG, "App Check debug secret updated & committed synchronously.")
                } else {
                    Log.d(TAG, "App Check debug secret already matches active session token.")
                }
            } else {
                Log.d(TAG, "No FIREBASE_APPCHECK_DEBUG_TOKEN extra on this launch; using persisted debug secret if present.")
            }

            if (appCheckInitialized.compareAndSet(false, true) || newDebugTokenPersisted) {
                appCheck.installAppCheckProviderFactory(
                    DebugAppCheckProviderFactory.getInstance()
                )
                appCheck.setTokenAutoRefreshEnabled(true)
                Log.d(TAG, "DebugAppCheckProviderFactory installed with auto-refresh enabled.")
            }
        } else if (appCheckInitialized.compareAndSet(false, true)) {
            val resId = appContext.resources.getIdentifier(
                RECAPTCHA_SITE_KEY_RES,
                "string",
                appContext.packageName
            )
            if (resId != 0) {
                val siteKey = appContext.getString(resId)
                if (siteKey.isNotBlank()) {
                    appCheck.installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                    appCheck.setTokenAutoRefreshEnabled(true)
                    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed with auto-refresh enabled.")
                } else {
                    appCheckInitialized.set(false)
                    Log.e(TAG, "recaptcha_site_key resource string is blank.")
                }
            } else {
                appCheckInitialized.set(false)
                Log.e(TAG, "recaptcha_site_key string resource not found in package.")
            }
        }

        // Proactively warm or force-refresh the App Check token without blocking UI startup.
        appCheck.getAppCheckToken(newDebugTokenPersisted)
            .addOnSuccessListener { token ->
                Log.d(TAG, "Firebase App Check token ready (expires=${token.expireTimeMillis}).")
            }
            .addOnFailureListener { err ->
                Log.w(TAG, "Initial App Check token warm-up deferred: ${err.localizedMessage}")
            }
    } catch (t: Throwable) {
        Log.e(TAG, "Failed to initialize Firebase App Check", t)
    }
}

/**
 * Ensures Firebase App Check is configured even if a background service (such as
 * [com.example.service.UnidenThreatSummaryService]) runs before MainActivity.
 */
fun ensureAppCheckInitialized(context: Context) {
    if (!appCheckInitialized.get()) {
        configureAppCheck(context.applicationContext ?: context, null)
    }
}

/**
 * Requests an active (or force-refreshed) Firebase App Check token before executing a
 * Firebase AI Logic call. Returns true if a non-empty token was acquired.
 */
suspend fun ensureFreshAppCheckToken(
    context: Context? = null,
    forceRefresh: Boolean = false
): Boolean {
    val resolvedContext = context?.applicationContext ?: runCatching {
        FirebaseApp.getInstance().applicationContext
    }.getOrNull()
    if (resolvedContext != null) {
        ensureAppCheckInitialized(resolvedContext)
    }

    val appCheck = runCatching { FirebaseAppCheck.getInstance() }.getOrNull() ?: return false
    return withTimeoutOrNull(TOKEN_FETCH_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            appCheck.getAppCheckToken(forceRefresh)
                .addOnSuccessListener { result ->
                    if (cont.isActive) {
                        cont.resume(result.token.isNotBlank())
                    }
                }
                .addOnFailureListener { err ->
                    Log.w(TAG, "App Check token fetch (force=$forceRefresh) failed: ${err.localizedMessage}")
                    if (cont.isActive) {
                        cont.resume(false)
                    }
                }
        }
    } ?: false
}

/**
 * Detects Firebase App Check token validation or expired session errors across the exception chain.
 */
fun isAppCheckTokenError(throwable: Throwable?): Boolean {
    var cursor = throwable
    var depth = 0
    while (cursor != null && depth < 8) {
        val msg = cursor.message.orEmpty().lowercase()
        if (msg.contains("app check") ||
            msg.contains("appcheck") ||
            msg.contains("token is invalid") ||
            msg.contains("attestation") ||
            (msg.contains("403") && msg.contains("token"))
        ) {
            return true
        }
        cursor = cursor.cause
        depth++
    }
    return false
}

/**
 * Produces a clean, driver-friendly error string when an App Check browser/preview session token
 * expires so the UI never displays a raw HTTP 403 error stack.
 */
fun formatAiErrorMessage(throwable: Throwable?, fallback: String): String {
    if (isAppCheckTokenError(throwable)) {
        return "App Check session token expired or needs refresh. Reload the preview session or restart RadarHUD to re-authenticate AI Co-Pilot."
    }
    return throwable?.localizedMessage?.takeIf { it.isNotBlank() } ?: fallback
}

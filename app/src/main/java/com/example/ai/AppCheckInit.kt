package com.example.ai

import android.content.Context
import android.content.Intent
import com.example.service.ApiKeyVault

/**
 * Legacy Firebase / App Check bootstrap bridge neutralized into a safe no-op in Step 9.9.5b-5a.
 *
 * RadarHUD now routes all Gemini AI calls directly over HTTPS via [RadarAiRepository] using
 * user-supplied keys from [ApiKeyVault] (with sanitized `BuildConfig.GEMINI_API_KEY` fallback).
 * Keeping these signatures as safe no-ops ensures any legacy caller or test continues to compile
 * cleanly while guaranteeing `"FirebaseApp is not initialized"` and
 * `"Firebase app check token is invalid"` can never occur at runtime.
 */

@Suppress("UNUSED_PARAMETER")
fun registerFirebaseAppContext(context: Context) {
    // No-op: Firebase runtime removed in favor of direct Gemini REST + ApiKeyVault.
}

@Suppress("UNUSED_PARAMETER")
fun ensureFirebaseInitialized(context: Context? = null): Boolean = false

@Suppress("UNUSED_PARAMETER")
fun isFirebaseInitialized(context: Context? = null): Boolean = false

fun isAppCheckProviderInstalled(): Boolean = false

@Suppress("UNUSED_PARAMETER")
fun configureAppCheck(context: Context, intent: Intent?) {
    // No-op: App Check runtime removed in favor of direct Gemini REST + ApiKeyVault.
}

@Suppress("UNUSED_PARAMETER")
fun ensureAppCheckInitialized(context: Context) {
    // No-op: App Check runtime removed in favor of direct Gemini REST + ApiKeyVault.
}

@Suppress("UNUSED_PARAMETER")
suspend fun ensureFreshAppCheckToken(
    context: Context? = null,
    forceRefresh: Boolean = false
): Boolean = false

@Suppress("UNUSED_PARAMETER")
fun isAppCheckTokenError(throwable: Throwable?): Boolean = false

/**
 * Formats an AI error into a clean, secret-redacted, driver-friendly message.
 */
fun formatAiErrorMessage(throwable: Throwable?, fallback: String): String {
    if (throwable is MissingGeminiApiKeyException) {
        return throwable.message ?: MissingGeminiApiKeyException.DEFAULT_MESSAGE
    }
    val raw = throwable?.localizedMessage?.takeIf { it.isNotBlank() } ?: fallback
    return ApiKeyVault.redactSecrets(raw)
}

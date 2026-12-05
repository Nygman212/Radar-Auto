package com.example.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.example.R
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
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

@Volatile
private var cachedAppContext: Context? = null

/**
 * Registers the process-wide application [Context] so singleton repositories (such as
 * [RadarAiRepository]) can always initialize [FirebaseApp] even when invoked without a caller context.
 */
fun registerFirebaseAppContext(context: Context) {
    cachedAppContext = context.applicationContext ?: context
}

/**
 * Resolves a non-blank string resource across both the runtime `applicationId`
 * (`com.aistudio.radarhud.v8k2m`) and the compiled resource `namespace` (`com.example`).
 *
 * Why this is needed: `FirebaseOptions.fromResource(context)` relies on
 * `StringResourceValueReader`, which queries a single package name and strictly requires
 * `google_app_id` and `google_api_key`. When `applicationId` differs from `namespace` or when
 * credentials live in `firebase_applet_config.xml` under `api_key` / `firebase_app_id`,
 * 1-arg `FirebaseApp.initializeApp(context)` returns `null`.
 */
internal fun resolveFirebaseStringResource(
    context: Context,
    vararg resourceNames: String
): String? {
    val resources = context.resources ?: return null
    val rPackage = runCatching {
        resources.getResourcePackageName(R.string.app_name)
    }.getOrNull()
    val candidatePackages = listOfNotNull(
        context.packageName,
        rPackage,
        "com.example",
        "com.aistudio.radarhud.v8k2m"
    ).distinct()

    for (name in resourceNames) {
        for (pkg in candidatePackages) {
            val resId = runCatching {
                resources.getIdentifier(name, "string", pkg)
            }.getOrDefault(0)
            if (resId != 0) {
                val value = runCatching { context.getString(resId).trim() }.getOrNull()
                if (!value.isNullOrBlank()) {
                    return value
                }
            }
        }
    }
    return null
}

/**
 * Builds explicit [FirebaseOptions] from string resources (`google-services.json` generated
 * values or `firebase_applet_config.xml` fallback entries) when standard 1-arg
 * `FirebaseApp.initializeApp(context)` returns `null`.
 */
internal fun buildExplicitFirebaseOptions(context: Context): FirebaseOptions? {
    val appId = resolveFirebaseStringResource(
        context,
        "google_app_id",
        "firebase_app_id",
        "app_id",
        "mobilesdk_app_id"
    )
    val apiKey = resolveFirebaseStringResource(
        context,
        "google_api_key",
        "api_key",
        "firebase_api_key",
        "current_key"
    )
    if (appId.isNullOrBlank() || apiKey.isNullOrBlank()) {
        return null
    }

    val builder = FirebaseOptions.Builder()
        .setApplicationId(appId)
        .setApiKey(apiKey)

    resolveFirebaseStringResource(
        context,
        "project_id",
        "firebase_project_id",
        "google_project_id"
    )?.let { builder.setProjectId(it) }

    resolveFirebaseStringResource(
        context,
        "gcm_defaultSenderId",
        "firebase_gcm_sender_id",
        "gcm_sender_id",
        "project_number"
    )?.let { builder.setGcmSenderId(it) }

    resolveFirebaseStringResource(
        context,
        "google_storage_bucket",
        "firebase_storage_bucket",
        "storage_bucket"
    )?.let { builder.setStorageBucket(it) }

    resolveFirebaseStringResource(
        context,
        "firebase_database_url",
        "database_url"
    )?.let { builder.setDatabaseUrl(it) }

    return builder.build()
}

/**
 * Guarantees the default [FirebaseApp] is initialized before any App Check installation or
 * `Firebase.ai(...)` invocation:
 * 1. Returns `true` immediately if `FirebaseApp.getApps(context)` is already non-empty.
 * 2. Attempts 1-arg `FirebaseApp.initializeApp(context)` first.
 * 3. If that returns `null`, constructs explicit [FirebaseOptions] from string resources
 *    (`google_app_id`/`firebase_app_id`, `google_api_key`/`api_key`, `project_id`, etc.) and
 *    initializes the default [FirebaseApp].
 */
@Synchronized
fun ensureFirebaseInitialized(context: Context? = null): Boolean {
    val appContext = (context?.applicationContext ?: context) ?: cachedAppContext
    if (appContext != null) {
        cachedAppContext = appContext
    } else {
        return runCatching { FirebaseApp.getInstance() != null }.getOrDefault(false)
    }

    val alreadyInitialized = runCatching {
        FirebaseApp.getApps(appContext).isNotEmpty()
    }.getOrDefault(false)
    if (alreadyInitialized) {
        return true
    }

    val defaultApp = runCatching {
        FirebaseApp.initializeApp(appContext)
    }.onFailure { err ->
        Log.w(TAG, "Standard FirebaseApp.initializeApp(context) failed: ${err.localizedMessage}")
    }.getOrNull()

    if (defaultApp != null || runCatching { FirebaseApp.getApps(appContext).isNotEmpty() }.getOrDefault(false)) {
        Log.d(TAG, "Default FirebaseApp initialized via standard resource lookup.")
        return true
    }

    val explicitOptions = buildExplicitFirebaseOptions(appContext)
    if (explicitOptions != null) {
        val explicitApp = runCatching {
            FirebaseApp.initializeApp(appContext, explicitOptions)
        }.onFailure { err ->
            Log.e(TAG, "Explicit FirebaseApp.initializeApp(context, options) failed", err)
        }.getOrNull()
        if (explicitApp != null || runCatching { FirebaseApp.getApps(appContext).isNotEmpty() }.getOrDefault(false)) {
            Log.d(
                TAG,
                "Default FirebaseApp initialized via explicit FirebaseOptions fallback (projectId=${explicitOptions.projectId})."
            )
            return true
        }
    }

    Log.w(TAG, "FirebaseApp could not be initialized: no valid Firebase credentials found in resources.")
    return false
}

/**
 * Returns `true` if at least one [FirebaseApp] instance is currently initialized in this process.
 */
fun isFirebaseInitialized(context: Context? = null): Boolean {
    val appContext = (context?.applicationContext ?: context) ?: cachedAppContext
    return if (appContext != null) {
        runCatching { FirebaseApp.getApps(appContext).isNotEmpty() }.getOrDefault(false)
    } else {
        runCatching { FirebaseApp.getInstance() != null }.getOrDefault(false)
    }
}

/**
 * Returns `true` if the Firebase App Check provider factory has been installed in this process.
 */
fun isAppCheckProviderInstalled(): Boolean = appCheckInitialized.get()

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
        if (!ensureFirebaseInitialized(appContext)) {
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
            val siteKey = resolveFirebaseStringResource(appContext, RECAPTCHA_SITE_KEY_RES)
            if (!siteKey.isNullOrBlank()) {
                appCheck.installAppCheckProviderFactory(
                    RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                )
                appCheck.setTokenAutoRefreshEnabled(true)
                Log.d(TAG, "RecaptchaAppCheckProviderFactory installed with auto-refresh enabled.")
            } else {
                appCheckInitialized.set(false)
                Log.e(TAG, "recaptcha_site_key string resource not found or blank.")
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
    val appContext = context.applicationContext ?: context
    ensureFirebaseInitialized(appContext)
    if (!appCheckInitialized.get()) {
        configureAppCheck(appContext, null)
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
    ensureFirebaseInitialized(context)
    val resolvedContext = (context?.applicationContext ?: context)
        ?: cachedAppContext
        ?: runCatching { FirebaseApp.getInstance().applicationContext }.getOrNull()

    if (resolvedContext != null) {
        ensureAppCheckInitialized(resolvedContext)
    }
    if (!isFirebaseInitialized(resolvedContext)) {
        return false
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

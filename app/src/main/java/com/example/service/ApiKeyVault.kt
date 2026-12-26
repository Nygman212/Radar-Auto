package com.example.service

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.example.BuildConfig
import com.example.state.RadarAppState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class ApiKeySource(val label: String) {
    IN_APP_VAULT("In-App Vault"),
    BUILD_CONFIG("Build Config"),
    NONE("Not Configured")
}

enum class ApiKeyVerificationState(val label: String) {
    UNVERIFIED("Unverified"),
    VERIFYING("Verifying"),
    VALID("Verified"),
    INVALID("Invalid"),
    NETWORK_ERROR("Network Error")
}

data class ApiKeyVerificationStatus(
    val state: ApiKeyVerificationState = ApiKeyVerificationState.UNVERIFIED,
    val message: String? = null,
    val httpCode: Int? = null,
    val checkedAtMs: Long = 0L
)

data class CustomApiKeyEntry(
    val id: String,
    val name: String,
    val key: String
) {
    fun maskedKey(): String = ApiKeyVault.maskApiKey(key)
}

data class ApiKeyVaultState(
    val geminiSource: ApiKeySource = ApiKeySource.NONE,
    val geminiMasked: String = ApiKeyVault.NOT_CONFIGURED_LABEL,
    val hasInAppGeminiKey: Boolean = false,
    val hasBuildConfigGeminiKey: Boolean = false,
    val geminiVerification: ApiKeyVerificationStatus = ApiKeyVerificationStatus(),
    val tomTomSource: ApiKeySource = ApiKeySource.NONE,
    val tomTomMasked: String = ApiKeyVault.NOT_CONFIGURED_LABEL,
    val hasInAppTomTomKey: Boolean = false,
    val hasBuildConfigTomTomKey: Boolean = false,
    val tomTomVerification: ApiKeyVerificationStatus = ApiKeyVerificationStatus(),
    val customKeys: List<CustomApiKeyEntry> = emptyList(),
    val hasInAppOverpassKey: Boolean = false,
    val overpassKeyMasked: String = ApiKeyVault.NOT_CONFIGURED_LABEL,
    val usingHardwareKeystore: Boolean = false,
    val revision: Long = 0L
) {
    val hasEffectiveGeminiKey: Boolean
        get() = geminiSource != ApiKeySource.NONE

    val hasEffectiveTomTomKey: Boolean
        get() = tomTomSource != ApiKeySource.NONE

    val hasEffectiveOverpassKey: Boolean
        get() = hasInAppOverpassKey
}

/**
 * Hardware-backed Android Keystore (AES-256-GCM) on-device API Key Vault storing optional
 * user-provided Gemini, TomTom, and up to [MAX_CUSTOM_KEYS] custom API keys in a dedicated
 * private file excluded from Android Auto Backup and Data Extraction rules.
 *
 * Resolution precedence is strictly symmetric for both Gemini and TomTom:
 * 1. In-app encrypted vault key (`IN_APP_VAULT`)
 * 2. Sanitized `BuildConfig` key fallback (`BUILD_CONFIG`)
 * 3. `null` (`NONE`)
 *
 * When `AndroidKeyStore` is unavailable in headless JVM / Robolectric unit tests, cleanly falls
 * back to an isolated in-memory AES-GCM cipher/store without crashing initialization.
 */
object ApiKeyVault {

    private const val TAG = "ApiKeyVault"
    private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "radarhud_api_key_vault_aes256_gcm_v1"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12

    internal const val VAULT_SUBDIR = "vault"
    internal const val VAULT_FILE_NAME = "api_keys.enc"
    const val MAX_CUSTOM_KEYS: Int = 3
    const val NOT_CONFIGURED_LABEL: String = "Not configured"
    private const val MASK_PREFIX: String = "••••••••••••"
    private const val MASK_VISIBLE_SUFFIX_CHARS: Int = 6
    private const val REDACTED_TOKEN: String = "[REDACTED]"

    private const val GEMINI_VALIDATE_URL = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1"
    private const val TOMTOM_VALIDATE_URL_TEMPLATE =
        "https://api.tomtom.com/search/2/reverseGeocode/37.7749,-122.4194.json?radius=50&key=%s"

    private val QUERY_KEY_REGEX = Regex("""(?i)([?&](?:api_?)?key=)[^&\s"'<>]+""")
    private val HEADER_KEY_REGEX = Regex("""(?i)(x-goog-api-key\s*[:=]\s*)[^\s,;'"<>]+""")
    private val BEARER_AUTH_REGEX = Regex("""(?i)(authorization\s*[:=]\s*bearer\s+)[^\s,;'"<>]+""")

    private data class VaultPayload(
        val geminiApiKey: String? = null,
        val tomTomApiKey: String? = null,
        val overpassApiKey: String? = null,
        val customKeys: List<CustomApiKeyEntry> = emptyList()
    )

    private val lock = Any()
    private val revisionCounter = AtomicLong(0L)

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var cachedAppContext: Context? = null

    @Volatile
    private var vaultFile: File? = null

    @Volatile
    private var inMemoryCipherBlob: ByteArray? = null

    @Volatile
    private var inMemoryFallbackKey: SecretKey? = null

    @Volatile
    private var usingHardwareKeystore: Boolean = false

    @Volatile
    private var currentPayload: VaultPayload = VaultPayload()

    @Volatile
    private var geminiVerificationStatus: ApiKeyVerificationStatus = ApiKeyVerificationStatus()

    @Volatile
    private var tomTomVerificationStatus: ApiKeyVerificationStatus = ApiKeyVerificationStatus()

    // Test overrides (null means read real BuildConfig)
    @Volatile
    private var testBuildConfigGeminiOverride: String? = null

    @Volatile
    private var testBuildConfigTomTomOverride: String? = null

    @Volatile
    private var hasTestBuildConfigOverride: Boolean = false

    private val cachedBuildConfigGeminiApiKey: String? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        sanitizeApiKey(readOptionalBuildConfigString("GEMINI_API_KEY"))
    }

    private val cachedBuildConfigTomTomApiKey: String? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        sanitizeApiKey(readOptionalBuildConfigString("TOMTOM_API_KEY"))
    }

    @Volatile
    private var cachedRedactionSecrets: List<String> = emptyList()

    private val validationHttpClient: OkHttpClient by lazy {
        SharedHttpClient.clientWithTimeouts(
            connectTimeoutSec = 6L,
            readTimeoutSec = 8L
        )
    }

    private val _state = MutableStateFlow(
        run {
            refreshRedactionSecretsLocked()
            buildSnapshotLocked()
        }
    )
    val state: StateFlow<ApiKeyVaultState> = _state.asStateFlow()

    /**
     * Safely initializes the vault from [context] in [com.example.RadarHudApplication.onCreate].
     * Always uses Android Keystore AES-GCM on Android devices and degrades cleanly to an isolated
     * in-memory AES-GCM cipher/store in headless JVM / Robolectric environments.
     */
    fun init(context: Context) {
        hydrateInternal(context = context, forceReload = true)
    }

    /**
     * Idempotent, thread-safe hydration guard called synchronously from
     * [com.example.RadarHudApplication.onCreate] and before any key read so early Android Auto /
     * foreground-service startup calls never observe an unhydrated empty TomTom or Gemini key.
     */
    fun ensureInitialized(context: Context? = null) {
        if (context != null) {
            cachedAppContext = context.applicationContext ?: context
        }
        if (initialized && (context == null || vaultFile != null)) return
        hydrateInternal(context = context, forceReload = false)
    }

    private fun hydrateInternal(context: Context?, forceReload: Boolean) {
        val resolvedContext = (context?.applicationContext ?: context) ?: cachedAppContext
        if (resolvedContext != null) {
            cachedAppContext = resolvedContext
        }
        var hydratedNonBlankTomTom = false
        synchronized(lock) {
            if (!forceReload && initialized && (resolvedContext == null || vaultFile != null)) {
                return
            }
            if (resolvedContext != null) {
                val dir = File(resolvedContext.filesDir, VAULT_SUBDIR).apply { mkdirs() }
                vaultFile = File(dir, VAULT_FILE_NAME)
            }
            if (resolvedContext != null || vaultFile != null || inMemoryCipherBlob != null) {
                // Probe / initialize Keystore or in-memory test cipher cleanly
                resolveSecretKeyLocked()
                val loaded = loadPayloadLocked()
                currentPayload = loaded
                initialized = true
                publishStateLocked()
                hydratedNonBlankTomTom =
                    sanitizeApiKey(loaded.tomTomApiKey) != null || buildConfigTomTomApiKey() != null
            } else {
                refreshRedactionSecretsLocked()
            }
        }
        if (hydratedNonBlankTomTom) {
            // Clear any startup 401/403 cooldowns the moment a non-blank key finishes hydrating
            MapsConfig.resetUnauthorizedCooldown()
            if (RadarAppState.tomTomApiHealth.value.status == com.example.state.TomTomHealthStatus.KEY_ERROR) {
                RadarAppState.bumpTomTomKeyRevision()
            }
        }
    }

    fun sanitizeApiKey(rawKey: String?): String? {
        val trimmed = rawKey?.trim()?.trim('"', '\'').orEmpty()
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("YOUR_", ignoreCase = true) ||
            trimmed.equals("null", ignoreCase = true) ||
            trimmed.equals("REPLACE_ME", ignoreCase = true) ||
            trimmed.equals("CHANGE_ME", ignoreCase = true) ||
            trimmed.equals("TODO", ignoreCase = true) ||
            trimmed.contains("DEFAULT_VALUE", ignoreCase = true) ||
            trimmed.contains("PLACEHOLDER", ignoreCase = true)
        ) {
            return null
        }
        return trimmed
    }

    fun maskApiKey(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isBlank()) return NOT_CONFIGURED_LABEL
        if (trimmed.length <= MASK_VISIBLE_SUFFIX_CHARS) return MASK_PREFIX
        return MASK_PREFIX + trimmed.takeLast(MASK_VISIBLE_SUFFIX_CHARS)
    }

    fun inAppGeminiApiKey(): String? {
        ensureInitialized()
        return synchronized(lock) {
            sanitizeApiKey(currentPayload.geminiApiKey)
        }
    }

    fun inAppTomTomApiKey(): String? {
        ensureInitialized()
        return synchronized(lock) {
            sanitizeApiKey(currentPayload.tomTomApiKey)
        }
    }

    private fun readOptionalBuildConfigString(fieldName: String): String? =
        runCatching {
            BuildConfig::class.java.getField(fieldName).get(null) as? String
        }.getOrNull()

    fun buildConfigGeminiApiKey(): String? =
        if (hasTestBuildConfigOverride) {
            sanitizeApiKey(testBuildConfigGeminiOverride)
        } else {
            cachedBuildConfigGeminiApiKey
        }

    fun buildConfigTomTomApiKey(): String? =
        if (hasTestBuildConfigOverride) {
            sanitizeApiKey(testBuildConfigTomTomOverride)
        } else {
            cachedBuildConfigTomTomApiKey
        }

    fun effectiveGeminiApiKey(): String? {
        ensureInitialized()
        return inAppGeminiApiKey() ?: buildConfigGeminiApiKey()
    }

    fun effectiveTomTomApiKey(): String? {
        ensureInitialized()
        return inAppTomTomApiKey() ?: buildConfigTomTomApiKey()
    }

    fun geminiKeySource(): ApiKeySource = when {
        inAppGeminiApiKey() != null -> ApiKeySource.IN_APP_VAULT
        buildConfigGeminiApiKey() != null -> ApiKeySource.BUILD_CONFIG
        else -> ApiKeySource.NONE
    }

    fun tomTomKeySource(): ApiKeySource = when {
        inAppTomTomApiKey() != null -> ApiKeySource.IN_APP_VAULT
        buildConfigTomTomApiKey() != null -> ApiKeySource.BUILD_CONFIG
        else -> ApiKeySource.NONE
    }

    fun hasEffectiveGeminiKey(): Boolean = effectiveGeminiApiKey() != null

    fun hasEffectiveTomTomKey(): Boolean = effectiveTomTomApiKey() != null

    fun customKeys(): List<CustomApiKeyEntry> {
        ensureInitialized()
        return synchronized(lock) {
            currentPayload.customKeys
        }
    }

    fun setGeminiApiKey(rawKey: String?): Boolean {
        val sanitized = sanitizeApiKey(rawKey)
        synchronized(lock) {
            currentPayload = currentPayload.copy(geminiApiKey = sanitized)
            geminiVerificationStatus = ApiKeyVerificationStatus()
            val persisted = persistPayloadLocked(currentPayload)
            publishStateLocked()
            return persisted
        }
    }

    fun clearGeminiApiKey(): Boolean = setGeminiApiKey(null)

    fun setTomTomApiKey(rawKey: String?): Boolean {
        val sanitized = sanitizeApiKey(rawKey)
        val persisted: Boolean
        synchronized(lock) {
            currentPayload = currentPayload.copy(tomTomApiKey = sanitized)
            tomTomVerificationStatus = ApiKeyVerificationStatus()
            persisted = persistPayloadLocked(currentPayload)
            publishStateLocked()
        }
        MapsConfig.resetUnauthorizedCooldown()
        RadarAppState.bumpTomTomKeyRevision()
        return persisted
    }

    fun clearTomTomApiKey(): Boolean = setTomTomApiKey(null)

    fun inAppOverpassApiKey(): String? {
        ensureInitialized()
        return synchronized(lock) {
            sanitizeApiKey(currentPayload.overpassApiKey)
        }
    }

    fun effectiveOverpassApiKey(): String? = inAppOverpassApiKey()

    fun hasEffectiveOverpassKey(): Boolean = effectiveOverpassApiKey() != null

    fun setOverpassApiKey(rawKey: String?): Boolean {
        ensureInitialized()
        val sanitized = sanitizeApiKey(rawKey)
        synchronized(lock) {
            currentPayload = currentPayload.copy(overpassApiKey = sanitized)
            val persisted = persistPayloadLocked(currentPayload)
            publishStateLocked()
            return persisted
        }
    }

    fun clearOverpassApiKey(): Boolean = setOverpassApiKey(null)

    fun addCustomKey(name: String, key: String): Result<CustomApiKeyEntry> {
        val cleanName = name.trim()
        val cleanKey = sanitizeApiKey(key)
        if (cleanName.isEmpty()) {
            return Result.failure(IllegalArgumentException("Custom key name cannot be blank."))
        }
        if (cleanKey == null) {
            return Result.failure(IllegalArgumentException("Custom API key cannot be blank or a placeholder."))
        }
        synchronized(lock) {
            if (currentPayload.customKeys.size >= MAX_CUSTOM_KEYS) {
                return Result.failure(
                    IllegalStateException("Maximum of $MAX_CUSTOM_KEYS custom API keys reached.")
                )
            }
            val entry = CustomApiKeyEntry(
                id = UUID.randomUUID().toString(),
                name = cleanName,
                key = cleanKey
            )
            currentPayload = currentPayload.copy(
                customKeys = (currentPayload.customKeys + entry).take(MAX_CUSTOM_KEYS)
            )
            persistPayloadLocked(currentPayload)
            publishStateLocked()
            return Result.success(entry)
        }
    }

    fun updateCustomKey(id: String, name: String, key: String): Result<CustomApiKeyEntry> {
        val cleanId = id.trim()
        val cleanName = name.trim()
        val cleanKey = sanitizeApiKey(key)
        if (cleanId.isEmpty()) {
            return Result.failure(IllegalArgumentException("Custom key ID cannot be blank."))
        }
        if (cleanName.isEmpty()) {
            return Result.failure(IllegalArgumentException("Custom key name cannot be blank."))
        }
        if (cleanKey == null) {
            return Result.failure(IllegalArgumentException("Custom API key cannot be blank or a placeholder."))
        }
        synchronized(lock) {
            val idx = currentPayload.customKeys.indexOfFirst { it.id == cleanId }
            if (idx < 0) {
                return Result.failure(NoSuchElementException("Custom key '$cleanId' not found."))
            }
            val updatedEntry = CustomApiKeyEntry(id = cleanId, name = cleanName, key = cleanKey)
            val nextList = currentPayload.customKeys.toMutableList().apply { set(idx, updatedEntry) }
            currentPayload = currentPayload.copy(customKeys = nextList)
            persistPayloadLocked(currentPayload)
            publishStateLocked()
            return Result.success(updatedEntry)
        }
    }

    fun upsertCustomKey(entry: CustomApiKeyEntry): Result<CustomApiKeyEntry> {
        val cleanId = entry.id.trim().ifBlank { UUID.randomUUID().toString() }
        val cleanName = entry.name.trim()
        val cleanKey = sanitizeApiKey(entry.key)
        if (cleanName.isEmpty()) {
            return Result.failure(IllegalArgumentException("Custom key name cannot be blank."))
        }
        if (cleanKey == null) {
            return Result.failure(IllegalArgumentException("Custom API key cannot be blank or a placeholder."))
        }
        synchronized(lock) {
            val idx = currentPayload.customKeys.indexOfFirst { it.id == cleanId }
            val normalized = CustomApiKeyEntry(id = cleanId, name = cleanName, key = cleanKey)
            val nextList = if (idx >= 0) {
                currentPayload.customKeys.toMutableList().apply { set(idx, normalized) }
            } else {
                if (currentPayload.customKeys.size >= MAX_CUSTOM_KEYS) {
                    return Result.failure(
                        IllegalStateException("Maximum of $MAX_CUSTOM_KEYS custom API keys reached.")
                    )
                }
                currentPayload.customKeys + normalized
            }
            currentPayload = currentPayload.copy(customKeys = nextList.take(MAX_CUSTOM_KEYS))
            persistPayloadLocked(currentPayload)
            publishStateLocked()
            return Result.success(normalized)
        }
    }

    fun removeCustomKey(id: String): Boolean {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return false
        synchronized(lock) {
            val filtered = currentPayload.customKeys.filterNot { it.id == cleanId }
            if (filtered.size == currentPayload.customKeys.size) return false
            currentPayload = currentPayload.copy(customKeys = filtered)
            persistPayloadLocked(currentPayload)
            publishStateLocked()
            return true
        }
    }

    /**
     * Exports the decrypted in-app vault payload (`geminiApiKey`, `tomTomApiKey`,
     * `overpassApiKey`, and `customKeys`) as JSON for inclusion in an opt-in master backup archive.
     */
    internal fun exportMigrationPayloadJson(): String {
        ensureInitialized()
        return synchronized(lock) {
            val normalized = VaultPayload(
                geminiApiKey = sanitizeApiKey(currentPayload.geminiApiKey),
                tomTomApiKey = sanitizeApiKey(currentPayload.tomTomApiKey),
                overpassApiKey = sanitizeApiKey(currentPayload.overpassApiKey),
                customKeys = currentPayload.customKeys.take(MAX_CUSTOM_KEYS)
            )
            serializePayload(normalized)
        }
    }

    /**
     * Restores a serialized vault migration JSON payload into the current app's Keystore,
     * publishes updated vault state, resets TomTom unauthorized cooldowns, and bumps the
     * TomTom key revision. Returns the number of restored non-null API keys.
     */
    internal fun restoreMigrationPayloadJson(rawJson: String): Int {
        ensureInitialized()
        if (rawJson.isBlank()) return 0
        val trimmed = rawJson.trim()
        val parsedRoot = runCatching { JSONObject(trimmed) }.getOrNull() ?: return 0
        val restored = deserializePayload(parsedRoot.toString())
        val restoredCount =
            (if (restored.geminiApiKey != null) 1 else 0) +
                (if (restored.tomTomApiKey != null) 1 else 0) +
                (if (restored.overpassApiKey != null) 1 else 0) +
                restored.customKeys.size
        synchronized(lock) {
            currentPayload = restored
            geminiVerificationStatus = ApiKeyVerificationStatus()
            tomTomVerificationStatus = ApiKeyVerificationStatus()
            persistPayloadLocked(currentPayload)
            publishStateLocked()
        }
        MapsConfig.resetUnauthorizedCooldown()
        RadarAppState.bumpTomTomKeyRevision()
        return restoredCount
    }

    /**
     * Scrubs all in-app built-in keys, custom keys, active `BuildConfig` fallback keys,
     * and common URL/header key patterns from [text] for safe logging, Diagnostics, and exports.
     */
    fun redactSecrets(text: String): String {
        if (text.isEmpty()) return text
        val secrets = cachedRedactionSecrets
        var result = text
        for (secret in secrets) {
            if (result.contains(secret)) {
                result = result.replace(secret, REDACTED_TOKEN)
            }
        }
        if (!result.contains('=') && !result.contains(':')) {
            return result
        }
        result = QUERY_KEY_REGEX.replace(result, "$1$REDACTED_TOKEN")
        result = HEADER_KEY_REGEX.replace(result, "$1$REDACTED_TOKEN")
        result = BEARER_AUTH_REGEX.replace(result, "$1$REDACTED_TOKEN")
        return result
    }

    /**
     * Performs a lightweight live validation call against the Gemini Models list endpoint over
     * [SharedHttpClient], authenticating strictly via the `x-goog-api-key` HTTP header.
     */
    suspend fun validateGeminiKey(
        rawKey: String? = effectiveGeminiApiKey(),
        httpClient: OkHttpClient = validationHttpClient
    ): ApiKeyVerificationStatus = withContext(Dispatchers.IO) {
        val cleanKey = sanitizeApiKey(rawKey)
        if (cleanKey == null) {
            val missing = ApiKeyVerificationStatus(
                state = ApiKeyVerificationState.INVALID,
                message = "No Gemini API key configured.",
                checkedAtMs = System.currentTimeMillis()
            )
            updateGeminiVerificationStatus(missing)
            return@withContext missing
        }

        updateGeminiVerificationStatus(
            ApiKeyVerificationStatus(
                state = ApiKeyVerificationState.VERIFYING,
                message = "Verifying Gemini API key…",
                checkedAtMs = System.currentTimeMillis()
            )
        )

        val request = Request.Builder()
            .url(GEMINI_VALIDATE_URL)
            .header("x-goog-api-key", cleanKey)
            .header("Accept", "application/json")
            .header("User-Agent", MapsConfig.USER_AGENT)
            .get()
            .build()

        val status = try {
            httpClient.newCall(request).execute().use { resp ->
                val code = resp.code
                val now = System.currentTimeMillis()
                when {
                    resp.isSuccessful -> ApiKeyVerificationStatus(
                        state = ApiKeyVerificationState.VALID,
                        message = "Gemini API key verified.",
                        httpCode = code,
                        checkedAtMs = now
                    )
                    code == 429 -> ApiKeyVerificationStatus(
                        state = ApiKeyVerificationState.VALID,
                        message = "Gemini key accepted (rate limited HTTP 429).",
                        httpCode = code,
                        checkedAtMs = now
                    )
                    code == 400 || code == 401 || code == 403 -> ApiKeyVerificationStatus(
                        state = ApiKeyVerificationState.INVALID,
                        message = "Gemini key rejected (HTTP $code).",
                        httpCode = code,
                        checkedAtMs = now
                    )
                    else -> ApiKeyVerificationStatus(
                        state = ApiKeyVerificationState.NETWORK_ERROR,
                        message = "Gemini verification returned HTTP $code.",
                        httpCode = code,
                        checkedAtMs = now
                    )
                }
            }
        } catch (err: IOException) {
            ApiKeyVerificationStatus(
                state = ApiKeyVerificationState.NETWORK_ERROR,
                message = redactSecrets(err.localizedMessage ?: "Network error verifying Gemini key."),
                checkedAtMs = System.currentTimeMillis()
            )
        } catch (err: Exception) {
            ApiKeyVerificationStatus(
                state = ApiKeyVerificationState.NETWORK_ERROR,
                message = redactSecrets(err.localizedMessage ?: "Unable to verify Gemini key."),
                checkedAtMs = System.currentTimeMillis()
            )
        }

        updateGeminiVerificationStatus(status)
        status
    }

    /**
     * Performs a lightweight live validation call against TomTom Reverse Geocode over
     * [SharedHttpClient].
     */
    suspend fun validateTomTomKey(
        rawKey: String? = effectiveTomTomApiKey(),
        httpClient: OkHttpClient = validationHttpClient
    ): ApiKeyVerificationStatus = withContext(Dispatchers.IO) {
        val cleanKey = sanitizeApiKey(rawKey)
        if (cleanKey == null) {
            val missing = ApiKeyVerificationStatus(
                state = ApiKeyVerificationState.INVALID,
                message = "No TomTom API key configured.",
                checkedAtMs = System.currentTimeMillis()
            )
            updateTomTomVerificationStatus(missing)
            return@withContext missing
        }

        updateTomTomVerificationStatus(
            ApiKeyVerificationStatus(
                state = ApiKeyVerificationState.VERIFYING,
                message = "Verifying TomTom API key…",
                checkedAtMs = System.currentTimeMillis()
            )
        )

        val url = String.format(java.util.Locale.US, TOMTOM_VALIDATE_URL_TEMPLATE, cleanKey)
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", MapsConfig.USER_AGENT)
            .get()
            .build()

        val status = try {
            httpClient.newCall(request).execute().use { resp ->
                val code = resp.code
                val now = System.currentTimeMillis()
                when {
                    resp.isSuccessful -> {
                        MapsConfig.resetUnauthorizedCooldown()
                        RadarAppState.bumpTomTomKeyRevision()
                        ApiKeyVerificationStatus(
                            state = ApiKeyVerificationState.VALID,
                            message = "TomTom API key verified.",
                            httpCode = code,
                            checkedAtMs = now
                        )
                    }
                    code == 429 -> {
                        MapsConfig.resetUnauthorizedCooldown()
                        RadarAppState.bumpTomTomKeyRevision()
                        ApiKeyVerificationStatus(
                            state = ApiKeyVerificationState.VALID,
                            message = "TomTom key accepted (rate limited HTTP 429).",
                            httpCode = code,
                            checkedAtMs = now
                        )
                    }
                    code == 401 || code == 403 -> ApiKeyVerificationStatus(
                        state = ApiKeyVerificationState.INVALID,
                        message = "TomTom key rejected (HTTP $code).",
                        httpCode = code,
                        checkedAtMs = now
                    )
                    else -> ApiKeyVerificationStatus(
                        state = ApiKeyVerificationState.NETWORK_ERROR,
                        message = "TomTom verification returned HTTP $code.",
                        httpCode = code,
                        checkedAtMs = now
                    )
                }
            }
        } catch (err: IOException) {
            ApiKeyVerificationStatus(
                state = ApiKeyVerificationState.NETWORK_ERROR,
                message = redactSecrets(err.localizedMessage ?: "Network error verifying TomTom key."),
                checkedAtMs = System.currentTimeMillis()
            )
        } catch (err: Exception) {
            ApiKeyVerificationStatus(
                state = ApiKeyVerificationState.NETWORK_ERROR,
                message = redactSecrets(err.localizedMessage ?: "Unable to verify TomTom key."),
                checkedAtMs = System.currentTimeMillis()
            )
        }

        updateTomTomVerificationStatus(status)
        status
    }

    /**
     * Validates [rawKey] live against the Gemini API before persisting it into the encrypted vault.
     * Persists immediately on [ApiKeyVerificationState.VALID] (preserving the `Verified` state) or
     * on [ApiKeyVerificationState.NETWORK_ERROR] (offline save, pill shows `Saved`), and rejects
     * saving on [ApiKeyVerificationState.INVALID] (HTTP 400/401/403 or blank/placeholder).
     */
    suspend fun validateAndSaveGeminiApiKey(
        rawKey: String,
        httpClient: OkHttpClient = validationHttpClient
    ): ApiKeyVerificationStatus {
        val cleanKey = sanitizeApiKey(rawKey)
        if (cleanKey == null) {
            val invalid = ApiKeyVerificationStatus(
                state = ApiKeyVerificationState.INVALID,
                message = "Enter a valid Gemini API key (placeholder values are ignored).",
                checkedAtMs = System.currentTimeMillis()
            )
            updateGeminiVerificationStatus(invalid)
            return invalid
        }
        val status = validateGeminiKey(cleanKey, httpClient)
        when (status.state) {
            ApiKeyVerificationState.VALID -> {
                synchronized(lock) {
                    currentPayload = currentPayload.copy(geminiApiKey = cleanKey)
                    geminiVerificationStatus = status
                    persistPayloadLocked(currentPayload)
                    publishStateLocked()
                }
            }
            ApiKeyVerificationState.NETWORK_ERROR -> {
                val savedOffline = status.copy(
                    message = "Saved offline — could not reach Gemini API to verify right now."
                )
                synchronized(lock) {
                    currentPayload = currentPayload.copy(geminiApiKey = cleanKey)
                    geminiVerificationStatus = savedOffline
                    persistPayloadLocked(currentPayload)
                    publishStateLocked()
                }
                return savedOffline
            }
            else -> Unit
        }
        return status
    }

    /**
     * Validates [rawKey] live against TomTom before persisting it into the encrypted vault.
     * Persists immediately on [ApiKeyVerificationState.VALID] (preserving `Verified`) or
     * [ApiKeyVerificationState.NETWORK_ERROR] (offline save, pill shows `Saved`), refreshes
     * TomTom tile/search revision without clearing cached tiles, and rejects saving on
     * [ApiKeyVerificationState.INVALID].
     */
    suspend fun validateAndSaveTomTomApiKey(
        rawKey: String,
        httpClient: OkHttpClient = validationHttpClient
    ): ApiKeyVerificationStatus {
        val cleanKey = sanitizeApiKey(rawKey)
        if (cleanKey == null) {
            val invalid = ApiKeyVerificationStatus(
                state = ApiKeyVerificationState.INVALID,
                message = "Enter a valid TomTom API key (placeholder values are ignored).",
                checkedAtMs = System.currentTimeMillis()
            )
            updateTomTomVerificationStatus(invalid)
            return invalid
        }
        val status = validateTomTomKey(cleanKey, httpClient)
        when (status.state) {
            ApiKeyVerificationState.VALID -> {
                synchronized(lock) {
                    currentPayload = currentPayload.copy(tomTomApiKey = cleanKey)
                    tomTomVerificationStatus = status
                    persistPayloadLocked(currentPayload)
                    publishStateLocked()
                }
                MapsConfig.resetUnauthorizedCooldown()
                RadarAppState.bumpTomTomKeyRevision()
            }
            ApiKeyVerificationState.NETWORK_ERROR -> {
                val savedOffline = status.copy(
                    message = "Saved offline — could not reach TomTom API to verify right now."
                )
                synchronized(lock) {
                    currentPayload = currentPayload.copy(tomTomApiKey = cleanKey)
                    tomTomVerificationStatus = savedOffline
                    persistPayloadLocked(currentPayload)
                    publishStateLocked()
                }
                MapsConfig.resetUnauthorizedCooldown()
                RadarAppState.bumpTomTomKeyRevision()
                return savedOffline
            }
            else -> Unit
        }
        return status
    }

    private fun updateGeminiVerificationStatus(status: ApiKeyVerificationStatus) {
        synchronized(lock) {
            geminiVerificationStatus = status
            publishStateLocked()
        }
    }

    private fun updateTomTomVerificationStatus(status: ApiKeyVerificationStatus) {
        synchronized(lock) {
            tomTomVerificationStatus = status
            publishStateLocked()
        }
    }

    private fun buildRedactionSecretsLocked(): List<String> {
        val raw = LinkedHashSet<String>()
        sanitizeApiKey(currentPayload.geminiApiKey)?.let { raw.add(it) }
        sanitizeApiKey(currentPayload.tomTomApiKey)?.let { raw.add(it) }
        sanitizeApiKey(currentPayload.overpassApiKey)?.let { raw.add(it) }
        currentPayload.customKeys.forEach { entry ->
            sanitizeApiKey(entry.key)?.let { raw.add(it) }
        }
        buildConfigGeminiApiKey()?.let { raw.add(it) }
        buildConfigTomTomApiKey()?.let { raw.add(it) }
        val filtered = raw.filter { it.length >= 4 }
        return if (filtered.isEmpty()) {
            emptyList()
        } else {
            Collections.unmodifiableList(filtered.sortedByDescending { it.length })
        }
    }

    private fun refreshRedactionSecretsLocked() {
        cachedRedactionSecrets = buildRedactionSecretsLocked()
    }

    private fun resolveSecretKeyLocked(): SecretKey {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER)
            keyStore.load(null)
            val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) {
                usingHardwareKeystore = true
                return existing
            }
            val keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE_PROVIDER
            )
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGenerator.init(spec)
            val generated = keyGenerator.generateKey()
            usingHardwareKeystore = true
            return generated
        } catch (err: KeyStoreException) {
            Log.d(TAG, "AndroidKeyStore unavailable; using isolated in-memory AES-GCM cipher: ${err.message}")
        } catch (err: GeneralSecurityException) {
            Log.d(TAG, "Keystore security exception; using isolated in-memory AES-GCM cipher: ${err.message}")
        } catch (err: Throwable) {
            Log.d(TAG, "Keystore fallback activated (${err::class.java.simpleName})")
        }
        usingHardwareKeystore = false
        inMemoryFallbackKey?.let { return it }
        val fallbackGen = KeyGenerator.getInstance("AES").apply { init(256) }
        return fallbackGen.generateKey().also { inMemoryFallbackKey = it }
    }

    private fun encryptLocked(plaintextUtf8: ByteArray): ByteArray {
        val secretKey = resolveSecretKeyLocked()
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintextUtf8)
        val out = ByteArray(1 + iv.size + ciphertext.size)
        out[0] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(ciphertext, 0, out, 1 + iv.size, ciphertext.size)
        return out
    }

    private fun decryptLocked(blob: ByteArray): ByteArray? {
        if (blob.size <= 1 + GCM_IV_BYTES) return null
        val ivLen = blob[0].toInt() and 0xFF
        if (ivLen < 8 || blob.size <= 1 + ivLen) return null
        val iv = blob.copyOfRange(1, 1 + ivLen)
        val ciphertext = blob.copyOfRange(1 + ivLen, blob.size)
        return try {
            val secretKey = resolveSecretKeyLocked()
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(ciphertext)
        } catch (err: GeneralSecurityException) {
            Log.w(TAG, "Unable to decrypt API key vault payload: ${err::class.java.simpleName}")
            null
        } catch (err: Throwable) {
            Log.w(TAG, "Vault decryption error: ${err::class.java.simpleName}")
            null
        }
    }

    private fun persistPayloadLocked(payload: VaultPayload): Boolean {
        val jsonBytes = serializePayload(payload).toByteArray(Charsets.UTF_8)
        val encrypted = runCatching { encryptLocked(jsonBytes) }.getOrNull() ?: return false
        inMemoryCipherBlob = encrypted
        if (!usingHardwareKeystore) {
            // In headless JVM / Robolectric fallback mode, keep ephemeral key & ciphertext in memory.
            return true
        }
        val target = vaultFile ?: return true
        return runCatching {
            target.parentFile?.mkdirs()
            val encoded = Base64.encodeToString(encrypted, Base64.NO_WRAP)
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(encoded, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(encoded, Charsets.UTF_8)
                tmp.delete()
            }
            true
        }.getOrElse { err ->
            Log.w(TAG, "Failed persisting encrypted API key vault: ${err::class.java.simpleName}")
            false
        }
    }

    private fun loadPayloadLocked(): VaultPayload {
        val rawBlob: ByteArray? = if (usingHardwareKeystore) {
            val target = vaultFile
            if (target != null && target.exists()) {
                runCatching {
                    val b64 = target.readText(Charsets.UTF_8).trim()
                    if (b64.isEmpty()) null else Base64.decode(b64, Base64.DEFAULT)
                }.getOrNull()
            } else {
                null
            }
        } else {
            inMemoryCipherBlob
        }
        if (rawBlob == null || rawBlob.isEmpty()) return VaultPayload()
        val decrypted = decryptLocked(rawBlob) ?: return VaultPayload()
        return deserializePayload(String(decrypted, Charsets.UTF_8))
    }

    private fun serializePayload(payload: VaultPayload): String {
        val root = JSONObject()
        root.put("schemaVersion", 1)
        payload.geminiApiKey?.let { root.put("geminiApiKey", it) }
        payload.tomTomApiKey?.let { root.put("tomTomApiKey", it) }
        payload.overpassApiKey?.let { root.put("overpassApiKey", it) }
        val customArr = JSONArray()
        payload.customKeys.take(MAX_CUSTOM_KEYS).forEach { entry ->
            customArr.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("name", entry.name)
                    .put("key", entry.key)
            )
        }
        root.put("customKeys", customArr)
        return root.toString()
    }

    private fun deserializePayload(rawJson: String): VaultPayload {
        if (rawJson.isBlank()) return VaultPayload()
        return runCatching {
            val root = JSONObject(rawJson)
            val gemini = sanitizeApiKey(root.optString("geminiApiKey", ""))
            val tomTom = sanitizeApiKey(root.optString("tomTomApiKey", ""))
            val overpass = sanitizeApiKey(root.optString("overpassApiKey", ""))
            val customArr = root.optJSONArray("customKeys") ?: JSONArray()
            val seenIds = HashSet<String>()
            val customs = buildList {
                for (i in 0 until customArr.length()) {
                    if (size >= MAX_CUSTOM_KEYS) break
                    val obj = customArr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim().ifBlank { UUID.randomUUID().toString() }
                    val name = obj.optString("name", "").trim()
                    val key = sanitizeApiKey(obj.optString("key", ""))
                    if (name.isNotEmpty() && key != null && seenIds.add(id)) {
                        add(CustomApiKeyEntry(id = id, name = name, key = key))
                    }
                }
            }
            VaultPayload(
                geminiApiKey = gemini,
                tomTomApiKey = tomTom,
                overpassApiKey = overpass,
                customKeys = customs
            )
        }.getOrDefault(VaultPayload())
    }

    private fun buildSnapshotLocked(): ApiKeyVaultState {
        val inAppGemini = sanitizeApiKey(currentPayload.geminiApiKey)
        val buildGemini = buildConfigGeminiApiKey()
        val effGemini = inAppGemini ?: buildGemini
        val geminiSrc = when {
            inAppGemini != null -> ApiKeySource.IN_APP_VAULT
            buildGemini != null -> ApiKeySource.BUILD_CONFIG
            else -> ApiKeySource.NONE
        }

        val inAppTomTom = sanitizeApiKey(currentPayload.tomTomApiKey)
        val buildTomTom = buildConfigTomTomApiKey()
        val effTomTom = inAppTomTom ?: buildTomTom
        val tomTomSrc = when {
            inAppTomTom != null -> ApiKeySource.IN_APP_VAULT
            buildTomTom != null -> ApiKeySource.BUILD_CONFIG
            else -> ApiKeySource.NONE
        }

        val inAppOverpass = sanitizeApiKey(currentPayload.overpassApiKey)

        return ApiKeyVaultState(
            geminiSource = geminiSrc,
            geminiMasked = maskApiKey(effGemini),
            hasInAppGeminiKey = inAppGemini != null,
            hasBuildConfigGeminiKey = buildGemini != null,
            geminiVerification = geminiVerificationStatus,
            tomTomSource = tomTomSrc,
            tomTomMasked = maskApiKey(effTomTom),
            hasInAppTomTomKey = inAppTomTom != null,
            hasBuildConfigTomTomKey = buildTomTom != null,
            tomTomVerification = tomTomVerificationStatus,
            customKeys = currentPayload.customKeys,
            hasInAppOverpassKey = inAppOverpass != null,
            overpassKeyMasked = maskApiKey(inAppOverpass),
            usingHardwareKeystore = usingHardwareKeystore,
            revision = revisionCounter.get()
        )
    }

    private fun publishStateLocked() {
        refreshRedactionSecretsLocked()
        revisionCounter.incrementAndGet()
        _state.value = buildSnapshotLocked()
    }

    internal fun setBuildConfigKeysForTesting(geminiKey: String?, tomTomKey: String?) {
        synchronized(lock) {
            hasTestBuildConfigOverride = true
            testBuildConfigGeminiOverride = geminiKey
            testBuildConfigTomTomOverride = tomTomKey
            publishStateLocked()
        }
    }

    internal fun resetForTesting() {
        synchronized(lock) {
            initialized = false
            hasTestBuildConfigOverride = false
            testBuildConfigGeminiOverride = null
            testBuildConfigTomTomOverride = null
            inMemoryCipherBlob = null
            currentPayload = VaultPayload()
            geminiVerificationStatus = ApiKeyVerificationStatus()
            tomTomVerificationStatus = ApiKeyVerificationStatus()
            vaultFile?.let { file -> runCatching { if (file.exists()) file.delete() } }
            publishStateLocked()
        }
    }
}

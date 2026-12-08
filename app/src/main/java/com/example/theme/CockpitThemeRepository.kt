package com.example.theme

import android.content.Context
import android.net.Uri
import com.example.state.DriverMode
import com.example.state.RadarAppState
import com.example.state.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Immutable reactive snapshot of Universal Theme Engine state.
 * Stored independently from Garage [com.example.state.VehicleProfile] records and `DriverModeSilo`.
 */
data class CockpitThemeState(
    val activeThemeId: String = CockpitThemeSpec.DEFAULT_THEME_ID,
    val customThemes: List<CockpitThemeSpec> = emptyList(),
    val selectedSwatchIndices: Map<String, Int> = emptyMap(),
    val themeAudioCuesEnabled: Boolean = true,
    val themeCarAvatarEnabled: Boolean = true,
    val themeVoicePromptsEnabled: Boolean = true
) {
    val builtInThemes: List<CockpitThemeSpec>
        get() = CockpitThemeSpec.BUILT_IN_THEMES

    /**
     * Built-in themes available for [driverMode]:
     * - `ENTHUSIAST`: `Default` + `Pit Wall`
     * - `STANDARD`: `Default` only (`Pit Wall` stays strictly Enthusiast-only)
     */
    fun builtInThemesFor(driverMode: DriverMode): List<CockpitThemeSpec> =
        if (driverMode == DriverMode.ENTHUSIAST) {
            builtInThemes
        } else {
            listOf(CockpitThemeSpec.DEFAULT)
        }

    /**
     * Complete selectable catalog: built-in themes first (`Default`, `Pit Wall`),
     * followed by installed custom themes sorted A–Z by display name.
     */
    val catalogThemes: List<CockpitThemeSpec>
        get() = builtInThemes + customThemes

    /**
     * Selectable catalog for [driverMode]: built-in theme(s) for that mode pinned first,
     * followed by installed custom `.zip` themes sorted A–Z by display name.
     */
    fun catalogThemesFor(driverMode: DriverMode): List<CockpitThemeSpec> =
        builtInThemesFor(driverMode) + customThemes

    val activeTheme: CockpitThemeSpec
        get() = catalogThemes.firstOrNull { it.id == activeThemeId } ?: CockpitThemeSpec.DEFAULT

    /**
     * Resolves the effective active theme for [driverMode] without mutating [activeThemeId]:
     * if [activeTheme] is `Pit Wall` while in [DriverMode.STANDARD], falls back cleanly to `Default`
     * so switching back to [DriverMode.ENTHUSIAST] restores `Pit Wall` untouched.
     */
    fun effectiveActiveThemeFor(driverMode: DriverMode): CockpitThemeSpec {
        val stored = activeTheme
        return if (driverMode != DriverMode.ENTHUSIAST && stored.id == CockpitThemeSpec.PIT_WALL_THEME_ID) {
            CockpitThemeSpec.DEFAULT
        } else {
            stored
        }
    }

    val activeSwatchIndex: Int
        get() = selectedSwatchIndexFor(activeTheme.id)

    val activeSwatch: ThemeColorSwatch?
        get() = activeTheme.vehicle.colorSwatches.getOrNull(activeSwatchIndex)

    val customSlotCount: Int
        get() = customThemes.size

    val customSlotLimit: Int
        get() = CockpitThemeSpec.MAX_CUSTOM_THEMES

    fun themeById(themeId: String): CockpitThemeSpec? =
        catalogThemes.firstOrNull { it.id == themeId }

    fun selectedSwatchIndexFor(themeId: String): Int {
        val theme = themeById(themeId) ?: return 0
        val swatches = theme.vehicle.colorSwatches
        if (swatches.isEmpty()) return 0
        return (selectedSwatchIndices[themeId] ?: 0).coerceIn(0, swatches.lastIndex)
    }

    /**
     * Deduplicates and sorts custom themes A–Z by display name (case-insensitive), enforces the
     * 10-slot cap, clamps per-theme swatch indices, and guarantees [activeThemeId] resolves cleanly.
     */
    fun normalized(): CockpitThemeState {
        val dedupedCustom = LinkedHashMap<String, CockpitThemeSpec>()
        for (raw in customThemes) {
            val clean = raw.copy(isBuiltIn = false).sanitized()
            if (CockpitThemeSpec.isValidCustomThemeId(clean.id)) {
                dedupedCustom[clean.id] = clean
            }
        }
        val sortedCustom = dedupedCustom.values
            .sortedWith(
                compareBy<CockpitThemeSpec>(
                    { it.name.lowercase(Locale.US) },
                    { it.id.lowercase(Locale.US) }
                )
            )
            .take(CockpitThemeSpec.MAX_CUSTOM_THEMES)

        val validThemesById = (builtInThemes + sortedCustom).associateBy { it.id }
        val resolvedActiveId = if (validThemesById.containsKey(activeThemeId)) {
            activeThemeId
        } else {
            CockpitThemeSpec.DEFAULT_THEME_ID
        }

        val cleanedSwatches = LinkedHashMap<String, Int>()
        for ((themeId, index) in selectedSwatchIndices) {
            val theme = validThemesById[themeId] ?: continue
            val swatches = theme.vehicle.colorSwatches
            if (swatches.isNotEmpty()) {
                cleanedSwatches[themeId] = index.coerceIn(0, swatches.lastIndex)
            }
        }

        return CockpitThemeState(
            activeThemeId = resolvedActiveId,
            customThemes = sortedCustom,
            selectedSwatchIndices = cleanedSwatches,
            themeAudioCuesEnabled = themeAudioCuesEnabled,
            themeCarAvatarEnabled = themeCarAvatarEnabled,
            themeVoicePromptsEnabled = themeVoicePromptsEnabled
        )
    }
}

/**
 * JSON persistence codec used by [SettingsStore] for installed custom themes and per-theme swatch selections.
 */
object CockpitThemePersistenceCodec {

    fun encodeCustomThemes(themes: List<CockpitThemeSpec>): String {
        val arr = JSONArray()
        themes.forEach { theme ->
            arr.put(theme.copy(isBuiltIn = false).sanitized().toJson())
        }
        return arr.toString()
    }

    fun decodeCustomThemes(raw: String?): List<CockpitThemeSpec> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val spec = CockpitThemeSpec.fromJson(obj, isBuiltIn = false)
                    if (spec.schemaVersion == CockpitThemeSpec.CURRENT_SCHEMA_VERSION &&
                        CockpitThemeSpec.isValidCustomThemeId(spec.id)
                    ) {
                        add(spec.sanitized())
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun encodeSelectedSwatches(swatches: Map<String, Int>): String {
        val obj = JSONObject()
        swatches.forEach { (themeId, index) ->
            if (themeId.isNotBlank() && index >= 0) {
                obj.put(themeId, index)
            }
        }
        return obj.toString()
    }

    fun decodeSelectedSwatches(raw: String?): Map<String, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, Int>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val idx = obj.optInt(key, -1)
                if (key.isNotBlank() && idx >= 0) {
                    map[key] = idx
                }
            }
            map
        }.getOrDefault(emptyMap())
    }
}

/**
 * Repository coordinating `.zip` theme pack installation, A–Z sorted catalog lookup,
 * active theme selection, per-theme swatch persistence, and clean custom theme deletion.
 *
 * Themes are strictly ephemeral: none of these operations mutate saved Garage
 * [com.example.state.VehicleProfile] records or Performance tab avatars.
 */
class CockpitThemeRepository(
    context: Context,
    private val settingsStore: SettingsStore = SettingsStore(context.applicationContext)
) {
    private val appContext: Context = context.applicationContext

    val themeState: StateFlow<CockpitThemeState> = RadarAppState.cockpitThemeState
    val activeTheme: StateFlow<CockpitThemeSpec> = RadarAppState.activeCockpitTheme
    val activeThemeId: StateFlow<String> = RadarAppState.activeCockpitThemeId
    val installedCustomThemes: StateFlow<List<CockpitThemeSpec>> = RadarAppState.installedCustomThemes

    val catalogThemes: List<CockpitThemeSpec>
        get() = RadarAppState.cockpitThemeState.value.catalogThemes

    /**
     * Loads persisted theme state from [SettingsStore], reconciles on-disk custom theme folders
     * under `filesDir/themes/<id>/`, and hydrates [RadarAppState] without overwriting newer
     * in-memory user selections.
     */
    suspend fun hydrate(expectedMutationVersion: Long? = null): CockpitThemeState = withContext(Dispatchers.IO) {
        val versionBeforeHydrate = expectedMutationVersion ?: RadarAppState.currentCockpitThemeMutationVersion()
        persistenceMutex.withLock {
            val stored = settingsStore.cockpitThemeStateFlow.first()
            val reconciledCustom = stored.customThemes.filter { theme ->
                val manifest = File(ThemePackImporter.themeDirectory(appContext, theme.id), ThemePackImporter.THEME_MANIFEST_FILE)
                manifest.isFile
            }
            val reconciled = stored.copy(customThemes = reconciledCustom).normalized()
            if (reconciled != stored) {
                settingsStore.reconcileInstalledCustomThemes(
                    validCustomThemeIds = reconciledCustom.map { it.id }.toSet(),
                    expectedMutationVersion = versionBeforeHydrate
                )
            } else {
                RadarAppState.hydrateCockpitThemeStateIfUnchanged(versionBeforeHydrate, reconciled)
                reconciled
            }
        }
    }

    /**
     * Imports a `.zip` theme pack from [uri] into `filesDir/themes/<id>/` and persists its metadata.
     * Installs into the catalog without auto-activating so the Settings UI controls activation.
     */
    suspend fun importThemeZip(uri: Uri): ThemeImportResult = withContext(Dispatchers.IO) {
        persistenceMutex.withLock {
            val currentState = settingsStore.cockpitThemeStateFlow.first()
            val existingIds = currentState.customThemes.map { it.id }.toSet()
            val result = ThemePackImporter.importFromUri(
                context = appContext,
                uri = uri,
                existingCustomThemeIds = existingIds
            )
            if (result is ThemeImportResult.Success) {
                ThemeVehicleOverlayCompositor.evictTheme(result.theme.id)
                settingsStore.upsertCustomThemeMetadata(result.theme)
            }
            result
        }
    }

    /**
     * Imports a `.zip` theme pack from raw archive bytes into `filesDir/themes/<id>/`.
     * Installs into the catalog without auto-activating.
     */
    suspend fun importThemeZipBytes(
        archiveBytes: ByteArray,
        displayName: String? = null
    ): ThemeImportResult = withContext(Dispatchers.IO) {
        persistenceMutex.withLock {
            val currentState = settingsStore.cockpitThemeStateFlow.first()
            val existingIds = currentState.customThemes.map { it.id }.toSet()
            val result = ThemePackImporter.importFromBytes(
                context = appContext,
                archiveBytes = archiveBytes,
                displayName = displayName,
                existingCustomThemeIds = existingIds
            )
            if (result is ThemeImportResult.Success) {
                ThemeVehicleOverlayCompositor.evictTheme(result.theme.id)
                settingsStore.upsertCustomThemeMetadata(result.theme)
            }
            result
        }
    }

    /**
     * Selects [themeId] as the active ephemeral cockpit theme (falling back to Default if unavailable).
     */
    suspend fun selectTheme(
        themeId: String,
        expectedMutationVersion: Long? = null
    ): CockpitThemeState = persistenceMutex.withLock {
        settingsStore.saveActiveCockpitThemeId(themeId, expectedMutationVersion = expectedMutationVersion)
    }

    /**
     * Persists the selected color swatch index for [themeId].
     * No-op for locked-artwork themes whose `colorSwatches` list is empty.
     */
    suspend fun selectThemeSwatch(
        themeId: String,
        swatchIndex: Int,
        expectedMutationVersion: Long? = null
    ): CockpitThemeState = persistenceMutex.withLock {
        settingsStore.saveThemeSelectedSwatchIndex(
            themeId = themeId,
            swatchIndex = swatchIndex,
            expectedMutationVersion = expectedMutationVersion
        )
    }

    /**
     * Toggles global Theme Audio Cues (preCue/postCue presets and custom `.wav`/`.ogg` clips) On/Off.
     */
    suspend fun setThemeAudioCuesEnabled(
        enabled: Boolean,
        expectedMutationVersion: Long? = null
    ): CockpitThemeState = persistenceMutex.withLock {
        settingsStore.saveThemeAudioCuesEnabled(enabled, expectedMutationVersion = expectedMutationVersion)
    }

    /**
     * Toggles global Theme Car Avatar On/Off (when Off, keeps the theme's HUD colors/audio while
     * rendering the user's own Garage car on the map).
     */
    suspend fun setThemeCarAvatarEnabled(
        enabled: Boolean,
        expectedMutationVersion: Long? = null
    ): CockpitThemeState = persistenceMutex.withLock {
        settingsStore.saveThemeCarAvatarEnabled(enabled, expectedMutationVersion = expectedMutationVersion)
    }

    /**
     * Toggles global Theme Voice Prompts On/Off (when Off, falls back to standard RadarHUD TTS
     * phrasing while still playing theme preCue/postCue sounds if Theme Audio Cues is On).
     */
    suspend fun setThemeVoicePromptsEnabled(
        enabled: Boolean,
        expectedMutationVersion: Long? = null
    ): CockpitThemeState = persistenceMutex.withLock {
        settingsStore.saveThemeVoicePromptsEnabled(enabled, expectedMutationVersion = expectedMutationVersion)
    }

    /**
     * Deletes a custom installed theme from `filesDir/themes/<themeId>/` and DataStore.
     * Built-in themes (`default`, `pit_wall`) cannot be deleted. If the deleted custom theme
     * was active, safely falls back to [CockpitThemeSpec.DEFAULT_THEME_ID].
     */
    suspend fun deleteCustomTheme(themeId: String): CockpitThemeState = withContext(Dispatchers.IO) {
        persistenceMutex.withLock {
            if (CockpitThemeSpec.builtInById(themeId) != null ||
                !CockpitThemeSpec.isValidCustomThemeId(themeId)
            ) {
                return@withLock settingsStore.cockpitThemeStateFlow.first()
            }

            val themeDir = ThemePackImporter.themeDirectory(appContext, themeId)
            val themesRoot = ThemePackImporter.themesRootDir(appContext)
            val rootCanonical = runCatching { themesRoot.canonicalPath + File.separator }.getOrNull()
            val targetCanonical = runCatching { themeDir.canonicalPath }.getOrNull()
            if (rootCanonical != null && targetCanonical != null && targetCanonical.startsWith(rootCanonical)) {
                themeDir.deleteRecursively()
            }

            ThemeVehicleOverlayCompositor.evictTheme(themeId)
            settingsStore.removeCustomThemeMetadata(themeId)
        }
    }

    /**
     * Resolves an installed custom theme's relative asset path (`assets/...`) to an on-disk [File]
     * with strict canonical containment verification, or returns `null` if missing or unsafe.
     */
    fun resolveThemeAssetFile(themeId: String, relativeAssetPath: String?): File? {
        if (relativeAssetPath.isNullOrBlank()) return null
        if (!CockpitThemeSpec.isValidCustomThemeId(themeId)) return null
        if (!relativeAssetPath.startsWith("assets/") || relativeAssetPath.contains("..")) return null
        val themeDir = ThemePackImporter.themeDirectory(appContext, themeId)
        if (!themeDir.isDirectory) return null
        val candidate = File(themeDir, relativeAssetPath)
        val rootCanonical = runCatching { themeDir.canonicalPath + File.separator }.getOrNull() ?: return null
        val fileCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        if (!fileCanonical.startsWith(rootCanonical)) return null
        return candidate.takeIf { it.isFile }
    }

    private companion object {
        val persistenceMutex = Mutex()
    }
}

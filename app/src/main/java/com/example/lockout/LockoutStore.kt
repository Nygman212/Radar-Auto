package com.example.lockout

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.state.GeoLockoutRule
import com.example.state.RadarBand
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

internal val Context.lockoutDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "radar_geo_lockouts"
)

class LockoutStore(private val context: Context) {

    private object Keys {
        val LOCKOUTS_JSON = stringPreferencesKey("geo_lockouts_json")
    }

    companion object {
        private const val MAX_RULES = 200

        internal fun serializeRules(rules: List<GeoLockoutRule>): String {
            val arr = JSONArray()
            rules.take(MAX_RULES).forEach { r ->
                val obj = JSONObject().apply {
                    put("id", r.id)
                    put("lat", r.lat)
                    put("lng", r.lng)
                    put("radiusMeters", r.radiusMeters)
                    put("band", r.band.name)
                    r.frequencyGhz?.let { put("frequencyGhz", it) }
                    put("frequencyToleranceGhz", r.frequencyToleranceGhz)
                    r.bearingDeg?.let { put("bearingDeg", it) }
                    put("matchHeading", r.matchHeading)
                    put("roadName", r.roadName)
                    put("isAutoLearned", r.isAutoLearned)
                    put("passCount", r.passCount)
                    put("enabled", r.enabled)
                    put("createdAtMs", r.createdAtMs)
                    put("suppressCameraCallout", r.suppressCameraCallout)
                    r.linkedCameraId?.let { put("linkedCameraId", it) }
                    put("mrcdConfirmed", r.mrcdConfirmed)
                }
                arr.put(obj)
            }
            return arr.toString()
        }

        internal fun deserializeRules(rawJson: String?): List<GeoLockoutRule> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(rawJson)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("id", "").ifBlank { continue }
                        val band = RadarBand.entries.firstOrNull {
                            it.name == obj.optString("band", "")
                        } ?: RadarBand.K
                        add(
                            GeoLockoutRule(
                                id = id,
                                lat = obj.optDouble("lat", 0.0),
                                lng = obj.optDouble("lng", 0.0),
                                radiusMeters = obj.optDouble("radiusMeters", 120.0),
                                band = band,
                                frequencyGhz = obj.optDouble("frequencyGhz", Double.NaN).takeIf { !it.isNaN() },
                                frequencyToleranceGhz = obj.optDouble("frequencyToleranceGhz", 0.008),
                                bearingDeg = obj.optDouble("bearingDeg", Double.NaN).takeIf { !it.isNaN() },
                                matchHeading = obj.optBoolean("matchHeading", !obj.isNull("bearingDeg")),
                                roadName = obj.optString("roadName", ""),
                                isAutoLearned = obj.optBoolean("isAutoLearned", false),
                                passCount = obj.optInt("passCount", 1),
                                enabled = obj.optBoolean("enabled", true),
                                createdAtMs = obj.optLong("createdAtMs", 0L),
                                suppressCameraCallout = obj.optBoolean("suppressCameraCallout", true),
                                linkedCameraId = obj.optString("linkedCameraId", "").takeIf { it.isNotBlank() },
                                mrcdConfirmed = obj.optBoolean("mrcdConfirmed", false)
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }

    /**
     * Lightweight read-only stream retained solely for one-time migration from legacy DataStore
     * lockouts into the permanent Room `auto_mute_zones` table.
     */
    val lockoutsFlow: Flow<List<GeoLockoutRule>> = context.lockoutDataStore.data.map { prefs ->
        deserializeRules(prefs[Keys.LOCKOUTS_JSON])
    }
}

package com.example.lockout

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.state.GeoLockoutRule
import com.example.state.RadarBand
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.lockoutDataStore: DataStore<Preferences> by preferencesDataStore(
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
                    put("roadName", r.roadName)
                    put("isAutoLearned", r.isAutoLearned)
                    put("passCount", r.passCount)
                    put("enabled", r.enabled)
                    put("createdAtMs", r.createdAtMs)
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
                                roadName = obj.optString("roadName", ""),
                                isAutoLearned = obj.optBoolean("isAutoLearned", false),
                                passCount = obj.optInt("passCount", 1),
                                enabled = obj.optBoolean("enabled", true),
                                createdAtMs = obj.optLong("createdAtMs", 0L)
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }

    val lockoutsFlow: Flow<List<GeoLockoutRule>> = context.lockoutDataStore.data.map { prefs ->
        deserializeRules(prefs[Keys.LOCKOUTS_JSON])
    }

    suspend fun saveRule(rule: GeoLockoutRule) {
        context.lockoutDataStore.edit { prefs ->
            val current = deserializeRules(prefs[Keys.LOCKOUTS_JSON])
            val updated = (listOf(rule) + current.filterNot { it.id == rule.id }).take(MAX_RULES)
            prefs[Keys.LOCKOUTS_JSON] = serializeRules(updated)
        }
    }

    suspend fun toggleRuleEnabled(ruleId: String) {
        context.lockoutDataStore.edit { prefs ->
            val current = deserializeRules(prefs[Keys.LOCKOUTS_JSON])
            val updated = current.map { if (it.id == ruleId) it.copy(enabled = !it.enabled) else it }
            prefs[Keys.LOCKOUTS_JSON] = serializeRules(updated)
        }
    }

    suspend fun deleteRule(ruleId: String) {
        context.lockoutDataStore.edit { prefs ->
            val current = deserializeRules(prefs[Keys.LOCKOUTS_JSON])
            prefs[Keys.LOCKOUTS_JSON] = serializeRules(current.filterNot { it.id == ruleId })
        }
    }

    suspend fun clearAll() {
        context.lockoutDataStore.edit { prefs ->
            prefs.remove(Keys.LOCKOUTS_JSON)
        }
    }
}

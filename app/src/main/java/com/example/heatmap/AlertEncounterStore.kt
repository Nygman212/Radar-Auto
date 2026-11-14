package com.example.heatmap

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.RadarBand
import com.example.state.RadarDirection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.encounterDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "radar_alert_encounters"
)

/**
 * Persists geo-stamped AlertEncounters and their AI-assigned class tags in Jetpack DataStore.
 *
 * Optimizations:
 * - Precomputed enum lookup maps (`BAND_BY_NAME`, `DIR_BY_NAME`, `TAG_BY_NAME`) replace repeated
 *   linear scans across hundreds of stored encounters.
 * - Coordinate validation discards NaN/Infinite/out-of-bounds entries before serialization or
 *   tile rendering.
 */
class AlertEncounterStore(private val context: Context) {

    private object Keys {
        val ENCOUNTERS_JSON = stringPreferencesKey("alert_encounters_json")
    }

    companion object {
        private const val MAX_ENCOUNTERS = 400

        private val BAND_BY_NAME = RadarBand.entries.associateBy { it.name }
        private val DIR_BY_NAME = RadarDirection.entries.associateBy { it.name }
        private val TAG_BY_NAME = AlertClassTag.entries.associateBy { it.name }

        internal fun isValidCoordinate(lat: Double, lng: Double): Boolean {
            return lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0
        }

        internal fun serializeEncounters(list: List<AlertEncounter>): String {
            val arr = JSONArray()
            var count = 0
            for (i in list.indices) {
                if (count >= MAX_ENCOUNTERS) break
                val e = list[i]
                if (!isValidCoordinate(e.lat, e.lng)) continue
                count++
                val obj = JSONObject().apply {
                    put("id", e.id)
                    put("lat", e.lat)
                    put("lng", e.lng)
                    e.endLat?.takeIf { it.isFinite() && it in -90.0..90.0 }?.let { put("endLat", it) }
                    e.endLng?.takeIf { it.isFinite() && it in -180.0..180.0 }?.let { put("endLng", it) }
                    e.bearingDeg?.takeIf { it.isFinite() }?.let { put("bearingDeg", it) }
                    put("roadName", e.roadName)
                    put("band", e.band.name)
                    e.frequencyGhz?.takeIf { it.isFinite() }?.let { put("frequencyGhz", it) }
                    put("initialBars", e.initialBars)
                    put("peakBars", e.peakBars)
                    put("isInstantOn", e.isInstantOn)
                    put("direction", e.direction.name)
                    put("endDirection", e.endDirection.name)
                    put("durationMs", e.durationMs)
                    put("speedMph", if (e.speedMph.isFinite()) e.speedMph else 0.0)
                    e.speedLimitMph?.let { put("speedLimitMph", it) }
                    put("sabreCorroborated", e.sabreCorroborated)
                    put("startedAtMs", e.startedAtMs)
                    put("endedAtMs", e.endedAtMs)
                    val tagsArr = JSONArray()
                    for (tIdx in e.tags.indices) {
                        tagsArr.put(e.tags[tIdx].name)
                    }
                    put("tags", tagsArr)
                    e.aiConfidence?.takeIf { it.isFinite() }?.let { put("aiConfidence", it) }
                    e.aiExplanation?.let { put("aiExplanation", it) }
                    put("aiTagged", e.aiTagged)
                }
                arr.put(obj)
            }
            return arr.toString()
        }

        internal fun deserializeEncounters(rawJson: String?): List<AlertEncounter> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(rawJson)
                val out = ArrayList<AlertEncounter>(arr.length().coerceAtMost(MAX_ENCOUNTERS))
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").ifBlank { continue }
                    val lat = obj.optDouble("lat", Double.NaN)
                    val lng = obj.optDouble("lng", Double.NaN)
                    if (!isValidCoordinate(lat, lng)) continue

                    val band = BAND_BY_NAME[obj.optString("band", "")] ?: RadarBand.UNKNOWN
                    val dir = DIR_BY_NAME[obj.optString("direction", "")] ?: RadarDirection.UNKNOWN
                    val endDir = DIR_BY_NAME[obj.optString("endDirection", "")] ?: dir

                    val tagsArr = obj.optJSONArray("tags")
                    val tags = if (tagsArr == null || tagsArr.length() == 0) {
                        emptyList()
                    } else {
                        ArrayList<AlertClassTag>(tagsArr.length()).apply {
                            for (j in 0 until tagsArr.length()) {
                                TAG_BY_NAME[tagsArr.optString(j, "")]?.let { add(it) }
                            }
                        }
                    }

                    out.add(
                        AlertEncounter(
                            id = id,
                            lat = lat,
                            lng = lng,
                            endLat = obj.optDouble("endLat", Double.NaN).takeIf { it.isFinite() && it in -90.0..90.0 },
                            endLng = obj.optDouble("endLng", Double.NaN).takeIf { it.isFinite() && it in -180.0..180.0 },
                            bearingDeg = obj.optDouble("bearingDeg", Double.NaN).takeIf { it.isFinite() },
                            roadName = obj.optString("roadName", ""),
                            band = band,
                            frequencyGhz = obj.optDouble("frequencyGhz", Double.NaN).takeIf { it.isFinite() },
                            initialBars = obj.optInt("initialBars", 1),
                            peakBars = obj.optInt("peakBars", 1),
                            isInstantOn = obj.optBoolean("isInstantOn", false),
                            direction = dir,
                            endDirection = endDir,
                            durationMs = obj.optLong("durationMs", 0L),
                            speedMph = obj.optDouble("speedMph", 0.0).takeIf { it.isFinite() } ?: 0.0,
                            speedLimitMph = if (obj.has("speedLimitMph")) obj.optInt("speedLimitMph") else null,
                            sabreCorroborated = obj.optBoolean("sabreCorroborated", false),
                            startedAtMs = obj.optLong("startedAtMs", 0L),
                            endedAtMs = obj.optLong("endedAtMs", 0L),
                            tags = tags,
                            aiConfidence = obj.optDouble("aiConfidence", Double.NaN).takeIf { it.isFinite() },
                            aiExplanation = obj.optString("aiExplanation", "").takeIf { it.isNotBlank() },
                            aiTagged = obj.optBoolean("aiTagged", false)
                        )
                    )
                }
                out
            }.getOrDefault(emptyList())
        }
    }

    val encountersFlow: Flow<List<AlertEncounter>> = context.encounterDataStore.data
        .map { prefs -> prefs[Keys.ENCOUNTERS_JSON] }
        .distinctUntilChanged()
        .map { raw -> deserializeEncounters(raw) }

    suspend fun saveEncounter(encounter: AlertEncounter) {
        if (!isValidCoordinate(encounter.lat, encounter.lng)) return
        context.encounterDataStore.edit { prefs ->
            val current = deserializeEncounters(prefs[Keys.ENCOUNTERS_JSON])
            val updated = (listOf(encounter) + current.filterNot { it.id == encounter.id })
                .take(MAX_ENCOUNTERS)
            prefs[Keys.ENCOUNTERS_JSON] = serializeEncounters(updated)
        }
    }

    suspend fun updateEncounters(updatedItems: List<AlertEncounter>) {
        if (updatedItems.isEmpty()) return
        val map = updatedItems.associateBy { it.id }
        context.encounterDataStore.edit { prefs ->
            val current = deserializeEncounters(prefs[Keys.ENCOUNTERS_JSON])
            val merged = current.map { map[it.id] ?: it }
            prefs[Keys.ENCOUNTERS_JSON] = serializeEncounters(merged)
        }
    }

    suspend fun clearAll() {
        context.encounterDataStore.edit { prefs ->
            prefs.remove(Keys.ENCOUNTERS_JSON)
        }
    }
}

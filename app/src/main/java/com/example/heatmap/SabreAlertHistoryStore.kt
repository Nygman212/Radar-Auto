package com.example.heatmap

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.sabre.AheadFilter
import com.example.state.LatLngPoint
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreHistoricalAlert
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal val Context.sabreHistoryDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "sabre_alert_history"
)

/**
 * Persists geo-stamped historical SABRE alert spots (Police, Speed Traps, Traffic Cameras,
 * Crashes & Road Hazards) in Jetpack DataStore for plotting high-threat zones on the
 * osmdroid heatmap overlay.
 *
 * Uses spatial-temporal deduplication (100 m / 20 min window) so repeated 20-second polling
 * of the same active alert refreshes timestamps without inflating historical hit counts,
 * while repeat enforcement sightings on separate trips amplify zone intensity.
 */
class SabreAlertHistoryStore(private val context: Context) {

    private object Keys {
        val HISTORY_JSON = stringPreferencesKey("sabre_history_json")
    }

    companion object {
        private const val MAX_HISTORY = 500
        private const val DEDUP_RADIUS_METERS = 100.0
        private const val REPEAT_TRIP_COOLDOWN_MS = 20 * 60_000L

        private val TYPE_BY_NAME = SabreAlertType.entries.associateBy { it.name }

        internal fun isValidCoordinate(lat: Double, lng: Double): Boolean {
            return lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0
        }

        internal fun mergeIncomingAlerts(
            existing: List<SabreHistoricalAlert>,
            incoming: List<RoadAlert>,
            nowMs: Long = System.currentTimeMillis()
        ): Pair<List<SabreHistoricalAlert>, Boolean> {
            val (merged, changedRows) = mergeIncomingAlertsDelta(existing, incoming, nowMs)
            return merged to changedRows.isNotEmpty()
        }

        /**
         * Merges incoming SABRE alerts with existing history using a fast bounding-box pre-check
         * and returns both the full merged list and the minimal delta of inserted/updated rows
         * so Room SQLite only upserts modified records.
         */
        internal fun mergeIncomingAlertsDelta(
            existing: List<SabreHistoricalAlert>,
            incoming: List<RoadAlert>,
            nowMs: Long = System.currentTimeMillis()
        ): Pair<List<SabreHistoricalAlert>, List<SabreHistoricalAlert>> {
            if (incoming.isEmpty()) return existing to emptyList()
            val working = existing.toMutableList()
            val changedById = LinkedHashMap<String, SabreHistoricalAlert>()

            for (alert in incoming) {
                if (!isValidCoordinate(alert.lat, alert.lng)) continue
                var alertPt: LatLngPoint? = null
                val alertTsMs = if (alert.timestampSec > 0L) alert.timestampSec * 1_000L else nowMs
                val observedAtMs = maxOf(nowMs, alertTsMs)

                var matchedIdx = -1
                for (i in working.indices) {
                    val prev = working[i]
                    if (prev.type != alert.type) continue
                    if (!AutoMuteIntelligenceEngine.isWithinBoundingBox(
                            alert.lat,
                            alert.lng,
                            prev.lat,
                            prev.lng,
                            DEDUP_RADIUS_METERS
                        )
                    ) {
                        continue
                    }
                    val pt = alertPt ?: LatLngPoint(alert.lat, alert.lng).also { alertPt = it }
                    val dist = AheadFilter.haversineMeters(LatLngPoint(prev.lat, prev.lng), pt)
                    if (dist <= DEDUP_RADIUS_METERS) {
                        matchedIdx = i
                        break
                    }
                }

                if (matchedIdx >= 0) {
                    val prev = working[matchedIdx]
                    val isNewSighting = (observedAtMs - prev.lastSeenMs) >= REPEAT_TRIP_COOLDOWN_MS
                    val nextHits = if (isNewSighting) (prev.hitCount + 1) else prev.hitCount
                    val nextThumbs = maxOf(prev.totalConfidenceThumbs, alert.confidenceThumbs)
                    val blendedLat = if (isNewSighting) (prev.lat * 0.75 + alert.lat * 0.25) else prev.lat
                    val blendedLng = if (isNewSighting) (prev.lng * 0.75 + alert.lng * 0.25) else prev.lng
                    val nextRoad = prev.roadName.ifBlank { alert.roadName }
                    val nextDesc = prev.description.ifBlank { alert.description }

                    val updated = prev.copy(
                        lat = blendedLat,
                        lng = blendedLng,
                        roadName = nextRoad,
                        description = nextDesc,
                        hitCount = nextHits,
                        totalConfidenceThumbs = nextThumbs,
                        lastSeenMs = maxOf(prev.lastSeenMs, observedAtMs)
                    )
                    if (updated != prev) {
                        working[matchedIdx] = updated
                        changedById[updated.id] = updated
                    }
                } else {
                    val entryId = alert.id.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
                    val created = SabreHistoricalAlert(
                        id = "sh_$entryId",
                        lat = alert.lat,
                        lng = alert.lng,
                        type = alert.type,
                        roadName = alert.roadName,
                        description = alert.description,
                        hitCount = 1,
                        totalConfidenceThumbs = alert.confidenceThumbs.coerceAtLeast(1),
                        firstSeenMs = observedAtMs,
                        lastSeenMs = observedAtMs
                    )
                    working.add(0, created)
                    changedById[created.id] = created
                }
            }

            if (changedById.isEmpty()) return existing to emptyList()
            val trimmed = working
                .sortedWith(
                    compareByDescending<SabreHistoricalAlert> { it.lastSeenMs }
                        .thenByDescending { it.hitCount }
                )
                .take(MAX_HISTORY)
            return trimmed to changedById.values.toList()
        }

        internal fun serializeHistory(list: List<SabreHistoricalAlert>): String {
            val arr = JSONArray()
            var count = 0
            for (i in list.indices) {
                if (count >= MAX_HISTORY) break
                val h = list[i]
                if (!isValidCoordinate(h.lat, h.lng)) continue
                count++
                arr.put(
                    JSONObject().apply {
                        put("id", h.id)
                        put("lat", h.lat)
                        put("lng", h.lng)
                        put("type", h.type.name)
                        put("roadName", h.roadName)
                        put("description", h.description)
                        put("hitCount", h.hitCount)
                        put("totalConfidenceThumbs", h.totalConfidenceThumbs)
                        put("firstSeenMs", h.firstSeenMs)
                        put("lastSeenMs", h.lastSeenMs)
                    }
                )
            }
            return arr.toString()
        }

        internal fun deserializeHistory(rawJson: String?): List<SabreHistoricalAlert> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(rawJson)
                val out = ArrayList<SabreHistoricalAlert>(arr.length().coerceAtMost(MAX_HISTORY))
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").ifBlank { continue }
                    val lat = obj.optDouble("lat", Double.NaN)
                    val lng = obj.optDouble("lng", Double.NaN)
                    if (!isValidCoordinate(lat, lng)) continue
                    val type = TYPE_BY_NAME[obj.optString("type", "")] ?: SabreAlertType.OTHER
                    out.add(
                        SabreHistoricalAlert(
                            id = id,
                            lat = lat,
                            lng = lng,
                            type = type,
                            roadName = obj.optString("roadName", ""),
                            description = obj.optString("description", ""),
                            hitCount = obj.optInt("hitCount", 1).coerceAtLeast(1),
                            totalConfidenceThumbs = obj.optInt("totalConfidenceThumbs", 1).coerceAtLeast(1),
                            firstSeenMs = obj.optLong("firstSeenMs", 0L),
                            lastSeenMs = obj.optLong("lastSeenMs", 0L)
                        )
                    )
                }
                out
            }.getOrDefault(emptyList())
        }
    }

    val historyFlow: Flow<List<SabreHistoricalAlert>> = context.sabreHistoryDataStore.data
        .map { prefs -> prefs[Keys.HISTORY_JSON] }
        .distinctUntilChanged()
        .map { raw -> deserializeHistory(raw) }

    suspend fun recordAlerts(alerts: List<RoadAlert>, nowMs: Long = System.currentTimeMillis()): Boolean {
        val valid = alerts.filter { isValidCoordinate(it.lat, it.lng) }
        if (valid.isEmpty()) return false
        var updatedAny = false
        context.sabreHistoryDataStore.edit { prefs ->
            val current = deserializeHistory(prefs[Keys.HISTORY_JSON])
            val (merged, changed) = mergeIncomingAlerts(current, valid, nowMs)
            if (changed) {
                prefs[Keys.HISTORY_JSON] = serializeHistory(merged)
                updatedAny = true
            }
        }
        return updatedAny
    }

    internal suspend fun clearAll() {
        context.sabreHistoryDataStore.edit { prefs ->
            prefs.remove(Keys.HISTORY_JSON)
        }
    }
}

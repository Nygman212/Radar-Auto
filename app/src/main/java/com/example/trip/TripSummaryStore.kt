package com.example.trip

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.state.RadarBand
import com.example.state.TripSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.tripHistoryDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "radar_trip_history"
)

/**
 * Persists completed TripSummary sessions locally in Jetpack DataStore for post-drive review.
 */
class TripSummaryStore(private val context: Context) {

    private object Keys {
        val TRIP_HISTORY_JSON = stringPreferencesKey("trip_history_json")
    }

    companion object {
        private const val MAX_STORED_TRIPS = 25

        internal fun serializeTrips(trips: List<TripSummary>): String {
            val array = JSONArray()
            trips.take(MAX_STORED_TRIPS).forEach { trip ->
                val obj = JSONObject().apply {
                    put("id", trip.id)
                    put("startedAtMs", trip.startedAtMs)
                    put("endedAtMs", trip.endedAtMs)
                    put("distanceMiles", trip.distanceMiles)
                    put("averageSpeedMph", trip.averageSpeedMph)
                    put("maxSpeedMph", trip.maxSpeedMph)
                    put("radarAlertsCount", trip.radarAlertsCount)
                    put("hazardAlertsCount", trip.hazardAlertsCount)
                    put("speedTrapsCount", trip.speedTrapsCount)
                    if (!trip.destinationName.isNullOrBlank()) {
                        put("destinationName", trip.destinationName)
                    }
                    if (!trip.vehicleId.isNullOrBlank()) {
                        put("vehicleId", trip.vehicleId)
                    }
                    if (!trip.vehicleName.isNullOrBlank()) {
                        put("vehicleName", trip.vehicleName)
                    }
                    if (trip.radarBandCounts.isNotEmpty()) {
                        val bandsObj = JSONObject()
                        trip.radarBandCounts.forEach { (band, count) ->
                            if (count > 0) {
                                bandsObj.put(band.name, count)
                            }
                        }
                        if (bandsObj.length() > 0) {
                            put("radarBandCounts", bandsObj)
                        }
                    }
                    trip.peakCombinedG?.takeIf { it.isFinite() }?.let { put("peakCombinedG", it) }
                    trip.peakLateralG?.takeIf { it.isFinite() }?.let { put("peakLateralG", it) }
                    trip.peakAccelG?.takeIf { it.isFinite() }?.let { put("peakAccelG", it) }
                    trip.peakBrakeG?.takeIf { it.isFinite() }?.let { put("peakBrakeG", it) }
                    trip.elevationGainMeters?.takeIf { it.isFinite() }?.let { put("elevationGainMeters", it) }
                    trip.elevationLossMeters?.takeIf { it.isFinite() }?.let { put("elevationLossMeters", it) }
                }
                array.put(obj)
            }
            return array.toString()
        }

        internal fun deserializeTrips(rawJson: String?): List<TripSummary> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(rawJson)
                buildList {
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        val id = obj.optString("id", "").ifBlank { continue }
                        val bandCounts = buildMap<RadarBand, Int> {
                            val bandsObj = obj.optJSONObject("radarBandCounts")
                            if (bandsObj != null) {
                                val keys = bandsObj.keys()
                                while (keys.hasNext()) {
                                    val key = keys.next()
                                    val band = RadarBand.entries.firstOrNull { it.name == key } ?: continue
                                    val count = bandsObj.optInt(key, 0)
                                    if (count > 0) put(band, count)
                                }
                            }
                        }
                        add(
                            TripSummary(
                                id = id,
                                startedAtMs = obj.optLong("startedAtMs", 0L),
                                endedAtMs = obj.optLong("endedAtMs", 0L),
                                distanceMiles = obj.optDouble("distanceMiles", 0.0),
                                averageSpeedMph = obj.optDouble("averageSpeedMph", 0.0),
                                maxSpeedMph = obj.optDouble("maxSpeedMph", 0.0),
                                radarAlertsCount = obj.optInt("radarAlertsCount", 0),
                                hazardAlertsCount = obj.optInt("hazardAlertsCount", 0),
                                speedTrapsCount = obj.optInt("speedTrapsCount", 0),
                                destinationName = obj.optString("destinationName", "").takeIf { it.isNotBlank() },
                                vehicleId = obj.optString("vehicleId", "").takeIf { it.isNotBlank() },
                                vehicleName = obj.optString("vehicleName", "").takeIf { it.isNotBlank() },
                                radarBandCounts = bandCounts,
                                peakCombinedG = obj.optNullableDouble("peakCombinedG"),
                                peakLateralG = obj.optNullableDouble("peakLateralG"),
                                peakAccelG = obj.optNullableDouble("peakAccelG"),
                                peakBrakeG = obj.optNullableDouble("peakBrakeG"),
                                elevationGainMeters = obj.optNullableDouble("elevationGainMeters"),
                                elevationLossMeters = obj.optNullableDouble("elevationLossMeters")
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

        private fun JSONObject.optNullableDouble(key: String): Double? {
            if (!has(key) || isNull(key)) return null
            val v = optDouble(key, Double.NaN)
            return v.takeIf { it.isFinite() }
        }
    }

    val tripHistoryFlow: Flow<List<TripSummary>> = context.tripHistoryDataStore.data.map { prefs ->
        deserializeTrips(prefs[Keys.TRIP_HISTORY_JSON])
    }

    suspend fun saveTrip(summary: TripSummary) {
        if (com.example.state.RadarAppState.isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        context.tripHistoryDataStore.edit { prefs ->
            val current = deserializeTrips(prefs[Keys.TRIP_HISTORY_JSON])
            val updated = (listOf(summary) + current.filterNot { it.id == summary.id })
                .take(MAX_STORED_TRIPS)
            prefs[Keys.TRIP_HISTORY_JSON] = serializeTrips(updated)
        }
    }

    suspend fun deleteTrip(tripId: String) {
        if (tripId.isBlank()) return
        context.tripHistoryDataStore.edit { prefs ->
            val current = deserializeTrips(prefs[Keys.TRIP_HISTORY_JSON])
            val updated = current.filterNot { it.id == tripId }
            if (updated.isEmpty()) {
                prefs.remove(Keys.TRIP_HISTORY_JSON)
            } else {
                prefs[Keys.TRIP_HISTORY_JSON] = serializeTrips(updated)
            }
        }
    }

    suspend fun clearHistory() {
        context.tripHistoryDataStore.edit { prefs ->
            prefs.remove(Keys.TRIP_HISTORY_JSON)
        }
    }
}

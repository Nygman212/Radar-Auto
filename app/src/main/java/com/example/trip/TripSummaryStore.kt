package com.example.trip

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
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
                                destinationName = obj.optString("destinationName", "").takeIf { it.isNotBlank() }
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }

    val tripHistoryFlow: Flow<List<TripSummary>> = context.tripHistoryDataStore.data.map { prefs ->
        deserializeTrips(prefs[Keys.TRIP_HISTORY_JSON])
    }

    suspend fun saveTrip(summary: TripSummary) {
        context.tripHistoryDataStore.edit { prefs ->
            val current = deserializeTrips(prefs[Keys.TRIP_HISTORY_JSON])
            val updated = (listOf(summary) + current.filterNot { it.id == summary.id })
                .take(MAX_STORED_TRIPS)
            prefs[Keys.TRIP_HISTORY_JSON] = serializeTrips(updated)
        }
    }

    suspend fun clearHistory() {
        context.tripHistoryDataStore.edit { prefs ->
            prefs.remove(Keys.TRIP_HISTORY_JSON)
        }
    }
}

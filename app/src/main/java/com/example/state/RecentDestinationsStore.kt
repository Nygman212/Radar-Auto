package com.example.state

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

internal val Context.recentDestinationsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "radar_hud_recent_destinations"
)

/**
 * Persists recently navigated destinations in DataStore so both the Phone Compose
 * Navigate screen and Android Auto DestinationSearchScreen offer instant 1-tap access.
 */
class RecentDestinationsStore(private val context: Context) {

    private object Keys {
        val RECENTS_JSON = stringPreferencesKey("recent_destinations_json")
    }

    companion object {
        private const val MAX_RECENTS = 8

        fun serialize(list: List<RouteDestination>): String {
            val arr = JSONArray()
            list.take(MAX_RECENTS).forEach { dest ->
                arr.put(
                    JSONObject().apply {
                        put("placeId", dest.placeId)
                        put("name", dest.name)
                        put("address", dest.address)
                        put("lat", dest.lat)
                        put("lng", dest.lng)
                    }
                )
            }
            return arr.toString()
        }

        fun deserialize(raw: String?): List<RouteDestination> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val name = obj.optString("name")
                        if (name.isBlank()) continue
                        add(
                            RouteDestination(
                                placeId = obj.optString("placeId"),
                                name = name,
                                address = obj.optString("address"),
                                lat = obj.optDouble("lat", 0.0),
                                lng = obj.optDouble("lng", 0.0)
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }

    val recentDestinationsFlow: Flow<List<RouteDestination>> =
        context.recentDestinationsDataStore.data.map { prefs ->
            deserialize(prefs[Keys.RECENTS_JSON])
        }

    suspend fun saveDestination(destination: RouteDestination) {
        context.recentDestinationsDataStore.edit { prefs ->
            val current = deserialize(prefs[Keys.RECENTS_JSON])
            val updated = (listOf(destination) + current.filterNot {
                (destination.placeId.isNotBlank() && it.placeId == destination.placeId) ||
                    (it.name.equals(destination.name, ignoreCase = true) &&
                        kotlin.math.abs(it.lat - destination.lat) < 0.0005 &&
                        kotlin.math.abs(it.lng - destination.lng) < 0.0005)
            }).take(MAX_RECENTS)
            prefs[Keys.RECENTS_JSON] = serialize(updated)
            RadarAppState.updateRecentDestinations(updated)
        }
    }

    suspend fun clear() {
        context.recentDestinationsDataStore.edit { prefs ->
            prefs.remove(Keys.RECENTS_JSON)
        }
        RadarAppState.updateRecentDestinations(emptyList())
    }
}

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
import java.util.UUID

internal val Context.favoriteDestinationsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "radar_hud_favorite_destinations"
)

/**
 * Persists Home, Work, and custom saved favorite destinations in DataStore so both
 * the Phone Navigate speed-dial bar and Android Auto DestinationSearchScreen offer
 * instant one-tap routing without typing.
 */
class FavoriteDestinationsStore(private val context: Context) {

    private object Keys {
        val FAVORITES_JSON = stringPreferencesKey("favorite_destinations_json")
    }

    companion object {
        const val HOME_ID = "slot_home"
        const val WORK_ID = "slot_work"
        private const val MAX_CUSTOM_FAVORITES = 12

        fun sortFavorites(list: List<FavoriteDestination>): List<FavoriteDestination> {
            return list.sortedWith(
                compareBy<FavoriteDestination> {
                    when (it.slotType) {
                        FavoriteSlotType.HOME -> 0
                        FavoriteSlotType.WORK -> 1
                        FavoriteSlotType.CUSTOM -> 2
                    }
                }.thenByDescending { it.updatedAtMs }
            )
        }

        fun isValidEntrancePin(lat: Double?, lon: Double?): Boolean {
            return lat != null &&
                lon != null &&
                lat.isFinite() &&
                lon.isFinite() &&
                lat in -90.0..90.0 &&
                lon in -180.0..180.0 &&
                (lat != 0.0 || lon != 0.0)
        }

        fun serialize(list: List<FavoriteDestination>): String {
            val arr = JSONArray()
            sortFavorites(list).forEach { fav ->
                arr.put(
                    JSONObject().apply {
                        put("id", fav.id)
                        put("slotType", fav.slotType.name)
                        put("label", fav.label)
                        put("updatedAtMs", fav.updatedAtMs)
                        put("placeId", fav.destination.placeId)
                        put("destName", fav.destination.name)
                        put("address", fav.destination.address)
                        put("lat", fav.destination.lat)
                        put("lng", fav.destination.lng)
                        if (fav.hasEntrancePin) {
                            put("entranceLat", fav.entranceLat)
                            put("entranceLon", fav.entranceLon)
                        }
                        fav.cleanPinZoneStreetOverride?.let { streetOverride ->
                            put("pinZoneStreetOverride", streetOverride)
                        }
                    }
                )
            }
            return arr.toString()
        }

        fun deserialize(raw: String?): List<FavoriteDestination> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                val parsed = buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val slotRaw = obj.optString("slotType")
                        val slotType = FavoriteSlotType.entries.firstOrNull { it.name == slotRaw }
                            ?: FavoriteSlotType.CUSTOM
                        val destName = obj.optString("destName").ifBlank { obj.optString("label") }
                        if (destName.isBlank()) continue
                        val label = obj.optString("label").ifBlank {
                            when (slotType) {
                                FavoriteSlotType.HOME -> "Home"
                                FavoriteSlotType.WORK -> "Work"
                                FavoriteSlotType.CUSTOM -> destName
                            }
                        }
                        val id = obj.optString("id").ifBlank {
                            when (slotType) {
                                FavoriteSlotType.HOME -> HOME_ID
                                FavoriteSlotType.WORK -> WORK_ID
                                FavoriteSlotType.CUSTOM -> UUID.randomUUID().toString()
                            }
                        }
                        val rawEntranceLat = if (obj.has("entranceLat") && !obj.isNull("entranceLat")) {
                            obj.optDouble("entranceLat", Double.NaN)
                        } else {
                            null
                        }
                        val rawEntranceLon = if (obj.has("entranceLon") && !obj.isNull("entranceLon")) {
                            obj.optDouble("entranceLon", Double.NaN)
                        } else {
                            null
                        }
                        val validPin = isValidEntrancePin(rawEntranceLat, rawEntranceLon)
                        val pinZoneStreetOverride = if (
                            obj.has("pinZoneStreetOverride") && !obj.isNull("pinZoneStreetOverride")
                        ) {
                            obj.optString("pinZoneStreetOverride").trim().takeIf { it.isNotEmpty() }
                        } else {
                            null
                        }
                        add(
                            FavoriteDestination(
                                id = id,
                                slotType = slotType,
                                label = label,
                                destination = RouteDestination(
                                    placeId = obj.optString("placeId"),
                                    name = destName,
                                    address = obj.optString("address"),
                                    lat = obj.optDouble("lat", 0.0),
                                    lng = obj.optDouble("lng", 0.0)
                                ),
                                updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis()),
                                entranceLat = if (validPin) rawEntranceLat else null,
                                entranceLon = if (validPin) rawEntranceLon else null,
                                pinZoneStreetOverride = pinZoneStreetOverride
                            )
                        )
                    }
                }
                sortFavorites(parsed)
            }.getOrDefault(emptyList())
        }
    }

    val favoriteDestinationsFlow: Flow<List<FavoriteDestination>> =
        context.favoriteDestinationsDataStore.data.map { prefs ->
            deserialize(prefs[Keys.FAVORITES_JSON])
        }

    suspend fun saveFavorite(
        slotType: FavoriteSlotType,
        label: String,
        destination: RouteDestination,
        nowMs: Long = System.currentTimeMillis(),
        entranceLat: Double? = null,
        entranceLon: Double? = null,
        pinZoneStreetOverride: String? = null
    ): List<FavoriteDestination> {
        var result: List<FavoriteDestination> = emptyList()
        context.favoriteDestinationsDataStore.edit { prefs ->
            val current = deserialize(prefs[Keys.FAVORITES_JSON])
            val resolvedLabel = when (slotType) {
                FavoriteSlotType.HOME -> label.trim().ifBlank { "Home" }
                FavoriteSlotType.WORK -> label.trim().ifBlank { "Work" }
                FavoriteSlotType.CUSTOM -> label.trim().ifBlank { destination.name }
            }
            val validPin = isValidEntrancePin(entranceLat, entranceLon)
            val cleanStreetOverride = pinZoneStreetOverride?.trim()?.takeIf { it.isNotEmpty() }
            val entry = FavoriteDestination(
                id = when (slotType) {
                    FavoriteSlotType.HOME -> HOME_ID
                    FavoriteSlotType.WORK -> WORK_ID
                    FavoriteSlotType.CUSTOM -> "fav_${UUID.randomUUID().toString().take(8)}"
                },
                slotType = slotType,
                label = resolvedLabel,
                destination = destination,
                updatedAtMs = nowMs,
                entranceLat = if (validPin) entranceLat else null,
                entranceLon = if (validPin) entranceLon else null,
                pinZoneStreetOverride = cleanStreetOverride
            )

            val filtered = when (slotType) {
                FavoriteSlotType.HOME, FavoriteSlotType.WORK -> {
                    current.filterNot { it.slotType == slotType }
                }
                FavoriteSlotType.CUSTOM -> {
                    current.filterNot {
                        it.slotType == FavoriteSlotType.CUSTOM &&
                            (it.label.equals(resolvedLabel, ignoreCase = true) ||
                                (kotlin.math.abs(it.destination.lat - destination.lat) < 0.0005 &&
                                    kotlin.math.abs(it.destination.lng - destination.lng) < 0.0005))
                    }
                }
            }

            val pinned = filtered.filter { it.slotType != FavoriteSlotType.CUSTOM }
            val customs = filtered.filter { it.slotType == FavoriteSlotType.CUSTOM }
            val combined = if (slotType == FavoriteSlotType.CUSTOM) {
                pinned + listOf(entry) + customs.take(MAX_CUSTOM_FAVORITES - 1)
            } else {
                listOf(entry) + pinned + customs
            }
            result = sortFavorites(combined)
            prefs[Keys.FAVORITES_JSON] = serialize(result)
            RadarAppState.updateFavoriteDestinations(result)
        }
        return result
    }

    /**
     * Updates or clears (`entranceLat = null`, `entranceLon = null`) the Entrance Pin coordinate
     * override for the saved Favorite identified by [id] without modifying its street address.
     *
     * By default (`preserveExistingStreetOverride = true`), legacy callers that only pass
     * `(id, entranceLat, entranceLon)` preserve any saved [FavoriteDestination.pinZoneStreetOverride].
     * Pass a non-null [pinZoneStreetOverride] to set/clear it (blank clears to `null`), or set
     * `preserveExistingStreetOverride = false` / call [updateEntrancePinAndStreetOverride] to
     * explicitly clear it with `null`.
     */
    suspend fun updateEntrancePin(
        id: String,
        entranceLat: Double?,
        entranceLon: Double?,
        nowMs: Long = System.currentTimeMillis(),
        pinZoneStreetOverride: String? = null,
        preserveExistingStreetOverride: Boolean = true
    ): List<FavoriteDestination> {
        var result: List<FavoriteDestination> = emptyList()
        val validPin = isValidEntrancePin(entranceLat, entranceLon)
        val cleanStreetOverride = pinZoneStreetOverride?.trim()?.takeIf { it.isNotEmpty() }
        context.favoriteDestinationsDataStore.edit { prefs ->
            val current = deserialize(prefs[Keys.FAVORITES_JSON])
            val updated = current.map { fav ->
                if (fav.id == id) {
                    val resolvedStreetOverride =
                        if (preserveExistingStreetOverride && pinZoneStreetOverride == null) {
                            fav.cleanPinZoneStreetOverride
                        } else {
                            cleanStreetOverride
                        }
                    fav.copy(
                        updatedAtMs = nowMs,
                        entranceLat = if (validPin) entranceLat else null,
                        entranceLon = if (validPin) entranceLon else null,
                        pinZoneStreetOverride = resolvedStreetOverride
                    )
                } else {
                    fav
                }
            }
            result = sortFavorites(updated)
            prefs[Keys.FAVORITES_JSON] = serialize(result)
            RadarAppState.updateFavoriteDestinations(result)
        }
        return result
    }

    /**
     * Atomically updates or clears both the Entrance Pin coordinate override and the optional
     * two-pin zone street override for the saved Favorite identified by [id].
     */
    suspend fun updateEntrancePinAndStreetOverride(
        id: String,
        entranceLat: Double?,
        entranceLon: Double?,
        pinZoneStreetOverride: String?,
        nowMs: Long = System.currentTimeMillis()
    ): List<FavoriteDestination> = updateEntrancePin(
        id = id,
        entranceLat = entranceLat,
        entranceLon = entranceLon,
        nowMs = nowMs,
        pinZoneStreetOverride = pinZoneStreetOverride,
        preserveExistingStreetOverride = false
    )

    suspend fun removeFavorite(id: String): List<FavoriteDestination> {
        var result: List<FavoriteDestination> = emptyList()
        context.favoriteDestinationsDataStore.edit { prefs ->
            val current = deserialize(prefs[Keys.FAVORITES_JSON])
            result = sortFavorites(current.filterNot { it.id == id })
            prefs[Keys.FAVORITES_JSON] = serialize(result)
            RadarAppState.updateFavoriteDestinations(result)
        }
        return result
    }

    suspend fun clear() {
        context.favoriteDestinationsDataStore.edit { prefs ->
            prefs.remove(Keys.FAVORITES_JSON)
        }
        RadarAppState.updateFavoriteDestinations(emptyList())
    }
}

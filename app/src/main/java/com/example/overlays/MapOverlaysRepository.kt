package com.example.overlays

import android.content.Context
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.location.Location
import com.example.service.MapsConfig
import com.example.state.AircraftTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.overlay.TilesOverlay
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Provides Highway Radar-style situational OpenMaps overlays without API keys:
 * 1) Live NWS NEXRAD precipitation composite TilesOverlay via Iowa State Mesonet.
 * 2) OpenSky Network ADS-B aircraft feed around the vehicle with low-altitude orbit flagging.
 */
object MapOverlaysRepository {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    fun createNexradTileSource(): OnlineTileSourceBase {
        return object : OnlineTileSourceBase(
            "NwsNexrad",
            3,
            14,
            256,
            ".png",
            arrayOf(MapsConfig.NEXRAD_TILE_BASE_URL)
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val zoom = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "$baseUrl$zoom/$x/$y.png"
            }
        }
    }

    fun createNexradOsmdroidOverlay(context: Context): TilesOverlay {
        val provider = MapTileProviderBasic(context.applicationContext, createNexradTileSource())
        return TilesOverlay(provider, context.applicationContext).apply {
            loadingBackgroundColor = Color.TRANSPARENT
            loadingLineColor = Color.TRANSPARENT
            val matrix = ColorMatrix().apply {
                setScale(1f, 1f, 1f, 0.58f)
            }
            setColorFilter(ColorMatrixColorFilter(matrix))
        }
    }

    suspend fun fetchNearbyAircraft(
        location: Location,
        radiusMiles: Double = 25.0
    ): List<AircraftTarget> = withContext(Dispatchers.IO) {
        val meters = radiusMiles * 1609.344
        val latDelta = meters / 111_132.0
        val lngDelta = meters / (111_412.84 * cos(Math.toRadians(location.latitude)).coerceAtLeast(0.1))

        val laMin = (location.latitude - latDelta).coerceIn(-89.0, 89.0)
        val laMax = (location.latitude + latDelta).coerceIn(-89.0, 89.0)
        val loMin = location.longitude - lngDelta
        val loMax = location.longitude + lngDelta

        val url = String.format(
            Locale.US,
            "https://opensky-network.org/api/states/all?lamin=%.4f&lomin=%.4f&lamax=%.4f&lomax=%.4f",
            laMin,
            loMin,
            laMax,
            loMax
        )
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .build()

        runCatching {
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string().orEmpty()
                parseOpenSkyStates(body)
            }
        }.getOrDefault(emptyList())
    }

    internal fun parseOpenSkyStates(rawJson: String): List<AircraftTarget> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(rawJson)
            val states = root.optJSONArray("states") ?: return emptyList()
            buildList {
                for (i in 0 until states.length()) {
                    val row = states.optJSONArray(i) ?: continue
                    val icao = row.optString(0, "").ifBlank { continue }
                    val callsign = row.optString(1, "").trim().ifBlank { icao.uppercase() }
                    val lng = row.optDouble(5, Double.NaN)
                    val lat = row.optDouble(6, Double.NaN)
                    if (lat.isNaN() || lng.isNaN()) continue
                    val altMeters = row.optDouble(7, row.optDouble(13, Double.NaN))
                    val onGround = row.optBoolean(8, false)
                    if (onGround) continue
                    val velocityMps = row.optDouble(9, 0.0)
                    val trackDeg = row.optDouble(10, 0.0)

                    val altFeet = if (altMeters.isNaN()) 0 else (altMeters * 3.28084).roundToInt()
                    val speedKnots = (velocityMps * 1.94384).roundToInt().coerceAtLeast(0)
                    val likelyOrbit = altFeet in 400..6_500 && speedKnots in 35..145

                    add(
                        AircraftTarget(
                            icao24 = icao,
                            callsign = callsign,
                            lat = lat,
                            lng = lng,
                            altitudeFeet = altFeet,
                            speedKnots = speedKnots,
                            headingDeg = trackDeg,
                            isLikelyLawEnforcementOrbit = likelyOrbit
                        )
                    )
                }
            }.take(30)
        }.getOrDefault(emptyList())
    }
}

package com.example.auto

import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import com.example.state.AircraftTarget
import com.example.state.LatLngPoint
import com.example.state.RiskTier
import com.example.state.ThreatRouteSegment
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.util.Locale

/**
 * Signature-gated OSMDroid map overlay helper shared between Android Auto [RadarNavScreen]
 * and Phone Map UI so 1Hz telemetry updates never trigger redundant polyline/marker rebuilds.
 */
class CarMapOverlayRenderer {

    private val routePolylines = mutableListOf<Polyline>()
    private val aircraftMarkers = mutableListOf<Marker>()
    private var lastRouteSig: Int? = null
    private var lastAircraftSig: Int? = null

    fun renderRouteCorridor(
        map: MapView,
        routePoints: List<LatLngPoint>,
        threatSegments: List<ThreatRouteSegment>
    ): Boolean {
        val nextSig = computeRouteSignature(routePoints, threatSegments)
        if (lastRouteSig == nextSig) return false
        lastRouteSig = nextSig

        if (routePolylines.isNotEmpty()) {
            map.overlays.removeAll(routePolylines)
            routePolylines.clear()
        }

        if (threatSegments.isNotEmpty()) {
            threatSegments.forEach { seg ->
                if (seg.points.size >= 2) {
                    val colorArgb = colorForRiskTier(seg.riskTier)
                    val poly = Polyline(map).apply {
                        setPoints(seg.points.map { GeoPoint(it.lat, it.lng) })
                        outlinePaint.color = colorArgb
                        outlinePaint.strokeWidth = 11f
                        outlinePaint.strokeCap = Paint.Cap.ROUND
                    }
                    routePolylines.add(poly)
                    map.overlays.add(poly)
                }
            }
        } else if (routePoints.size >= 2) {
            val poly = Polyline(map).apply {
                setPoints(routePoints.map { GeoPoint(it.lat, it.lng) })
                outlinePaint.color = Color.argb(190, 0, 229, 255)
                outlinePaint.strokeWidth = 10f
                outlinePaint.strokeCap = Paint.Cap.ROUND
            }
            routePolylines.add(poly)
            map.overlays.add(poly)
        }
        return true
    }

    fun renderAircraftMarkers(
        map: MapView,
        showAircraft: Boolean,
        targets: List<AircraftTarget>,
        circleIconFactory: (fillArgb: Int, strokeArgb: Int, sizePx: Int) -> Drawable
    ): Boolean {
        val nextSig = computeAircraftSignature(showAircraft, targets)
        if (lastAircraftSig == nextSig) return false
        lastAircraftSig = nextSig

        if (aircraftMarkers.isNotEmpty()) {
            map.overlays.removeAll(aircraftMarkers)
            aircraftMarkers.clear()
        }

        if (showAircraft) {
            targets.forEach { target ->
                val fill = when {
                    target.orbitDetected -> Color.rgb(255, 59, 92)
                    target.isLikelyLawEnforcementOrbit -> Color.rgb(255, 184, 0)
                    else -> Color.rgb(0, 229, 255)
                }
                val stroke = if (target.orbitDetected) Color.rgb(255, 214, 102) else Color.WHITE
                val reasonSuffix = target.lawEnforcementMatchReason?.let { " • $it" }.orEmpty()
                val turnSuffix = if (target.orbitDetected) " • Orbit ${target.cumulativeTurnDeg.toInt()}°" else ""
                val marker = Marker(map).apply {
                    position = GeoPoint(target.lat, target.lng)
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    title = if (target.isLikelyLawEnforcementOrbit) {
                        "✈ ${target.callsign} (LE)"
                    } else {
                        "✈ ${target.callsign}"
                    }
                    snippet = String.format(
                        Locale.US,
                        "%d ft • %d kt • %s%s%s",
                        target.altitudeFeet,
                        target.speedKnots,
                        target.feedSource,
                        reasonSuffix,
                        turnSuffix
                    )
                    rotation = -target.headingDeg.toFloat()
                    icon = circleIconFactory(fill, stroke, if (target.isLikelyLawEnforcementOrbit) 24 else 18)
                }
                aircraftMarkers.add(marker)
                map.overlays.add(marker)
            }
        }
        return true
    }

    fun reset() {
        routePolylines.clear()
        aircraftMarkers.clear()
        lastRouteSig = null
        lastAircraftSig = null
    }

    companion object {
        fun colorForRiskTier(tier: RiskTier): Int = when (tier) {
            RiskTier.LOW -> Color.argb(195, 0, 229, 255)
            RiskTier.MODERATE -> Color.argb(225, 255, 184, 0)
            RiskTier.HIGH -> Color.argb(235, 255, 107, 53)
            RiskTier.CRITICAL -> Color.argb(245, 255, 59, 92)
        }

        fun computeRouteSignature(
            routePoints: List<LatLngPoint>,
            threatSegments: List<ThreatRouteSegment>
        ): Int {
            var hash = routePoints.size
            if (routePoints.isNotEmpty()) {
                val first = routePoints.first()
                val last = routePoints.last()
                hash = 31 * hash + (first.lat * 10000).toInt()
                hash = 31 * hash + (first.lng * 10000).toInt()
                hash = 31 * hash + (last.lat * 10000).toInt()
                hash = 31 * hash + (last.lng * 10000).toInt()
            }
            hash = 31 * hash + threatSegments.size
            threatSegments.forEach { seg ->
                hash = 31 * hash + seg.riskTier.ordinal
                hash = 31 * hash + seg.points.size
            }
            return hash
        }

        fun computeAircraftSignature(
            showAircraft: Boolean,
            targets: List<AircraftTarget>
        ): Int {
            if (!showAircraft) return -1
            var hash = targets.size
            targets.forEach { t ->
                hash = 31 * hash + t.icao24.hashCode()
                hash = 31 * hash + (t.lat * 1000).toInt()
                hash = 31 * hash + (t.lng * 1000).toInt()
                hash = 31 * hash + (if (t.isLikelyLawEnforcementOrbit) 1 else 0)
                hash = 31 * hash + (if (t.orbitDetected) 2 else 0)
            }
            return hash
        }
    }
}

package com.example

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoRightActionRailView
import com.example.auto.RadarNavScreen
import com.example.auto.RightRailAction
import com.example.auto.TurnManeuverHudView
import com.example.phone.RouteOverviewGeometry
import com.example.phone.RouteOverviewMarkerDrawables
import com.example.state.HeatMapCluster
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.RadarBand
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Pass3CockpitHudUiTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    // ── 1. Alternate Route Pills (+1 min (4 min) Legibility) ──

    @Test
    fun `alternate route delta pills use dark slate 0_92 fill crisp white text and at least 14sp bold across day and night`() {
        assertTrue(
            "Alternate route pill text size must be >= 14sp",
            RouteOverviewMarkerDrawables.DELTA_PILL_TEXT_SIZE_SP >= 14f
        )
        assertEquals(
            "Pill fill must match rgba(15, 23, 42, 0.92)",
            Color.argb(235, 15, 23, 42),
            RouteOverviewMarkerDrawables.DELTA_PILL_BG_ARGB
        )
        assertEquals(
            "Pill text must be crisp white #FFFFFF",
            Color.WHITE,
            RouteOverviewMarkerDrawables.DELTA_PILL_TEXT_ARGB
        )

        val pill = RouteOverviewGeometry.formatAlternativeDeltaPill(
            altDurationSeconds = 240,
            activeDurationSeconds = 180
        )
        assertEquals("+1 min", pill.text)
        assertFalse("Route pill must not contain duplicate parenthetical duration", pill.text.contains("("))

        val darkBmp = RouteOverviewMarkerDrawables.createDeltaCalloutPillBitmap(
            pill = pill,
            isDarkMap = true,
            density = 2f
        )
        val lightBmp = RouteOverviewMarkerDrawables.createDeltaCalloutPillBitmap(
            pill = pill,
            isDarkMap = false,
            density = 2f
        )
        assertTrue("Pill bitmap height must preserve >=52dp tap target", darkBmp.height >= 104)
        assertTrue("Pill bitmap width must accommodate generous horizontal padding", darkBmp.width >= 150)
        assertEquals("Dark and daylight maps must both render identical dark-slate pill dimensions", darkBmp.width, lightBmp.width)
        assertEquals(darkBmp.height, lightBmp.height)
    }

    // ── 2. Bottom Bar Alignment, Redundant Mic Removal & Upper-Right Container Contrast ──

    @Test
    fun `bottom safe margin uses uniform 12dp to 16dp floating spacing aligned with map controls`() {
        assertTrue(
            "Bottom float margin must be within 12dp..16dp (actual=${RadarNavScreen.BOTTOM_FLOAT_MARGIN_DP})",
            RadarNavScreen.BOTTOM_FLOAT_MARGIN_DP in 12f..16f
        )
        assertEquals(
            14,
            RadarNavScreen.computeBottomSafeMarginPx(
                surfaceHeight = 1000,
                stableAreaBottom = 1000,
                visibleAreaBottom = 1000,
                density = 1f
            )
        )
        assertEquals(
            64,
            RadarNavScreen.computeBottomSafeMarginPx(
                surfaceHeight = 1000,
                stableAreaBottom = 950,
                visibleAreaBottom = 980,
                density = 1f
            )
        )
    }

    @Test
    fun `AutoRightActionRailView renders dark translucent container rgba(15, 23, 42, 0_85) behind controls and hit-tests cleanly`() {
        assertEquals(
            Color.argb(217, 15, 23, 42),
            AutoRightActionRailView.CONTAINER_BG_ARGB
        )

        val rail = AutoRightActionRailView(context)
        assertNotNull("Upper-right rail must have a container background", rail.background)
        assertTrue("Rail container background must be a rounded GradientDrawable", rail.background is GradientDrawable)
        assertTrue("Rail container must pad buttons away from border", rail.paddingLeft > 0 && rail.paddingTop > 0)

        rail.updateState(isNight = false, isNavigating = true)
        rail.measure(
            View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST)
        )
        rail.layout(0, 0, rail.measuredWidth, rail.measuredHeight)

        val topHit = rail.hitTest(rail.measuredWidth / 2f, rail.paddingTop + 20f)
        val bottomHit = rail.hitTest(rail.measuredWidth / 2f, rail.measuredHeight - rail.paddingBottom - 20f)
        assertEquals(RightRailAction.SEARCH, topHit)
        assertEquals(RightRailAction.SETTINGS, bottomHit)
    }

    @Test
    fun `RadarNavScreen removes redundant top-right mic and uses Map Layers while preserving 68dp ActionStrip clearance`() {
        val navScreenFile = findSourceFile("app/src/main/java/com/example/auto/RadarNavScreen.kt")
        assertTrue("RadarNavScreen.kt must exist", navScreenFile.exists())
        val content = navScreenFile.readText()
        val templateStart = content.indexOf("override fun onGetTemplate(): Template")
        assertTrue(templateStart > 0)
        val templateBody = content.substring(templateStart)

        assertFalse("Top-right ActionStrip must not show redundant mic", templateBody.contains("ic_voice_mic"))
        assertTrue("Top-right ActionStrip must expose Map Layers", templateBody.contains("ic_map_layers"))
        assertTrue("Map Layers ActionStrip must open CarMapThemeScreen", templateBody.contains("CarMapThemeScreen"))
        assertEquals(68, RadarNavScreen.computeTopHudActionStripClearancePx(density = 1f))
    }

    // ── 3. Top-Left Turn Card Deduplication, Constrained Progress Bar, White END TRIP & Risk Sync ──

    @Test
    fun `TurnManeuverHudView deduplicates repeated primary road name and constrains progress bar left of white END TRIP`() {
        val turnView = TurnManeuverHudView(context)
        val duplicateRoad = "I-287 E • Cross Westchester Expy E"
        val step = NavStepPreview(
            instruction = "Continue on $duplicateRoad",
            roadName = duplicateRoad,
            distanceMeters = 1_600,
            remainingMeters = 14_000,
            remainingSeconds = 900,
            maneuverDirection = ManeuverDirection.STRAIGHT,
            isHighwayRoad = true,
            stepInitialDistanceMeters = 3_200
        )

        // Exact duplicate road name -> secondary line must hide
        turnView.updateManeuver(
            step = step,
            isNight = true,
            bearingDeg = 90.0,
            currentRoadName = duplicateRoad
        )
        assertEquals(duplicateRoad, turnView.roadText)
        assertFalse(
            "Duplicate primary road name must not repeat on consecutive line",
            turnView.isCurrentRoadVisible
        )

        // Subset duplicate (e.g., "I-287 E" already inside primary road) -> secondary line must hide
        turnView.updateManeuver(
            step = step,
            isNight = true,
            bearingDeg = 90.0,
            currentRoadName = "I-287 E"
        )
        assertFalse(
            "Already-included highway shield must not duplicate below primary road line",
            turnView.isCurrentRoadVisible
        )

        // Distinct road name (turning from Main St onto I-287 E) -> secondary line stays visible
        turnView.updateManeuver(
            step = step,
            isNight = false,
            bearingDeg = 90.0,
            currentRoadName = "Main St"
        )
        assertTrue("Distinct current road must remain visible", turnView.isCurrentRoadVisible)
        assertEquals("Main St", turnView.currentRoadText)

        // Crisp white END TRIP text in both day and night modes
        assertEquals(Color.WHITE, turnView.endTripButtonTextColor)
        turnView.refreshTheme(isNight = true)
        assertEquals(Color.WHITE, turnView.endTripButtonTextColor)

        // Measure & layout in both standalone and compact top-bar modes -> progress bar terminates strictly left of END TRIP
        for (compact in listOf(false, true)) {
            turnView.setCompactTopBarMode(compact)
            turnView.measure(
                View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST)
            )
            turnView.layout(0, 0, turnView.measuredWidth, turnView.measuredHeight)
            assertTrue(
                "Progress bar must terminate cleanly left of END TRIP (compact=$compact)",
                turnView.isProgressBarLeftOfEndTrip()
            )
            assertTrue(
                "END TRIP button must remain cleanly hit-testable (compact=$compact)",
                turnView.hitTestEndTripButtonLocal(
                    localX = turnView.measuredWidth - 30f,
                    localY = turnView.measuredHeight - 24f
                )
            )
        }
    }

    @Test
    fun `bottom-right corridor status dynamically syncs with Risk Score tiers and active heatmap hotspot proximity`() {
        // Low risk + no nearby heatmap -> Corridor Clear
        val clearText = RadarNavScreen.formatGaugeFooterStatus(
            themeShort = "SATELLITE",
            riskScore = 12,
            riskScoreEnabled = true,
            isMapPanned = false,
            isInPanMode = false,
            isAutoZoomPaused = false,
            speedAutoZoomEnabled = true,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null,
            isInHotspotZone = false
        )
        assertEquals("SATELLITE • R12 • Corridor Clear", clearText)

        // Moderate risk (30..54) -> Moderate Risk
        val moderateText = RadarNavScreen.formatGaugeFooterStatus(
            themeShort = "SATELLITE",
            riskScore = 42,
            riskScoreEnabled = true,
            isMapPanned = false,
            isInPanMode = false,
            isAutoZoomPaused = false,
            speedAutoZoomEnabled = true,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null,
            isInHotspotZone = false
        )
        assertEquals("SATELLITE • R42 • Moderate Risk", moderateText)

        // High risk (>= 55) -> High Risk
        val highText = RadarNavScreen.formatGaugeFooterStatus(
            themeShort = "SATELLITE",
            riskScore = 68,
            riskScoreEnabled = true,
            isMapPanned = false,
            isInPanMode = false,
            isAutoZoomPaused = false,
            speedAutoZoomEnabled = true,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null,
            isInHotspotZone = false
        )
        assertEquals("SATELLITE • R68 • High Risk", highText)

        // Inside red-ringed RF heatmap cluster (within 300m) -> Hotspot Zone even if score is low
        val carLoc = Location("gps").apply {
            latitude = 41.0339
            longitude = -73.7629
        }
        val nearbyCluster = HeatMapCluster(
            id = "rf_hot_1",
            centerLat = 41.0345, // ~67m north
            centerLng = -73.7629,
            roadName = "I-287 E",
            encounterCount = 5,
            threatScore = 82.0,
            dominantBand = RadarBand.KA,
            dominantFrequencyGhz = 34.71,
            dominantTags = emptyList(),
            peakHoursSummary = "8 AM",
            latestAiExplanation = null,
            encounters = emptyList()
        )
        val distantSabreZone = SabreHeatZone(
            id = "sz_far",
            centerLat = 41.0500, // > 1.7 km away
            centerLng = -73.7629,
            roadName = "I-287 E",
            totalReports = 4,
            trapScore = 70.0,
            dominantType = SabreAlertType.POLICE,
            lastSeenMs = 1L
        )
        assertTrue(
            RadarNavScreen.isNearActiveHeatmapZone(
                location = carLoc,
                activeHotspotAlert = null,
                rfClusters = listOf(nearbyCluster),
                sabreZones = listOf(distantSabreZone)
            )
        )
        assertFalse(
            RadarNavScreen.isNearActiveHeatmapZone(
                location = carLoc,
                activeHotspotAlert = null,
                rfClusters = emptyList(),
                sabreZones = listOf(distantSabreZone)
            )
        )

        val hotspotText = RadarNavScreen.formatGaugeFooterStatus(
            themeShort = "SATELLITE",
            riskScore = 22,
            riskScoreEnabled = true,
            isMapPanned = false,
            isInPanMode = false,
            isAutoZoomPaused = false,
            speedAutoZoomEnabled = true,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null,
            isInHotspotZone = true
        )
        assertEquals("SATELLITE • R22 • Hotspot Zone", hotspotText)

        // P3-2: When riskScoreEnabled == false, high risk score alone must stay Corridor Clear in both text & level
        assertEquals(
            RadarNavScreen.Companion.CorridorStatusLevel.CLEAR,
            RadarNavScreen.resolveCorridorStatusLevel(
                riskScore = 75,
                riskScoreEnabled = false,
                isInHotspotZone = false
            )
        )
        assertEquals(
            "SATELLITE • Corridor Clear",
            RadarNavScreen.formatGaugeFooterStatus(
                themeShort = "SATELLITE",
                riskScore = 75,
                riskScoreEnabled = false,
                isMapPanned = false,
                isInPanMode = false,
                isAutoZoomPaused = false,
                speedAutoZoomEnabled = true,
                nearestAlertLabel = null,
                nearestAlertDistanceMiles = null,
                isInHotspotZone = false
            )
        )

        // P3-3: Reordered multi-part road aliases must deduplicate cleanly
        assertTrue(
            TurnManeuverHudView.isDuplicateRoadName(
                "I-287 E • Cross Westchester Expy E",
                "Cross Westchester Expy E • I-287 E"
            )
        )
    }

    private fun findSourceFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
            File(System.getProperty("user.dir") ?: ".", relativePath)
        )
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }
}

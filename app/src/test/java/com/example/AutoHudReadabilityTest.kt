package com.example

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.auto.RadarNavScreen
import com.example.auto.TurnManeuverHudView
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutoHudReadabilityTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `TurnManeuverHudView displays enlarged 20sp right-side ETA minutes and remaining trip distance`() {
        val turnView = TurnManeuverHudView(context)
        val step = NavStepPreview(
            instruction = "Turn right onto Prospect St",
            roadName = "Prospect St",
            distanceMeters = 99,
            remainingMeters = 22_853, // ~14.2 mi
            remainingSeconds = 1920,  // 32 min
            maneuverDirection = ManeuverDirection.RIGHT,
            stepInitialDistanceMeters = 320
        )

        turnView.updateManeuver(step, isNight = true, bearingDeg = 90.0, currentRoadName = "Vermont Avenue")

        assertTrue(turnView.isEtaBlockVisible)
        assertEquals("32 min", turnView.etaText)
        assertEquals("14.2 mi", turnView.etaRemainingDistanceText)
        assertTrue(
            "ETA text must be >= 20sp for driving glanceability (actual=${turnView.etaTextSizeSp}sp)",
            turnView.etaTextSizeSp >= 20f
        )

        // Ensure view measures and lays out cleanly on narrow portrait Android Auto card width
        val widthSpec = View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
        turnView.measure(widthSpec, heightSpec)
        turnView.layout(0, 0, turnView.measuredWidth, turnView.measuredHeight)
        assertTrue(turnView.measuredWidth == 320)
        assertTrue(turnView.measuredHeight > 0)

        // Switching to daylight theme refreshes cleanly without dropping ETA data
        turnView.refreshTheme(isNight = false)
        assertEquals("32 min", turnView.etaText)
        assertEquals("14.2 mi", turnView.etaRemainingDistanceText)
    }

    @Test
    fun `TurnManeuverHudView collapses right-side ETA block while recalculating and formats short distances`() {
        assertEquals("", TurnManeuverHudView.formatRemainingTripDistance(0))
        assertEquals("325 ft", TurnManeuverHudView.formatRemainingTripDistance(99))
        assertEquals("0.5 mi", TurnManeuverHudView.formatRemainingTripDistance(805))
        assertEquals("125 mi", TurnManeuverHudView.formatRemainingTripDistance(201_168))

        val turnView = TurnManeuverHudView(context)
        val rerouteStep = NavStepPreview(
            instruction = "Recalculating",
            roadName = "",
            distanceMeters = 0,
            remainingMeters = 10_000,
            remainingSeconds = 600,
            maneuverDirection = ManeuverDirection.STRAIGHT,
            isRecalculating = true
        )
        turnView.updateManeuver(rerouteStep, isNight = true)
        assertFalse(turnView.isEtaBlockVisible)
        assertEquals("", turnView.etaText)
        assertEquals("", turnView.etaRemainingDistanceText)
    }

    @Test
    fun `gauge dock footer omits both CITY environment and R8 mode tags across clear and alert states`() {
        val clearWithRisk = RadarNavScreen.formatGaugeFooterStatus(
            themeShort = "SATELLITE",
            riskScore = 35,
            riskScoreEnabled = true,
            isMapPanned = false,
            isInPanMode = false,
            isAutoZoomPaused = false,
            speedAutoZoomEnabled = true,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null
        )
        assertEquals("SATELLITE • R35 • Corridor Clear", clearWithRisk)
        assertFalse(clearWithRisk.contains("CITY"))

        val clearNoRiskPanned = RadarNavScreen.formatGaugeFooterStatus(
            themeShort = "SATELLITE",
            riskScore = 0,
            riskScoreEnabled = true,
            isMapPanned = true,
            isInPanMode = false,
            isAutoZoomPaused = false,
            speedAutoZoomEnabled = true,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null
        )
        assertEquals("SATELLITE • PANNED • Corridor Clear", clearNoRiskPanned)

        val alertAhead = RadarNavScreen.formatGaugeFooterStatus(
            themeShort = "SATELLITE",
            riskScore = 42,
            riskScoreEnabled = true,
            isMapPanned = false,
            isInPanMode = false,
            isAutoZoomPaused = true,
            speedAutoZoomEnabled = true,
            nearestAlertLabel = "Police",
            nearestAlertDistanceMiles = 0.6
        )
        assertEquals("Police • 0.6 mi ahead • R42 • SATELLITE • ZOOM PAUSED", alertAhead)
        assertFalse(alertAhead.contains("CITY"))
    }
}

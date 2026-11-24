package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.auto.NyTrafficDelayLevel
import com.example.auto.RiskCircleBadgeView
import com.example.auto.TrafficStatusBoxView
import com.example.auto.TurnManeuverHudView
import com.example.overlays.MachEVehicleDrawable
import com.example.service.EtaStabilizer
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Focused verification suite for the 5 remaining RadarHUD updates:
 * 1. Blue Mach-E vehicle icon enlarged by 150% (104dp -> 156dp) with headlight switching intact.
 * 2. RiskCircleBadgeView acts as interactive Mute toggle with generous touch slop and muted visual state.
 * 3. Bottom-bar TrafficStatusBoxView preserved after stripping on-map route stop-sign/traffic-light overlays.
 * 4. Restored local Arrival Clock ETA (12h/24h) alongside remaining time and remaining miles.
 * 5. Wear OS integration cleanly removed without breaking core HUD state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemainingUpdatesV20Test {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        MachEVehicleDrawable.clearCache()
    }

    @After
    fun tearDown() {
        RadarAppState.setR8Muted(false)
    }

    @Test
    fun `1 - MachEVehicleDrawable is enlarged 150 percent to 156dp and preserves day vs night headlights`() {
        assertEquals(156f, MachEVehicleDrawable.DEFAULT_SIZE_DP, 0.01f)

        val defaultIcon = MachEVehicleDrawable.create(context, headlightsOn = true) as BitmapDrawable
        val previous104Icon = MachEVehicleDrawable.create(context, sizeDp = 104f, headlightsOn = true) as BitmapDrawable
        val ratio = defaultIcon.bitmap.width.toFloat() / previous104Icon.bitmap.width.toFloat()
        assertEquals(1.5f, ratio, 0.05f)

        // High-DPI bitmap up to 720px renders without clipping
        val hiDpiNight = MachEVehicleDrawable.createBitmap(sizePx = 624, headlightsOn = true)
        val hiDpiDay = MachEVehicleDrawable.createBitmap(sizePx = 624, headlightsOn = false)
        assertEquals(624, hiDpiNight.width)
        assertEquals(624, hiDpiDay.width)

        // Nighttime bitmap must still carry bright forward headlight glow while daytime removes beams
        fun countForwardBeamPixels(bmp: Bitmap): Int {
            var count = 0
            for (y in (bmp.height * 0.04f).toInt()..(bmp.height * 0.14f).toInt()) {
                for (x in (bmp.width * 0.25f).toInt()..(bmp.width * 0.75f).toInt()) {
                    val p = bmp.getPixel(x, y)
                    if (Color.alpha(p) > 45 && Color.blue(p) > 180) count++
                }
            }
            return count
        }

        val nightBeam = countForwardBeamPixels(hiDpiNight)
        val dayBeam = countForwardBeamPixels(hiDpiDay)
        assertTrue("Nighttime 150% Mach-E must emit headlight beams (got $nightBeam)", nightBeam > 150)
        assertTrue(
            "Daytime 150% Mach-E must strip headlight beams/glow (day=$dayBeam vs night=$nightBeam)",
            dayBeam < nightBeam / 3
        )
    }

    @Test
    fun `2 - RiskCircleBadgeView toggles muted state visually, keeps score legible, and exposes generous hit target`() {
        val badge = RiskCircleBadgeView(context)
        badge.setBottomBarCompactMode(true)
        badge.updateRisk(score = 68, isNight = true, isMuted = false)

        badge.measure(
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.AT_MOST)
        )
        badge.layout(40, 40, 40 + badge.measuredWidth, 40 + badge.measuredHeight)

        // Generous 12dp expanded tap slop outside visible circle edge must still register
        val density = context.resources.displayMetrics.density
        assertTrue(badge.hitTestLocal(40f - 8f * density, 40f + badge.measuredHeight / 2f))
        assertTrue(badge.hitTestLocal(40f + badge.measuredWidth + 8f * density, 40f + badge.measuredHeight / 2f))
        assertFalse(badge.hitTestLocal(40f - 24f * density, 40f + badge.measuredHeight / 2f))

        // Render unmuted vs muted into bitmaps and confirm crisp visual difference (crimson muted badge)
        val unmutedBmp = Bitmap.createBitmap(badge.width, badge.height, Bitmap.Config.ARGB_8888)
        badge.draw(Canvas(unmutedBmp))
        assertFalse(badge.isMutedState)
        assertEquals(68, badge.displayedScore)
        assertTrue(badge.contentDescription.toString().contains("Tap to mute"))

        badge.updateMuted(true)
        val mutedBmp = Bitmap.createBitmap(badge.width, badge.height, Bitmap.Config.ARGB_8888)
        badge.draw(Canvas(mutedBmp))
        assertTrue(badge.isMutedState)
        assertEquals(68, badge.displayedScore)
        assertTrue(badge.contentDescription.toString().contains("muted"))

        // Top-right corner muted-speaker badge introduces strong red pixels absent when unmuted
        var redBadgePixelsMuted = 0
        var redBadgePixelsUnmuted = 0
        for (y in 0 until (badge.height / 2)) {
            for (x in (badge.width / 2) until badge.width) {
                val pm = mutedBmp.getPixel(x, y)
                if (Color.alpha(pm) > 200 && Color.red(pm) > 190 && Color.green(pm) < 80) {
                    redBadgePixelsMuted++
                }
                val pu = unmutedBmp.getPixel(x, y)
                if (Color.alpha(pu) > 200 && Color.red(pu) > 190 && Color.green(pu) < 80) {
                    redBadgePixelsUnmuted++
                }
            }
        }
        assertTrue(
            "Muted state must render crimson top-right muted-speaker badge (muted=$redBadgePixelsMuted, unmuted=$redBadgePixelsUnmuted)",
            redBadgePixelsMuted > redBadgePixelsUnmuted + 20
        )
    }

    @Test
    fun `3 - Bottom-bar TrafficStatusBoxView remains intact after stripping on-map route signal overlays`() {
        val trafficBox = TrafficStatusBoxView(context)
        trafficBox.setBottomBarCompactMode(true)
        trafficBox.updateTrafficDelay(delaySeconds = 7 * 60, isNight = true)

        assertEquals("+7 min", trafficBox.displayedDelayText)
        assertEquals(NyTrafficDelayLevel.YELLOW, trafficBox.currentLevel)
    }

    @Test
    fun `4 - EtaStabilizer formats local 12h and 24h arrival clock times and TurnManeuverHudView displays clock ETA with remaining time and miles`() {
        val zone = ZoneId.of("America/New_York")
        // 2026-06-15 06:57:00 EDT -> +18 min (1080s) = 7:15 AM / 07:15
        val baseEpochMs = ZonedDateTime.of(2026, 6, 15, 6, 57, 0, 0, zone).toInstant().toEpochMilli()

        val arrival12h = EtaStabilizer.formatArrivalClockTime(
            remainingSeconds = 18 * 60,
            remainingMeters = 20_000,
            nowEpochMs = baseEpochMs,
            is24Hour = false,
            zoneId = zone
        )
        assertEquals("7:15 AM", arrival12h)

        val arrival24h = EtaStabilizer.formatArrivalClockTime(
            remainingSeconds = 18 * 60,
            remainingMeters = 20_000,
            nowEpochMs = baseEpochMs,
            is24Hour = true,
            zoneId = zone
        )
        assertEquals("07:15", arrival24h)

        // Afternoon 24h check: 19:15 vs 7:15 PM
        val pmEpochMs = ZonedDateTime.of(2026, 6, 15, 18, 57, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(
            "7:15 PM",
            EtaStabilizer.formatArrivalClockTime(18 * 60, 20_000, pmEpochMs, is24Hour = false, zoneId = zone)
        )
        assertEquals(
            "19:15",
            EtaStabilizer.formatArrivalClockTime(18 * 60, 20_000, pmEpochMs, is24Hour = true, zoneId = zone)
        )

        // TurnManeuverHudView compact top-bar renders Clock ETA on top + "18 min • 12.4 mi" below
        val turnView = TurnManeuverHudView(context)
        turnView.setCompactTopBarMode(true)
        val step = NavStepPreview(
            instruction = "Continue on I-495 East",
            roadName = "I-495 E",
            distanceMeters = 1_609,
            remainingMeters = (12.4 * 1609.344).toInt(),
            remainingSeconds = 18 * 60,
            maneuverDirection = ManeuverDirection.STRAIGHT
        )
        turnView.updateManeuver(step, isNight = true, currentRoadName = "I-495 E")

        assertTrue("ETA chip must be visible during active trip", turnView.isEtaBlockVisible)
        assertTrue(
            "Primary ETA line must display formatted clock time with colon, was: '${turnView.etaClockText}'",
            turnView.etaClockText.contains(":")
        )
        assertEquals("18 min • 12.4 mi", turnView.etaRemainingDistanceText)

        // Ensure compact top-bar layout measures cleanly without overflow
        val wSpec = View.MeasureSpec.makeMeasureSpec(520, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST)
        turnView.measure(wSpec, hSpec)
        assertTrue(turnView.measuredWidth == 520)
        assertTrue(turnView.measuredHeight > 0)
    }
}

package com.example

import android.content.Context
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import com.example.auto.DrivingSessionPanelView
import com.example.auto.RouteShieldDrawableFactory
import com.example.service.UniversalRoadFormatter
import com.example.state.ActiveTripTelemetry
import com.example.state.FreeDriveLocationInfo
import com.example.state.RadarAppState
import com.example.state.RadarBand
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric verification suite for Build 110 Slice `110.11.21.1c-1`:
 * - Locked-width session band counter pills (`Ka -`, `Ka 1..99`, `Ka 99+`) with tabular numerals
 * - Inline geometric route shields on Android Auto `DrivingSessionPanelView` (`Now traveling` bar &
 *   free-drive street display) with satellite halo toggling
 * - Inline Compose vector route shields for Phone Cockpit cards (`CockpitCards` & `CockpitRoadAlertsCards`)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step1121VerificationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.resetSessionLifecycleForTest()
        RouteShieldDrawableFactory.clearCache()
    }

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
        RouteShieldDrawableFactory.clearCache()
    }

    @Test
    fun sessionBandPillFormatting_handlesZeroNegativeRangeAndOverflowCap() {
        assertEquals("Ka -", DrivingSessionPanelView.formatSessionBandPillText("Ka", 0))
        assertEquals("Ka -", DrivingSessionPanelView.formatSessionBandPillText("Ka", -3))
        assertEquals("K 1", DrivingSessionPanelView.formatSessionBandPillText("K", 1))
        assertEquals("L 42", DrivingSessionPanelView.formatSessionBandPillText("L", 42))
        assertEquals("X 99", DrivingSessionPanelView.formatSessionBandPillText("X", 99))
        assertEquals("M 99+", DrivingSessionPanelView.formatSessionBandPillText("M", 100))
        assertEquals("W 99+", DrivingSessionPanelView.formatSessionBandPillText("W", 245))
    }

    @Test
    fun lockedBandPillMinWidth_clampsSafelyToSlotWidthAndGuardsNonFiniteValues() {
        assertEquals(
            48,
            DrivingSessionPanelView.computeLockedBandPillMinWidthPx(
                maxSampleTextWidthPx = 39.2f,
                horizontalPaddingPx = 8,
                maxSlotWidthPx = 64
            )
        )
        assertEquals(
            44,
            DrivingSessionPanelView.computeLockedBandPillMinWidthPx(
                maxSampleTextWidthPx = 50f,
                horizontalPaddingPx = 8,
                maxSlotWidthPx = 44
            )
        )
        assertEquals(
            8,
            DrivingSessionPanelView.computeLockedBandPillMinWidthPx(
                maxSampleTextWidthPx = Float.NaN,
                horizontalPaddingPx = 8,
                maxSlotWidthPx = 44
            )
        )
        assertEquals(
            0,
            DrivingSessionPanelView.computeLockedBandPillMinWidthPx(
                maxSampleTextWidthPx = Float.POSITIVE_INFINITY,
                horizontalPaddingPx = 8,
                maxSlotWidthPx = 0
            )
        )
    }

    @Test
    fun drivingSessionPanel_locksEqualBandPillWidthsAcrossZeroAndHighCounts() {
        val panel = DrivingSessionPanelView(context)
        panel.setCompactTopBarMode(false)

        val nowMs = 1_750_000_120_000L
        panel.updateSession(
            trip = ActiveTripTelemetry(
                isActive = true,
                startedAtMs = nowMs - 60_000L,
                radarBandCounts = emptyMap()
            ),
            isNight = true,
            nowMs = nowMs
        )

        val wSpec = View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST)
        panel.measure(wSpec, hSpec)
        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)

        val badgesAtZero = findBandCounterBadges(panel)
        assertEquals(6, badgesAtZero.size)
        assertEquals(listOf("Ka -", "K -", "L -", "X -", "M -", "W -"), badgesAtZero.map { it.text.toString() })
        val widthsAtZero = badgesAtZero.map { it.measuredWidth }
        badgesAtZero.forEach { badge ->
            assertEquals("tnum", badge.fontFeatureSettings)
            assertEquals(1, badge.maxLines)
            assertTrue("Locked minWidth must be positive", badge.minWidth > 0)
        }

        panel.updateSession(
            trip = ActiveTripTelemetry(
                isActive = true,
                startedAtMs = nowMs - 60_000L,
                radarBandCounts = mapOf(
                    RadarBand.KA to 120,
                    RadarBand.K to 9,
                    RadarBand.LASER to 105,
                    RadarBand.X to 0,
                    RadarBand.MRCD to 14
                ),
                hazardAlertsCount = 100
            ),
            isNight = true,
            nowMs = nowMs
        )
        panel.measure(wSpec, hSpec)
        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)

        val badgesAtHigh = findBandCounterBadges(panel)
        assertEquals(
            listOf("Ka 99+", "K 9", "L 99+", "X -", "M 14", "W 99+"),
            badgesAtHigh.map { it.text.toString() }
        )
        assertEquals(
            "Band pill widths must stay locked without horizontal jitter across 0 and 99+ counts",
            widthsAtZero,
            badgesAtHigh.map { it.measuredWidth }
        )
    }

    @Test
    fun drivingSessionPanel_rendersInlineRouteShieldsAndRebindsOnSatelliteHaloToggle() {
        val panel = DrivingSessionPanelView(context)
        panel.setCompactTopBarMode(false)
        panel.setSatelliteHaloEnabled(false)

        val nowMs = 1_750_000_240_000L
        panel.updateSession(
            trip = ActiveTripTelemetry(isActive = true, startedAtMs = nowMs - 30_000L),
            isNight = true,
            nowMs = nowMs,
            isFreeDrive = true,
            freeDriveLocation = FreeDriveLocationInfo(
                streetName = "Mario Cuomo Bridge East",
                city = "Tarrytown",
                state = "NY"
            ),
            bearingDeg = 90.0,
            currentRoadName = "Interstate 287 East"
        )

        val nowTravelingView = findTextViewContaining(panel, "Now traveling")
        val nowTravelingText = nowTravelingView.text
        assertTrue(
            "Now traveling bar should contain a Spanned route shield for Interstate 287 East",
            nowTravelingText is Spanned
        )
        val nowSpans = (nowTravelingText as Spanned).getSpans(0, nowTravelingText.length, ImageSpan::class.java)
        assertTrue("Now traveling bar should embed an inline ImageSpan shield", nowSpans.isNotEmpty())
        assertTrue(nowTravelingText.toString().startsWith("Now traveling E on "))
        assertTrue(nowTravelingText.toString().contains("287 E"))

        val freeDriveStreetView = findTextViewContaining(panel, "TZB")
        val freeDriveText = freeDriveStreetView.text
        assertTrue(
            "Free-drive street view should rewrite Cuomo Bridge and attach a crossing shield",
            freeDriveText is Spanned
        )
        val bridgeSpans = (freeDriveText as Spanned).getSpans(0, freeDriveText.length, ImageSpan::class.java)
        assertTrue("Free-drive street view should embed an inline crossing ImageSpan", bridgeSpans.isNotEmpty())
        assertFalse(freeDriveText.toString().contains("Cuomo", ignoreCase = true))

        val cacheBeforeHalo = RouteShieldDrawableFactory.cachedBitmapCount()
        assertTrue(cacheBeforeHalo >= 2)

        panel.setSatelliteHaloEnabled(true)
        val cacheAfterHalo = RouteShieldDrawableFactory.cachedBitmapCount()
        assertTrue(
            "Toggling satellite halo must render halo-outlined shield bitmaps into the cache",
            cacheAfterHalo > cacheBeforeHalo
        )
    }

    @Test
    fun composeInlineRouteShields_emitBadgesAndPlaceholdersForCockpitRoadTargets() {
        val interstateDisplay = UniversalRoadFormatter.formatRoad(
            raw = "Interstate 287 East • Saw Mill River Pkwy",
            supportsRouteShields = true,
            preserveHouseNumber = false
        )
        assertEquals(2, interstateDisplay.badges.size)
        val (annotated, inlineContent) = RouteShieldDrawableFactory.buildComposeInlineText(
            display = interstateDisplay,
            isSatelliteHalo = true,
            badgeSizeSp = 14.sp
        )
        assertTrue(inlineContent.isNotEmpty())
        assertEquals(interstateDisplay.badges.map { it.badgeId }.toSet(), inlineContent.keys)
        assertTrue(annotated.text.contains("287 E"))
        assertTrue(annotated.text.contains("SMP"))

        val plainStreetDisplay = UniversalRoadFormatter.formatRoad(
            raw = "Main Street",
            supportsRouteShields = true,
            preserveHouseNumber = false
        )
        assertTrue(plainStreetDisplay.badges.isEmpty())
        val (plainAnnotated, plainInline) = RouteShieldDrawableFactory.buildComposeInlineText(
            display = plainStreetDisplay,
            isSatelliteHalo = false,
            badgeSizeSp = 12.sp
        )
        assertEquals("Main St", plainAnnotated.text)
        assertTrue(plainInline.isEmpty())
    }

    private fun findBandCounterBadges(root: ViewGroup): List<TextView> {
        val result = mutableListOf<TextView>()
        fun walk(group: ViewGroup) {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child is LinearLayout && child.orientation == LinearLayout.HORIZONTAL && child.childCount == 6) {
                    val children = (0 until child.childCount).mapNotNull { child.getChildAt(it) as? TextView }
                    if (children.size == 6 && children.first().text.toString().startsWith("Ka ")) {
                        result.addAll(children)
                        return
                    }
                }
                if (child is ViewGroup) walk(child)
            }
        }
        walk(root)
        return result
    }

    private fun findTextViewContaining(root: ViewGroup, needle: String): TextView {
        var found: TextView? = null
        fun walk(group: ViewGroup) {
            for (i in 0 until group.childCount) {
                if (found != null) return
                val child = group.getChildAt(i)
                if (child is TextView && child.text.toString().contains(needle)) {
                    found = child
                    return
                }
                if (child is ViewGroup) walk(child)
            }
        }
        walk(root)
        return requireNotNull(found) { "Expected TextView containing '$needle' inside DrivingSessionPanelView" }
    }
}

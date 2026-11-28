package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.car.app.model.Distance
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoFasterRoutePromptView
import com.example.auto.AutoHudTextFit
import com.example.auto.AutoRightActionRailView
import com.example.auto.AutoRouteOverviewOverlayView
import com.example.auto.AutoViewportMetrics
import com.example.auto.ClusterNavigationController
import com.example.auto.DrivingSessionPanelView
import com.example.auto.HeadingSmoother
import com.example.auto.HudSpeedRadarGaugeView
import com.example.auto.PixelSnappedVehicleMarker
import com.example.auto.RadarNavScreen
import com.example.auto.RouteOverviewAutoStartController
import com.example.auto.RouteOverviewOverlayHit
import com.example.auto.TopRightAlertHudView
import com.example.auto.TurnManeuverHudView
import com.example.overlays.MachEVehicleDrawable
import com.example.phone.RouteOverviewGeometry
import com.example.phone.RouteOverviewMarkerDrawables
import com.example.service.DrivingEnvironmentMode
import com.example.service.SpeedAutoZoomController
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatItem
import com.example.state.ActiveThreatSource
import com.example.state.ActiveThreatUiState
import com.example.state.FasterRouteOffer
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RouteDestination
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.VehicleAvatarModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.views.MapView
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/**
 * Comprehensive verification suite for:
 * - Part A: Android Auto Route Selection UI & Decoupled Transient HUD Stability Hotfix
 * - Part B: Standalone Ford Flex (800x480 Low-DPI Android Auto) Fixes
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AndroidAutoRouteHudAndFlexHotfixTest {

    private lateinit var context: Context

    private val destination = RouteDestination(
        placeId = "dest_flex_test",
        name = "Detroit Metro Airport",
        address = "11050 Rogell Dr, Romulus, MI",
        lat = 42.2162,
        lng = -83.3554
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        MachEVehicleDrawable.clearCache()
    }

    private fun buildRoute(
        index: Int,
        durationSeconds: Int,
        distanceMeters: Int,
        summary: String = "Route $index"
    ): OpenRoutePlan {
        val latOffset = (index - 1) * 0.015
        val lngOffset = (index - 1) * 0.02
        return OpenRoutePlan(
            destination = destination,
            points = listOf(
                LatLngPoint(42.3314, -83.0458),
                LatLngPoint(42.2800 + latOffset, -83.1800 - lngOffset),
                LatLngPoint(42.2500 + latOffset, -83.2700 - lngOffset),
                LatLngPoint(destination.lat, destination.lng)
            ),
            steps = listOf(
                OpenRouteStep(
                    instruction = "Merge onto I-94 West toward Romulus",
                    roadName = "I-94 West",
                    maneuverLat = 42.3100,
                    maneuverLng = -83.1000,
                    distanceMeters = 3_218, // 2.0 mi
                    durationSeconds = 180,
                    maneuverDirection = ManeuverDirection.MERGE_RIGHT,
                    isHighwayApproach = true
                ),
                OpenRouteStep(
                    instruction = "Take exit 198 toward Merriman Rd",
                    roadName = "Merriman Rd",
                    maneuverLat = 42.2400,
                    maneuverLng = -83.3200,
                    distanceMeters = 805, // 0.5 mi
                    durationSeconds = 60,
                    maneuverDirection = ManeuverDirection.RAMP_RIGHT,
                    exitNumber = "198",
                    isHighwayApproach = true
                )
            ),
            totalDistanceMeters = distanceMeters,
            totalDurationSeconds = durationSeconds,
            routeSummary = summary
        )
    }

    // ── PART A.1: Single Source of Truth for Route ETAs & On-Map Route Pills ──────────────

    @Test
    fun `Audit 1 - bottom route header and on-map route pills bind to exact same TomTom duration snapshot`() {
        // Edge-case TomTom seconds where naive integer division vs rounding previously mismatched
        val routes = listOf(
            buildRoute(1, durationSeconds = 2429, distanceMeters = 41_800, summary = "I-94 W"), // 40 min
            buildRoute(2, durationSeconds = 2535, distanceMeters = 44_200, summary = "M-39 S"), // 42 min (+2 min)
            buildRoute(3, durationSeconds = 2600, distanceMeters = 45_500, summary = "I-96 W")  // 43 min (+3 min)
        )
        val overlay = AutoRouteOverviewOverlayView(context)

        for (selectedIdx in routes.indices) {
            val snapshot = RouteOverviewGeometry.computeRouteOverviewSnapshot(routes, selectedIdx)
            overlay.updateState(
                destination = destination,
                alternatives = routes,
                selectedIndex = selectedIdx,
                autoStartSnapshot = RouteOverviewAutoStartController.Snapshot(isOverviewActive = true),
                isNight = true,
                precomputedSnapshot = snapshot
            )

            val selectedEntry = snapshot.selectedEntry!!
            assertEquals(
                "Header displayedDurationMinutes must equal canonical snapshot selectedDurationMinutes for idx=$selectedIdx",
                selectedEntry.canonicalMinutes,
                overlay.displayedDurationMinutes
            )
            assertEquals(
                "Selected on-map pill must show exact total duration matching header",
                "${selectedEntry.canonicalMinutes} min",
                selectedEntry.mapPill.text
            )
            assertTrue(
                "Bottom card subtitle (${overlay.subtitleText}) must contain canonical ${selectedEntry.canonicalMinutes} min",
                overlay.subtitleText.contains("${selectedEntry.canonicalMinutes} min")
            )

            // Verify every alternative pill delta strictly equals (altMinutes - selectedMinutes)
            for (entry in snapshot.entries) {
                if (entry.routeIndex == selectedIdx) {
                    assertTrue(entry.mapPill.isSelected)
                    assertEquals("${selectedEntry.canonicalMinutes} min", entry.mapPill.text)
                } else {
                    assertFalse(entry.mapPill.isSelected)
                    val expectedDelta = entry.canonicalMinutes - selectedEntry.canonicalMinutes
                    val expectedText = when {
                        expectedDelta == 0 -> "Same"
                        expectedDelta > 0 -> "+$expectedDelta min"
                        else -> "$expectedDelta min"
                    }
                    assertEquals(expectedText, entry.mapPill.text)
                }
            }
        }
    }

    // ── PART A.2: Zero Duplicate Parentheticals, High Legibility, Top Z-Order ─────────────

    @Test
    fun `Audit 2 - on-map route pills have no duplicate parentheticals, legible sizing, and highest z-order`() {
        val routes = listOf(
            buildRoute(1, durationSeconds = 40 * 60, distanceMeters = 40_000),
            buildRoute(2, durationSeconds = 42 * 60, distanceMeters = 42_000),
            buildRoute(3, durationSeconds = 37 * 60, distanceMeters = 39_000),
            buildRoute(4, durationSeconds = 40 * 60, distanceMeters = 41_000)
        )
        val snapshot = RouteOverviewGeometry.computeRouteOverviewSnapshot(routes, selectedIndex = 0)
        assertEquals(listOf("40 min", "+2 min", "-3 min", "Same"), snapshot.entries.map { it.mapPill.text })
        snapshot.entries.forEach { entry ->
            assertFalse("Pill text must never contain parenthetical duplicate: ${entry.mapPill.text}", entry.mapPill.text.contains("("))
            assertFalse("Pill text must never contain parenthetical duplicate: ${entry.mapPill.text}", entry.mapPill.text.contains(")"))
        }

        // Legible in-car font sizing, generous padding, contrast, and bilinear filtering
        assertTrue("Route pill text must be >= 17.5sp", RouteOverviewMarkerDrawables.DELTA_PILL_TEXT_SIZE_SP >= 17.5f)
        assertTrue("Route pill H padding must be >= 18dp", RouteOverviewMarkerDrawables.DELTA_PILL_HORIZONTAL_PAD_DP >= 18f)
        assertTrue("Route pill V padding must be >= 10dp", RouteOverviewMarkerDrawables.DELTA_PILL_VERTICAL_PAD_DP >= 10f)

        val selectedBmp = RouteOverviewMarkerDrawables.createDeltaCalloutPillBitmap(
            pill = snapshot.entries[0].mapPill,
            isDarkMap = true,
            density = 1.0f,
            textScaleMultiplier = 1.2f
        )
        assertTrue("Selected pill bitmap height must be >= 52px at 1.0 density", selectedBmp.height >= 52)
        val drawable = RouteOverviewMarkerDrawables.createDeltaCalloutPillDrawable(
            context = context,
            pill = snapshot.entries[1].mapPill,
            isDarkMap = true,
            densityOverride = 1.0f
        ) as BitmapDrawable
        assertTrue("Route pill drawable must enable bilinear filtering", drawable.paint.isFilterBitmap)

        // Verify RadarNavScreen hoists routeOverviewPillMarkers strictly ABOVE heatmap/marker/vehicle layers
        val navScreenSource = findSourceFile("app/src/main/java/com/example/auto/RadarNavScreen.kt").readText()
        val bringToFrontIdx = navScreenSource.indexOf("private fun bringVehicleMarkerToFront(")
        assertTrue("bringVehicleMarkerToFront must exist", bringToFrontIdx > 0)
        val bringToFrontBody = navScreenSource.substring(bringToFrontIdx, (bringToFrontIdx + 1200).coerceAtMost(navScreenSource.length))
        val vehicleAddIdx = bringToFrontBody.indexOf("overlays.add(marker)")
        val pillHoistIdx = bringToFrontBody.indexOf("overlays.add(pillMarker)")
        assertTrue("bringVehicleMarkerToFront must hoist routeOverviewPillMarkers", pillHoistIdx > 0)
        assertTrue(
            "Route overview pill markers must be added strictly AFTER vehicle/heatmap/alert overlays so pills sit on top",
            pillHoistIdx > vehicleAddIdx
        )
    }

    // ── PART A.3: Symmetric Margins Inside stableArea & Zero Left-Edge Clipping ───────────

    @Test
    fun `Audit 3 - bottom route card has symmetric margins inside stableArea and zero left clipping`() {
        // Test asymmetric Coolwalk left dock on 800x480 Ford Flex AND 1920x720 BMW CIC
        val flexStable = Rect(92, 0, 792, 444)
        val flexMetrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(92, 0, 800, 480),
            stableArea = flexStable
        )
        assertTrue(
            "Flex route card left margin (${flexMetrics.routeOverviewLeftMarginPx}) must sit strictly inside stableArea.left (${flexStable.left})",
            flexMetrics.routeOverviewLeftMarginPx >= flexStable.left + flexMetrics.routeOverviewHorizontalEdgeMarginPx
        )
        val flexRightEdge = flexMetrics.routeOverviewLeftMarginPx + flexMetrics.routeOverviewWidthPx
        assertTrue(
            "Flex route card right edge ($flexRightEdge) must sit strictly inside stableArea.right (${flexStable.right})",
            flexRightEdge <= flexStable.right - flexMetrics.routeOverviewHorizontalEdgeMarginPx + 1
        )
        val flexLeftPadInsideStable = flexMetrics.routeOverviewLeftMarginPx - flexStable.left
        val flexRightPadInsideStable = flexStable.right - flexRightEdge
        assertTrue(
            "Flex route card left ($flexLeftPadInsideStable) & right ($flexRightPadInsideStable) margins inside stableArea must be symmetric",
            abs(flexLeftPadInsideStable - flexRightPadInsideStable) <= 1
        )

        val cicStable = Rect(120, 0, 1840, 700)
        val cicMetrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            surfaceDpi = 240,
            visibleArea = Rect(120, 0, 1920, 720),
            stableArea = cicStable
        )
        val cicLeftPad = cicMetrics.routeOverviewLeftMarginPx - cicStable.left
        val cicRightPad = cicStable.right - (cicMetrics.routeOverviewLeftMarginPx + cicMetrics.routeOverviewWidthPx)
        assertTrue("CIC route card must not clip left stableArea", cicMetrics.routeOverviewLeftMarginPx > cicStable.left)
        assertTrue(
            "CIC route card left ($cicLeftPad) & right ($cicRightPad) margins inside stableArea must be symmetric",
            abs(cicLeftPad - cicRightPad) <= 1
        )

        val card = AutoRouteOverviewOverlayView(context)
        assertTrue("Route card must clip cleanly to symmetric rounded outline", card.clipToOutline)
        assertTrue("Route card corner radius must be >= 18dp", card.cardCornerRadiusPx >= 17.5f)
    }

    // ── PART A.4: Compact Scrollable Numbered Route Selector (>3 Routes Supported) ────────

    @Test
    fun `Audit 4 - compact scrollable numbered route buttons support 6 routes and update header cleanly`() {
        val sixRoutes = listOf(
            buildRoute(1, 2400, 40_000, "I-94 W"),
            buildRoute(2, 2520, 42_000, "M-39 S"),
            buildRoute(3, 2580, 43_000, "I-96 W"),
            buildRoute(4, 2700, 46_000, "US-12 W"),
            buildRoute(5, 2280, 38_500, "Express Lanes"),
            buildRoute(6, 2820, 48_000, "Scenic Blvd")
        )
        val view = AutoRouteOverviewOverlayView(context)
        view.setCompactLowDpiMode(true)
        view.updateState(
            destination = destination,
            alternatives = sixRoutes,
            selectedIndex = 0,
            autoStartSnapshot = RouteOverviewAutoStartController.Snapshot(isOverviewActive = true),
            isNight = true
        )

        assertTrue("Route button row must be horizontally scrollable", view.isRouteRowScrollable)
        assertEquals("All 6 routes must render without truncating at 3", 6, view.routeChipCount)
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), view.routeButtonLabels)
        assertEquals(40, view.displayedDurationMinutes)

        view.measure(
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.AT_MOST)
        )
        view.layout(0, 0, 640, view.measuredHeight)

        // Tap route "2" via hitTest -> returns SelectRoute(1)
        val hitRoute2 = view.hitTest(screenX = 85f, screenY = view.measuredHeight - 28f)
        assertEquals(RouteOverviewOverlayHit.SelectRoute(1), hitRoute2)

        // Selecting route 5 (index 4, 38 min) updates selection highlight and header ETA cleanly
        view.updateState(
            destination = destination,
            alternatives = sixRoutes,
            selectedIndex = 4,
            autoStartSnapshot = RouteOverviewAutoStartController.Snapshot(isOverviewActive = true),
            isNight = true
        )
        assertEquals(4, view.selectedRouteIndex)
        assertEquals(38, view.displayedDurationMinutes)
        assertTrue(view.subtitleText.contains("38 min"))
    }

    // ── PART A.5: Decoupled Transient Overlays Prevent HUD Reflow ─────────────────────────

    @Test
    fun `Audit 5 - toggling transient overlays causes zero layout shift of persistent HUD elements`() {
        val width = 800
        val height = 480
        val metrics = AutoViewportMetrics.compute(
            surfaceWidthPx = width,
            surfaceHeightPx = height,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, width, height),
            stableArea = Rect(12, 0, 788, 456)
        )

        val root = FrameLayout(context)
        val persistentLayer = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val transientLayer = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(persistentLayer)
        root.addView(transientLayer)

        // Persistent HUD elements anchored strictly to stableArea
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                metrics.topContainerWidthPx,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply {
                leftMargin = metrics.topContainerLeftMarginPx
                topMargin = metrics.topContainerTopMarginPx
                rightMargin = metrics.topContainerRightMarginPx
            }
        }
        val turnCard = TurnManeuverHudView(context).apply {
            updateManeuver(
                step = NavStepPreview(
                    instruction = "Turn right onto Woodward Ave",
                    distanceMeters = 450,
                    stepInitialDistanceMeters = 900,
                    remainingMeters = 5000,
                    remainingSeconds = 420,
                    roadName = "Woodward Ave",
                    maneuverDirection = ManeuverDirection.RIGHT
                ),
                isNight = true
            )
        }
        topRow.addView(turnCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        persistentLayer.addView(topRow)

        val rightRail = AutoRightActionRailView(context).apply {
            updateState(isNight = true, isNavigating = true)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = metrics.rightRailTopOffsetPx
                rightMargin = metrics.rightRailRightMarginPx
            }
        }
        persistentLayer.addView(rightRail)

        val speedGauge = HudSpeedRadarGaugeView(context).apply {
            updateTelemetry(
                speedMph = 65.0,
                speedLimitMph = 70,
                activeRadar = null,
                unidenState = UnidenConnectionState.Connected("Uniden R8", "00:11:22:33:44:55"),
                isMuted = false,
                isNight = true
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                rightMargin = metrics.bottomRightMarginPx
                bottomMargin = metrics.bottomSafeMarginPx
            }
        }
        persistentLayer.addView(speedGauge)

        // Independent top-center transient overlay stack floating below top status row
        val transientStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = metrics.transientBannerTopMarginPx
            }
        }
        val alertBanner = TopRightAlertHudView(context).apply { visibility = View.GONE }
        val fasterRouteBanner = AutoFasterRoutePromptView(context).apply { visibility = View.GONE }
        transientStack.addView(alertBanner)
        transientStack.addView(fasterRouteBanner)
        transientLayer.addView(transientStack)

        fun layoutRoot() {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, width, height)
        }

        // Baseline bounds with transient overlays hidden
        layoutRoot()
        val baseTopRow = Rect(topRow.left, topRow.top, topRow.right, topRow.bottom)
        val baseTurnCard = Rect(turnCard.left, turnCard.top, turnCard.right, turnCard.bottom)
        val baseRightRail = Rect(rightRail.left, rightRail.top, rightRail.right, rightRail.bottom)
        val baseGauge = Rect(speedGauge.left, speedGauge.top, speedGauge.right, speedGauge.bottom)

        // Show BOTH transient overlays simultaneously
        alertBanner.visibility = View.VISIBLE
        val kaThreat = ActiveThreatItem(
            id = "ka_test_1",
            category = ActiveThreatCategory.RADAR,
            badgeLabel = "KA BAND",
            shortLabel = "Ka 34.702",
            primaryHeader = "Ka 34.702 GHz • AHEAD",
            contextSubtitle = "Signal 7/8 • Uniden R8",
            source = ActiveThreatSource.UNIDEN_R8
        )
        alertBanner.updateThreat(
            state = ActiveThreatUiState(
                primaryThreat = kaThreat,
                rankedThreats = listOf(kaThreat),
                hasActiveRadarLock = true
            ),
            isNight = true
        )
        fasterRouteBanner.visibility = View.VISIBLE
        val altFasterPlan = buildRoute(2, 1800, 35_000, "I-275 N")
        fasterRouteBanner.updateOffer(
            offer = FasterRouteOffer(
                candidatePlan = altFasterPlan,
                alternatives = listOf(altFasterPlan),
                savedSeconds = 360,
                routeSummary = "I-275 N"
            ),
            isNight = true
        )
        layoutRoot()

        assertEquals("Top row must have 0px shift when transient overlays appear", baseTopRow, Rect(topRow.left, topRow.top, topRow.right, topRow.bottom))
        assertEquals("Left Navigation card must have 0px shift when transient overlays appear", baseTurnCard, Rect(turnCard.left, turnCard.top, turnCard.right, turnCard.bottom))
        assertEquals("3-button right action rail must have 0px shift when transient overlays appear", baseRightRail, Rect(rightRail.left, rightRail.top, rightRail.right, rightRail.bottom))
        assertEquals("Bottom-right speed gauge must have 0px shift when transient overlays appear", baseGauge, Rect(speedGauge.left, speedGauge.top, speedGauge.right, speedGauge.bottom))
        assertTrue("Transient stack must float below top status row", transientStack.top >= metrics.topContainerTopMarginPx)
    }

    // ── PART B.1: Stationary Zoom Cap (17.0), Satellite Ceiling (17.5), Low-DPI -0.6 ──────

    @Test
    fun `Flex 1 - stationary zoom caps at 17_0, satellite enforces 17_5 ceiling, and low-DPI applies -0_6 offset`() {
        // Default stationary (< 3 mph) = 17.0
        assertEquals(17.0, SpeedAutoZoomController.targetZoomForSpeed(speedMph = 0.0), 0.001)
        assertEquals(17.0, SpeedAutoZoomController.targetZoomForSpeed(speedMph = 2.9), 0.001)

        // Satellite mode enforces 17.5 ceiling even with imminent turn boost
        val satTurnZoom = SpeedAutoZoomController.targetZoomForSpeed(
            speedMph = 15.0,
            distanceToNextTurnMeters = 80,
            isSatelliteMode = true
        )
        assertTrue("Satellite zoom ($satTurnZoom) must never exceed 17.5", satTurnZoom <= 17.5 + 1e-6)

        // Ford Flex 800x480 @ 160 dpi detects compact/low-DPI and supplies -0.6 zoom offset
        val flexMetrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, 800, 480),
            stableArea = Rect(0, 0, 800, 444)
        )
        assertTrue("800x480 @ 160dpi must enable isCompactLowDpi", flexMetrics.isCompactLowDpi)
        assertEquals(-0.6, flexMetrics.zoomOffset, 0.001)

        val flexStationaryZoom = SpeedAutoZoomController.targetZoomForSpeed(
            speedMph = 0.0,
            isSatelliteMode = false,
            zoomOffset = flexMetrics.zoomOffset
        )
        assertEquals(16.4, flexStationaryZoom, 0.001)

        val controller = SpeedAutoZoomController()
        val computed = controller.computeNextZoom(
            rawSpeedMph = 1.0,
            enabled = true,
            nowMs = 1_000L,
            force = true,
            isSatelliteMode = true,
            zoomOffset = flexMetrics.zoomOffset
        )
        assertNotNull(computed)
        assertEquals(16.4, computed!!, 0.01)
    }

    // ── PART B.2: Safe Low-DPI 1.2x Text Enlargement + Single-Line Auto-Fit ───────────────

    @Test
    fun `Flex 2 - compact low-DPI applies 1_2x text scale, 5-6dp padding, and single-line step-down fit`() {
        val flexMetrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, 800, 480),
            stableArea = Rect(0, 0, 800, 444)
        )
        val hdMetrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 1280,
            surfaceHeightPx = 720,
            surfaceDpi = 240,
            visibleArea = Rect(0, 0, 1280, 720),
            stableArea = Rect(0, 0, 1280, 680)
        )
        assertEquals(1.2f, flexMetrics.hudTextScaleMultiplier, 0.001f)
        assertFalse(hdMetrics.isCompactLowDpi)
        assertEquals(1.0f, hdMetrics.hudTextScaleMultiplier, 0.001f)

        // Single-line auto-fit steps down paint text size when label exceeds container width
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val fitted = AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = paint,
            text = "188 MPH SUPER LONG READOUT",
            desiredSizePx = 36f,
            minSizePx = 10f,
            maxWidthPx = 180f
        )
        assertTrue("Fitted text size ($fitted) must step down below 36px", fitted < 36f)
        paint.textSize = fitted
        assertTrue(
            "Fitted text width (${paint.measureText("188 MPH SUPER LONG READOUT")}) must fit <= 180px",
            paint.measureText("188 MPH SUPER LONG READOUT") <= 180.5f
        )
        val minClamped = AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = paint,
            text = "188 MPH SUPER LONG READOUT",
            desiredSizePx = 36f,
            minSizePx = 10f,
            maxWidthPx = 90f
        )
        assertEquals("Extreme squeeze must clamp cleanly at minSizePx", 10f, minClamped, 0.01f)

        // Custom-drawn gauge & HUD card views accept setCompactLowDpiMode cleanly without clipping
        val gauge = HudSpeedRadarGaugeView(context)
        gauge.setCompactLowDpiMode(true)
        assertTrue(gauge.isCompactLowDpi)
        gauge.updateTelemetry(
            speedMph = 124.0,
            speedLimitMph = 70,
            activeRadar = UnidenAlert(
                id = "ka_1",
                band = RadarBand.KA,
                frequencyGhz = 34.702,
                signalBars = 6,
                direction = RadarDirection.FRONT,
                isMuted = false
            ),
            unidenState = UnidenConnectionState.Connected("Uniden R8", "00:11:22:33:44:55"),
            isMuted = false,
            isNight = true
        )
        gauge.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.AT_MOST)
        )
        assertTrue(gauge.measuredWidth > 0 && gauge.measuredHeight > 0)

        val alertView = TopRightAlertHudView(context)
        alertView.setCompactLowDpiMode(true)
        assertTrue(alertView.isCompactLowDpi)
        assertTrue("Compact alert padding must tighten to ~6dp H / 5dp V", alertView.paddingLeft <= 8 && alertView.paddingTop <= 7)

        val sessionView = DrivingSessionPanelView(context)
        sessionView.setCompactLowDpiMode(true)
        assertTrue(sessionView.isCompactLowDpi)
        assertTrue(sessionView.paddingLeft <= 8 && sessionView.paddingTop <= 7)
    }

    // ── PART B.3: Proportional Vehicle Avatar (14% stableArea.height, 72..140px) & Trim ───

    @Test
    fun `Flex 3 - vehicle avatar uses 14 percent of stableArea height clamped 72 to 140px on compact low-DPI and preserves SYNC 4A 150 percent Mach-E scale`() {
        val flex = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, 800, 480),
            stableArea = Rect(0, 0, 800, 444) // compact/low-DPI: 14% = 62.16 -> clamps to 72px min
        )
        assertTrue(flex.isCompactLowDpi)
        assertEquals(72, flex.vehicleAvatarSizePx)

        val lowDpiHd = AutoViewportMetrics.compute(
            surfaceWidthPx = 1280,
            surfaceHeightPx = 720,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, 1280, 720),
            stableArea = Rect(0, 0, 1280, 680) // low-DPI (<= 160 dpi): 14% = 95.2 -> 95px
        )
        assertTrue(lowDpiHd.isCompactLowDpi)
        assertEquals(95, lowDpiHd.vehicleAvatarSizePx)

        val lowDpiTall = AutoViewportMetrics.compute(
            surfaceWidthPx = 1200,
            surfaceHeightPx = 1920,
            surfaceDpi = 160,
            visibleArea = Rect(0, 64, 1200, 1740),
            stableArea = Rect(0, 64, 1200, 1700) // low-DPI (<= 160 dpi): 14% = 229 -> clamps to 140px max
        )
        assertTrue(lowDpiTall.isCompactLowDpi)
        assertEquals(140, lowDpiTall.vehicleAvatarSizePx)

        // Hard SYNC 4A Guardrail: 1200x1920 @ 240 dpi (!isCompactLowDpi) preserves 104dp base -> 156dp at 1.5x Mach-E
        val sync4aPortrait = AutoViewportMetrics.compute(
            surfaceWidthPx = 1200,
            surfaceHeightPx = 1920,
            surfaceDpi = 240,
            visibleArea = Rect(0, 64, 1200, 1740),
            stableArea = Rect(0, 64, 1200, 1700)
        )
        assertFalse(sync4aPortrait.isCompactLowDpi)
        assertEquals(156, sync4aPortrait.vehicleAvatarSizePx) // 104dp * 1.5 density
        assertEquals(234, sync4aPortrait.resolveVehicleAvatarSizePx(1.5f)) // 156dp * 1.5 density = exact 150% Mach-E

        // Padding normalization trims excessive transparent canvas margin to uniform ~90% visual fill
        val padded = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        for (y in 35 until 65) {
            for (x in 40 until 60) {
                padded.setPixel(x, y, Color.CYAN)
            }
        }
        val normalized = MachEVehicleDrawable.normalizeTransparentCanvasPadding(padded, targetSizePx = 100, fillFraction = 0.90f)
        var minY = 100
        var maxY = -1
        for (y in 0 until normalized.height) {
            for (x in 0 until normalized.width) {
                if (Color.alpha(normalized.getPixel(x, y)) > 16) {
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        val contentHeight = maxY - minY + 1
        assertTrue("Normalized avatar visual height ($contentHeight) must fill ~90% of canvas (>= 82px)", contentHeight >= 82)

        // createWithPixelSize returns exact pixel size with bilinear filtering enabled
        val flexDrawable = MachEVehicleDrawable.createWithPixelSize(
            context = context,
            sizePx = flex.vehicleAvatarSizePx,
            model = VehicleAvatarModel.FLEX,
            normalizePadding = true
        ) as BitmapDrawable
        assertEquals(72, flexDrawable.bitmap.width)
        assertTrue("Vehicle avatar BitmapDrawable must enable bilinear filtering", flexDrawable.paint.isFilterBitmap)
    }

    // ── PART B.4: Eliminate Icon Shake / Jitter (< 3 mph lock, 1.5° deadband, pixel snap) ─

    @Test
    fun `Flex 4 - heading locks below 3 mph, deadbands 1_5 deg jitter, snaps to integer pixels, and filters bitmap`() {
        val session = HeadingSmoother.Session()
        // Moving at 12 m/s (~27 mph), heading 45°
        assertEquals(45f, session.update(targetDeg = 45f, speedMps = 12f), 0.01f)

        // Below 3 mph (1.20 m/s = 2.68 mph) -> MUST lock and hold 45° even if GPS jumps 180°
        val lockedAt2_7Mph = session.update(targetDeg = 225f, speedMps = 1.20f)
        assertTrue("Heading must lock below 3 mph (1.34112 m/s)", session.isStopLocked)
        assertEquals(45f, lockedAt2_7Mph, 0.01f)

        // Resume moving at 6 m/s (~13.4 mph): micro-jitter within 1.5° stays deadbanded
        assertEquals(45f, session.update(targetDeg = 46.2f, speedMps = 6f), 0.01f)
        assertFalse(session.isStopLocked)

        // Shortest-arc interpolation across 0°/360°
        val wrapSession = HeadingSmoother.Session()
        wrapSession.update(targetDeg = 358f, speedMps = 15f)
        val stepped = wrapSession.update(targetDeg = 4f, speedMps = 15f)
        assertTrue("Shortest-arc step from 358° toward 4° must cross near 0° (got $stepped)", stepped > 358f || stepped <= 4f)

        // Pixel snapping helper rounds sub-pixel floats to exact integers
        val snapped = PixelSnappedVehicleMarker.snapPointToPixels(123.6f, 240.4f)
        assertEquals(124, snapped.x)
        assertEquals(240, snapped.y)

        // PixelSnappedVehicleMarker enforces bilinear filtering when icon is assigned
        val mapView = MapView(context)
        val marker = PixelSnappedVehicleMarker(mapView)
        val rawBmp = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888)
        val rawDrawable = BitmapDrawable(context.resources, rawBmp).apply {
            paint.isFilterBitmap = false
        }
        marker.icon = rawDrawable
        assertTrue("PixelSnappedVehicleMarker must enforce isFilterBitmap = true", rawDrawable.paint.isFilterBitmap)
    }

    // ── PART B.5: Stationary Camera Anchor Below Top HUD Card ─────────────────────────────

    @Test
    fun `Flex 5 - stationary camera centers within stableArea strictly below top HUD card`() {
        val flexMetrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(0, 0, 800, 480),
            stableArea = Rect(0, 0, 800, 444)
        )
        // Top HUD card occupies 110px on 480px tall display; bottom controls occupy 64px
        val stationaryOffset = flexMetrics.computeCameraFocalOffset(
            topOccupiedPx = 110,
            bottomOccupiedPx = 64,
            isStationary = true
        )
        // Available vertical corridor inside stableArea [110..416] -> center = 263px vs surface center 240px -> +23px downward
        assertTrue(
            "Stationary camera offsetY (${stationaryOffset.offsetY}) must shift downward below top HUD card (> 0)",
            stationaryOffset.offsetY > 0
        )
        val placedCenterY = 240 + stationaryOffset.offsetY
        assertTrue("Stationary vehicle Y ($placedCenterY) must sit well below top HUD card (110px)", placedCenterY > 150)
        assertTrue("Stationary vehicle Y ($placedCenterY) must sit strictly above bottom controls (416px)", placedCenterY < 416)
    }

    // ── PART B.6: Instrument Cluster Navigation Metadata (Live Imperial Distances) ────────

    @Test
    fun `Flex 6 - ClusterNavigationController populates live Imperial step and destination estimates from TomTom route`() {
        val route = buildRoute(
            index = 1,
            durationSeconds = 2_400, // 40 min
            distanceMeters = 41_843, // 26.0 mi
            summary = "I-94 West"
        )
        // Simulate live active navigation where step preview hasn't emitted yet -> falls back to activeRoutePlan
        val tripFromRouteFallback = ClusterNavigationController.buildNativeTrip(
            destination = destination,
            step = null,
            currentRoadName = null,
            currentSpeedMps = 20.0,
            nowEpochMs = 1_750_000_000_000L,
            includeManeuverStep = true,
            activeRoutePlan = route
        )
        assertFalse("Active TomTom navigation must not show loading when route plan exists", tripFromRouteFallback.isLoading)
        assertEquals("Current road must be populated from TomTom route", "I-94 West", tripFromRouteFallback.currentRoad?.toString())
        assertTrue("Must populate at least 1 step", tripFromRouteFallback.steps.isNotEmpty())
        assertTrue("Must populate stepTravelEstimates", tripFromRouteFallback.stepTravelEstimates.isNotEmpty())
        assertEquals(1, tripFromRouteFallback.destinationTravelEstimates.size)

        val stepDist = tripFromRouteFallback.stepTravelEstimates.first().remainingDistance!!
        assertEquals("Next turn at 3,218m (2.0 mi) must use UNIT_MILES_P1", Distance.UNIT_MILES_P1, stepDist.displayUnit)
        assertEquals(2.0, stepDist.displayDistance, 0.1)

        val destEstimate = tripFromRouteFallback.destinationTravelEstimates.first()
        val destDist = destEstimate.remainingDistance!!
        assertEquals("Destination remaining 41.8 km (26.0 mi) must use UNIT_MILES_P1", Distance.UNIT_MILES_P1, destDist.displayUnit)
        assertTrue("Destination remaining distance (${destDist.displayDistance}) must be > 0 (never 0.00 km)", destDist.displayDistance > 25.0)
        assertEquals(2_400L, destEstimate.remainingTimeSeconds)
        assertNotNull("arrivalTimeAtDestination must be populated", destEstimate.arrivalTimeAtDestination)

        // Short distance (< 0.2 mi) uses UNIT_FEET and never displays 0.00
        val shortStep = NavStepPreview(
            instruction = "Turn left onto Merriman Rd",
            distanceMeters = 152, // ~500 ft
            remainingMeters = 1_609, // 1.0 mi
            remainingSeconds = 120,
            roadName = "Merriman Rd",
            maneuverDirection = ManeuverDirection.LEFT
        )
        val shortTrip = ClusterNavigationController.buildNativeTrip(
            destination = destination,
            step = shortStep,
            currentRoadName = "I-94 West",
            currentSpeedMps = 12.0,
            nowEpochMs = 1_750_000_000_000L,
            includeManeuverStep = true,
            activeRoutePlan = route
        )
        val shortStepDist = shortTrip.stepTravelEstimates.first().remainingDistance!!
        assertEquals("Short turn distance (<0.2 mi) must use UNIT_FEET", Distance.UNIT_FEET, shortStepDist.displayUnit)
        assertTrue("Short turn distance (${shortStepDist.displayDistance} ft) must be >= 450 ft", shortStepDist.displayDistance >= 450.0)
    }

    private fun findSourceFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        val parent = File("..", relativePath)
        if (parent.exists()) return parent
        return direct
    }
}

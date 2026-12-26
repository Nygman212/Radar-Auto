package com.example

import com.example.auto.AaDisplayGeometryResolver
import com.example.auto.AaShapeLatch
import com.example.auto.AutoTelemetryPodTier
import com.example.auto.AutoTelemetrySlotLayoutPolicy
import com.example.auto.AutoViewportMetrics
import com.example.auto.DialogAnchorGravity
import com.example.auto.RadarNavHudBinder
import com.example.auto.RailSlotBoundsPx
import com.example.auto.RightRailSlotHitTester
import com.example.phone.applyPastedAaTrimPreset
import com.example.service.DiagnosticBundleExporter
import com.example.service.DiagnosticExportMode
import com.example.state.AaDisplayShapeClass
import com.example.state.AaDisplayShapeOverride
import com.example.state.AaRightControlsLayout
import com.example.state.AaSessionBarMode
import com.example.state.AaVehicleDisplayConfig
import com.example.state.AaViewportDiagnosticsSnapshot
import com.example.state.RadarAppState
import com.example.state.TelemetrySlotMode
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleProfile
import com.example.state.ViewportBoundsPx
import com.example.state.buildAaActiveVehicleKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/**
 * Pure-JVM JUnit 4 verification suite for Step 115.11.21.5 (Build 115 Final).
 *
 * Strictly zero `android.graphics.Rect`, zero `android.graphics.Color`, zero `org.json.*`,
 * and zero Robolectric runner.
 */
class Step11215VerificationTest {

    @Test
    fun classify_latchesAndRequiresExplicitStable() {
        // Lucid Air: 1920x720, density 1.5f, visible == stable (0,0,1306,720) -> RIGHT_WING_TEARDROP
        val lucidBounds = ViewportBoundsPx(left = 0, top = 0, right = 1306, bottom = 720)
        val lucid = AaDisplayGeometryResolver.classifyDisplayShape(
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            density = 1.5f,
            visibleBounds = lucidBounds,
            stableBounds = lucidBounds
        )
        assertEquals(AaDisplayShapeClass.RIGHT_WING_TEARDROP, lucid.detectedShape)

        // BMW: 2400x900, (300,0,2100,840) -> SLANTED_TRAPEZOID
        val bmwBounds = ViewportBoundsPx(left = 300, top = 0, right = 2100, bottom = 840)
        val bmw = AaDisplayGeometryResolver.classifyDisplayShape(
            surfaceWidthPx = 2400,
            surfaceHeightPx = 900,
            density = 1.5f,
            visibleBounds = bmwBounds,
            stableBounds = bmwBounds
        )
        assertEquals(AaDisplayShapeClass.SLANTED_TRAPEZOID, bmw.detectedShape)

        // MINI: 960x960, (140,140,820,820) -> CIRCULAR_OR_FOUR_CORNER
        val miniBounds = ViewportBoundsPx(left = 140, top = 140, right = 820, bottom = 820)
        val mini = AaDisplayGeometryResolver.classifyDisplayShape(
            surfaceWidthPx = 960,
            surfaceHeightPx = 960,
            density = 1.5f,
            visibleBounds = miniBounds,
            stableBounds = miniBounds
        )
        assertEquals(AaDisplayShapeClass.CIRCULAR_OR_FOUR_CORNER, mini.detectedShape)

        // SYNC 3: 800x480, (92,0,800,480) -> STANDARD_RECT
        val sync3Bounds = ViewportBoundsPx(left = 92, top = 0, right = 800, bottom = 480)
        val sync3 = AaDisplayGeometryResolver.classifyDisplayShape(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            density = 1.0f,
            visibleBounds = sync3Bounds,
            stableBounds = sync3Bounds
        )
        assertEquals(AaDisplayShapeClass.STANDARD_RECT, sync3.detectedShape)

        // SYNC 4A: 1200x1920 -> STANDARD_RECT
        val sync4aBounds = ViewportBoundsPx(left = 0, top = 0, right = 1200, bottom = 1920)
        val sync4a = AaDisplayGeometryResolver.classifyDisplayShape(
            surfaceWidthPx = 1200,
            surfaceHeightPx = 1920,
            density = 1.5f,
            visibleBounds = sync4aBounds,
            stableBounds = sync4aBounds
        )
        assertEquals(AaDisplayShapeClass.STANDARD_RECT, sync4a.detectedShape)

        // RHD 76dp dock (76 * 1.5 = 114px) on 1280x720 -> STANDARD_RECT
        val rhdRightInsetPx = (76f * 1.5f).roundToInt()
        val rhdBounds = ViewportBoundsPx(left = 0, top = 0, right = 1280 - rhdRightInsetPx, bottom = 720)
        val rhd = AaDisplayGeometryResolver.classifyDisplayShape(
            surfaceWidthPx = 1280,
            surfaceHeightPx = 720,
            density = 1.5f,
            visibleBounds = rhdBounds,
            stableBounds = rhdBounds
        )
        assertEquals(AaDisplayShapeClass.STANDARD_RECT, rhd.detectedShape)

        // stableBounds = null with 108dp right inset (108 * 1.5 = 162px) -> STANDARD_RECT
        val unconfirmedInsetPx = (108f * 1.5f).roundToInt()
        val unconfirmedVis = ViewportBoundsPx(left = 0, top = 0, right = 1280 - unconfirmedInsetPx, bottom = 720)
        val noStable = AaDisplayGeometryResolver.classifyDisplayShape(
            surfaceWidthPx = 1280,
            surfaceHeightPx = 720,
            density = 1.5f,
            visibleBounds = unconfirmedVis,
            stableBounds = null
        )
        assertEquals(AaDisplayShapeClass.STANDARD_RECT, noStable.detectedShape)

        // Latch preserves shape and latchedVisibleRightPx across 68dp visible-only shrink (isStableAreaChange = false)
        val initialLatch: AaShapeLatch = AaDisplayGeometryResolver.resolveLatchedShape(
            previous = null,
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            surfaceDpi = 240,
            density = 1.5f,
            visibleBounds = lucidBounds,
            stableBounds = lucidBounds,
            isStableAreaChange = true
        )
        assertEquals(AaDisplayShapeClass.RIGHT_WING_TEARDROP, initialLatch.classification.detectedShape)
        assertEquals(1306, initialLatch.latchedVisibleRightPx)

        val shrunkVis = ViewportBoundsPx(
            left = 0,
            top = 0,
            right = 1306 - (68f * 1.5f).roundToInt(),
            bottom = 720
        )
        val heldLatch = AaDisplayGeometryResolver.resolveLatchedShape(
            previous = initialLatch,
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            surfaceDpi = 240,
            density = 1.5f,
            visibleBounds = shrunkVis,
            stableBounds = lucidBounds,
            isStableAreaChange = false
        )
        assertEquals(AaDisplayShapeClass.RIGHT_WING_TEARDROP, heldLatch.classification.detectedShape)
        assertEquals(1306, heldLatch.latchedVisibleRightPx)
    }

    @Test
    fun wingRequiresOptIn_andPlayCompliantBypasses() {
        val lucidBounds = ViewportBoundsPx(left = 0, top = 0, right = 1306, bottom = 720)
        val latch = AaDisplayGeometryResolver.resolveLatchedShape(
            previous = null,
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            surfaceDpi = 240,
            density = 1.5f,
            visibleBounds = lucidBounds,
            stableBounds = lucidBounds,
            isStableAreaChange = true
        )

        val defaultResolved = AaDisplayGeometryResolver.resolve(
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            density = 1.5f,
            visibleBounds = lucidBounds,
            stableBounds = lucidBounds,
            config = AaVehicleDisplayConfig.DEFAULT,
            playCompliantModeEnabled = false,
            latch = latch
        )
        assertFalse(defaultResolved.useRightWingOverhang)
        assertTrue(defaultResolved.useCompactLeftTuckedSession)
        assertTrue(defaultResolved.isHorizontalRightRail)
        assertEquals(0, defaultResolved.wingWidthPx)

        // Confirmed auto-wing enables wing overhang
        val confirmedResolved = AaDisplayGeometryResolver.resolve(
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            density = 1.5f,
            visibleBounds = lucidBounds,
            stableBounds = lucidBounds,
            config = AaVehicleDisplayConfig(autoWingConfirmed = true),
            playCompliantModeEnabled = false,
            latch = latch
        )
        assertTrue(confirmedResolved.useRightWingOverhang)
        assertEquals(614, confirmedResolved.wingWidthPx)

        // Explicit shapeOverride RIGHT_WING_TEARDROP also enables wing overhang
        val overriddenResolved = AaDisplayGeometryResolver.resolve(
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            density = 1.5f,
            visibleBounds = lucidBounds,
            stableBounds = lucidBounds,
            config = AaVehicleDisplayConfig(
                shapeOverride = AaDisplayShapeOverride.RIGHT_WING_TEARDROP,
                autoWingConfirmed = false
            ),
            playCompliantModeEnabled = false,
            latch = latch
        )
        assertTrue(overriddenResolved.useRightWingOverhang)
        assertEquals(614, overriddenResolved.wingWidthPx)

        // Play-compliant mode bypasses wing & left-tuck, clamps negative trims -80 -> 0, preserves +16
        val playResolved = AaDisplayGeometryResolver.resolve(
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            density = 1.5f,
            visibleBounds = lucidBounds,
            stableBounds = lucidBounds,
            config = AaVehicleDisplayConfig(
                shapeOverride = AaDisplayShapeOverride.RIGHT_WING_TEARDROP,
                autoWingConfirmed = true,
                topTrimDp = 16,
                leftTrimDp = -80,
                rightTrimDp = -80,
                bottomTrimDp = -48
            ),
            playCompliantModeEnabled = true,
            latch = latch
        )
        assertFalse(playResolved.useRightWingOverhang)
        assertFalse(playResolved.useCompactLeftTuckedSession)
        assertFalse(playResolved.isHorizontalRightRail)
        assertEquals(0, playResolved.wingWidthPx)
        assertEquals(0, playResolved.leftTrimPx)
        assertEquals(0, playResolved.rightTrimPx)
        assertEquals(0, playResolved.bottomTrimPx)
        assertEquals((16f * 1.5f).roundToInt(), playResolved.topTrimPx)

        // Left-tucked session promotes right alert stack to top slot when not play-compliant
        assertTrue(
            RadarNavHudBinder.shouldPromoteRightAlertToTopSlot(
                useCompactSessionWithAlertHide = false,
                useCompactLeftTuckedSession = true,
                playCompliantModeEnabled = false,
                hasLiveBogeys = false,
                isSessionHiddenForAlert = false
            )
        )
        assertFalse(
            RadarNavHudBinder.shouldPromoteRightAlertToTopSlot(
                useCompactSessionWithAlertHide = false,
                useCompactLeftTuckedSession = true,
                playCompliantModeEnabled = true,
                hasLiveBogeys = false,
                isSessionHiddenForAlert = false
            )
        )
    }

    @Test
    fun railHitTester_horizontalAndVertical_fullTargets() {
        // 168x60dp horizontal rail (1dp = 1px) with 3 slots of 48x32dp centered at y=30
        val horizSlots = listOf(
            RailSlotBoundsPx(left = 4, top = 14, right = 52, bottom = 46),
            RailSlotBoundsPx(left = 60, top = 14, right = 108, bottom = 46),
            RailSlotBoundsPx(left = 116, top = 14, right = 164, bottom = 46)
        )
        assertEquals(0, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, 28f, 30f, 48f, 0f))
        assertEquals(1, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, 84f, 30f, 48f, 0f))
        assertEquals(2, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, 140f, 30f, 48f, 0f))

        // Full 48dp height on center slot (30 +/- 24 => 6..54)
        for (y in listOf(6f, 10f, 30f, 50f, 54f)) {
            assertEquals(
                "Expected center slot hit at y=$y",
                1,
                RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, 84f, y, 48f, 0f)
            )
        }
        // Out of bounds returns -1
        assertEquals(-1, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, -1f, 30f, 48f, 0f))
        assertEquals(-1, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, 169f, 30f, 48f, 0f))
        assertEquals(-1, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, 84f, -1f, 48f, 0f))
        assertEquals(-1, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, 84f, 61f, 48f, 0f))
        assertEquals(-1, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, Float.NaN, 30f, 48f, 0f))

        // Non-overlapping horizontal slot ownership
        assertEquals(0, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, 51.5f, 30f, 48f, 0f))
        assertEquals(1, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, 60.5f, 30f, 48f, 0f))
        assertEquals(1, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, 107.5f, 30f, 48f, 0f))
        assertEquals(2, RightRailSlotHitTester.hitTestSlotIndex(horizSlots, true, 168, 60, 116.5f, 30f, 48f, 0f))

        // 60x168dp vertical rail with 3 slots of 32x48dp centered at x=30
        val vertSlots = listOf(
            RailSlotBoundsPx(left = 14, top = 4, right = 46, bottom = 52),
            RailSlotBoundsPx(left = 14, top = 60, right = 46, bottom = 108),
            RailSlotBoundsPx(left = 14, top = 116, right = 46, bottom = 164)
        )
        assertEquals(0, RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, 30f, 28f, 48f, 0f))
        assertEquals(1, RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, 30f, 84f, 48f, 0f))
        assertEquals(2, RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, 30f, 140f, 48f, 0f))

        // Full 48dp width on center slot (30 +/- 24 => 6..54)
        for (x in listOf(6f, 12f, 30f, 48f, 54f)) {
            assertEquals(
                "Expected center vertical slot hit at x=$x",
                1,
                RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, x, 84f, 48f, 0f)
            )
        }
        assertEquals(-1, RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, -1f, 84f, 48f, 0f))
        assertEquals(-1, RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, 61f, 84f, 48f, 0f))
        assertEquals(-1, RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, 30f, -1f, 48f, 0f))
        assertEquals(-1, RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, 30f, 169f, 48f, 0f))

        // Non-overlapping vertical slot ownership
        assertEquals(0, RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, 30f, 51.5f, 48f, 0f))
        assertEquals(1, RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, 30f, 60.5f, 48f, 0f))
        assertEquals(1, RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, 30f, 107.5f, 48f, 0f))
        assertEquals(2, RightRailSlotHitTester.hitTestSlotIndex(vertSlots, false, 60, 168, 30f, 116.5f, 48f, 0f))
    }

    @Test
    fun bottomSafeMargin_trimFloorAndLegacyIdentity() {
        // Build 114 baseline identity at 800x480 / visible=stable=444 (density = 1.0f): (480-444) + 16 = 52
        val flexBaseline = 52
        assertEquals(
            flexBaseline,
            AutoViewportMetrics.computeBottomLeftClusterTotalMarginPx(
                surfaceHeightPx = 480,
                visibleAreaBottomPx = 444,
                stableAreaBottomPx = 444,
                density = 1.0f,
                hasNativeTravelEstimate = false,
                bottomTrimPx = 0
            )
        )
        assertEquals(
            flexBaseline,
            RadarNavHudBinder.computeBottomSafeMarginPx(
                surfaceHeight = 480,
                stableAreaBottom = 444,
                visibleAreaBottom = 444,
                density = 1.0f,
                playCompliantModeEnabled = false,
                bottomTrimPx = 0
            )
        )

        // Build 114 baseline identity at 1280x720 / visible=stable=680 (density = 1.5f): (720-680) + 24 = 64
        val hdBaseline = 64
        assertEquals(
            hdBaseline,
            AutoViewportMetrics.computeBottomLeftClusterTotalMarginPx(
                surfaceHeightPx = 720,
                visibleAreaBottomPx = 680,
                stableAreaBottomPx = 680,
                density = 1.5f,
                hasNativeTravelEstimate = false,
                bottomTrimPx = 0
            )
        )
        assertEquals(
            hdBaseline,
            RadarNavHudBinder.computeBottomSafeMarginPx(
                surfaceHeight = 720,
                stableAreaBottom = 680,
                visibleAreaBottom = 680,
                density = 1.5f,
                playCompliantModeEnabled = false,
                bottomTrimPx = 0
            )
        )

        // Negative trims never drop below (surfaceH - visibleBottom) + 4dp
        val flexFloorPx = (480 - 444) + (4f * 1.0f).roundToInt()
        val hdFloorPx = (720 - 680) + (4f * 1.5f).roundToInt()
        assertEquals(
            flexFloorPx,
            AutoViewportMetrics.computeBottomLeftClusterTotalMarginPx(
                surfaceHeightPx = 480,
                visibleAreaBottomPx = 444,
                stableAreaBottomPx = 444,
                density = 1.0f,
                hasNativeTravelEstimate = false,
                bottomTrimPx = -10_000
            )
        )
        assertEquals(
            hdFloorPx,
            RadarNavHudBinder.computeBottomSafeMarginPx(
                surfaceHeight = 720,
                stableAreaBottom = 680,
                visibleAreaBottom = 680,
                density = 1.5f,
                playCompliantModeEnabled = false,
                bottomTrimPx = -10_000
            )
        )
        // Also verify Play-Compliant mode respects (surfaceH - visibleBottom) + 4dp floor for system inset
        val playVisibleInsetFloor = (720 - 680) + (4f * 1.5f).roundToInt()
        assertEquals(
            playVisibleInsetFloor,
            RadarNavHudBinder.computeBottomSafeMarginPx(
                surfaceHeight = 720,
                stableAreaBottom = 680,
                visibleAreaBottom = 680,
                density = 1.5f,
                playCompliantModeEnabled = true,
                bottomTrimPx = -10_000
            )
        )
    }

    @Test
    fun wingPodTier_stepsDownToFitWingBudget() {
        val density = 1.5f
        val speedLimitWidthPx = (160f * density).roundToInt() // 240px

        // Legacy unconstrained (maxRightClusterWidthPx = 0) matches Build 114 TIER_1_DUAL
        val legacyTier = AutoTelemetrySlotLayoutPolicy.resolvePodTier(
            slotMode = TelemetrySlotMode.BOTH,
            showOnAndroidAuto = true,
            isCompactLowDpi = false,
            availableBottomRowWidthPx = 1920,
            bottomLeftWidthPx = 300,
            speedLimitWidthPx = speedLimitWidthPx,
            availableVisibleHeightPx = 720,
            density = density,
            isCompactHeightViewport = false,
            maxRightClusterWidthPx = 0
        )
        assertEquals(AutoTelemetryPodTier.TIER_1_DUAL, legacyTier)

        // Tier 1 requires max(240 + 84*1.5 + 8*1.5 = 378, (204+54)*1.5 = 387) = 387px
        val tier1 = AutoTelemetrySlotLayoutPolicy.resolvePodTier(
            slotMode = TelemetrySlotMode.BOTH,
            showOnAndroidAuto = true,
            isCompactLowDpi = false,
            availableBottomRowWidthPx = 1920,
            bottomLeftWidthPx = 300,
            speedLimitWidthPx = speedLimitWidthPx,
            availableVisibleHeightPx = 720,
            density = density,
            isCompactHeightViewport = false,
            maxRightClusterWidthPx = 420
        )
        assertEquals(AutoTelemetryPodTier.TIER_1_DUAL, tier1)

        // Shrinking budget to 380px (< 387px, >= 378px) steps down to TIER_2_SINGLE_SWAP
        val tier2Swap = AutoTelemetrySlotLayoutPolicy.resolvePodTier(
            slotMode = TelemetrySlotMode.BOTH,
            showOnAndroidAuto = true,
            isCompactLowDpi = false,
            availableBottomRowWidthPx = 1920,
            bottomLeftWidthPx = 300,
            speedLimitWidthPx = speedLimitWidthPx,
            availableVisibleHeightPx = 720,
            density = density,
            isCompactHeightViewport = false,
            maxRightClusterWidthPx = 380
        )
        assertEquals(AutoTelemetryPodTier.TIER_2_SINGLE_SWAP, tier2Swap)

        // Shrinking budget below 378px steps down to TIER_3_HIDDEN
        val tier3 = AutoTelemetrySlotLayoutPolicy.resolvePodTier(
            slotMode = TelemetrySlotMode.BOTH,
            showOnAndroidAuto = true,
            isCompactLowDpi = false,
            availableBottomRowWidthPx = 1920,
            bottomLeftWidthPx = 300,
            speedLimitWidthPx = speedLimitWidthPx,
            availableVisibleHeightPx = 720,
            density = density,
            isCompactHeightViewport = false,
            maxRightClusterWidthPx = 300
        )
        assertEquals(AutoTelemetryPodTier.TIER_3_HIDDEN, tier3)

        // Fixed single-gauge modes also step down cleanly to TIER_3_HIDDEN when budget is too narrow
        assertEquals(
            AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_G_FORCE,
            AutoTelemetrySlotLayoutPolicy.resolvePodTier(
                slotMode = TelemetrySlotMode.G_FORCE_ONLY,
                showOnAndroidAuto = true,
                isCompactLowDpi = false,
                availableBottomRowWidthPx = 1920,
                bottomLeftWidthPx = 300,
                speedLimitWidthPx = speedLimitWidthPx,
                availableVisibleHeightPx = 720,
                density = density,
                isCompactHeightViewport = false,
                maxRightClusterWidthPx = 380
            )
        )
        assertEquals(
            AutoTelemetryPodTier.TIER_3_HIDDEN,
            AutoTelemetrySlotLayoutPolicy.resolvePodTier(
                slotMode = TelemetrySlotMode.ALTIMETER_ONLY,
                showOnAndroidAuto = true,
                isCompactLowDpi = false,
                availableBottomRowWidthPx = 1920,
                bottomLeftWidthPx = 300,
                speedLimitWidthPx = speedLimitWidthPx,
                availableVisibleHeightPx = 720,
                density = density,
                isCompactHeightViewport = false,
                maxRightClusterWidthPx = 300
            )
        )
    }

    @Test
    fun dialogClamp_threatStackStaysInsideVisibleBounds() {
        val containerW = 1920
        val containerH = 720
        val cardW = 300
        val cardH = 120
        val pad = 6
        val clampBounds = ViewportBoundsPx(left = 100, top = 40, right = 1300, bottom = 680)

        fun renderedLeft(gravity: DialogAnchorGravity, left: Int, right: Int): Int = when (gravity) {
            DialogAnchorGravity.TOP_END -> containerW - right - cardW
            DialogAnchorGravity.BOTTOM_START -> left
            DialogAnchorGravity.TOP_CENTER, DialogAnchorGravity.BOTTOM_CENTER ->
                ((containerW - cardW) / 2) + left - right
        }

        fun renderedTop(gravity: DialogAnchorGravity, top: Int, bottom: Int): Int = when (gravity) {
            DialogAnchorGravity.TOP_END, DialogAnchorGravity.TOP_CENTER -> top
            DialogAnchorGravity.BOTTOM_START, DialogAnchorGravity.BOTTOM_CENTER ->
                containerH - bottom - cardH
        }

        for (gravity in DialogAnchorGravity.entries) {
            val base = AaDisplayGeometryResolver.applyClampedDialogOffset(
                anchorGravity = gravity,
                containerWidthPx = containerW,
                containerHeightPx = containerH,
                cardWidthPx = cardW,
                estimatedCardHeightPx = cardH,
                baseLeftMarginPx = 400,
                baseTopMarginPx = 200,
                baseRightMarginPx = 800,
                baseBottomMarginPx = 200,
                offsetXPx = 0,
                offsetYPx = 0,
                minEdgePadPx = pad,
                clampBounds = clampBounds
            )
            val shifted = AaDisplayGeometryResolver.applyClampedDialogOffset(
                anchorGravity = gravity,
                containerWidthPx = containerW,
                containerHeightPx = containerH,
                cardWidthPx = cardW,
                estimatedCardHeightPx = cardH,
                baseLeftMarginPx = 400,
                baseTopMarginPx = 200,
                baseRightMarginPx = 800,
                baseBottomMarginPx = 200,
                offsetXPx = 24,
                offsetYPx = 20,
                minEdgePadPx = pad,
                clampBounds = clampBounds
            )
            assertTrue(
                "+X should shift right for $gravity",
                renderedLeft(gravity, shifted.leftMarginPx, shifted.rightMarginPx) >
                    renderedLeft(gravity, base.leftMarginPx, base.rightMarginPx)
            )
            assertTrue(
                "+Y should shift down for $gravity",
                renderedTop(gravity, shifted.topMarginPx, shifted.bottomMarginPx) >
                    renderedTop(gravity, base.topMarginPx, base.bottomMarginPx)
            )
        }

        // Threat stack stays strictly inside visibleBounds on extreme -200dp and +200dp X offsets
        val density = 1.5f
        val threatPadPx = (RadarNavHudBinder.DIALOG_MIN_EDGE_PAD_DP * density).roundToInt()
        val visBounds = ViewportBoundsPx(left = 100, top = 40, right = 1300, bottom = 680)

        val pushLeft = RadarNavHudBinder.computeClampedRightAlertStackMarginsPx(
            containerWidthPx = containerW,
            containerHeightPx = containerH,
            cardWidthPx = 320,
            baseLeftMarginPx = 0,
            baseTopMarginPx = 100,
            baseRightMarginPx = containerW - 500, // near left edge so -200dp would cross visibleBounds.left
            offsetXPx = (-200f * density).roundToInt(),
            offsetYPx = 0,
            density = density,
            isCompactLowDpi = false,
            visibleBoundsPx = visBounds
        )
        assertTrue(containerW - pushLeft.rightMarginPx - 320 >= visBounds.left + threatPadPx)

        val pushRight = RadarNavHudBinder.computeClampedRightAlertStackMarginsPx(
            containerWidthPx = containerW,
            containerHeightPx = containerH,
            cardWidthPx = 320,
            baseLeftMarginPx = 0,
            baseTopMarginPx = 100,
            baseRightMarginPx = containerW - visBounds.right + 12, // near right edge so +200dp would cross visibleBounds.right
            offsetXPx = (200f * density).roundToInt(),
            offsetYPx = 0,
            density = density,
            isCompactLowDpi = false,
            visibleBoundsPx = visBounds
        )
        assertTrue(pushRight.rightMarginPx >= (containerW - visBounds.right) + threatPadPx)
    }

    @Test
    fun displayConfig_clampAndPresetCodec_isolatesIdentity() {
        val clamped = AaVehicleDisplayConfig(
            shapeOverride = AaDisplayShapeOverride.RIGHT_WING_TEARDROP,
            sessionBarMode = AaSessionBarMode.COMPACT_LEFT_TUCK,
            rightControlsLayout = AaRightControlsLayout.HORIZONTAL_ABOVE_POD,
            topTrimDp = -999,
            leftTrimDp = 999,
            rightTrimDp = -999,
            bottomTrimDp = 999,
            dialogOffsetXDp = -999,
            dialogOffsetYDp = 999,
            autoWingConfirmed = true
        ).normalized()
        assertEquals(AaVehicleDisplayConfig.MIN_TOP_TRIM_DP, clamped.topTrimDp)
        assertEquals(AaVehicleDisplayConfig.MAX_LEFT_TRIM_DP, clamped.leftTrimDp)
        assertEquals(AaVehicleDisplayConfig.MIN_RIGHT_TRIM_DP, clamped.rightTrimDp)
        assertEquals(AaVehicleDisplayConfig.MAX_BOTTOM_TRIM_DP, clamped.bottomTrimDp)
        assertEquals(AaVehicleDisplayConfig.MIN_DIALOG_OFFSET_X_DP, clamped.dialogOffsetXDp)
        assertEquals(AaVehicleDisplayConfig.MAX_DIALOG_OFFSET_Y_DP, clamped.dialogOffsetYDp)

        val source = AaVehicleDisplayConfig(
            shapeOverride = AaDisplayShapeOverride.SLANTED_TRAPEZOID,
            sessionBarMode = AaSessionBarMode.COMPACT_LEFT_TUCK,
            rightControlsLayout = AaRightControlsLayout.HORIZONTAL_ABOVE_POD,
            topTrimDp = 12,
            leftTrimDp = -16,
            rightTrimDp = 28,
            bottomTrimDp = 8,
            dialogOffsetXDp = -20,
            dialogOffsetYDp = 16,
            autoWingConfirmed = true
        )
        val encoded = AaVehicleDisplayConfig.PresetJsonCodec.encode(source, modelHint = "LUCID_AIR")
        val decoded = AaVehicleDisplayConfig.PresetJsonCodec.decode(encoded)
        assertTrue(decoded is AaVehicleDisplayConfig.PresetJsonCodec.DecodeResult.Success)
        decoded as AaVehicleDisplayConfig.PresetJsonCodec.DecodeResult.Success
        assertEquals(source, decoded.config)
        assertEquals("LUCID_AIR", decoded.modelHint)

        // Error cases
        val wrongSchema = encoded.replace(AaVehicleDisplayConfig.PresetJsonCodec.SCHEMA_ID, "bad_schema_v9")
        val nonIntTrim = encoded.replace("\"topTrimDp\": 12", "\"topTrimDp\": 12.5")
        val oversized = "a".repeat(8_193)
        for (bad in listOf("", "{", wrongSchema, nonIntTrim, oversized)) {
            assertTrue(
                "Expected DecodeResult.Error for payload length=${bad.length}",
                AaVehicleDisplayConfig.PresetJsonCodec.decode(bad)
                    is AaVehicleDisplayConfig.PresetJsonCodec.DecodeResult.Error
            )
        }

        // Identity isolation on both withAaDisplayConfig and applyPastedAaTrimPreset
        val baseProfile = VehicleProfile(
            id = "bt:AA:BB:CC:DD:EE:FF",
            displayName = "My Lucid Air Grand Touring",
            avatarModel = VehicleAvatarModel.LUCID_AIR,
            bluetoothAddress = "AA:BB:CC:DD:EE:FF",
            associatedDetectorAddress = "11:22:33:44:55:66",
            isElectricVehicle = true,
            evUsableBatteryKwh = 112.0
        )

        val directUpdated = baseProfile.withAaDisplayConfig(source)
        assertEquals(baseProfile.id, directUpdated.id)
        assertEquals(baseProfile.displayName, directUpdated.displayName)
        assertEquals(baseProfile.bluetoothAddress, directUpdated.bluetoothAddress)
        assertEquals(baseProfile.associatedDetectorAddress, directUpdated.associatedDetectorAddress)
        assertEquals(baseProfile.isElectricVehicle, directUpdated.isElectricVehicle)
        assertEquals(baseProfile.evUsableBatteryKwh, directUpdated.evUsableBatteryKwh)
        assertEquals(source, directUpdated.toAaDisplayConfig())

        val pasteOutcome = applyPastedAaTrimPreset(baseProfile, encoded)
        assertFalse(pasteOutcome.isError)
        val pastedProfile = pasteOutcome.appliedProfile
        assertNotNull(pastedProfile)
        pastedProfile!!
        assertEquals(baseProfile.id, pastedProfile.id)
        assertEquals(baseProfile.displayName, pastedProfile.displayName)
        assertEquals(baseProfile.bluetoothAddress, pastedProfile.bluetoothAddress)
        assertEquals(baseProfile.associatedDetectorAddress, pastedProfile.associatedDetectorAddress)
        assertEquals(baseProfile.isElectricVehicle, pastedProfile.isElectricVehicle)
        assertEquals(baseProfile.evUsableBatteryKwh, pastedProfile.evUsableBatteryKwh)
        assertEquals(source, pastedProfile.toAaDisplayConfig())
    }

    @Test
    fun viewportSnapshot_dedupeLiveToLastSeenAndJson() {
        val uniqueKey = buildAaActiveVehicleKey("LUCID_AIR", "step11215-dedupe-profile")
        val snapA = AaViewportDiagnosticsSnapshot(
            isLiveSession = true,
            capturedAtMs = 1_000L,
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            surfaceDpi = 240,
            surfaceDensity = 1.5f,
            visibleBounds = ViewportBoundsPx(0, 0, 1306, 720),
            stableBounds = ViewportBoundsPx(0, 0, 1306, 720),
            rightOverhangRatio = 0.319f,
            persistentRightOverhangDp = 409.3f,
            detectedShape = AaDisplayShapeClass.RIGHT_WING_TEARDROP,
            effectiveShape = AaDisplayShapeClass.RIGHT_WING_TEARDROP,
            effectiveSessionBarMode = AaSessionBarMode.COMPACT_LEFT_TUCK,
            effectiveRightControlsLayout = AaRightControlsLayout.HORIZONTAL_ABOVE_POD,
            useRightWingOverhang = true,
            isCompactLowDpi = false,
            isCompactHeightViewport = false,
            playCompliantModeActive = false,
            activeVehicleKey = uniqueKey,
            activeDisplayConfig = AaVehicleDisplayConfig(topTrimDp = 12, autoWingConfirmed = true)
        )
        val snapADup = snapA.copy(isLiveSession = false, capturedAtMs = 99_999L)
        assertEquals(snapA.geometryKey, snapADup.geometryKey)

        // Ensure clean state transition even if another test left a snapshot
        assertTrue(RadarAppState.publishLiveAaViewportDiagnostics(snapA))
        assertFalse(RadarAppState.publishLiveAaViewportDiagnostics(snapADup))

        val loadedOther = snapA.copy(
            isLiveSession = false,
            capturedAtMs = 500L,
            surfaceWidthPx = 800,
            surfaceHeightPx = 480
        )
        // Must not overwrite active [LIVE]
        assertFalse(RadarAppState.hydrateLastSeenAaViewportDiagnosticsIfEmpty(loadedOther))
        assertEquals(1920, RadarAppState.aaViewportDiagnostics.value?.surfaceWidthPx)
        assertTrue(RadarAppState.aaViewportDiagnostics.value?.isLiveSession == true)

        // Disconnecting flips to [LAST SEEN] while keeping geometry intact
        RadarAppState.markAaViewportDisconnected()
        val afterDisconnect = RadarAppState.aaViewportDiagnostics.value
        assertNotNull(afterDisconnect)
        afterDisconnect!!
        assertFalse(afterDisconnect.isLiveSession)
        assertEquals("[LAST SEEN]", afterDisconnect.sourceBadge)
        assertEquals(snapA.geometryKey, afterDisconnect.geometryKey)

        // JSON codec round-trip
        val json = AaViewportDiagnosticsSnapshot.JsonCodec.encode(snapA)
        val decoded = AaViewportDiagnosticsSnapshot.JsonCodec.decode(json)
        assertEquals(snapA, decoded)
    }

    @Test
    fun sanitizedScrub_keepsGeometry_dropsIdentity() {
        val rawProfileId = "bt:AA:BB:CC:DD:EE:FF"
        val rawVehicleName = "Secret Lucid Air Touring"
        val macPairRegex = Regex("(?i)[0-9a-f]{2}(?::[0-9a-f]{2}){1,5}")

        val safeKey = buildAaActiveVehicleKey("LUCID_AIR", rawProfileId)
        assertTrue(safeKey.startsWith("LUCID_AIR#"))
        assertFalse(macPairRegex.containsMatchIn(safeKey))

        val sanitizedRawKey = DiagnosticBundleExporter.sanitizeAaVehicleKey(rawProfileId)
        assertFalse(macPairRegex.containsMatchIn(sanitizedRawKey))
        assertFalse(sanitizedRawKey.contains(rawProfileId, ignoreCase = true))

        val snap = AaViewportDiagnosticsSnapshot(
            isLiveSession = true,
            capturedAtMs = 1_700_000_000_000L,
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            surfaceDpi = 240,
            surfaceDensity = 1.5f,
            visibleBounds = ViewportBoundsPx(0, 0, 1306, 720),
            stableBounds = ViewportBoundsPx(0, 0, 1306, 720),
            rightOverhangRatio = 0.319f,
            persistentRightOverhangDp = 409.3f,
            detectedShape = AaDisplayShapeClass.RIGHT_WING_TEARDROP,
            effectiveShape = AaDisplayShapeClass.RIGHT_WING_TEARDROP,
            effectiveSessionBarMode = AaSessionBarMode.COMPACT_LEFT_TUCK,
            effectiveRightControlsLayout = AaRightControlsLayout.HORIZONTAL_ABOVE_POD,
            useRightWingOverhang = true,
            activeVehicleKey = safeKey,
            activeDisplayConfig = AaVehicleDisplayConfig(topTrimDp = 12, leftTrimDp = -8, autoWingConfirmed = true)
        )

        val summary = snap.formatSanitizeSafeSummaryLine()
        val scrubbedSummary = DiagnosticBundleExporter.scrubDiagnosticText(
            rawText = summary,
            mode = DiagnosticExportMode.SANITIZED,
            extraSensitiveLiterals = emptySet()
        )
        assertTrue(scrubbedSummary.contains("R=31.9% (0.319)"))
        assertFalse(scrubbedSummary.contains("<REDACTED_LAT_LON>"))
        assertFalse(scrubbedSummary.contains("<REDACTED_VIN>"))

        val header = snap.formatSnoopHeaderLine()
        val scrubbedHeader = DiagnosticBundleExporter.scrubDiagnosticText(
            rawText = header,
            mode = DiagnosticExportMode.SANITIZED,
            extraSensitiveLiterals = emptySet()
        )
        assertTrue(scrubbedHeader.contains("R=31.9% (0.319)"))
        assertTrue(scrubbedHeader.contains("[0,0 - 1306,720]"))
        assertTrue(scrubbedHeader.contains("240dpi"))
        assertTrue(scrubbedHeader.contains("trimDp=[T=12 L=-8 R=0 B=0]"))
        assertFalse(scrubbedHeader.contains("<REDACTED_LAT_LON>"))
        assertFalse(scrubbedHeader.contains("<REDACTED_VIN>"))

        val poisonedSnap = snap.copy(activeVehicleKey = rawProfileId)
        for (mode in listOf(DiagnosticExportMode.SANITIZED, DiagnosticExportMode.FULL_RAW)) {
            val block = DiagnosticBundleExporter.buildAaViewportJsonBlock(poisonedSnap, mode)
            assertFalse(block.contains(rawProfileId, ignoreCase = true))
            assertFalse(block.contains(rawVehicleName, ignoreCase = true))
            assertFalse(macPairRegex.containsMatchIn(block))
        }
    }
}

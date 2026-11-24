package com.example

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import androidx.test.core.app.ApplicationProvider
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.HeadingSmoother
import com.example.overlays.MachEVehicleDrawable
import com.example.overlays.PoiMarkerDrawable
import com.example.state.LatLngPoint
import com.example.state.PoiCategory
import com.example.state.RenderedBreadcrumbSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V16MachEAndOptimizationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        MachEVehicleDrawable.clearCache()
        PoiMarkerDrawable.clearCache()
    }

    @Test
    fun `MachEVehicleDrawable renders larger dark-blue top-down Mach-E with light halo, LED headlights, and caching`() {
        val bmp = MachEVehicleDrawable.createBitmap(sizePx = 128)
        assertEquals(128, bmp.width)
        assertEquals(128, bmp.height)

        // Size clamping bounds
        assertEquals(48, MachEVehicleDrawable.createBitmap(sizePx = 16).width)
        assertEquals(600, MachEVehicleDrawable.createBitmap(sizePx = 600).width)
        assertEquals(720, MachEVehicleDrawable.createBitmap(sizePx = 900).width)

        // Verify cache returns identical Bitmap instance on repeat calls
        val cachedBmp = MachEVehicleDrawable.createBitmap(sizePx = 128)
        assertSame("Mach-E bitmap must be served from bounded cache", bmp, cachedBmp)

        // Verify dark-blue hood pixels (blue channel clearly dominant over red in hood region)
        val hoodPixel = bmp.getPixel(64, 34) // cx, ~26% down from top = Mach-E dark-blue hood
        assertTrue("Hood must be opaque", Color.alpha(hoodPixel) > 200)
        assertTrue(
            "Hood must be dark blue (blue > red)",
            Color.blue(hoodPixel) > Color.red(hoodPixel) + 30
        )

        // Verify forward LED headlight glow ahead of the nose (top ~12% region)
        var brightHeadlightPixels = 0
        for (y in 8..28) {
            for (x in 24..104) {
                val p = bmp.getPixel(x, y)
                if (Color.alpha(p) > 80 && Color.blue(p) > 200) {
                    brightHeadlightPixels++
                }
            }
        }
        assertTrue("Forward LED headlight beams must be rendered ahead of nose", brightHeadlightPixels > 25)

        // Verify corners remain transparent (no rectangular PNG box artifacts during 0-360° rotation)
        assertEquals(0, Color.alpha(bmp.getPixel(1, 1)))
        assertEquals(0, Color.alpha(bmp.getPixel(126, 126)))

        // Verify larger default 64dp drawable creation
        val drawable = MachEVehicleDrawable.create(context, sizeDp = 64f) as BitmapDrawable
        assertTrue("Mach-E icon must be >= 64px", drawable.bitmap.width >= 64)
    }

    @Test
    fun `active route corridor masks only overlapping breadcrumbs while keeping off-route trails and restoring on route end`() {
        val nowMs = 1_750_000_000_000L
        // Active route running North along -118.2437 from 34.0500 to 34.0600
        val activeRoute = listOf(
            LatLngPoint(34.0500, -118.2437),
            LatLngPoint(34.0550, -118.2437),
            LatLngPoint(34.0600, -118.2437)
        )

        val onRouteSeg = RenderedBreadcrumbSegment(
            startLat = 34.0520,
            startLng = -118.2437,
            endLat = 34.0526,
            endLng = -118.2437,
            tripCount = 4,
            lastRecordedAtMs = nowMs
        )
        // Parallel street ~350m East (outside active route corridor)
        val offRouteSeg = RenderedBreadcrumbSegment(
            startLat = 34.0520,
            startLng = -118.2398,
            endLat = 34.0526,
            endLng = -118.2398,
            tripCount = 2,
            lastRecordedAtMs = nowMs
        )

        val allSegments = listOf(onRouteSeg, offRouteSeg)

        // While active route is running: on-route breadcrumb is suppressed, off-route stays visible
        val duringRoute = CarMapOverlayRenderer.filterBreadcrumbsOutsideActiveRoute(allSegments, activeRoute)
        assertEquals(1, duringRoute.size)
        assertEquals(offRouteSeg, duringRoute.first())

        // Once route ends (empty route): all recorded breadcrumbs (including driven corridor) reappear!
        val afterRoute = CarMapOverlayRenderer.filterBreadcrumbsOutsideActiveRoute(allSegments, emptyList())
        assertEquals(2, afterRoute.size)

        // Signature must differ between active route and free-drive so overlay automatically refreshes
        val sigDuring = CarMapOverlayRenderer.computeBreadcrumbsSignature(true, allSegments, activeRoute)
        val sigAfter = CarMapOverlayRenderer.computeBreadcrumbsSignature(true, allSegments, emptyList())
        assertTrue("Signature must invalidate when active route starts or ends", sigDuring != sigAfter)
    }

    @Test
    fun `batchSegmentsIntoChains merges contiguous same-tier breadcrumbs into continuous multi-point polylines`() {
        val nowMs = 1_750_000_000_000L
        // 3 contiguous tier-1 segments (including one reversed) + 1 separate tier-4 segment
        val seg1 = RenderedBreadcrumbSegment(34.0500, -118.2400, 34.0504, -118.2400, tripCount = 1, lastRecordedAtMs = nowMs)
        val seg2 = RenderedBreadcrumbSegment(34.0508, -118.2400, 34.0504, -118.2400, tripCount = 1, lastRecordedAtMs = nowMs) // reversed
        val seg3 = RenderedBreadcrumbSegment(34.0508, -118.2400, 34.0512, -118.2400, tripCount = 1, lastRecordedAtMs = nowMs)
        val segTier4 = RenderedBreadcrumbSegment(34.0512, -118.2400, 34.0516, -118.2400, tripCount = 5, lastRecordedAtMs = nowMs)

        val chains = CarMapOverlayRenderer.batchSegmentsIntoChains(listOf(segTier4, seg2, seg1, seg3))
        assertEquals("3 contiguous tier-1 segments + 1 tier-4 segment should collapse to 2 chains", 2, chains.size)

        // Lighter tier (1x) must be ordered before heavier tier (4x+) so Warm Amber renders on top
        assertEquals(1, chains[0].tier)
        assertEquals(4, chains[0].points.size)
        assertEquals(4, chains[1].tier)
        assertEquals(2, chains[1].points.size)
    }

    @Test
    fun `HeadingSmoother Session enforces stop-light hysteresis lock, jitter deadband, and wrap-around smoothness`() {
        val session = HeadingSmoother.Session()

        // Initial driving heading: 355° at 15 m/s (~33 mph)
        val h0 = session.update(targetDeg = 355f, speedMps = 15f)
        assertEquals(355f, h0, 0.01f)
        assertFalse(session.isStopLocked)

        // Micro-jitter (< 1.5°) is ignored
        val hJitter = session.update(targetDeg = 356.0f, speedMps = 15f)
        assertEquals(355f, hJitter, 0.01f)

        // Smooth shortest-arc wrap across 0° toward 5°
        val hWrap = session.update(targetDeg = 5f, speedMps = 15f)
        assertTrue("Shortest-arc wrap across 0° must step past 355° toward 5° (got $hWrap)", hWrap > 356f || hWrap <= 5f)

        // Come to a red light (< 0.98 m/s / 2.2 mph) -> engages stop-light lock; wild GPS bearing must be ignored!
        val lockedBefore = session.currentHeadingDeg!!
        val hStopped = session.update(targetDeg = 180f, speedMps = 0.4f)
        assertTrue(session.isStopLocked)
        assertEquals(lockedBefore, hStopped, 0.01f)

        // Slight GPS speed drift (1.2 m/s ~ 2.7 mph) stays locked due to hysteresis (< 1.56 m/s unlock threshold)
        val hStillLocked = session.update(targetDeg = 180f, speedMps = 1.2f)
        assertTrue(session.isStopLocked)
        assertEquals(lockedBefore, hStillLocked, 0.01f)

        // Pull away from light (> 1.56 m/s ~ 3.5 mph) -> unlocks and turns smoothly
        val hMoving = session.update(targetDeg = 90f, speedMps = 4.0f)
        assertFalse(session.isStopLocked)
        assertTrue("Heading must rotate once speed exceeds unlock threshold", hMoving != lockedBefore)
    }

    @Test
    fun `PoiMarkerDrawable caches bitmaps across repeated marker requests`() {
        val first = PoiMarkerDrawable.createBitmap(PoiCategory.EV_CHARGING, sizePx = 64, isActivePitStop = false)
        val second = PoiMarkerDrawable.createBitmap(PoiCategory.EV_CHARGING, sizePx = 64, isActivePitStop = false)
        val pitStop = PoiMarkerDrawable.createBitmap(PoiCategory.EV_CHARGING, sizePx = 64, isActivePitStop = true)

        assertSame("Identical POI key must reuse cached bitmap", first, second)
        assertNotSame("Pit-stop variant must have its own cached bitmap", first, pitStop)
        assertEquals(2, PoiMarkerDrawable.cachedEntryCount())
    }
}

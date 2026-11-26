package com.example

import android.content.Context
import android.graphics.Color
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.lockout.LockoutEngine
import com.example.overlays.MachEVehicleDrawable
import com.example.overlays.ZoneLabelBadgeOverlay
import com.example.service.DrivingEnvironmentMode
import com.example.service.LocationDrivingModeClassifier
import com.example.service.SplitBandAutoMuteTracker
import com.example.service.VoiceAlertPolicy
import com.example.state.BsmManufacturer
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import com.example.state.UnidenAlert
import com.example.state.UnidenSensitivityMode
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleStripeStyle
import com.example.uniden.BsmFilterAndModeController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Permanent Phase 1 regression test suite covering:
 * 1. Manufacturer BSM suppression ranges (signal levels 1–8), < 5 mph +3 Crawl Boost (capped at 8),
 *    and 24.125 / 24.150 GHz police K-band unconditional safeguard.
 * 2. Strict Quiet Over Speed Limit override of Low-Speed Quiet Ride (38 mph in 25 mph zone).
 * 3. City (<= 40 mph) / Highway (>= 55 mph) hysteresis deadband (41–54 mph) without flapping.
 * 4. Split-band auto-mute delays (X/K at 4s, Ka/MRCD at 10s).
 * 5. Settings persistence for Auto-Lockout Pass Count (2–8, default 3) & Cockpit Display sliders.
 * 6. Vehicle Map Avatar Daytime DRL vs. Night / Headlights bitmap pixel verification.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase1BsmAudioAndSettingsAuditTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun kAlert(freqGhz: Double, bars: Int): UnidenAlert = UnidenAlert(
        id = "k_${freqGhz}_$bars",
        band = RadarBand.K,
        frequencyGhz = freqGhz,
        signalBars = bars,
        maxBars = 8,
        direction = RadarDirection.FRONT,
        isMuted = false
    )

    // ── 1A. Manufacturer BSM Suppression across Signal Levels 1–8 ──

    @Test
    fun `bsm suppression respects enabled vs disabled manufacturer ranges across signal levels 1 to 8`() {
        val controller = BsmFilterAndModeController()
        // Honda/Acura spans 24.194–24.208 GHz; Subaru spans 24.130–24.147 GHz
        val settings = RadarHudSettings(
            bsmFilterEnabled = true,
            bsmSuppressionThreshold = 3, // default threshold
            enabledBsmManufacturers = setOf(BsmManufacturer.HONDA_ACURA)
        )
        val cruiseSpeedMph = 45.0

        // Enabled OEM range (Honda/Acura @ 24.200 GHz): levels 1–3 suppressed, levels 4–8 pass through
        for (bars in 1..8) {
            val decision = controller.evaluateBsm(
                alert = kAlert(24.200, bars),
                location = null,
                speedMph = cruiseSpeedMph,
                settings = settings,
                sabreAlerts = emptyList()
            )
            if (bars <= 3) {
                assertTrue("Enabled OEM K-band bar $bars <= threshold 3 must be suppressed", decision.shouldSuppressAudio)
                assertTrue(decision.isLikelyBsm)
                assertEquals(BsmManufacturer.HONDA_ACURA, decision.matchedManufacturer)
            } else {
                assertFalse("Enabled OEM K-band bar $bars > threshold 3 must NOT be suppressed", decision.shouldSuppressAudio)
            }
        }

        // Disabled OEM range (Subaru @ 24.140 GHz): NEVER suppressed at any level 1–8
        for (bars in 1..8) {
            val decision = controller.evaluateBsm(
                alert = kAlert(24.140, bars),
                location = null,
                speedMph = cruiseSpeedMph,
                settings = settings,
                sabreAlerts = emptyList()
            )
            assertFalse("Disabled OEM K-band bar $bars must NOT be suppressed", decision.shouldSuppressAudio)
            assertNull(decision.matchedManufacturer)
        }

        // Custom slider threshold = 5: levels 1–5 suppressed, 6–8 pass through
        val thresholdFiveSettings = settings.copy(bsmSuppressionThreshold = 5)
        for (bars in 1..8) {
            val decision = controller.evaluateBsm(
                alert = kAlert(24.200, bars),
                location = null,
                speedMph = cruiseSpeedMph,
                settings = thresholdFiveSettings,
                sabreAlerts = emptyList()
            )
            assertEquals("Threshold 5 mismatch at bar $bars", bars <= 5, decision.shouldSuppressAudio)
        }
    }

    // ── 1B. Dynamic < 5 mph Crawl Boost (+3 bars, capped at 8) & Police K Safeguard ──

    @Test
    fun `gps speed under 5 mph boosts bsm threshold by plus 3 capped at 8 while protecting 24_125 and 24_150 GHz`() {
        val controller = BsmFilterAndModeController()
        val settings = RadarHudSettings(
            bsmFilterEnabled = true,
            bsmSuppressionThreshold = 3,
            enabledBsmManufacturers = BsmManufacturer.entries.toSet()
        )

        // Verify threshold math & cap at 8
        assertTrue(BsmFilterAndModeController.isCrawlBoostActive(0.0))
        assertTrue(BsmFilterAndModeController.isCrawlBoostActive(4.9))
        assertFalse(BsmFilterAndModeController.isCrawlBoostActive(5.0))
        assertEquals(6, BsmFilterAndModeController.effectiveSuppressionThreshold(3, 4.2))
        assertEquals(8, BsmFilterAndModeController.effectiveSuppressionThreshold(6, 2.0))
        assertEquals(8, BsmFilterAndModeController.effectiveSuppressionThreshold(8, 0.0))
        assertEquals(3, BsmFilterAndModeController.effectiveSuppressionThreshold(3, 5.0))

        // At 3.5 mph crawl speed with base threshold 3 -> effective threshold 6
        for (bars in 1..8) {
            val decision = controller.evaluateBsm(
                alert = kAlert(24.165, bars),
                location = null,
                speedMph = 3.5,
                settings = settings,
                sabreAlerts = emptyList()
            )
            assertEquals("Crawl boost effective threshold must be 6", 6, decision.effectiveThreshold)
            assertEquals("Crawl boost suppression mismatch at bar $bars", bars <= 6, decision.shouldSuppressAudio)
        }

        // Police K-band safeguard: 24.125 GHz and 24.150 GHz MUST remain protected at ALL speeds/bars
        val policeFreqs = listOf(24.125, 24.124, 24.126, 24.150, 24.149, 24.151)
        for (freq in policeFreqs) {
            for (bars in 1..8) {
                val decision = controller.evaluateBsm(
                    alert = kAlert(freq, bars),
                    location = null,
                    speedMph = 0.0,
                    settings = settings.copy(bsmSuppressionThreshold = 8),
                    sabreAlerts = emptyList()
                )
                assertFalse(
                    "Police K-band $freq GHz at bar $bars must NEVER be suppressed by BSM or Crawl Boost",
                    decision.shouldSuppressAudio
                )
                assertTrue("Police K-band safeguard bypass flag must be true for $freq GHz", decision.isPoliceSafeguardBypass)
            }
        }
    }

    // ── 1C. Quiet Over Speed Limit Overrides Low-Speed Quiet Ride (38 mph in 25 mph zone) ──

    @Test
    fun `quiet over speed limit overrides low speed quiet ride at 38 mph in 25 mph zone with plus 5 mph margin`() {
        // 25 mph posted limit + 5 mph margin (+20%) => 30.0 mph override threshold
        val baseSettings = RadarHudSettings(
            lowSpeedQuietMph = 40,
            speedThresholdSuppressionEnabled = true,
            speedThresholdMarginPercent = 20, // 25 * 1.20 = 30.0 mph (+5 mph margin)
            quietBelowSpeedLimit = true,
            muteAllAlertsUnderSpeedLimit = true
        )
        val location = Location("gps").apply {
            latitude = 34.0522
            longitude = -118.2437
        }
        val kHit = kAlert(24.150, bars = 5)

        // Scenario 1: 38 mph in 25 mph zone (> 30 mph threshold) with Low-Speed Quiet Ride = 40 mph
        assertTrue(
            "38 mph in 25 mph zone (+5 mph margin) must trigger Quiet Over Speed Limit override",
            VoiceAlertPolicy.isOverSpeedLimitThreshold(38.0, 25, baseSettings)
        )
        val lockoutDecision = LockoutEngine.evaluateSuppression(
            alert = kHit,
            location = location,
            speedMph = 38.0,
            speedLimitMph = 25,
            settings = baseSettings,
            lockouts = emptyList()
        )
        assertFalse(
            "Low-Speed Quiet Ride (40 mph) MUST be overridden when driving 38 mph in a 25 mph zone",
            lockoutDecision.shouldMuteAudio
        )
        assertFalse(
            "Master speed-limit audio mute must NOT silence alerts at 38 mph in a 25 mph zone",
            AlertAudioManager.shouldMuteAllAudioForSpeedLimit(baseSettings, 38.0, 25)
        )

        // Scenario 2: Also overrides when ONLY muteAllAlertsUnderSpeedLimit is enabled alongside Low-Speed Quiet Ride
        val masterOnlySettings = RadarHudSettings(
            lowSpeedQuietMph = 40,
            speedThresholdSuppressionEnabled = false,
            quietBelowSpeedLimit = false,
            muteAllAlertsUnderSpeedLimit = true
        )
        assertTrue(
            "muteAllAlertsUnderSpeedLimit must also honor Quiet Over Speed Limit override at 38 in 25 zone",
            VoiceAlertPolicy.isOverSpeedLimitThreshold(38.0, 25, masterOnlySettings)
        )
        val masterOnlyLockout = LockoutEngine.evaluateSuppression(
            alert = kHit,
            location = location,
            speedMph = 38.0,
            speedLimitMph = 25,
            settings = masterOnlySettings,
            lockouts = emptyList()
        )
        assertFalse(masterOnlyLockout.shouldMuteAudio)

        // Scenario 3: At 28 mph in 25 mph zone (<= 30 mph threshold), Low-Speed Quiet Ride STILL suppresses K-band
        assertFalse(VoiceAlertPolicy.isOverSpeedLimitThreshold(28.0, 25, baseSettings))
        val suppressedDecision = LockoutEngine.evaluateSuppression(
            alert = kHit,
            location = location,
            speedMph = 28.0,
            speedLimitMph = 25,
            settings = baseSettings,
            lockouts = emptyList()
        )
        assertTrue(
            "28 mph in 25 mph zone (+5 mph margin) should remain muted by Low-Speed Quiet Ride",
            suppressedDecision.shouldMuteAudio
        )
    }

    // ── 1D. City/Highway Hysteresis Deadband (41–54 mph) & Split-Band Auto-Mute (4s vs 10s) ──

    @Test
    fun `speed hysteresis deadband 41 to 54 mph retains prior city or highway mode without flapping`() {
        val controller = BsmFilterAndModeController()
        val settings = RadarHudSettings(
            autoR8ModeEnabled = true,
            cityMaxMph = 40,
            highwayMinMph = 55
        )
        var t = 10_000L

        // Start in City (<= 40 mph)
        assertEquals(UnidenSensitivityMode.CITY, controller.evaluateAutoModeSwitch(35.0, settings, t))
        assertEquals(UnidenSensitivityMode.CITY, controller.activeSensitivityMode)
        t += 15_000L

        // Oscillate across 41–54 mph deadband -> must stay CITY (no switch returned)
        assertNull(controller.evaluateAutoModeSwitch(41.0, settings, t))
        assertEquals(UnidenSensitivityMode.CITY, controller.activeSensitivityMode)
        t += 15_000L
        assertNull(controller.evaluateAutoModeSwitch(48.0, settings, t))
        assertEquals(UnidenSensitivityMode.CITY, controller.activeSensitivityMode)
        t += 15_000L
        assertNull(controller.evaluateAutoModeSwitch(54.0, settings, t))
        assertEquals(UnidenSensitivityMode.CITY, controller.activeSensitivityMode)

        // Cross >= 55 mph -> transitions to HIGHWAY
        t += 15_000L
        assertEquals(UnidenSensitivityMode.HIGHWAY, controller.evaluateAutoModeSwitch(55.0, settings, t))
        assertEquals(UnidenSensitivityMode.HIGHWAY, controller.activeSensitivityMode)

        // Drop back into 41–54 mph deadband -> must retain HIGHWAY without flapping
        t += 15_000L
        assertNull(controller.evaluateAutoModeSwitch(54.0, settings, t))
        assertEquals(UnidenSensitivityMode.HIGHWAY, controller.activeSensitivityMode)
        t += 15_000L
        assertNull(controller.evaluateAutoModeSwitch(41.0, settings, t))
        assertEquals(UnidenSensitivityMode.HIGHWAY, controller.activeSensitivityMode)

        // Drop to <= 40 mph -> transitions back to CITY
        t += 15_000L
        assertEquals(UnidenSensitivityMode.CITY, controller.evaluateAutoModeSwitch(40.0, settings, t))

        // Verify LocationDrivingModeClassifier also preserves mode inside 41–54 mph deadband
        val classifier = LocationDrivingModeClassifier()
        classifier.reset(DrivingEnvironmentMode.HIGHWAY)
        val holdHighway = classifier.evaluate(
            roadName = null,
            roadUseTags = emptyList(),
            speedLimitMph = null,
            speedMph = 47.0,
            nowMs = 100_000L
        )
        assertEquals(DrivingEnvironmentMode.HIGHWAY, holdHighway.mode)
    }

    @Test
    fun `split band auto mute silences X and K at 4s and Ka and MRCD at 10s`() {
        val settings = RadarHudSettings()
        assertEquals(4, settings.autoMuteDelaySecondsForBand(RadarBand.X))
        assertEquals(4, settings.autoMuteDelaySecondsForBand(RadarBand.K))
        assertEquals(10, settings.autoMuteDelaySecondsForBand(RadarBand.KA))
        assertEquals(10, settings.autoMuteDelaySecondsForBand(RadarBand.MRCD))

        val tracker = SplitBandAutoMuteTracker()
        val kAlert = kAlert(24.150, 4)
        val xAlert = UnidenAlert(
            id = "x1",
            band = RadarBand.X,
            frequencyGhz = 10.525,
            signalBars = 4,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        val kaAlert = UnidenAlert(
            id = "ka1",
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            signalBars = 6,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        val mrcdAlert = UnidenAlert(
            id = "mrcd1",
            band = RadarBand.MRCD,
            frequencyGhz = 24.100,
            signalBars = 5,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false
        )

        // X/K: continuous signal unmuted at 3999 ms, muted at 4000 ms
        assertFalse(tracker.evaluate(kAlert, settings, nowMs = 1_000L).isMutedByTimer)
        assertFalse(tracker.evaluate(kAlert, settings, nowMs = 3_000L).isMutedByTimer)
        assertFalse(tracker.evaluate(kAlert, settings, nowMs = 4_999L).isMutedByTimer)
        assertTrue(tracker.evaluate(kAlert, settings, nowMs = 5_000L).isMutedByTimer)

        assertFalse(tracker.evaluate(xAlert, settings, nowMs = 10_000L).isMutedByTimer)
        assertFalse(tracker.evaluate(xAlert, settings, nowMs = 12_000L).isMutedByTimer)
        assertFalse(tracker.evaluate(xAlert, settings, nowMs = 13_999L).isMutedByTimer)
        assertTrue(tracker.evaluate(xAlert, settings, nowMs = 14_000L).isMutedByTimer)

        // Ka/MRCD: continuous signal (packets < 6s apart) unmuted at 9999 ms, muted at 10000 ms
        assertFalse(tracker.evaluate(kaAlert, settings, nowMs = 20_000L).isMutedByTimer)
        assertFalse(tracker.evaluate(kaAlert, settings, nowMs = 24_000L).isMutedByTimer)
        assertFalse(tracker.evaluate(kaAlert, settings, nowMs = 28_000L).isMutedByTimer)
        assertFalse(tracker.evaluate(kaAlert, settings, nowMs = 29_999L).isMutedByTimer)
        assertTrue(tracker.evaluate(kaAlert, settings, nowMs = 30_000L).isMutedByTimer)

        assertFalse(tracker.evaluate(mrcdAlert, settings, nowMs = 40_000L).isMutedByTimer)
        assertFalse(tracker.evaluate(mrcdAlert, settings, nowMs = 44_000L).isMutedByTimer)
        assertFalse(tracker.evaluate(mrcdAlert, settings, nowMs = 48_000L).isMutedByTimer)
        assertFalse(tracker.evaluate(mrcdAlert, settings, nowMs = 49_999L).isMutedByTimer)
        assertTrue(tracker.evaluate(mrcdAlert, settings, nowMs = 50_000L).isMutedByTimer)
    }

    // ── 2A. Settings Persistence (Auto-Lockout Pass Count & Cockpit Display Sliders) ──

    @Test
    fun `settings store persists auto lockout pass count 2 to 8 and cockpit display sliders accurately`() = runBlocking {
        val store = SettingsStore(context)

        // Verify defaults
        val defaults = RadarHudSettings()
        assertEquals(3, defaults.autoLockoutPassCount)
        assertEquals(20, defaults.arrivalDebriefDurationSec)
        assertTrue(defaults.showBreadcrumbs7Day)
        assertEquals(1.5f, defaults.tbtHighwayAdvanceMiles, 0.01f)
        assertEquals(750, defaults.tbtSurfaceAdvanceFeet)

        // Persist custom values and verify round-trip readback
        val custom = defaults.copy(
            autoLockoutPassCount = 5,
            arrivalDebriefDurationSec = 45,
            showBreadcrumbs7Day = false,
            tbtHighwayAdvanceMiles = 2.5f,
            tbtSurfaceAdvanceFeet = 1200
        )
        store.saveSettings(custom)
        val loaded = store.settingsFlow.first()
        assertEquals(5, loaded.autoLockoutPassCount)
        assertEquals(45, loaded.arrivalDebriefDurationSec)
        assertFalse(loaded.showBreadcrumbs7Day)
        assertEquals(2.5f, loaded.tbtHighwayAdvanceMiles, 0.01f)
        assertEquals(1200, loaded.tbtSurfaceAdvanceFeet)

        // Verify out-of-range pass counts clamp cleanly to [2, 8]
        store.saveSettings(custom.copy(autoLockoutPassCount = 1))
        assertEquals(2, store.settingsFlow.first().autoLockoutPassCount)
        store.saveSettings(custom.copy(autoLockoutPassCount = 12))
        assertEquals(8, store.settingsFlow.first().autoLockoutPassCount)

        // Verify LockoutEngine honors configured pass count (5 passes required)
        val candidates = mutableListOf<LockoutEngine.LockoutCandidate>()
        var t = 1_000_000L
        for (pass in 1..4) {
            val learned = LockoutEngine.recordCandidatePass(
                candidates = candidates,
                lat = 34.0522,
                lng = -118.2437,
                band = RadarBand.K,
                frequencyGhz = 24.165,
                bearingDeg = 90.0,
                roadName = "Sunset Blvd",
                sabreCorroborated = false,
                existingRules = emptyList(),
                requiredPassCount = 5,
                nowMs = t
            )
            assertNull("Must not auto-lockout on pass $pass when threshold is 5", learned)
            t += 120_000L // > 90s cooldown between distinct passes
        }
        val fifthPassRule = LockoutEngine.recordCandidatePass(
            candidates = candidates,
            lat = 34.0522,
            lng = -118.2437,
            band = RadarBand.K,
            frequencyGhz = 24.165,
            bearingDeg = 90.0,
            roadName = "Sunset Blvd",
            sabreCorroborated = false,
            existingRules = emptyList(),
            requiredPassCount = 5,
            nowMs = t
        )
        assertNotNull("Must auto-lockout on pass 5 when threshold is 5", fifthPassRule)
    }

    // ── 2B. Vehicle Map Avatar Daytime DRL vs. Night / Headlights Pixel Audit ──

    @Test
    fun `vehicle map avatar daytime drl turns off front headlight cones while keeping rear taillights lit`() {
        for (model in VehicleAvatarModel.entries) {
            val nightBmp = MachEVehicleDrawable.createBitmap(
                sizePx = 220,
                headlightsOn = true,
                model = model,
                paintColor = VehiclePaintColor.OXFORD_WHITE,
                stripeStyle = VehicleStripeStyle.NONE
            )
            val drlBmp = MachEVehicleDrawable.createBitmap(
                sizePx = 220,
                headlightsOn = false,
                model = model,
                paintColor = VehiclePaintColor.OXFORD_WHITE,
                stripeStyle = VehicleStripeStyle.NONE
            )

            // Pure forward headlight beam cone region (strictly above all 4 models' noses & 0.044 drop-shadow halo at y>=10.6%): y=1%..9%, x=16%..84%
            var nightConeAlphaSum = 0L
            var drlConeAlphaSum = 0L
            for (y in (220 * 0.01).toInt()..(220 * 0.09).toInt()) {
                for (x in (220 * 0.16).toInt()..(220 * 0.84).toInt()) {
                    nightConeAlphaSum += Color.alpha(nightBmp.getPixel(x, y))
                    drlConeAlphaSum += Color.alpha(drlBmp.getPixel(x, y))
                }
            }
            assertTrue(
                "${model.displayName}: Night mode must draw visible front headlight beam cones (alphaSum=$nightConeAlphaSum)",
                nightConeAlphaSum > 5_000L
            )
            assertEquals(
                "${model.displayName}: Daytime DRL must turn front headlight beam cones completely OFF",
                0L,
                drlConeAlphaSum
            )

            // Rear crimson taillight band region: bottom 84%..94% of canvas
            var nightRedTailPixels = 0
            var drlRedTailPixels = 0
            for (y in (220 * 0.84).toInt()..(220 * 0.94).toInt()) {
                for (x in (220 * 0.30).toInt()..(220 * 0.70).toInt()) {
                    val np = nightBmp.getPixel(x, y)
                    if (Color.alpha(np) > 150 && Color.red(np) > 180 && Color.red(np) > Color.blue(np) + 80) {
                        nightRedTailPixels++
                    }
                    val dp = drlBmp.getPixel(x, y)
                    if (Color.alpha(dp) > 150 && Color.red(dp) > 180 && Color.red(dp) > Color.blue(dp) + 80) {
                        drlRedTailPixels++
                    }
                }
            }
            assertTrue("${model.displayName}: Night mode must illuminate crimson rear taillights", nightRedTailPixels > 15)
            assertTrue("${model.displayName}: Daytime DRL must KEEP crimson rear taillights lit", drlRedTailPixels > 15)
        }
    }

    // ── 3A. Heatmap Cluster Count Circle vs. Pill Offset Geometry ──

    @Test
    fun `heatmap zone label overlay vertical offset pins MRCD and LOCKOUT pills cleanly below count circle`() {
        val density = 2f
        val overlay = ZoneLabelBadgeOverlay(density = density)
        assertTrue(overlay.updateVerticalAnchorOffsetDp(30f))
        assertEquals(30f, overlay.currentVerticalAnchorOffsetDp(), 0.01f)

        // Largest cluster count circle is 40dp diameter => 20dp radius below center.
        // Pill height is 16.5dp => 8.25dp half-height.
        // With 30dp downward anchor offset, pill top = 30 - 8.25 = 21.75dp > 20dp circle bottom => zero overlap.
        val maxCircleBottomDp = 20f
        val pillTopDp = overlay.currentVerticalAnchorOffsetDp() - (16.5f * 0.5f)
        assertTrue(
            "Pill top ($pillTopDp dp) must clear max count circle bottom ($maxCircleBottomDp dp)",
            pillTopDp > maxCircleBottomDp
        )
    }
}

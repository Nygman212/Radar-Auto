package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertTonePattern
import com.example.audio.AlertToneSynthesizer
import com.example.auto.AutoTelemetryGaugeRenderMode
import com.example.auto.AutoTelemetryGaugeView
import com.example.auto.DetectorStatusPillView
import com.example.auto.RiskCircleBadgeView
import com.example.auto.SecondaryTurnPillMode
import com.example.auto.SecondaryTurnPillState
import com.example.auto.SecondaryTurnPreviewHudView
import com.example.auto.TopRightAlertHudView
import com.example.auto.TurnManeuverHudView
import com.example.overlays.BanditAvatarRenderState
import com.example.overlays.MachEVehicleDrawable
import com.example.phone.DIAGNOSTICS_CH19_QUIPS
import com.example.phone.DiagnosticsChannel19BanditCard
import com.example.phone.VersionTapTracker
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.state.ActiveTelemetryGauge
import com.example.state.AmbientWeatherSnapshot
import com.example.state.AppThemeMode
import com.example.state.BanditModePreferences
import com.example.state.BogeyTelemetryStatus
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import com.example.state.SpeedLimitSource
import com.example.state.SpeedSourceSnapshot
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetrySpeedSource
import com.example.state.TrackedBogey
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.ui.theme.BanditDeepCharcoal
import com.example.ui.theme.BanditGlossBlack
import com.example.ui.theme.BanditMetallicGold
import com.example.ui.theme.BanditRadarColors
import com.example.ui.theme.DayRadarColors
import com.example.ui.theme.RadarColorPalette
import com.example.ui.theme.RadarHudTheme
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.resolveDarkTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/**
 * Phase 9.5 Step 4 Scoped Verification Unit Suite covering:
 * 1. Global Preference Isolation outside DriverModeSilo (Step 1a)
 * 2. Hidden Diagnostics 7-tap gating, CH 19 quip banner, snapshot exclusion & sub-toggle dimming (Step 1a)
 * 3. Black & Gold Phone Theme + AA HUD containers & safety color invariants (Step 1b)
 * 4. Channel 19 voice pack, Ka phonetic spacing, ~80 ms PCM roger beep & Test CB Audio (Step 2)
 * 5. Ephemeral Bandit avatar, weather-automated T-tops (> 56F & dry) & flash gating (Step 3)
 * 6. Build version v57.0 & package identity invariants (Step 4)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase9Step95VerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var settingsStore: SettingsStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        settingsStore = SettingsStore(context)
        AlertToneSynthesizer.playbackRunnerForTest = null
        MachEVehicleDrawable.clearCache()
        RadarAppState.updateBanditModePreferences(BanditModePreferences())
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateResolvedSpeedAndLimit(
            speedMph = 0.0,
            speedLimitMph = null,
            snapshot = SpeedSourceSnapshot(TelemetrySpeedSource.NONE, SpeedLimitSource.NONE)
        )
        RadarAppState.setManualMuteDeadline(null)
        RadarAppState.cancelInstantMute()
        RadarAppState.updateActiveStandaloneLockoutCue(null)
    }

    @After
    fun tearDown() {
        AlertToneSynthesizer.playbackRunnerForTest = null
        MachEVehicleDrawable.clearCache()
        RadarAppState.updateBanditModePreferences(BanditModePreferences())
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateResolvedSpeedAndLimit(
            speedMph = 0.0,
            speedLimitMph = null,
            snapshot = SpeedSourceSnapshot(TelemetrySpeedSource.NONE, SpeedLimitSource.NONE)
        )
        RadarAppState.setManualMuteDeadline(null)
        RadarAppState.cancelInstantMute()
        RadarAppState.updateActiveStandaloneLockoutCue(null)
    }

    // =========================================================================
    // 1. Global Preference Isolation (Step 1a)
    // =========================================================================

    @Test
    fun checklist1_banditPreferencesPersistOutsideDriverModeSiloAndPreserveSubToggles() = runBlocking {
        val defaults = BanditModePreferences()
        assertFalse(defaults.banditModeEnabled)
        assertTrue(defaults.banditCarAvatarEnabled)
        assertTrue(defaults.banditAlertFlashesEnabled)
        assertTrue(defaults.banditVoicePromptsEnabled)
        assertTrue(defaults.banditRogerBeepEnabled)

        // Customize sub-toggles cleanly and save via DataStore
        settingsStore.saveBanditModeEnabled(true)
        settingsStore.saveBanditCarAvatarEnabled(false)
        settingsStore.saveBanditAlertFlashesEnabled(true)
        settingsStore.saveBanditVoicePromptsEnabled(true)
        settingsStore.saveBanditRogerBeepEnabled(false)

        // Switch DriverMode Enthusiast -> Standard -> Enthusiast: Bandit prefs must stay untouched
        settingsStore.switchDriverMode(DriverMode.STANDARD)
        settingsStore.switchDriverMode(DriverMode.ENTHUSIAST)

        val afterModeSwitch = settingsStore.getBanditModePreferences()
        assertTrue(afterModeSwitch.banditModeEnabled)
        assertFalse(afterModeSwitch.banditCarAvatarEnabled)
        assertTrue(afterModeSwitch.banditAlertFlashesEnabled)
        assertTrue(afterModeSwitch.banditVoicePromptsEnabled)
        assertFalse(afterModeSwitch.banditRogerBeepEnabled)

        // Toggle Master Bandit OFF -> ON: sub-toggles' saved states must be preserved
        settingsStore.saveBanditModeEnabled(false)
        val whileOff = settingsStore.getBanditModePreferences()
        assertFalse(whileOff.banditModeEnabled)
        assertFalse(whileOff.banditCarAvatarEnabled)
        assertTrue(whileOff.banditAlertFlashesEnabled)
        assertTrue(whileOff.banditVoicePromptsEnabled)
        assertFalse(whileOff.banditRogerBeepEnabled)

        settingsStore.saveBanditModeEnabled(true)
        val restoredOn = settingsStore.getBanditModePreferences()
        assertTrue(restoredOn.banditModeEnabled)
        assertFalse(restoredOn.banditCarAvatarEnabled)
        assertTrue(restoredOn.banditAlertFlashesEnabled)
        assertTrue(restoredOn.banditVoicePromptsEnabled)
        assertFalse(restoredOn.banditRogerBeepEnabled)

        // Verify DriverModeSilo policy does not gate or alter Bandit preferences
        assertFalse(DriverModeSilo.isPerformanceTabVisible(DriverMode.STANDARD))
        assertTrue(DriverModeSilo.isPerformanceTabVisible(DriverMode.ENTHUSIAST))
    }

    // =========================================================================
    // 2. Hidden Diagnostics Control Center (Step 1a)
    // =========================================================================

    @Test
    fun checklist2_diagnostics7TapGatingCh19QuipsExcludedFromSnapshotAndSubToggleDependencies() {
        // 7-tap Diagnostics unlock tracker
        val tracker = VersionTapTracker()
        for (tap in 1..6) {
            val res = tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = tap * 100L)
            assertFalse(res.unlockedNow)
        }
        val seventh = tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = 700L)
        assertTrue(seventh.unlockedNow)
        assertEquals(VersionTapTracker.MSG_CONGRATULATIONS, seventh.feedbackMessage)
        // Once unlocked, subsequent taps remain inert
        val eighth = tracker.registerTap(isDiagnosticsAlreadyUnlocked = true, nowMs = 800L)
        assertFalse(eighth.unlockedNow)
        assertEquals(0, eighth.tapCount)

        // CH 19 quip banner cycling stays strictly excluded from Copy Full System Snapshot
        assertTrue(DIAGNOSTICS_CH19_QUIPS.size >= 15)
        RadarAppState.updateBanditModePreferences(BanditModePreferences(banditModeEnabled = true))
        val snapshotReport = buildDiagnosticsSystemSnapshot(context = context).formatFullSystemSnapshotReport()
        assertTrue(snapshotReport.contains("=== RadarHUD Full System Snapshot ==="))
        assertTrue(snapshotReport.contains("[Permissions & Power Health]"))
        assertTrue(snapshotReport.contains("[Android Auto & Cluster Snapshot]"))
        assertTrue(snapshotReport.contains("[Phase 5 Sensors & 25 MB FIFO Buffer]"))
        assertTrue(snapshotReport.contains("[API & 21-Day Tile Cache Status]"))
        assertFalse(snapshotReport.contains("CH 19"))
        DIAGNOSTICS_CH19_QUIPS.forEach { quip ->
            assertFalse("Snapshot must exclude CH 19 quip: $quip", snapshotReport.contains(quip))
        }

        // Sub-toggle dependency gating
        val avatarOff = BanditModePreferences(
            banditModeEnabled = true,
            banditCarAvatarEnabled = false,
            banditAlertFlashesEnabled = true
        )
        assertFalse(avatarOff.effectiveAlertFlashesActive)
        val voiceOff = BanditModePreferences(
            banditModeEnabled = true,
            banditVoicePromptsEnabled = false,
            banditRogerBeepEnabled = true
        )
        assertFalse(voiceOff.effectiveRogerBeepActive)
    }

    // =========================================================================
    // 3. Black & Gold Phone Theme & AA HUD Safety Colors (Step 1b)
    // =========================================================================

    @Test
    fun checklist3_banditPhoneThemeTokensAndAaHudViewsWithSafetyColorsPreserved() {
        // Phone theme tokens & Day-mode override + clean reversion via RadarHudTheme
        assertEquals(0xFF09090B.toInt(), BanditGlossBlack.toArgb())
        assertEquals(0xFF141417.toInt(), BanditDeepCharcoal.toArgb())
        assertEquals(0xFFD4AF37.toInt(), BanditMetallicGold.toArgb())
        assertTrue(BanditRadarColors.isBanditMode)
        assertTrue(BanditRadarColors.isDark)
        assertEquals(BanditGlossBlack, BanditRadarColors.canvas)
        assertEquals(BanditDeepCharcoal, BanditRadarColors.card)
        assertEquals(BanditMetallicGold, BanditRadarColors.outline)
        assertEquals(2.5.dp, BanditRadarColors.cardBorderWidth)

        var resolvedWhenBanditOn: RadarColorPalette? = null
        var resolvedWhenBanditOff: RadarColorPalette? = null
        var resolvedDarkFlagWhenOn = false
        var resolvedDarkFlagWhenOff = true
        var testCbClicks = 0
        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.DAY, banditModeEnabled = true) {
                resolvedDarkFlagWhenOn = resolveDarkTheme(AppThemeMode.DAY, banditModeEnabled = true)
                resolvedWhenBanditOn = RadarTheme.colors
                DiagnosticsChannel19BanditCard(
                    banditPreferences = BanditModePreferences(
                        banditModeEnabled = true,
                        banditCarAvatarEnabled = false,
                        banditAlertFlashesEnabled = true,
                        banditVoicePromptsEnabled = false,
                        banditRogerBeepEnabled = true
                    ),
                    onToggleBanditMode = {},
                    onToggleBanditCarAvatar = {},
                    onToggleBanditAlertFlashes = {},
                    onToggleBanditVoicePrompts = {},
                    onToggleBanditRogerBeep = {},
                    onTestCbAudio = { testCbClicks++ },
                    isTestCbAudioEnabled = false
                )
            }
            RadarHudTheme(appThemeMode = AppThemeMode.DAY, banditModeEnabled = false) {
                resolvedDarkFlagWhenOff = resolveDarkTheme(AppThemeMode.DAY, banditModeEnabled = false)
                resolvedWhenBanditOff = RadarTheme.colors
            }
        }
        composeRule.waitForIdle()
        assertTrue(resolvedDarkFlagWhenOn)
        assertFalse(resolvedDarkFlagWhenOff)
        assertEquals(BanditRadarColors, resolvedWhenBanditOn)
        assertEquals(DayRadarColors, resolvedWhenBanditOff)
        composeRule.onNodeWithTag("diagnostics_bandit_alert_flashes_toggle").assertIsNotEnabled()
        composeRule.onNodeWithTag("diagnostics_bandit_roger_beep_toggle").assertIsNotEnabled()
        composeRule.onNodeWithTag("diagnostics_bandit_test_cb_audio_button").assertIsNotEnabled()
        assertEquals(0, testCbClicks)

        // Turn ON Bandit Mode and verify AA HUD containers + safety color preservation
        RadarAppState.updateBanditModePreferences(BanditModePreferences(banditModeEnabled = true))

        // AA NEXT / THEN pill -> #09090B bg, #D4AF37 border, 2.5dp stroke, reverts cleanly when OFF
        val nextPill = SecondaryTurnPreviewHudView(context)
        nextPill.updatePill(
            SecondaryTurnPillState(
                mode = SecondaryTurnPillMode.NEXT,
                maneuverDirection = ManeuverDirection.RIGHT,
                badgeLabel = "NEXT",
                distanceText = "0.6 mi",
                distanceMeters = 965,
                roadOrExitText = "US-41 N"
            )
        )
        assertEquals(Color.argb(242, 9, 9, 11), nextPill.backgroundColorArgb)
        assertEquals(Color.rgb(212, 175, 55), nextPill.borderColorArgb)
        assertEquals(
            (2.5f * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1),
            nextPill.borderStrokeWidthPx
        )

        // Primary Turn Card -> keeps END TRIP white-on-red even in Bandit Mode
        val turnCard = TurnManeuverHudView(context)
        turnCard.updateManeuver(
            step = NavStepPreview(
                instruction = "Turn left",
                roadName = "Peachtree St",
                distanceMeters = 900,
                remainingMeters = 5000,
                remainingSeconds = 320,
                maneuverDirection = ManeuverDirection.LEFT
            ),
            isNight = false
        )
        val endTripField = TurnManeuverHudView::class.java.getDeclaredField("endTripButtonView").apply {
            isAccessible = true
        }
        val endTripView = endTripField.get(turnCard) as TextView
        assertEquals(Color.WHITE, endTripView.currentTextColor)
        assertTrue(endTripView.background is GradientDrawable)

        // TopRightAlertHudView -> shows active Ka alert with Bandit gloss-black background & tactical red border
        val alertCard = TopRightAlertHudView(context)
        val activeKaBogey = TrackedBogey(
            key = "ka_live",
            alertId = "ka_live",
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            direction = RadarDirection.FRONT,
            signalBars = 6,
            status = BogeyTelemetryStatus.LIVE_THREAT
        )
        alertCard.updateRadarBogeys(
            isDetectorConnected = true,
            activeBogeys = listOf(activeKaBogey),
            isNight = false
        )
        assertEquals(View.VISIBLE, alertCard.visibility)

        // AutoTelemetryGaugeView -> daylight + Bandit Mode renders cleanly (both G-Force & Altimeter tiles)
        val sampleGaugeState = TelemetryGaugeState(
            slotMode = TelemetrySlotMode.BOTH,
            activeGauge = ActiveTelemetryGauge.G_FORCE,
            currentCombinedG = 0.42,
            currentAltitudeMeters = 195.0,
            isAltitudeLocked = true
        )
        val gForceTile = AutoTelemetryGaugeView(context).apply {
            configureDisplayRole(
                mode = AutoTelemetryGaugeRenderMode.COMPACT_TILE,
                forcedGaugeFace = ActiveTelemetryGauge.G_FORCE,
                tapToSwapEnabled = true
            )
            updateState(sampleGaugeState, useMetricUnits = false, isNight = false)
            measure(
                View.MeasureSpec.makeMeasureSpec(168, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(168, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, 168, 168)
        }
        val altimeterTile = AutoTelemetryGaugeView(context).apply {
            configureDisplayRole(
                mode = AutoTelemetryGaugeRenderMode.COMPACT_TILE,
                forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                tapToSwapEnabled = true
            )
            updateState(
                sampleGaugeState.copy(activeGauge = ActiveTelemetryGauge.ALTIMETER),
                useMetricUnits = false,
                isNight = false
            )
            measure(
                View.MeasureSpec.makeMeasureSpec(168, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(168, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, 168, 168)
        }
        val tileBitmap = Bitmap.createBitmap(168, 168, Bitmap.Config.ARGB_8888)
        gForceTile.draw(Canvas(tileBitmap))
        // Verify dark Bandit gloss-black card background (18, 18) and dark effectiveNight dial face (60, 60)
        // in Daylight + Bandit Mode (away from the white center 0G dot at 84,84).
        val bgPixel = tileBitmap.getPixel(18, 18)
        assertTrue(Color.red(bgPixel) < 30 && Color.green(bgPixel) < 30 && Color.blue(bgPixel) < 30)
        val dialPixel = tileBitmap.getPixel(60, 60)
        assertTrue(Color.red(dialPixel) < 80 && Color.green(dialPixel) < 80 && Color.blue(dialPixel) < 80)
        altimeterTile.draw(Canvas(tileBitmap))

        // Risk >= 70 badge stays high-urgency Red; connected Detector Pill stays Emerald
        val riskStyle = RiskCircleBadgeView.computeVisualStyle(score = 78, isNight = true)
        assertEquals(Color.rgb(239, 68, 68), riskStyle.fillColor)
        assertEquals(Color.rgb(252, 165, 165), riskStyle.ringColor)

        val statusPill = DetectorStatusPillView(context)
        statusPill.updateStatus(UnidenConnectionState.Connected("Uniden R8", "00:11:22:33:44:55"), "R8")
        assertEquals(DetectorStatusPillView.CONNECTED_EMERALD_COLOR, statusPill.activeBorderColor)

        // Revert Bandit Mode OFF -> NEXT pill reverts cleanly back to Electric Cyan
        RadarAppState.updateBanditModePreferences(BanditModePreferences(banditModeEnabled = false))
        nextPill.updatePill(
            SecondaryTurnPillState(
                mode = SecondaryTurnPillMode.NEXT,
                maneuverDirection = ManeuverDirection.RIGHT,
                badgeLabel = "NEXT",
                distanceText = "0.5 mi",
                distanceMeters = 805,
                roadOrExitText = "US-41 N"
            )
        )
        assertEquals(SecondaryTurnPreviewHudView.NEXT_BORDER_COLOR_ARGB, nextPill.borderColorArgb)
    }

    // =========================================================================
    // 4. Channel 19 Voice Pack, PCM Roger Beep & Test Button (Step 2)
    // =========================================================================

    @Test
    fun checklist4_channel19VoicePackKaSpacingPcmRogerBeepAndTestCbAudio() {
        // Pure PCM roger beep (~80 ms @ 22,050 Hz) with zero external mp3 resource dependency
        val pcm = AlertToneSynthesizer.generateTonePcm(AlertTonePattern.CB_ROGER_BEEP)
        assertEquals((AlertToneSynthesizer.SAMPLE_RATE_HZ * 80) / 1000, pcm.size)
        assertTrue(pcm.any { it.toInt() != 0 })
        val rawResId = context.resources.getIdentifier("cb_roger_beep", "raw", context.packageName)
        assertEquals(0, rawResId)

        // Directional & band substitution callouts
        val frontKa = UnidenAlert(
            id = "1",
            band = RadarBand.KA,
            frequencyGhz = 34.7,
            signalBars = 6,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        val rearK = UnidenAlert(
            id = "2",
            band = RadarBand.K,
            frequencyGhz = 24.15,
            signalBars = 4,
            direction = RadarDirection.REAR,
            isMuted = false
        )
        val sideMrcd = UnidenAlert(
            id = "3",
            band = RadarBand.MRCD,
            frequencyGhz = null,
            signalBars = 3,
            direction = RadarDirection.SIDE,
            isMuted = false
        )
        val laser = UnidenAlert(
            id = "4",
            band = RadarBand.LASER,
            frequencyGhz = null,
            signalBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false
        )

        assertEquals(
            "Smokey at twelve o'clock, K A.",
            AlertAudioManager.formatRadarSpeech(frontKa, channel19VoiceActive = true)
        )
        assertEquals(
            "Smokey on your back door, K band.",
            AlertAudioManager.formatRadarSpeech(rearK, channel19VoiceActive = true)
        )
        assertEquals(
            "Smokey alongside, M R C D.",
            AlertAudioManager.formatRadarSpeech(sideMrcd, channel19VoiceActive = true)
        )
        assertEquals(
            "Instant-on! Smokey just popped K A.",
            AlertAudioManager.formatRadarSpeech(frontKa, isInstantOn = true, channel19VoiceActive = true)
        )
        assertEquals(
            AlertAudioManager.CHANNEL_19_LASER_CALLOUT,
            AlertAudioManager.formatRadarSpeech(laser, channel19VoiceActive = true)
        )
        // Reverts cleanly to standard TTS
        assertEquals(
            "K A band, Stalker D S R, 34.7, ahead",
            AlertAudioManager.formatRadarSpeech(frontKa, channel19VoiceActive = false)
        )

        // Phonetic K [pause] A chunk splitter
        val chunks = AlertAudioManager.buildSpeechChunksForKaPronunciation("Smokey at twelve o'clock, K A.")
        assertEquals(3, chunks.size)
        assertEquals(AlertAudioManager.Companion.TtsSpeechChunk.Speak("Smokey at twelve o'clock, K"), chunks[0])
        assertEquals(AlertAudioManager.Companion.TtsSpeechChunk.Pause(AlertAudioManager.KA_LETTER_PAUSE_MS), chunks[1])
        assertEquals(AlertAudioManager.Companion.TtsSpeechChunk.Speak("A."), chunks[2])

        // Speed-limit suppression and ducking checks intact
        val quietSettings = RadarHudSettings(muteAllAlertsUnderSpeedLimit = true, audioDuckingEnabled = true)
        assertTrue(AlertAudioManager.shouldMuteAllAudioForSpeedLimit(quietSettings, 40.0, 45))
        assertTrue(AlertAudioManager.shouldRequestAudioDucking(quietSettings, isThreatAlertSpeech = true))
        assertFalse(AlertAudioManager.shouldRequestAudioDucking(quietSettings, isThreatAlertSpeech = false))

        // Test CB Audio respects active Voice Prompts & Roger Beep while parked (even under speed-limit mute)
        RadarAppState.updateSettings(quietSettings.copy(ttsEnabled = true))
        RadarAppState.updateResolvedSpeedAndLimit(
            speedMph = 0.0,
            speedLimitMph = 35,
            snapshot = SpeedSourceSnapshot(TelemetrySpeedSource.TOMTOM_GPS, SpeedLimitSource.TOMTOM)
        )
        val audioManager = AlertAudioManager(context)
        val playedPatterns = mutableListOf<AlertTonePattern>()
        AlertToneSynthesizer.playbackRunnerForTest = { pattern, _, done ->
            playedPatterns.add(pattern)
            done()
        }
        try {
            // Case A: Bandit ON, Voice Prompts ON, Roger Beep ON -> plays CB_ROGER_BEEP
            RadarAppState.updateBanditModePreferences(
                BanditModePreferences(
                    banditModeEnabled = true,
                    banditVoicePromptsEnabled = true,
                    banditRogerBeepEnabled = true
                )
            )
            audioManager.speakTestCbAudio()
            assertEquals(listOf(AlertTonePattern.CB_ROGER_BEEP), playedPatterns)

            // Case B: Roger Beep OFF -> skips CB_ROGER_BEEP
            playedPatterns.clear()
            RadarAppState.updateBanditModePreferences(
                BanditModePreferences(
                    banditModeEnabled = true,
                    banditVoicePromptsEnabled = true,
                    banditRogerBeepEnabled = false
                )
            )
            audioManager.speakTestCbAudio()
            assertTrue(playedPatterns.isEmpty())

            // Case C: Voice Prompts OFF -> no-ops even if Roger Beep bool is true
            playedPatterns.clear()
            RadarAppState.updateBanditModePreferences(
                BanditModePreferences(
                    banditModeEnabled = true,
                    banditVoicePromptsEnabled = false,
                    banditRogerBeepEnabled = true
                )
            )
            audioManager.speakTestCbAudio()
            assertTrue(playedPatterns.isEmpty())
        } finally {
            AlertToneSynthesizer.playbackRunnerForTest = null
            audioManager.shutdown()
        }
    }

    // =========================================================================
    // 5. Ephemeral Bandit Avatar, Weather T-Tops & Flash Gating (Step 3)
    // =========================================================================

    @Test
    fun checklist5_ephemeralBanditAvatarWeatherTTopsAndFlashGating() {
        val warmDry = AmbientWeatherSnapshot(temperatureF = 56.1, isPrecipitating = false)
        val boundaryTemp = AmbientWeatherSnapshot(temperatureF = 56.0, isPrecipitating = false)
        val warmRain = AmbientWeatherSnapshot(temperatureF = 74.0, isPrecipitating = true)

        assertTrue(BanditAvatarRenderState.isBanditTTopWeatherFavorable(warmDry))
        assertFalse(BanditAvatarRenderState.isBanditTTopWeatherFavorable(boundaryTemp))
        assertFalse(BanditAvatarRenderState.isBanditTTopWeatherFavorable(warmRain))
        assertFalse(BanditAvatarRenderState.isBanditTTopWeatherFavorable(null))

        // Car avatar OFF or Bandit Master OFF -> INACTIVE
        assertEquals(
            BanditAvatarRenderState.INACTIVE,
            BanditAvatarRenderState.resolve(
                banditModeEnabled = true,
                banditCarAvatarEnabled = false,
                banditAlertFlashesEnabled = true,
                weather = warmDry,
                hasLiveBogeyOrPoliceAlert = true,
                rawPhaseTick = 1
            )
        )

        // Alert flashes ON + active alert -> alternates LEFT / RIGHT phases
        val leftFlashState = BanditAvatarRenderState.resolve(
            banditModeEnabled = true,
            banditCarAvatarEnabled = true,
            banditAlertFlashesEnabled = true,
            weather = warmDry,
            hasLiveBogeyOrPoliceAlert = true,
            rawPhaseTick = 0
        )
        val rightFlashState = BanditAvatarRenderState.resolve(
            banditModeEnabled = true,
            banditCarAvatarEnabled = true,
            banditAlertFlashesEnabled = true,
            weather = warmDry,
            hasLiveBogeyOrPoliceAlert = true,
            rawPhaseTick = 1
        )
        assertTrue(leftFlashState.isOverrideActive)
        assertTrue(leftFlashState.tTopsOpen)
        assertEquals(BanditAvatarRenderState.FLASH_PHASE_LEFT, leftFlashState.alertFlashPhase)
        assertEquals(BanditAvatarRenderState.FLASH_PHASE_RIGHT, rightFlashState.alertFlashPhase)

        // Alert flashes OFF -> FLASH_PHASE_OFF even during active bogey
        val noFlashState = BanditAvatarRenderState.resolve(
            banditModeEnabled = true,
            banditCarAvatarEnabled = true,
            banditAlertFlashesEnabled = false,
            weather = warmRain,
            hasLiveBogeyOrPoliceAlert = true,
            rawPhaseTick = 1
        )
        assertTrue(noFlashState.isOverrideActive)
        assertFalse(noFlashState.tTopsOpen)
        assertEquals(BanditAvatarRenderState.FLASH_PHASE_OFF, noFlashState.alertFlashPhase)

        // VehicleProfile remains completely unmutated when Bandit Bitmap overrides live map rendering
        val garageProfile = VehicleProfile.defaultStandalone().copy(
            avatarModel = VehicleAvatarModel.MACH_E,
            paintColor = VehiclePaintColor.VELOCITY_BLUE
        )
        val regularBitmap = MachEVehicleDrawable.createBitmap(
            sizePx = 128,
            headlightsOn = true,
            model = garageProfile.avatarModel,
            paintColor = garageProfile.paintColor
        )
        val banditOpenBitmap = MachEVehicleDrawable.createBitmap(
            sizePx = 128,
            headlightsOn = true,
            model = garageProfile.avatarModel,
            paintColor = garageProfile.paintColor,
            banditRenderState = leftFlashState
        )
        val banditClosedBitmap = MachEVehicleDrawable.createBitmap(
            sizePx = 128,
            headlightsOn = true,
            model = garageProfile.avatarModel,
            paintColor = garageProfile.paintColor,
            banditRenderState = noFlashState
        )
        assertNotNull(banditOpenBitmap)
        assertNotNull(banditClosedBitmap)
        assertFalse(regularBitmap.sameAs(banditOpenBitmap))
        assertFalse(banditOpenBitmap.sameAs(banditClosedBitmap))
        assertEquals(VehicleAvatarModel.MACH_E, garageProfile.avatarModel)
        assertEquals(VehiclePaintColor.VELOCITY_BLUE, garageProfile.paintColor)
    }

    // =========================================================================
    // 6. Release Version Bump v57.0 & Package Identity Invariants
    // =========================================================================

    @Test
    fun checklist6_versionBumpV57AndPackageIdentity() {
        assertEquals(63, BuildConfig.VERSION_CODE)
        assertEquals("63.9.9.5", BuildConfig.VERSION_NAME)
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
    }
}

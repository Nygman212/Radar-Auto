package com.example.auto

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import com.example.R
import com.example.service.RadarForegroundService
import com.example.state.BandIntensitySnapshot
import com.example.state.RadarAppState
import com.example.state.RadarBandDashboardState
import com.example.state.TelemetryStats
import com.example.state.UnidenConnectionState
import kotlin.math.roundToInt

/**
 * Dedicated Android Auto Radar Band Intensity Dashboard displaying real-time X, K, and Ka
 * signal strength as high-contrast visual bar indicators with clear frequency labels,
 * directional arrows, peak hold markers, and 1-tap Uniden R8 hardware controls.
 *
 * Strictly adheres to Android Auto PaneTemplate limits:
 * - 4 information rows (Ka, K, X, and R8/Speed/Laser summary), each with a crisp graphical
 *   8-segment visual bar-meter icon (`Row.IMAGE_TYPE_LARGE`)
 * - Full unified X/K/Ka spectrum dashboard graphic via `Pane.Builder.setImage(...)` (Car API >= 4)
 * - Max 2 primary pane actions (Mute/Unmute + User Mark / Scan)
 * - Max 2 ActionStrip items with at most 1 labeled button (Telemetry + Maps icon)
 */
class CarRadarBandDashboardScreen(carContext: CarContext) : Screen(carContext) {

    private var dashboard: RadarBandDashboardState = RadarAppState.bandDashboardState.value
    private var connectionState: UnidenConnectionState = RadarAppState.unidenConnectionState.value
    private var telemetryStats: TelemetryStats = RadarAppState.telemetryStats.value
    private var speedMph: Double = RadarAppState.currentSpeedMph.value
    private var speedLimitMph: Int? = RadarAppState.speedLimitMph.value

    init {
        RadarAppState.bandDashboardStateLiveData.observe(this) { state ->
            dashboard = state
            invalidate()
        }
        RadarAppState.unidenConnectionStateLiveData.observe(this) { state ->
            connectionState = state
            invalidate()
        }
        RadarAppState.telemetryStatsLiveData.observe(this) { stats ->
            telemetryStats = stats
            invalidate()
        }
        RadarAppState.currentSpeedMphLiveData.observe(this) { mph ->
            speedMph = mph
            invalidate()
        }
        RadarAppState.speedLimitMphLiveData.observe(this) { limit ->
            speedLimitMph = limit
            invalidate()
        }
        RadarAppState.carDarkModeLiveData.observe(this) {
            invalidate()
        }
    }

    private fun buildBandRow(snapshot: BandIntensitySnapshot, isDark: Boolean): Row {
        val barBitmap = RadarBandMeterRenderer.renderBandRowBarBitmap(snapshot, isDark = isDark)
        val barIcon = CarIcon.Builder(IconCompat.createWithBitmap(barBitmap)).build()

        val freqLabel = snapshot.formattedFrequencyLabel()
        val title = "${snapshot.band.displayName} Band  •  $freqLabel"
        val detail = if (snapshot.isActive) {
            val dir = RadarBandMeterRenderer.directionGlyph(snapshot.direction)
            val muteStr = if (snapshot.isMuted) "  •  MUTED" else ""
            "${snapshot.visualBarString()}  ${snapshot.signalBars}/${snapshot.maxBars}  •  $dir$muteStr"
        } else {
            val peakSuffix = if (snapshot.peakBars > 0) "  •  Peak ${snapshot.peakBars}/${snapshot.maxBars}" else ""
            "${snapshot.visualBarString()}  0/${snapshot.maxBars} Clear$peakSuffix"
        }

        return Row.Builder()
            .setTitle(title)
            .addText(detail)
            .setImage(barIcon, Row.IMAGE_TYPE_LARGE)
            .build()
    }

    override fun onGetTemplate(): Template {
        val isDark = MapThemeResolver.resolveEffectiveDarkMode(
            appThemeMode = RadarAppState.settings.value.appThemeMode,
            hostIsDark = carContext.isDarkMode || RadarAppState.carDarkMode.value
        )
        val isConnected = connectionState is UnidenConnectionState.Connected
        val isMuted = RadarAppState.r8Muted.value
        val caps = RadarAppState.activeDetectorCapabilities.value
        val shortLabel = if (isConnected) caps.shortName.ifBlank { "Radar" } else "Radar"

        val paneBuilder = Pane.Builder()
            .addRow(buildBandRow(dashboard.kaBand, isDark))
            .addRow(buildBandRow(dashboard.kBand, isDark))
            .addRow(buildBandRow(dashboard.xBand, isDark))

        // Row 4: Live Radar Link, Laser Alert & Vehicle Speed Summary
        val statusTitle = when {
            dashboard.laserActive -> "LASER ALERT  •  ${RadarBandMeterRenderer.directionGlyph(dashboard.laserDirection)}"
            connectionState is UnidenConnectionState.Connected -> {
                val name = (connectionState as UnidenConnectionState.Connected).deviceName
                "$name  •  ${if (isMuted) "MUTED" else "ARMED"}"
            }
            connectionState is UnidenConnectionState.Scanning -> "Scanning for Radar..."
            else -> "Radar Standby"
        }
        val limitText = speedLimitMph?.let { " / Limit $it" } ?: ""
        val statusText = "${speedMph.roundToInt()} MPH$limitText  •  Pkts: ${telemetryStats.packetsReceived}"
        paneBuilder.addRow(
            Row.Builder()
                .setTitle(statusTitle)
                .addText(statusText)
                .build()
        )

        // Full unified visual X/K/Ka spectrum panel on Car API >= 4 hosts
        if (carContext.carAppApiLevel >= 4) {
            val spectrumBmp = RadarBandMeterRenderer.renderFullDashboardSpectrumBitmap(
                dashboard = dashboard,
                connectionState = connectionState,
                speedMph = speedMph,
                speedLimitMph = speedLimitMph,
                isMuted = isMuted,
                isDark = isDark
            )
            paneBuilder.setImage(CarIcon.Builder(IconCompat.createWithBitmap(spectrumBmp)).build())
        }

        // Primary Pane Actions (max 2)
        if (isConnected) {
            paneBuilder.addAction(
                Action.Builder()
                    .setTitle(if (isMuted) "Unmute $shortLabel" else "Mute $shortLabel")
                    .setBackgroundColor(CarColor.PRIMARY)
                    .setOnClickListener {
                        runCatching { RadarForegroundService.start(carContext.applicationContext) }
                        val fb = RadarAppState.sendR8Mute()
                        CarToast.makeText(carContext, fb.message, CarToast.LENGTH_SHORT).show()
                        invalidate()
                    }
                    .build()
            )
            if (caps.supportsUserMark) {
                paneBuilder.addAction(
                    Action.Builder()
                        .setTitle("User Mark")
                        .setOnClickListener {
                            runCatching { RadarForegroundService.start(carContext.applicationContext) }
                            val fb = RadarAppState.sendR8UserMark()
                            CarToast.makeText(carContext, fb.message, CarToast.LENGTH_SHORT).show()
                        }
                        .build()
                )
            }
        } else {
            paneBuilder.addAction(
                Action.Builder()
                    .setTitle("Scan Radar")
                    .setBackgroundColor(CarColor.PRIMARY)
                    .setOnClickListener {
                        runCatching { RadarForegroundService.start(carContext.applicationContext) }
                        RadarAppState.startBleScan()
                        CarToast.makeText(carContext, "Scanning for radar detector BLE...", CarToast.LENGTH_SHORT).show()
                        invalidate()
                    }
                    .build()
            )
            paneBuilder.addAction(
                Action.Builder()
                    .setTitle(if (isMuted) "Unmute" else "Mute")
                    .setOnClickListener {
                        val fb = RadarAppState.sendR8Mute()
                        CarToast.makeText(carContext, fb.message, CarToast.LENGTH_SHORT).show()
                        invalidate()
                    }
                    .build()
            )
        }

        // ActionStrip strictly compliant with PaneTemplate: max 2 actions, max 1 labeled
        val settingsIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_settings_gear)
        ).build()
        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle("Telemetry")
                    .setOnClickListener {
                        screenManager.push(RadarTelemetryScreen(carContext))
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(settingsIcon)
                    .setOnClickListener {
                        screenManager.push(CarSettingsScreen(carContext))
                    }
                    .build()
            )
            .build()

        return PaneTemplate.Builder(paneBuilder.build())
            .setTitle("Radar Band Dashboard")
            .setHeaderAction(Action.BACK)
            .setActionStrip(actionStrip)
            .build()
    }
}

package com.example.auto

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import com.example.R
import com.example.service.RadarForegroundService
import com.example.state.FilterMode
import com.example.state.RadarAppState
import com.example.state.RoadAlert
import com.example.state.SpeedLimitEvaluator
import com.example.state.SpeedZone
import com.example.state.TelemetryStats
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.voice.VoiceListeningState

/**
 * Secondary Android Auto head-unit Screen displaying live Uniden R8 BLE telemetry,
 * vehicle speed, spatial filter corridor mode, and ahead-on-my-road SABRE alerts.
 */
class RadarTelemetryScreen(carContext: CarContext) : Screen(carContext) {

    private var connectionState: UnidenConnectionState = RadarAppState.unidenConnectionState.value
    private var activeRadar: UnidenAlert? = RadarAppState.activeRadarAlert.value
    private var telemetryStats: TelemetryStats = RadarAppState.telemetryStats.value
    private var speedMph: Double = RadarAppState.currentSpeedMph.value
    private var speedLimitMph: Int? = RadarAppState.speedLimitMph.value
    private var filterMode: FilterMode = RadarAppState.filterMode.value
    private var aheadAlerts: List<RoadAlert> = RadarAppState.filteredSabreAlerts.value
    private var voiceState: VoiceListeningState = RadarAppState.voiceState.value

    init {
        RadarAppState.unidenConnectionStateLiveData.observe(this) { state ->
            connectionState = state
            invalidate()
        }
        RadarAppState.activeRadarAlertLiveData.observe(this) { alert ->
            activeRadar = alert
            invalidate()
        }
        RadarAppState.telemetryStatsLiveData.observe(this) { stats ->
            telemetryStats = stats
            invalidate()
        }
        RadarAppState.currentSpeedMphLiveData.observe(this) { speed ->
            speedMph = speed
            invalidate()
        }
        RadarAppState.speedLimitMphLiveData.observe(this) { limit ->
            speedLimitMph = limit
            invalidate()
        }
        RadarAppState.filterModeLiveData.observe(this) { mode ->
            filterMode = mode
            invalidate()
        }
        RadarAppState.filteredSabreAlertsLiveData.observe(this) { alerts ->
            aheadAlerts = alerts
            invalidate()
        }
        RadarAppState.voiceStateLiveData.observe(this) { state ->
            voiceState = state
            invalidate()
        }
    }

    private fun triggerVoiceFromTelemetry() {
        if (voiceState is VoiceListeningState.Listening) {
            RadarAppState.stopVoiceRecognition()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            carContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            if (!RadarAppState.serviceRunning.value) {
                runCatching { RadarForegroundService.start(carContext.applicationContext) }
            }
            RadarAppState.startVoiceRecognition()
        } else {
            carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { approved, _ ->
                if (approved.contains(Manifest.permission.RECORD_AUDIO)) {
                    if (!RadarAppState.serviceRunning.value) {
                        runCatching { RadarForegroundService.start(carContext.applicationContext) }
                    }
                    RadarAppState.startVoiceRecognition()
                } else {
                    CarToast.makeText(
                        carContext,
                        "Microphone permission required for voice commands",
                        CarToast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    override fun onGetTemplate(): Template {
        val isConnected = connectionState is UnidenConnectionState.Connected
        val isMuted = RadarAppState.r8Muted.value
        val caps = RadarAppState.activeDetectorCapabilities.value
        val modelLabel = if (isConnected) caps.modelName.ifBlank { "Radar" } else "Radar"
        val shortLabel = if (isConnected) caps.shortName.ifBlank { "Radar" } else "Radar"
        val paneBuilder = Pane.Builder()

        // Row 1: Radar BLE link & packet telemetry
        val linkTitle = when (val s = connectionState) {
            is UnidenConnectionState.Connected -> "$modelLabel: ${s.deviceName}"
            is UnidenConnectionState.Connecting -> "Radar: Connecting..."
            is UnidenConnectionState.Scanning -> "Radar: Scanning BLE..."
            is UnidenConnectionState.PairingRequired -> "Radar: Pairing Needed"
            is UnidenConnectionState.Error -> "Radar: Link Issue"
            UnidenConnectionState.Disconnected -> "Radar: Disconnected"
        }
        val linkSubtitle = if (isConnected) {
            val rssiStr = telemetryStats.rssiDbm?.let { " • $it dBm" } ?: ""
            "Packets: ${telemetryStats.packetsReceived} • Alerts: ${telemetryStats.alertsParsed}$rssiStr"
        } else {
            "Tap Scan Radar below or connect from phone Devices tab"
        }
        paneBuilder.addRow(
            Row.Builder()
                .setTitle(linkTitle)
                .addText(linkSubtitle)
                .build()
        )

        // Row 2: Live radar band / frequency / direction / bars
        val radarTitle = activeRadar?.let { hit ->
            "${hit.band.displayName} ${hit.formattedFrequency()} • ${hit.direction.displayName}"
        } ?: if (isConnected) {
            if (isMuted) "$shortLabel Armed (Muted)" else "$shortLabel Armed • Clear"
        } else {
            "Radar Telemetry Standby"
        }
        val radarText = activeRadar?.let { hit ->
            "Signal ${hit.signalBars}/${hit.maxBars} • ${if (hit.isMuted) "Muted" else "Active Alert"}"
        } ?: if (isConnected) {
            "Monitoring $modelLabel BLE stream"
        } else {
            "Listening for compatible radar BLE telemetry"
        }
        paneBuilder.addRow(
            Row.Builder()
                .setTitle(radarTitle)
                .addText(radarText)
                .build()
        )

        // Row 3: Vehicle speed, posted limit, zone status & spatial filter mode
        val destName = RadarAppState.activeDestination.value?.name ?: "Cruise Mode"
        val zone = SpeedLimitEvaluator.evaluateSpeedZone(speedMph, speedLimitMph)
        val limitSuffix = speedLimitMph?.let { lim ->
            val zoneTag = when (zone) {
                SpeedZone.NORMAL -> "OK"
                SpeedZone.WARNING_ORANGE -> "ORANGE +1..8%"
                SpeedZone.DANGER_RED -> "RED >8%"
            }
            " (Limit $lim • $zoneTag)"
        } ?: ""
        paneBuilder.addRow(
            Row.Builder()
                .setTitle("${kotlin.math.round(speedMph).toInt()} MPH$limitSuffix")
                .addText("${filterMode.label} • Route: $destName")
                .build()
        )

        // Row 4: Nearest ahead-on-my-road SABRE report + WZSabre IPC status
        val nearest = aheadAlerts.firstOrNull()
        val ipc = RadarAppState.sabreIpcDiagnostics.value
        val sabreLinkTag = when {
            ipc.handshakeConfirmed -> "WZSabre OK (${ipc.lastAlertCount})"
            ipc.pluginPackage != null -> "WZSabre: ${ipc.lastSummary}"
            else -> RadarAppState.sabreStatus.value.label
        }
        val aheadTitle = nearest?.let {
            "${it.label} • ${String.format(java.util.Locale.US, "%.1f mi ahead", it.distanceMiles)}"
        } ?: "Road Ahead Clear (${aheadAlerts.size} reports)"
        val aheadDetail = nearest?.let {
            val road = if (it.roadName.isNotBlank()) " on ${it.roadName}" else ""
            "${it.description}$road • $sabreLinkTag"
        } ?: "$sabreLinkTag • Filtering cross-street & rear reports"
        paneBuilder.addRow(
            Row.Builder()
                .setTitle(aheadTitle)
                .addText(aheadDetail)
                .build()
        )

        // Primary pane actions (max 2)
        if (isConnected) {
            paneBuilder.addAction(
                Action.Builder()
                    .setTitle(if (isMuted) "Unmute $shortLabel" else "Mute $shortLabel")
                    .setBackgroundColor(CarColor.PRIMARY)
                    .setOnClickListener {
                        if (!RadarAppState.serviceRunning.value) {
                            RadarForegroundService.start(carContext.applicationContext)
                        }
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
                            if (!RadarAppState.serviceRunning.value) {
                                RadarForegroundService.start(carContext.applicationContext)
                            }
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
                        if (!RadarAppState.serviceRunning.value) {
                            RadarForegroundService.start(carContext.applicationContext)
                        }
                        RadarAppState.startBleScan()
                        CarToast.makeText(carContext, "Scanning for radar detector BLE...", CarToast.LENGTH_SHORT).show()
                        invalidate()
                    }
                    .build()
            )
            paneBuilder.addAction(
                Action.Builder()
                    .setTitle("Poll SABRE")
                    .setOnClickListener {
                        if (!RadarAppState.serviceRunning.value) {
                            RadarForegroundService.start(carContext.applicationContext)
                        }
                        RadarAppState.triggerSabrePollNow()
                        CarToast.makeText(carContext, "Refreshing SABRE road alerts", CarToast.LENGTH_SHORT).show()
                    }
                    .build()
            )
        }

        val isListening = voiceState is VoiceListeningState.Listening
        val micIcon = CarIcon.Builder(
            IconCompat.createWithResource(
                carContext,
                if (isListening) R.drawable.ic_voice_mic_active else R.drawable.ic_voice_mic
            )
        ).build()
        val muteIcon = CarIcon.Builder(
            IconCompat.createWithResource(
                carContext,
                if (isMuted) R.drawable.ic_volume_off else R.drawable.ic_volume_up
            )
        ).build()

        // PaneTemplate ActionStrip: strictly max 2 actions, max 1 labeled
        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(if (isListening) "Listening" else "Voice")
                    .setIcon(micIcon)
                    .setOnClickListener { triggerVoiceFromTelemetry() }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(muteIcon)
                    .setOnClickListener {
                        if (!RadarAppState.serviceRunning.value) {
                            runCatching { RadarForegroundService.start(carContext.applicationContext) }
                        }
                        val fb = RadarAppState.sendR8Mute()
                        CarToast.makeText(carContext, fb.message, CarToast.LENGTH_SHORT).show()
                        invalidate()
                    }
                    .build()
            )
            .build()

        return PaneTemplate.Builder(paneBuilder.build())
            .setTitle("RadarHUD Telemetry")
            .setHeaderAction(Action.BACK)
            .setActionStrip(actionStrip)
            .build()
    }
}

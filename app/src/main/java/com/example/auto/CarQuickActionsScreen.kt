package com.example.auto

import android.Manifest
import android.content.pm.PackageManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import com.example.R
import com.example.service.RadarForegroundService
import com.example.state.CrowdVoteType
import com.example.state.RadarAppState
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import com.example.voice.VoiceListeningState
import java.util.Locale

/**
 * Android Auto Quick Actions & Reporting screen (Highway Radar parity).
 * Provides large 1-tap driving controls: Drop R8 User Mark, 60s Instant Mute, Report Police Ahead,
 * Lockout Active K/X Alert, Confirm / Not There for nearest SABRE threat, Destination Search,
 * Stop Route, and Hands-Free Voice Command.
 */
class CarQuickActionsScreen(carContext: CarContext) : Screen(carContext) {

    private var aheadAlerts: List<RoadAlert> = RadarAppState.filteredSabreAlerts.value
    private var activeRadar: UnidenAlert? = RadarAppState.activeRadarAlert.value
    private var voiceState: VoiceListeningState = RadarAppState.voiceState.value

    init {
        RadarAppState.filteredSabreAlertsLiveData.observe(this) { alerts ->
            aheadAlerts = alerts
            invalidate()
        }
        RadarAppState.activeRadarAlertLiveData.observe(this) { alert ->
            activeRadar = alert
            invalidate()
        }
        RadarAppState.voiceStateLiveData.observe(this) { state ->
            voiceState = state
            invalidate()
        }
    }

    private fun ensureServiceRunning() {
        if (!RadarAppState.serviceRunning.value) {
            runCatching { RadarForegroundService.start(carContext.applicationContext) }
        }
    }

    private fun triggerVoiceCommand() {
        if (voiceState is VoiceListeningState.Listening) {
            RadarAppState.stopVoiceRecognition()
            invalidate()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            carContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            ensureServiceRunning()
            RadarAppState.startVoiceRecognition()
            CarToast.makeText(carContext, "Listening for voice command...", CarToast.LENGTH_SHORT).show()
            invalidate()
        } else {
            carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { approved, _ ->
                if (approved.contains(Manifest.permission.RECORD_AUDIO)) {
                    ensureServiceRunning()
                    RadarAppState.startVoiceRecognition()
                } else {
                    CarToast.makeText(
                        carContext,
                        "Grant Microphone permission on phone for voice commands",
                        CarToast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    override fun onGetTemplate(): Template {
        val builder = ListTemplate.Builder()
            .setTitle("Quick Actions")
            .setHeaderAction(Action.BACK)

        // ListTemplate ActionStrip: max 2 actions, max 1 labeled button
        val radarDashIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_radar_telemetry)
        ).build()
        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle("Maps")
                    .setOnClickListener {
                        screenManager.push(CarMapThemeScreen(carContext))
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(radarDashIcon)
                    .setOnClickListener {
                        screenManager.push(CarRadarBandDashboardScreen(carContext))
                    }
                    .build()
            )
            .build()
        builder.setActionStrip(actionStrip)

        val nearest = aheadAlerts.firstOrNull()
        if (nearest != null) {
            val dist = String.format(Locale.US, "%.1f mi ahead", nearest.distanceMiles)
            val threatSection = ItemList.Builder()
                .addItem(
                    Row.Builder()
                        .setTitle("Confirm: ${nearest.label}")
                        .addText("$dist • Still active on road")
                        .setOnClickListener {
                            RadarAppState.submitCrowdVote(nearest.id, CrowdVoteType.CONFIRM)
                            CarToast.makeText(carContext, "Confirmed ${nearest.label}", CarToast.LENGTH_SHORT).show()
                            invalidate()
                        }
                        .build()
                )
                .addItem(
                    Row.Builder()
                        .setTitle("Not There (Dismiss)")
                        .addText("Clear ${nearest.label} ($dist)")
                        .setOnClickListener {
                            RadarAppState.submitCrowdVote(nearest.id, CrowdVoteType.NOT_THERE)
                            CarToast.makeText(carContext, "Dismissed ${nearest.label}", CarToast.LENGTH_SHORT).show()
                            invalidate()
                        }
                        .build()
                )
                .build()
            builder.addSectionedList(SectionedItemList.create(threatSection, "Nearest Road Alert"))
        }

        val instantMuteSec = RadarAppState.remainingInstantMuteSeconds()
        val activeDest = RadarAppState.activeDestination.value
        val isListening = voiceState is VoiceListeningState.Listening
        val caps = RadarAppState.activeDetectorCapabilities.value
        val isDetectorConnected = RadarAppState.unidenConnectionState.value is com.example.state.UnidenConnectionState.Connected
        val detectorShortLabel = if (isDetectorConnected) caps.shortName.ifBlank { "Radar" } else "Radar"
        val detectorModelLabel = if (isDetectorConnected) caps.modelName.ifBlank { "radar detector" } else "radar detector"

        val actionsBuilder = ItemList.Builder()
        if (caps.supportsUserMark) {
            actionsBuilder.addItem(
                Row.Builder()
                    .setTitle("Drop $detectorShortLabel User Mark")
                    .addText("Save current GPS spot on $detectorModelLabel")
                    .setOnClickListener {
                        ensureServiceRunning()
                        val fb = RadarAppState.sendR8UserMark()
                        CarToast.makeText(carContext, fb.message, CarToast.LENGTH_SHORT).show()
                    }
                    .build()
            )
        }
        actionsBuilder.addItem(
            Row.Builder()
                .setTitle(
                    if (instantMuteSec > 0) "Cancel Instant Mute (${instantMuteSec}s)"
                    else "60s Instant Mute"
                )
                .addText(
                    if (instantMuteSec > 0) "Tap to restore radar audio immediately"
                    else "Silence $detectorShortLabel & alerts for 60 seconds"
                )
                .setOnClickListener {
                    ensureServiceRunning()
                    if (RadarAppState.isInstantMuteActive()) {
                        RadarAppState.cancelInstantMute()
                        CarToast.makeText(carContext, "Instant Mute cancelled", CarToast.LENGTH_SHORT).show()
                    } else {
                        RadarAppState.activateInstantMute()
                        CarToast.makeText(carContext, "Muted for 60 seconds", CarToast.LENGTH_SHORT).show()
                    }
                    invalidate()
                }
                .build()
        )
            .addItem(
                Row.Builder()
                    .setTitle("Report Police Ahead")
                    .addText("Broadcast speed trap at current location")
                    .setOnClickListener {
                        ensureServiceRunning()
                        RadarAppState.reportCrowdTrap(SabreAlertType.POLICE)
                        CarToast.makeText(carContext, "Police trap reported", CarToast.LENGTH_SHORT).show()
                        invalidate()
                    }
                    .build()
            )
            .addItem(
                Row.Builder()
                    .setTitle("Lockout Active K/X Alert")
                    .addText(
                        activeRadar?.let {
                            "Mute false ${it.band.displayName} ${it.formattedFrequency()} at this spot"
                        } ?: "Tap during a false K or X door-opener alert"
                    )
                    .setOnClickListener {
                        ensureServiceRunning()
                        RadarAppState.requestLockoutActiveAlert()
                        CarToast.makeText(carContext, "Lockout requested for active alert", CarToast.LENGTH_SHORT).show()
                    }
                    .build()
            )
            .addItem(
                Row.Builder()
                    .setTitle(if (activeDest != null) "Stop Route: ${activeDest.name}" else "Destination Search")
                    .addText(
                        if (RadarAppState.isSimulationLoopActive.value) "Locked during Open Headunit Loop (stop in Diagnostics)"
                        else if (activeDest != null) "Cancel active turn-by-turn guidance"
                        else "Search address, exit, or highway stop"
                    )
                    .setOnClickListener {
                        if (RadarAppState.isSimulationLoopActive.value) {
                            CarToast.makeText(
                                carContext,
                                "Simulation loop active — stop in Diagnostics tab",
                                CarToast.LENGTH_SHORT
                            ).show()
                            return@setOnClickListener
                        }
                        if (activeDest != null) {
                            RadarAppState.stopNavigation()
                            CarToast.makeText(carContext, "Route guidance stopped", CarToast.LENGTH_SHORT).show()
                            screenManager.pop()
                        } else {
                            screenManager.push(DestinationSearchScreen(carContext))
                        }
                    }
                    .build()
            )
            .addItem(
                Row.Builder()
                    .setTitle(if (isListening) "Stop Voice Command" else "Voice Command")
                    .addText("Say 'Mute', 'Unmute', 'Lockout', or 'Find Gas'")
                    .setOnClickListener {
                        triggerVoiceCommand()
                    }
                    .build()
            )

        builder.addSectionedList(
            SectionedItemList.create(actionsBuilder.build(), "Radar & Navigation Controls")
        )

        return builder.build()
    }
}

package com.example.state

import android.bluetooth.BluetoothDevice

/**
 * Typed command events dispatched across the [RadarAppState.commands] SharedFlow bus.
 *
 * Replaces all mutable nullable callback lambdas on [RadarAppState] so Android Auto screens,
 * Phone Compose UI, ViewModel, and background helpers never leak service/activity references
 * or silently drop user actions across lifecycle transitions.
 */
sealed interface RadarCommand {
    // Uniden R8 BLE & Hardware Controls
    data class MuteR8(val targetMuted: Boolean? = null) : RadarCommand
    data object UserMarkR8 : RadarCommand
    data object AutoConnectR8 : RadarCommand
    data object StartSessionDetectorScan : RadarCommand
    data object StartBleScan : RadarCommand
    data object StopBleScan : RadarCommand
    data class ConnectR8Device(val device: BluetoothDevice) : RadarCommand
    data class ConnectR8Address(val address: String) : RadarCommand
    data object DisconnectR8 : RadarCommand
    data class SetR8SensitivityMode(val mode: UnidenSensitivityMode) : RadarCommand
    data class SetAdapterType(val adapterType: AdapterType) : RadarCommand
    data class SetUnidenDetectorModel(val model: UnidenDetectorModel, val autoDetect: Boolean = false) : RadarCommand
    data class SendDetectorCommand(val command: DetectorCommand) : RadarCommand
    data class EvaluateTimedMuteExpiry(val nowMs: Long = System.currentTimeMillis()) : RadarCommand

    // Navigation & Routing
    data class NavigateToDestination(val destination: RouteDestination) : RadarCommand
    data class SaveSelectedDestination(val destination: RouteDestination) : RadarCommand
    data object StopGuidance : RadarCommand
    data object DetourRoute : RadarCommand
    data class SelectRouteAlternative(val index: Int) : RadarCommand
    data class AcceptFasterRoute(val offer: FasterRouteOffer) : RadarCommand
    data object AutoDriveSimulation : RadarCommand
    data class RefreshFavoriteEtas(val force: Boolean = false) : RadarCommand

    // SABRE, Crowd Reporting & Overlays
    data object PollSabreNow : RadarCommand
    data class CrowdVote(val alertId: String, val vote: CrowdVoteType) : RadarCommand
    data class ReportTrap(val alertType: SabreAlertType) : RadarCommand
    data object LockoutActiveAlert : RadarCommand
    data object AiTagEncounters : RadarCommand
    data object RefreshAircraft : RadarCommand
    data object ToggleAverageSpeedSimulator : RadarCommand
    data object ClearBreadcrumbs : RadarCommand

    // Audio, TTS & Voice Recognition
    data object SilenceAudio : RadarCommand
    data class SpeakTts(
        val message: String,
        val queueFlush: Boolean = false,
        val isThreatAlert: Boolean = false
    ) : RadarCommand
    data class PreviewBandTone(val band: RadarBand, val isInstantOn: Boolean = false) : RadarCommand
    data object TestCbAudio : RadarCommand
    data object TestPitRadioAudio : RadarCommand
    data object TestThemeAudio : RadarCommand
    data object StartVoiceRecognition : RadarCommand
    data object StopVoiceRecognition : RadarCommand
    data class ProcessVoiceTranscript(val transcript: String) : RadarCommand

    // GPS-Loss Dead Zones
    data class ConfirmSaveGpsLossZone(val customLabel: String? = null) : RadarCommand
    data object DismissGpsLossPrompt : RadarCommand
    data class ToggleGpsLossZone(val zoneId: String, val enabled: Boolean) : RadarCommand
    data class DeleteGpsLossZone(val zoneId: String) : RadarCommand
    data class ToggleFavoriteGarageMuteZone(
        val favoriteId: String,
        val label: String,
        val lat: Double,
        val lng: Double,
        val enabled: Boolean,
        val radiusMeters: Double = com.example.service.GpsSignalLossMonitor.DEFAULT_ZONE_RADIUS_METERS
    ) : RadarCommand

    // Trip, Performance & Session Lifecycle
    data object SaveAndResetTrip : RadarCommand
    data object ResetPerformanceTrip : RadarCommand
    data class ResetPerformanceMetric(
        val metricType: PerformanceMetricType,
        val vehicleId: String? = null
    ) : RadarCommand
    data class ClearPerformanceRecords(val vehicleIds: Set<String>? = null) : RadarCommand
    data class DeleteVehiclePerformanceRuns(val vehicleIds: Set<String>) : RadarCommand
    data class ResetTelemetryTripBucket(val mode: TelemetryTripMode) : RadarCommand
    data class NotifyTelemetryTripEnded(val reason: TelemetryTripEndReason) : RadarCommand
    data object NotifyTelemetryTripResumed : RadarCommand
    data object CalibrateGForceZero : RadarCommand
    data object DisconnectAndExit : RadarCommand
    data object FinishCarApp : RadarCommand

    // Learned Road Controls (Stop Signs & Traffic Lights)
    data class ConfirmRoadControl(
        val id: String,
        val controlType: RoadControlType? = null,
        val latitude: Double? = null,
        val longitude: Double? = null,
        val roadName: String? = null
    ) : RadarCommand
    data class DismissRoadControl(val id: String) : RadarCommand
    data class ToggleRoadControlType(val id: String) : RadarCommand
    data class SwitchRoadControlType(
        val id: String,
        val targetType: RoadControlType,
        val latitude: Double? = null,
        val longitude: Double? = null,
        val roadName: String? = null
    ) : RadarCommand
    data class TombstoneRoadControl(
        val id: String,
        val controlType: RoadControlType? = null,
        val latitude: Double? = null,
        val longitude: Double? = null,
        val roadName: String? = null
    ) : RadarCommand
    data class DeleteRoadControl(val id: String) : RadarCommand
    data class InsertManualRoadControl(
        val controlType: RoadControlType,
        val latitude: Double,
        val longitude: Double,
        val roadName: String? = null,
        val headingDeg: Double? = null
    ) : RadarCommand
    data class SyncOsmRoadControlsNow(val forceRefresh: Boolean = true) : RadarCommand
    data object ClearOsmRoadControlsCache : RadarCommand
    data object ClearLearnedRoadControls : RadarCommand
    data class SetTrafficLightRlcMrcdLockout(
        val pin: HeatmapRoadControlPin,
        val camera: TrafficCamera,
        val enabled: Boolean,
        val approachHeadingDeg: Double? = pin.headingDeg
    ) : RadarCommand

    // Traffic Camera Regional OSM Refresh
    data object RefreshRegionalCamerasNow : RadarCommand
}


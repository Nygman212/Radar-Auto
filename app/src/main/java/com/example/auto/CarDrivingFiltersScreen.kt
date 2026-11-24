package com.example.auto

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Compact Android Auto sub-screen for Auto-Lockout, Quiet Below Speed Limit, Low-Speed Quiet MPH
 * thresholds, and 1-tap Quick Actions (Report Police / User Mark / Telemetry).
 */
class CarDrivingFiltersScreen(carContext: CarContext) : Screen(carContext) {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsStore = SettingsStore(carContext.applicationContext)
    private var settings: RadarHudSettings = RadarAppState.settings.value

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                screenScope.cancel()
            }
        })
        screenScope.launch {
            RadarAppState.settings.collect { updated ->
                if (updated != settings) {
                    settings = updated
                    invalidate()
                }
            }
        }
    }

    companion object {
        internal fun nextSilentBandMode(silentX: Boolean, silentK: Boolean): Pair<Boolean, Boolean> = when {
            !silentX && !silentK -> true to false   // X-Band
            silentX && !silentK -> false to true    // K-Band
            !silentX && silentK -> true to true     // X & K
            else -> false to false                  // Off
        }

        internal fun nextVoiceSpeedMarginPreset(
            enabled: Boolean,
            marginPercent: Int
        ): Pair<Boolean, Int> {
            val presets = listOf(
                false to marginPercent,
                true to -5,
                true to 0,
                true to 3,
                true to 5,
                true to 10
            )
            if (!enabled) return true to -5
            val idx = presets.indexOfFirst { it.first && it.second >= marginPercent }
            return if (idx < 0 || idx == presets.lastIndex) {
                presets.first()
            } else {
                presets[idx + 1]
            }
        }

        internal fun buildFiltersTemplate(
            current: RadarHudSettings,
            onToggleSilentLowLevel: (Boolean) -> Unit,
            onCycleSilentBandMode: () -> Unit,
            onToggleAutoLockout: (Boolean) -> Unit,
            onToggleQuietBelowLimit: (Boolean) -> Unit,
            onCycleLowSpeedQuiet: () -> Unit,
            onOpenQuickActions: () -> Unit,
            onMuteClick: () -> Unit,
            onCycleVoiceSpeedMargin: (() -> Unit)? = null,
            onToggleMuteAllUnderSpeedLimit: ((Boolean) -> Unit)? = null
        ): ListTemplate {
            val quietLabel = if (current.lowSpeedQuietMph == 0) "Off" else "Below ${current.lowSpeedQuietMph} MPH"
            val silentBandLabel = when {
                current.silentXBandAlerts && current.silentKBandAlerts -> "X & K Bands"
                current.silentXBandAlerts -> "X-Band Only"
                current.silentKBandAlerts -> "K-Band Only"
                else -> "None"
            }
            val voiceMarginLabel = if (!current.speedThresholdSuppressionEnabled) {
                "Off"
            } else {
                val sign = if (current.speedThresholdMarginPercent >= 0) "+" else ""
                "Limit ${sign}${current.speedThresholdMarginPercent}%"
            }

            // Strictly 6 rows (Android Auto driving list limit)
            val listBuilder = ItemList.Builder()
                .addItem(
                    Row.Builder()
                        .setTitle("Silent Low-Level Alerts")
                        .addText("Mute 1-2 bar radar & non-police hazards (visual card only)")
                        .setToggle(
                            Toggle.Builder { enabled -> onToggleSilentLowLevel(enabled) }
                                .setChecked(current.silentLowLevelAlerts)
                                .build()
                        )
                        .build()
                )
                .addItem(
                    Row.Builder()
                        .setTitle("Also Mute X / K Bands: $silentBandLabel")
                        .addText("Tap to cycle None / X-Band / K-Band / X & K (visual only)")
                        .setOnClickListener { onCycleSilentBandMode() }
                        .build()
                )
                .addItem(
                    Row.Builder()
                        .setTitle("Auto-Lockout False K/X")
                        .addText("Mute stationary repeat false alerts (never Ka/Laser)")
                        .setToggle(
                            Toggle.Builder { enabled -> onToggleAutoLockout(enabled) }
                                .setChecked(current.autoLockoutsEnabled)
                                .build()
                        )
                        .build()
                )
                .addItem(
                    when {
                        onToggleMuteAllUnderSpeedLimit != null -> {
                            Row.Builder()
                                .setTitle("Mute All Under Speed Limit")
                                .addText("Silence all alerts & nav voice when <= posted speed limit")
                                .setToggle(
                                    Toggle.Builder { enabled -> onToggleMuteAllUnderSpeedLimit(enabled) }
                                        .setChecked(current.muteAllAlertsUnderSpeedLimit)
                                        .build()
                                )
                                .build()
                        }
                        onCycleVoiceSpeedMargin != null -> {
                            Row.Builder()
                                .setTitle("Voice Speed Threshold: $voiceMarginLabel")
                                .addText("Quiet <= limit + margin (30 mph default) • Tap to cycle")
                                .setOnClickListener { onCycleVoiceSpeedMargin() }
                                .build()
                        }
                        else -> {
                            Row.Builder()
                                .setTitle("Quiet Below Speed Limit")
                                .addText("Suppress K/X chimes at or under posted speed limit")
                                .setToggle(
                                    Toggle.Builder { enabled -> onToggleQuietBelowLimit(enabled) }
                                        .setChecked(current.quietBelowSpeedLimit)
                                        .build()
                                )
                                .build()
                        }
                    }
                )
                .addItem(
                    Row.Builder()
                        .setTitle("Low-Speed Quiet: $quietLabel")
                        .addText("Tap to cycle Off / 20 / 25 / 35 / 45 MPH")
                        .setOnClickListener { onCycleLowSpeedQuiet() }
                        .build()
                )
                .addItem(
                    Row.Builder()
                        .setTitle("Quick Actions & Police Report")
                        .addText("Report police trap, drop User Mark, or open Telemetry")
                        .setBrowsable(true)
                        .setOnClickListener { onOpenQuickActions() }
                        .build()
                )

            val actionStrip = ActionStrip.Builder()
                .addAction(
                    Action.Builder()
                        .setTitle("Mute")
                        .setOnClickListener { onMuteClick() }
                        .build()
                )
                .build()

            return ListTemplate.Builder()
                .setTitle("Quiet & Alert Filters")
                .setHeaderAction(Action.BACK)
                .setActionStrip(actionStrip)
                .setSingleList(listBuilder.build())
                .build()
        }
    }

    internal fun cycleSilentBandMode(): Pair<Boolean, Boolean> {
        val next = nextSilentBandMode(settings.silentXBandAlerts, settings.silentKBandAlerts)
        val label = when (next) {
            true to false -> "Silent X-Band: ON"
            false to true -> "Silent K-Band: ON"
            true to true -> "Silent X & K Bands: ON"
            else -> "Silent X / K Bands: OFF"
        }
        persist(
            settings.copy(
                silentXBandAlerts = next.first,
                silentKBandAlerts = next.second
            ),
            label
        )
        return next
    }

    internal fun cycleLowSpeedQuietMph(): Int {
        val presets = listOf(0, 20, 25, 35, 45)
        val idx = presets.indexOfFirst { it >= settings.lowSpeedQuietMph }
        val next = if (idx < 0 || idx == presets.lastIndex) presets.first() else presets[idx + 1]
        val updated = settings.copy(lowSpeedQuietMph = next)
        val label = if (next == 0) "Low-Speed Quiet: OFF" else "Low-Speed Quiet: < $next MPH"
        persist(updated, label)
        return next
    }

    private fun persist(updated: RadarHudSettings, toast: String) {
        settings = updated
        RadarAppState.updateSettings(updated)
        screenScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveSettings(updated) }
        }
        CarToast.makeText(carContext, toast, CarToast.LENGTH_SHORT).show()
        invalidate()
    }

    internal fun cycleVoiceSpeedMargin(): Pair<Boolean, Int> {
        val next = nextVoiceSpeedMarginPreset(
            enabled = settings.speedThresholdSuppressionEnabled,
            marginPercent = settings.speedThresholdMarginPercent
        )
        val updated = settings.copy(
            speedThresholdSuppressionEnabled = next.first,
            speedThresholdMarginPercent = next.second
        )
        val toast = if (!next.first) {
            "Voice Speed Threshold: OFF"
        } else {
            val sign = if (next.second >= 0) "+" else ""
            "Voice Speed Threshold: Limit ${sign}${next.second}%"
        }
        persist(updated, toast)
        return next
    }

    override fun onGetTemplate(): Template {
        val current = settings
        return buildFiltersTemplate(
            current = current,
            onToggleSilentLowLevel = { enabled ->
                persist(
                    current.copy(silentLowLevelAlerts = enabled),
                    if (enabled) "Silent Low-Level: ON" else "Silent Low-Level: OFF"
                )
            },
            onCycleSilentBandMode = { cycleSilentBandMode() },
            onToggleAutoLockout = { enabled ->
                persist(
                    current.copy(autoLockoutsEnabled = enabled),
                    if (enabled) "Auto-Lockout: ON" else "Auto-Lockout: OFF"
                )
            },
            onToggleQuietBelowLimit = { enabled ->
                persist(
                    current.copy(quietBelowSpeedLimit = enabled),
                    if (enabled) "Quiet Below Limit: ON" else "Quiet Below Limit: OFF"
                )
            },
            onCycleLowSpeedQuiet = { cycleLowSpeedQuietMph() },
            onOpenQuickActions = { screenManager.push(CarQuickActionsScreen(carContext)) },
            onMuteClick = {
                val fb = RadarAppState.toggleUnifiedHudMute()
                CarToast.makeText(carContext, fb.message, CarToast.LENGTH_SHORT).show()
            },
            onCycleVoiceSpeedMargin = { cycleVoiceSpeedMargin() },
            onToggleMuteAllUnderSpeedLimit = { enabled ->
                persist(
                    current.copy(muteAllAlertsUnderSpeedLimit = enabled),
                    if (enabled) "Mute Under Speed Limit: ON" else "Mute Under Speed Limit: OFF"
                )
            }
        )
    }
}

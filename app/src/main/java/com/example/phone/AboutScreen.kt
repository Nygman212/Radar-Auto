package com.example.phone

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LocalCafe
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.BuildConfig
import com.example.MainActivity
import com.example.R
import com.example.service.ApiKeyVault
import com.example.service.DiagnosticBundleExporter
import com.example.service.DiagnosticExportMode
import com.example.service.MapTileCacheManager
import com.example.state.AaViewportDiagnosticsSnapshot
import com.example.state.FavoriteDestination
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import com.example.uniden.BinderSafeClipboard
import com.example.uniden.BlePacketLogger
import java.util.LinkedHashSet

internal const val SUPPORT_EMAIL: String = "radarhud@gmail.com"
internal const val PAYPAL_DONATE_URL: String =
    "https://www.paypal.com/donate/?business=radarhud%40gmail.com&currency_code=USD"
internal const val RDFORUM_URL: String = "https://www.rdforum.org/"

/**
 * Deterministic version-row state machine:
 * - Resets the tap counter if more than [TAP_RESET_TIMEOUT_MS] (2,000 ms) elapses between taps.
 * - If [isDiagnosticsAlreadyUnlocked] is true, further taps are a no-op (no countdown restart).
 * - Taps 1..3: Silent (null message).
 * - Tap 4: "Three to go"
 * - Tap 5: "Two to go"
 * - Tap 6: "One to go"
 * - Tap 7: "Congratulations" and [VersionTapResult.unlockedNow] == true.
 */
data class VersionTapResult(
    val tapCount: Int,
    val feedbackMessage: String?,
    val unlockedNow: Boolean
)

class VersionTapTracker(
    private val resetTimeoutMs: Long = TAP_RESET_TIMEOUT_MS
) {
    var tapCount: Int = 0
        private set
    var lastTapAtMs: Long = 0L
        private set

    fun registerTap(
        isDiagnosticsAlreadyUnlocked: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): VersionTapResult {
        if (isDiagnosticsAlreadyUnlocked) {
            tapCount = 0
            lastTapAtMs = 0L
            return VersionTapResult(tapCount = 0, feedbackMessage = null, unlockedNow = false)
        }
        if (lastTapAtMs > 0L && (nowMs - lastTapAtMs) > resetTimeoutMs) {
            tapCount = 0
        }
        lastTapAtMs = nowMs
        tapCount += 1

        return when (tapCount) {
            1, 2, 3 -> VersionTapResult(tapCount = tapCount, feedbackMessage = null, unlockedNow = false)
            4 -> VersionTapResult(tapCount = 4, feedbackMessage = MSG_THREE_TO_GO, unlockedNow = false)
            5 -> VersionTapResult(tapCount = 5, feedbackMessage = MSG_TWO_TO_GO, unlockedNow = false)
            6 -> VersionTapResult(tapCount = 6, feedbackMessage = MSG_ONE_TO_GO, unlockedNow = false)
            else -> {
                tapCount = 0
                lastTapAtMs = 0L
                VersionTapResult(tapCount = 7, feedbackMessage = MSG_CONGRATULATIONS, unlockedNow = true)
            }
        }
    }

    fun reset() {
        tapCount = 0
        lastTapAtMs = 0L
    }

    companion object {
        const val TAP_RESET_TIMEOUT_MS: Long = 2_000L
        const val MSG_THREE_TO_GO: String = "Three to go"
        const val MSG_TWO_TO_GO: String = "Two to go"
        const val MSG_ONE_TO_GO: String = "One to go"
        const val MSG_CONGRATULATIONS: String = "Congratulations"
    }
}

/**
 * Formats the About screen Version pill label without mid-number truncation on narrow
 * folded cover displays (`< 400dp`).
 *
 * - Compact width (`isCompactWidth == true`): `"v105.11.20.5b-1 (#105)"`
 * - Regular / expanded width (`isCompactWidth == false`): `"v105.11.20.5b-1 (Build 105)"`
 */
fun formatCompactVersionLabel(
    versionName: String,
    versionCode: Int,
    isCompactWidth: Boolean
): String {
    val trimmed = versionName.trim().removePrefix("v").removePrefix("V")
    return if (isCompactWidth) {
        "v$trimmed (#$versionCode)"
    } else {
        "v$trimmed (Build $versionCode)"
    }
}

data class HelpGuideTopic(
    val key: String,
    val titleRes: Int,
    val subtitleRes: Int,
    val icon: ImageVector,
    val badgeText: String,
    val testTag: String,
    val bullets: List<Pair<String, String>>,
    val compactSubtitle: String? = null
)

internal val HELP_GUIDE_TOPICS: List<HelpGuideTopic> = listOf(
    HelpGuideTopic(
        key = "help_quick_setup",
        titleRes = R.string.about_help_setup_title,
        subtitleRes = R.string.about_help_setup_subtitle,
        icon = Icons.Filled.Key,
        badgeText = "Setup",
        testTag = "about_help_card_setup",
        compactSubtitle = "Zero-key OSM, BYOK keys & WzSabre",
        bullets = listOf(
            "Zero-Key Mode & First-Install Wizard" to "RadarHUD works out of the box with zero API keys using OpenStreetMap tiles, Photon/Nominatim search, OSRM routing, Open-Meteo weather, and Overpass regional traffic cameras and road controls (traffic lights & stop signs). New installs walk through a parked-only 4-step Setup Wizard.",
            "Optional BYOK Free API Keys (Settings)" to "Open Settings → API Keys & Services while parked to add your own free TomTom Developer or Gemini API keys (with one-tap registration links), encrypted via Android Keystore and masked to the last 6 characters.",
            "Automatic Provider Quota Fallback" to "If an optional TomTom key reaches its daily quota, per-endpoint cooldowns automatically fall back to free OSM, OSRM, and Photon services until midnight UTC so routing and search keep working seamlessly.",
            "Optional WzSabre Companion" to "When optional WzSabre (app.sabre.wzsabre) is installed, RadarHUD receives crowd-sourced police, camera, and hazard alerts via local IPC. Dismissed alerts stay pinned on the map in a grayed-out style until passed (> 150 ft), and the map REPORT button hides automatically when WzSabre is absent."
        )
    ),
    HelpGuideTopic(
        key = "help_cockpit_map",
        titleRes = R.string.about_help_cockpit_title,
        subtitleRes = R.string.about_help_cockpit_subtitle,
        icon = Icons.Filled.Radar,
        badgeText = "Driving",
        testTag = "about_help_card_cockpit",
        compactSubtitle = "EV range, Twisty Route, breadcrumbs & AA",
        bullets = listOf(
            "Live Telemetry, EV Range & Risk Mute" to "Monitor live radar bands, directional arrows, MHz-normalized frequencies (including K 23.936 GHz), V1 K-Verifier junk filtering, and compact SESSION badges (Ka, K, L, X, M, W). EV profiles also display arrival battery % with Avg/Ins efficiency, and tapping the Enforcement Risk circle toggles 2-way hardware/app mute.",
            "Driver's Route, Breadcrumbs & Road Controls" to "Enable Driver's Route / Twisty Route (> 5 mi steering-wheel badge) for engaging back-road routes, trace 7-day Electric Cyan breadcrumbs on both Phone Map and Android Auto, and view on-route OSM Traffic Lights & Stop Signs with Directional Stop-Sign Auto-Ignore so side-street stops stay quiet.",
            "Android Auto HUD, Quick Reroute & Waze Dismiss" to "Follow the always-on Primary Turn Card with NEXT/THEN cascading pills, trigger 1-tap Quick Reroute around traffic or closures, dismiss active Waze banners with a single tap on DISMISS, and rely on CarHardware wheel-speed fallback when GPS drops.",
            "Startup Chips, Entrance Pins & Saved Trips" to "Use Smart Home/Work Startup Destination Chips for one-tap routing, customize Favorite Entrance Pins, and review the 30-trip FIFO Saved Trips history (with up to 5 pinned trips) for CSV/JSON export."
        )
    ),
    HelpGuideTopic(
        key = "help_garage_devices",
        titleRes = R.string.about_help_garage_title,
        subtitleRes = R.string.about_help_garage_subtitle,
        icon = Icons.Filled.Garage,
        badgeText = "Vehicles",
        testTag = "about_help_card_garage",
        compactSubtitle = "EV profiles, Garage mutes & BLE detectors",
        bullets = listOf(
            "Garage, Guest & EV Profiles" to "Set up ICE or EV vehicles with per-vehicle EV Range & Efficiency settings (EV readouts never apply to ICE cars). New installs include a starter Vapor Blue Mustang Mach-E you can customize or remove via 1.5-second hold-to-forget; pair your own car, toggle Keep in Garage, sort with ↑ / ↓, and back up via SAF JSON export/import.",
            "GPS-Loss-Only Garage Mute Zones" to "Silence recurring false K/X alerts inside parking garages or underground lots using GPS-Loss-Only Garage Mute Zones while Ka, Laser, and POP stay permanently protected.",
            "Pinned Preview & Custom .zip Themes" to "Customize 10 vehicle bodies with factory paint names, stripes (including Motorcycle), roof/trim, and reactive effects, or import shareable .zip Custom Theme Packs with canonical footprint calibration across 1.0x–2.5x Map Icon Scale.",
            "BLE Detector Parity & Full-Trip Cluster" to "Choose Auto-Detect, Uniden (R4/R4w, R8/R8w, R9/R9w), or Valentine One V1 Gen2 / V1 Gen1 ESP (via V1connection LE) with full feature parity. Switch V1 Analyzer Modes, send remote mute, export/clear the 5 MB BLE hex log (.txt), check WzSabre status, and project 1 Hz Full-Trip guidance to your cluster."
        )
    ),
    HelpGuideTopic(
        key = "help_performance_gauges",
        titleRes = R.string.about_help_perf_title,
        subtitleRes = R.string.about_help_perf_subtitle,
        icon = Icons.Filled.Speed,
        badgeText = "Telemetry",
        testTag = "about_help_card_performance",
        compactSubtitle = "0–60 runs, G-meter, altimeter & exports",
        bullets = listOf(
            "Dual-Unit GPS Benchmarks" to "Capture simultaneous Imperial (0–60, 0–100 mph, 1/8 & 1/4 mi, 0–X–0 Accel-Brake) and Metric runs, view Global record-owner mini avatars, and hold any record for 2 seconds to reset.",
            "Full-Bleed G-Meter & Altimeter" to "Configure your cockpit gauge slot in Settings → HUD, Gauges & Timing to display the barometer-filtered Altimeter, Full-Bleed Telemetry Grid G-Meter (with 4-way peak pips and directional edge glow), or Both (tap to swap).",
            "L / 1 / 2 Trip Buckets & Zeroing" to "Use Live (L, clears 10s after trip end) or persistent Trip 1 / Trip 2 peak-hold slots (hold 1 or 2 to reset), tune the 0–5s G-force comet tail in Settings → HUD, Gauges & Timing, and calibrate resting mount offsets while parked.",
            "25 MB FIFO CSV / JSON Export" to "Export 2-second downsampled G-force and elevation logs with preserved Trip 1 and Trip 2 peak metadata via Android Share or Save to Files."
        )
    ),
    HelpGuideTopic(
        key = "help_heatmap_lockouts",
        titleRes = R.string.about_help_heatmap_title,
        subtitleRes = R.string.about_help_heatmap_subtitle,
        icon = Icons.Filled.Whatshot,
        badgeText = "Analysis",
        testTag = "about_help_card_heatmap",
        compactSubtitle = "Share Intel packs, lockouts & voice",
        bullets = listOf(
            "Radar-Only Heatmap & Band Filters" to "Filter historical Ka, K, X, MRCD, and Laser clusters over 7-day, 30-day, 90-day, or All-Time windows. Heatmap defaults to Radar-Only for a clean enforcement view, with an optional Show Waze on Heatmap toggle in Settings.",
            "Share Intel Mode & Regional Packs" to "Open Share Intel Mode to select 0.25° map tiles and export privacy-scrubbed regional intel packs, then review shared packs with Import Preview and organize installed packs under Manage Packs.",
            "Additive OSM Updates & Road-Control Overrides" to "Regional OSM camera and road-control updates add new marks without erasing your existing cache. Zoom in to >= 16.5x and long-press any intersection to create, edit, or hide local Road-Control overrides, and manage 75 m RLC/MRCD linked lockouts while Ka, Laser, and POP stay protected.",
            "Backup & Hands-Free Voice Control" to "Export or import Curated (or Full) JSON backups—including encounter history, mute zones, GPS-loss mute zones, road-control overrides, and cameras—plus hands-free voice commands (\"mute\", \"unmute\", or \"lockout\" for K/X/MRCD)."
        )
    ),
    HelpGuideTopic(
        key = "help_ai_copilot",
        titleRes = R.string.about_help_copilot_title,
        subtitleRes = R.string.about_help_copilot_subtitle,
        icon = Icons.Filled.AutoAwesome,
        badgeText = "AI",
        testTag = "about_help_card_copilot",
        compactSubtitle = "Live threat briefs, Q&A & voice cues",
        bullets = listOf(
            "Live Drive Threat Briefs" to "Generate concise situational summaries combining active radar hits, active mute context, upcoming road alerts, enforcement risk, and route traffic using your optional Gemini API key.",
            "Interactive Radar & Band Q&A" to "Ask natural-language questions about Ka 34.7/35.5 GHz, MRCD, K-band false filtering, corridor sizing, or detector behavior directly from the Co-Pilot screen.",
            "Automated Encounter Tagging" to "Classify recent radar encounters into likely enforcement vs. stationary false patterns to keep your history organized.",
            "Hands-Free Voice Briefings" to "Trigger spoken threat summaries or Co-Pilot answers with audio ducking and themed voice cues so your eyes stay on the road."
        )
    ),
    HelpGuideTopic(
        key = "help_settings",
        titleRes = R.string.about_help_settings_title,
        subtitleRes = R.string.about_help_settings_subtitle,
        icon = Icons.Filled.Settings,
        badgeText = "Controls",
        testTag = "about_help_card_settings",
        compactSubtitle = "10 accordions, Custom mode & tile cache",
        bullets = listOf(
            "10-Accordion Layout & Unified Settings" to "Browse 10 organized Settings accordions with collapsed sub-accordions (including HUD, Gauges & Timing). Settings stay unified across modes—toggling extra controls in Standard mode switches cleanly to a non-destructive Custom badge without wiping your Enthusiast preferences.",
            "OSM Cameras, Road Controls & Map Tile Cache" to "Sync regional OSM traffic cameras and road controls additively (with 7-day Wi-Fi auto-refresh and explicit Clear Cache resets), and size offline map storage using the 250–750 MB Map Tile Cache slider.",
            "Lockout Sizing, IO Ka Tail & Filters" to "Tune Default Lockout Radius (100–300 m), Default Heading Cone (20°–60°), IO Ka Ghost Tail Duration (0–10 s, shared across Phone & Android Auto), X-Band Alert Threshold (2–8 bars), and 7 Waze Alert Filter categories (Stopped Car on Shoulder defaults to OFF).",
            "Passenger Motion Lock, HUD & BSM Filters" to "Projection-only Passenger Motion Lock protects complex edits above 5 mph on Android Auto, alongside Android Auto Top HUD Text Size (1.0x / 1.15x / 1.30x), Speed-Limit Audio Suppression, Low-Speed Quiet Ride, and K-band BSM / V1 K-Verifier junk filtering."
        )
    )
)

/**
 * Responsive About & Help Guide screen (Phase 6, Steps 1 & 2).
 *
 * Reflows cleanly between a single-column vertical list on compact/folded screens (< 600dp)
 * and a balanced two-column layout on expanded/unfolded screens (>= 600dp).
 */
@Composable
fun AboutScreen(
    isExpandedWidth: Boolean = false,
    isDiagnosticsUnlocked: Boolean = false,
    onUnlockDiagnostics: () -> Unit = {},
    onShowCountdownFeedback: (String) -> Unit = {},
    onVersionTap: (() -> Unit)? = null,
    hasMarkedSupportGiven: Boolean? = null,
    onMarkSupportGiven: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val context = LocalContext.current
    val hostActivity = remember(context) { context.findComponentActivity() }
    val sharedViewModel: RadarHudViewModel? = if (hostActivity is MainActivity) {
        viewModel(viewModelStoreOwner = hostActivity)
    } else {
        null
    }
    val vmSettings = sharedViewModel?.settings?.collectAsStateWithLifecycle()?.value
    var fallbackSupportGiven by rememberSaveable { mutableStateOf(false) }
    val resolvedHasMarkedSupportGiven =
        hasMarkedSupportGiven ?: vmSettings?.hasMarkedSupportGiven ?: fallbackSupportGiven
    val resolvedOnMarkSupportGiven: () -> Unit = onMarkSupportGiven ?: {
        val vm = sharedViewModel
        val settings = vmSettings
        if (vm != null && settings != null) {
            vm.saveSettings(settings.copy(hasMarkedSupportGiven = true))
        } else {
            fallbackSupportGiven = true
        }
    }

    val tapTracker = remember { VersionTapTracker() }
    val splitIndex = (HELP_GUIDE_TOPICS.size + 1) / 2
    val leftTopics = HELP_GUIDE_TOPICS.subList(0, splitIndex)
    val rightTopics = HELP_GUIDE_TOPICS.subList(splitIndex, HELP_GUIDE_TOPICS.size)

    val handleVersionRowTap: () -> Unit = {
        onVersionTap?.invoke()
        val result = tapTracker.registerTap(isDiagnosticsAlreadyUnlocked = isDiagnosticsUnlocked)
        if (result.unlockedNow) {
            onUnlockDiagnostics()
        }
        result.feedbackMessage?.let { msg ->
            onShowCountdownFeedback(msg)
        }
    }

    val headerAndPrimaryHelpItems: LazyListScope.() -> Unit = {
        item(key = "about_title", contentType = "header") {
            Text(
                text = stringResource(R.string.about_screen_title),
                style = MaterialTheme.typography.headlineMedium,
                color = colors.textPrimary,
                modifier = Modifier.testTag("about_screen_title")
            )
        }

        item(key = "about_header_card", contentType = "about_header") {
            AboutHeaderCard(
                onVersionTap = handleVersionRowTap,
                sharedViewModel = sharedViewModel
            )
        }

        if (!BuildConfig.IS_PLAY_STORE) {
            item(key = "about_support_project_card", contentType = "support_project") {
                AboutSupportProjectCard(
                    hasMarkedSupportGiven = resolvedHasMarkedSupportGiven,
                    onMarkSupportGiven = resolvedOnMarkSupportGiven
                )
            }
        }

        item(key = "about_help_header_left", contentType = "section_header") {
            Text(
                text = stringResource(R.string.about_help_guide_header),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .testTag("about_help_guide_header")
            )
        }

        leftTopics.forEach { topic ->
            item(key = topic.key, contentType = "help_topic") {
                HelpGuideTopicCard(
                    topic = topic,
                    initiallyExpanded = false
                )
            }
        }
    }

    val secondaryHelpItems: LazyListScope.() -> Unit = {
        rightTopics.forEach { topic ->
            item(key = topic.key, contentType = "help_topic") {
                HelpGuideTopicCard(
                    topic = topic,
                    initiallyExpanded = false
                )
            }
        }

        item(key = "help_voice_commands", contentType = "help_topic") {
            AboutVoiceCommandsCard()
        }

        item(key = "about_community_support_card", contentType = "community_support") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("about_community_support_card"),
                colors = CardDefaults.cardColors(containerColor = colors.card),
                border = BorderStroke(colors.cardBorderWidth, colors.outline),
                shape = RoundedCornerShape(colors.cardCornerRadius)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.about_community_support_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.headerText
                    )
                    Text(
                        text = stringResource(R.string.about_community_support_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
            }
        }

        item(key = "about_bottom_spacer", contentType = "spacer") {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (isExpandedWidth) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("about_screen_list"),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .testTag("about_expanded_left_pane"),
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = headerAndPrimaryHelpItems
            )
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .testTag("about_expanded_right_pane"),
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = secondaryHelpItems
            )
        }
    } else {
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .testTag("about_screen_list"),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            headerAndPrimaryHelpItems()
            secondaryHelpItems()
        }
    }
}

@Composable
internal fun AboutHeaderCard(
    onVersionTap: () -> Unit,
    sharedViewModel: RadarHudViewModel? = null,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val context = LocalContext.current
    var creditsExpanded by remember { mutableStateOf(false) }
    var supportSnapshotStatusMessage by remember { mutableStateOf<String?>(null) }
    var supportSnapshotCopyFailed by remember { mutableStateOf(false) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("about_header_card"),
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(colors.cardBorderWidth, colors.outline),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.accentContainer,
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .size(56.dp)
                        .testTag("about_app_icon_badge")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.Radar,
                            contentDescription = stringResource(R.string.app_name),
                            tint = colors.onAccentContainer,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.headerText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.about_header_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // Tappable Version Row
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.cardElevated,
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        role = Role.Button,
                        onClick = onVersionTap
                    )
                    .testTag("about_version_row")
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                ) {
                    val isCompactWidth = maxWidth < 340.dp
                    val versionDisplay = remember(isCompactWidth) {
                        formatCompactVersionLabel(
                            versionName = BuildConfig.VERSION_NAME,
                            versionCode = BuildConfig.VERSION_CODE,
                            isCompactWidth = isCompactWidth
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (isCompactWidth) 5.dp else 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.about_version_label),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        Text(
                            text = versionDisplay,
                            fontFamily = MonoFontFamily,
                            style = if (isCompactWidth) {
                                MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.2).sp
                                )
                            } else {
                                MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            color = colors.accent,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .padding(start = 6.dp)
                                .testTag("about_version_value")
                        )
                    }
                }
            }

            // Spoiler-free Copy Support Snapshot action button
            OutlinedButton(
                onClick = {
                    val copyResult = copySanitizedSupportSnapshotToClipboard(
                        context = context,
                        sharedViewModel = sharedViewModel
                    )
                    if (copyResult.copied) {
                        supportSnapshotCopyFailed = false
                        supportSnapshotStatusMessage = if (copyResult.wasTruncated) {
                            "Copied latest sanitized support snapshot to clipboard."
                        } else {
                            "Copied sanitized support snapshot to clipboard."
                        }
                    } else {
                        supportSnapshotCopyFailed = true
                        supportSnapshotStatusMessage = "Unable to copy support snapshot to clipboard."
                    }
                },
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("about_copy_support_snapshot_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Copy Support Snapshot",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val snapshotFeedback = supportSnapshotStatusMessage
            if (snapshotFeedback != null) {
                Text(
                    text = snapshotFeedback,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (supportSnapshotCopyFailed) {
                        MaterialTheme.colorScheme.error
                    } else {
                        colors.successAccent
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("about_copy_support_snapshot_status")
                )
            }

            // Tap-to-Expand Mapping & Alert Credits Accordion Card
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.canvas.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        role = Role.Button,
                        onClick = { creditsExpanded = !creditsExpanded }
                    )
                    .animateContentSize()
                    .testTag("about_attribution_row")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Mapping & Alert Credits",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                                .testTag("about_attribution_title")
                        )
                        Icon(
                            imageVector = if (creditsExpanded) {
                                Icons.Rounded.KeyboardArrowUp
                            } else {
                                Icons.Rounded.KeyboardArrowDown
                            },
                            contentDescription = if (creditsExpanded) {
                                "Collapse Mapping & Alert Credits"
                            } else {
                                "Expand Mapping & Alert Credits"
                            },
                            tint = colors.accent,
                            modifier = Modifier
                                .size(22.dp)
                                .testTag("about_attribution_chevron")
                        )
                    }

                    if (creditsExpanded) {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
                        val vortexThanksText = stringResource(R.string.about_credits_vortex_thanks)
                        val rdForumTitle = stringResource(R.string.about_credits_rdforum_title)
                        val rdForumUrlLabel = stringResource(R.string.about_credits_rdforum_url)
                        val rdForumCd = stringResource(R.string.about_credits_rdforum_cd)
                        val rdForumNoBrowserToast = stringResource(R.string.about_credits_rdforum_no_browser_toast)
                        Text(
                            text = "Mapping & Live Routing: TomTom Maps, TomTom Orbis Live Traffic & Extended Routing, plus zero-key OSRM routing & Photon geocoding.\n" +
                                "Road Controls, Speed Limits & Cameras: OpenStreetMap (OSM) & Overpass API contributors (traffic lights, stop signs, speed & red-light cameras).\n" +
                                "Radar Hardware Telemetry: Uniden R4/R8/R8W/R9W & Valentine One V1 Gen2 / V1 Gen1 ESP (V1connection LE) Bluetooth Low Energy (BLE) telemetry.\n" +
                                "Crowdsourced Road Alerts: WzSabre (SABRE IPC) police, speed trap, camera & hazard feed.\n" +
                                "Weather & Aviation Overlays: Open-Meteo, NOAA / IEM NEXRAD weather radar & ADS-B Exchange.\n" +
                                vortexThanksText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            softWrap = true,
                            overflow = TextOverflow.Visible,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("about_attribution_expanded_text")
                        )
                        Surface(
                            onClick = {
                                openExternalWebPage(
                                    context = context,
                                    url = RDFORUM_URL,
                                    fallbackToastMessage = rdForumNoBrowserToast
                                )
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = colors.cardElevated,
                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("about_credits_rdforum_link")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = rdForumTitle,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = rdForumUrlLabel,
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = rdForumCd,
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun HelpGuideTopicCard(
    topic: HelpGuideTopic,
    initiallyExpanded: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    CollapsibleSectionCard(
        title = stringResource(topic.titleRes),
        subtitle = topic.compactSubtitle ?: stringResource(topic.subtitleRes),
        icon = topic.icon,
        badgeText = topic.badgeText,
        initiallyExpanded = initiallyExpanded,
        testTag = topic.testTag,
        modifier = modifier
    ) {
        topic.bullets.forEachIndexed { index, (heading, body) ->
            if (index > 0) {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = colors.divider.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = heading,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }
    }
}

internal val VOICE_COMMANDS_HELP_BULLETS: List<Pair<String, String>> = listOf(
    "Push-to-Talk Navigation" to "Tap the Cockpit or Android Auto mic button (explicit push-to-talk, never always-on) and say \"Navigate to [address or place]\", \"Find nearest [gas station or charger]\", \"Stop navigation\", or \"Save trip\", or send a destination from Android Auto navigation intents.",
    "Hands-Free Radar & Crowd Control" to "Say \"Mute\" or \"Mute radar\" for a 30-second quick mute, \"Unmute\", \"Lockout\" to silence active K, X, or MRCD false signals (Ka and Laser stay protected), \"User mark\" on supported detectors, or WzSabre crowd commands (\"Report police\", \"Still there\", \"Not there\").",
    "5-Minute Alert Recap" to "Ask \"What did I miss?\" or \"Alert recap\" for a spoken 5-minute alert recap (< 8 s, summarizing up to the last 3 alerts) that is immediately preempted whenever a live radar or laser alert arrives.",
    "Cockpit Themes & Voice Help" to "Spoken cues adapt to your active Garage theme—Default, Pit Wall in Enthusiast mode, or imported custom .zip themes—and you can say \"What can I say?\" anytime for a quick spoken command reminder."
)

@Composable
internal fun AboutVoiceCommandsCard(
    initiallyExpanded: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    CollapsibleSectionCard(
        title = "Voice Commands Cheat Sheet",
        subtitle = "Push-to-talk routing, radar control, 5-min recap & themes",
        icon = Icons.Filled.Mic,
        badgeText = "Voice",
        initiallyExpanded = initiallyExpanded,
        modifier = modifier.testTag("about_help_card_voice_commands")
    ) {
        VOICE_COMMANDS_HELP_BULLETS.forEachIndexed { index, (heading, body) ->
            if (index > 0) {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = colors.divider.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = heading,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }
    }
}

@Composable
internal fun AboutSupportProjectCard(
    hasMarkedSupportGiven: Boolean = false,
    onMarkSupportGiven: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val context = LocalContext.current
    val clipboardLabel = stringResource(R.string.about_support_clipboard_label)
    val emailCopiedToast = stringResource(R.string.about_support_email_copied_toast, SUPPORT_EMAIL)
    val zelleCopiedToast = stringResource(R.string.about_support_zelle_copied_toast, SUPPORT_EMAIL)
    val noBrowserToast = stringResource(R.string.about_support_paypal_no_browser_toast)
    val thankYouToast = stringResource(R.string.about_support_thank_you_toast)
    var temporarilyExpanded by rememberSaveable { mutableStateOf(false) }
    val showExpanded = !hasMarkedSupportGiven || temporarilyExpanded

    Card(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .testTag("about_support_project_card"),
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(colors.cardBorderWidth, colors.outline),
        shape = RoundedCornerShape(colors.cardCornerRadius)
    ) {
        if (showExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.LocalCafe,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.about_support_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.headerText
                    )
                }

                Text(
                    text = stringResource(R.string.about_support_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.cardElevated,
                    border = BorderStroke(1.dp, colors.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(
                            role = Role.Button,
                            onClick = {
                                copySupportEmailToClipboard(
                                    context = context,
                                    clipLabel = clipboardLabel,
                                    toastMessage = emailCopiedToast
                                )
                            }
                        )
                        .testTag("about_support_email_chip")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = SUPPORT_EMAIL,
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accent,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .padding(end = 8.dp)
                        )
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.about_support_email_cd, SUPPORT_EMAIL),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                FlowWrapRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("about_support_actions_row"),
                    horizontalSpacing = 10.dp,
                    verticalSpacing = 8.dp
                ) {
                    FilledTonalButton(
                        onClick = {
                            openPayPalDonatePage(
                                context = context,
                                fallbackToastMessage = noBrowserToast
                            )
                        },
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = colors.accentContainer,
                            contentColor = colors.onAccentContainer
                        ),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("about_support_paypal_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.about_support_paypal_button),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            copySupportEmailToClipboard(
                                context = context,
                                clipLabel = clipboardLabel,
                                toastMessage = zelleCopiedToast
                            )
                        },
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("about_support_zelle_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.about_support_zelle_button),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accent,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    if (!hasMarkedSupportGiven) {
                        TextButton(
                            onClick = {
                                onMarkSupportGiven()
                                temporarilyExpanded = false
                                Toast.makeText(context, thankYouToast, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("about_support_mark_given_button")
                        ) {
                            Text(
                                text = stringResource(R.string.about_support_mark_given_button),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                                color = colors.textSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        TextButton(
                            onClick = { temporarilyExpanded = false },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("about_support_done_button")
                        ) {
                            Text(
                                text = stringResource(R.string.about_support_done_button),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accent,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .testTag("about_support_compact_row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.about_support_supporter_badge),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.headerText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("about_support_supporter_label")
                )
                TextButton(
                    onClick = { temporarilyExpanded = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("about_support_give_again_button")
                ) {
                    Text(
                        text = stringResource(R.string.about_support_give_again_button),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accent,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}

private fun copySupportEmailToClipboard(
    context: Context,
    clipLabel: String,
    toastMessage: String
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText(clipLabel, SUPPORT_EMAIL))
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}

private fun openPayPalDonatePage(
    context: Context,
    fallbackToastMessage: String
) {
    openExternalWebPage(
        context = context,
        url = PAYPAL_DONATE_URL,
        fallbackToastMessage = fallbackToastMessage
    )
}

internal fun openExternalWebPage(
    context: Context,
    url: String,
    fallbackToastMessage: String
): Boolean {
    val launched = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.isSuccess
    if (!launched) {
        Toast.makeText(context, fallbackToastMessage, Toast.LENGTH_SHORT).show()
    }
    return launched
}

internal fun collectSupportSnapshotSensitiveLiterals(
    activeVehicleProfile: VehicleProfile,
    allVehicleProfiles: Collection<VehicleProfile> = emptyList(),
    connectedVehicleIdentity: VehicleIdentity? = null,
    activeDestination: RouteDestination? = null,
    navStepPreview: NavStepPreview? = null,
    currentRoadName: String? = null,
    favoriteDestinations: Collection<FavoriteDestination> = emptyList(),
    recentDestinations: Collection<RouteDestination> = emptyList(),
    autoMuteRoadNames: Collection<String> = emptyList(),
    gpsLossZoneLabels: Collection<String> = emptyList()
): List<String> {
    val literals = LinkedHashSet<String>()
    fun addIfSensitive(raw: String?) {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.length >= DiagnosticBundleExporter.MIN_SENSITIVE_LITERAL_LENGTH) {
            literals.add(trimmed)
        }
    }
    fun addProfileIfCustom(profile: VehicleProfile) {
        if (!profile.isBuiltInPreset || profile.hasCustomName) {
            addIfSensitive(profile.displayName)
        }
        addIfSensitive(profile.bluetoothName)
    }

    addProfileIfCustom(activeVehicleProfile)
    allVehicleProfiles.forEach(::addProfileIfCustom)
    addIfSensitive(connectedVehicleIdentity?.bluetoothName)
    addIfSensitive(activeDestination?.name)
    addIfSensitive(activeDestination?.address)
    addIfSensitive(navStepPreview?.roadName)
    addIfSensitive(currentRoadName)

    favoriteDestinations.forEach { fav ->
        addIfSensitive(fav.label)
        addIfSensitive(fav.destination.name)
        addIfSensitive(fav.destination.address)
        addIfSensitive(fav.cleanPinZoneStreetOverride)
    }
    recentDestinations.forEach { dest ->
        addIfSensitive(dest.name)
        addIfSensitive(dest.address)
    }
    autoMuteRoadNames.forEach(::addIfSensitive)
    gpsLossZoneLabels.forEach(::addIfSensitive)

    return literals.toList()
}

internal fun formatSanitizedSupportSnapshot(
    rawSnapshotReport: String,
    aaViewport: AaViewportDiagnosticsSnapshot? = null,
    extraSensitiveLiterals: Collection<String> = emptyList()
): String {
    val validViewport = aaViewport?.takeIf { it.hasValidSurface }
    val combinedReport = if (validViewport != null && !rawSnapshotReport.contains("AA_VIEWPORT ")) {
        buildString(rawSnapshotReport.length + 360) {
            append(rawSnapshotReport.trimEnd())
            append('\n')
            append("AA Viewport: ")
            append(validViewport.formatSnoopHeaderLine())
        }
    } else {
        rawSnapshotReport
    }
    val scrubbed = DiagnosticBundleExporter.scrubDiagnosticText(
        rawText = combinedReport,
        mode = DiagnosticExportMode.SANITIZED,
        extraSensitiveLiterals = extraSensitiveLiterals
    )
    return ApiKeyVault.redactSecrets(scrubbed)
}

private fun readLivePermissionStatusSnapshot(context: Context): PermissionStatusSnapshot {
    val fine = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED
    val btScan = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BLUETOOTH_SCAN
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
    val btConn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
    val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
    val audio = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    return PermissionStatusSnapshot(
        fineLocationGranted = fine,
        bluetoothScanGranted = btScan,
        bluetoothConnectGranted = btConn,
        postNotificationsGranted = notif,
        recordAudioGranted = audio
    )
}

private fun copySanitizedSupportSnapshotToClipboard(
    context: Context,
    sharedViewModel: RadarHudViewModel?
): com.example.uniden.ClipboardCopyResult {
    val aaViewport = RadarAppState.aaViewportDiagnostics.value?.takeIf { it.hasValidSurface }
    val activeVehicle = RadarAppState.activeVehicleProfile.value
    val connectedIdentity = RadarAppState.connectedVehicleIdentity.value
    val activeDestination = RadarAppState.activeDestination.value
    val navStepPreview = RadarAppState.navStepPreview.value
    val bleEntries = BlePacketLogger.entries.value

    val snapshot = buildDiagnosticsSystemSnapshot(
        context = context,
        permissions = sharedViewModel?.permissions?.value ?: readLivePermissionStatusSnapshot(context),
        carSessionActive = RadarAppState.carSessionActive.value,
        carWasConnectedInSession = RadarAppState.carWasConnectedInSession.value,
        autoSurfaceWidthPx = aaViewport?.surfaceWidthPx ?: 0,
        autoSurfaceHeightPx = aaViewport?.surfaceHeightPx ?: 0,
        autoSurfaceDpi = aaViewport?.surfaceDpi ?: 0,
        activeVehicleProfile = activeVehicle,
        connectedVehicleIdentity = connectedIdentity,
        settings = RadarAppState.settings.value,
        driverMode = RadarAppState.driverMode.value,
        activeDestination = activeDestination,
        navStepPreview = navStepPreview,
        activeTrip = RadarAppState.activeTrip.value,
        currentLocation = RadarAppState.currentLocation.value,
        telemetryGaugeState = RadarAppState.telemetryGaugeState.value,
        telemetryLogStorageStats = RadarAppState.telemetryLogStorageStats.value,
        tomTomApiHealth = RadarAppState.tomTomApiHealth.value,
        aiTriageHealth = RadarAppState.aiTriageHealth.value,
        mapTileCacheStats = MapTileCacheManager.stats.value,
        trafficCameraDbStatus = RadarAppState.trafficCameraDbStatus.value,
        unidenState = RadarAppState.unidenConnectionState.value,
        detectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
        telemetryStats = RadarAppState.telemetryStats.value,
        totalBlePacketsCaptured = BlePacketLogger.totalPacketsCaptured.value,
        unmappedBlePacketsCount = bleEntries.count { !it.isParserMatch },
        unidenAutomation = RadarAppState.unidenAutomation.value,
        pollingMode = RadarAppState.pollingModeState.value,
        sabreIpc = RadarAppState.sabreIpcDiagnostics.value,
        aiCopilotModelId = RadarAppState.aiCopilotModelId.value,
        aiTaggingModelId = RadarAppState.aiTaggingModelId.value
    )

    val extraLiterals = collectSupportSnapshotSensitiveLiterals(
        activeVehicleProfile = activeVehicle,
        allVehicleProfiles = RadarAppState.vehicleProfiles.value.values,
        connectedVehicleIdentity = connectedIdentity,
        activeDestination = activeDestination,
        navStepPreview = navStepPreview,
        currentRoadName = RadarAppState.currentRoadName.value,
        favoriteDestinations = RadarAppState.favoriteDestinations.value,
        recentDestinations = sharedViewModel?.recentDestinations?.value.orEmpty(),
        autoMuteRoadNames = sharedViewModel?.autoMuteZones?.value?.map { it.roadName }.orEmpty(),
        gpsLossZoneLabels = RadarAppState.gpsLossZones.value.map { it.label }
    )

    val sanitizedText = formatSanitizedSupportSnapshot(
        rawSnapshotReport = snapshot.formatFullSystemSnapshotReport(),
        aaViewport = aaViewport,
        extraSensitiveLiterals = extraLiterals
    )

    val copyResult = BinderSafeClipboard.copyTextSafely(
        context = context,
        rawText = sanitizedText,
        label = "RadarHUD Support Snapshot"
    )
    if (copyResult.copied && !copyResult.wasTruncated) {
        runCatching {
            Toast.makeText(
                context,
                "Support snapshot copied to clipboard",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    return copyResult
}

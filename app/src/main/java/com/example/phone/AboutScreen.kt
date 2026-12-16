package com.example.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.BuildConfig
import com.example.MainActivity
import com.example.R
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme

internal const val SUPPORT_EMAIL: String = "radarhud@gmail.com"
internal const val PAYPAL_DONATE_URL: String =
    "https://www.paypal.com/donate/?business=radarhud%40gmail.com&currency_code=USD"
internal const val RDFORUM_URL: String = "https://www.rdforum.org/"

/**
 * Deterministic 7-tap version row state machine (Phase 6, Step 2):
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

data class HelpGuideTopic(
    val key: String,
    val titleRes: Int,
    val subtitleRes: Int,
    val icon: ImageVector,
    val badgeText: String,
    val testTag: String,
    val bullets: List<Pair<String, String>>
)

internal val HELP_GUIDE_TOPICS: List<HelpGuideTopic> = listOf(
    HelpGuideTopic(
        key = "help_quick_setup",
        titleRes = R.string.about_help_setup_title,
        subtitleRes = R.string.about_help_setup_subtitle,
        icon = Icons.Filled.Key,
        badgeText = "Setup",
        testTag = "about_help_card_setup",
        bullets = listOf(
            "Zero-Key Mode & First-Install Wizard" to "RadarHUD works out of the box with zero API keys using OpenStreetMap tiles, Nominatim search, OSRM routing, Open-Meteo weather, and Overpass camera/road-control data. New installs walk through a parked-only 4-step Setup Wizard.",
            "Optional BYOK Free API Keys (Settings)" to "Open Settings → API Keys & Services while parked to paste your own free TomTom Developer or Google AI Studio Gemini keys (or tap the one-tap registration links), encrypted via Android Keystore and masked to the last 6 characters.",
            "Optional .env Source Keys & Cooldowns" to "For self-compiled source builds, set TOMTOM_API_KEY and GEMINI_API_KEY in .env; any key saved in Settings takes precedence, and per-endpoint TomTom quota cooldowns automatically fall back to OSM/OSRM until midnight UTC.",
            "Optional WzSabre Companion" to "When optional WzSabre (app.sabre.wzsabre) is installed, RadarHUD receives crowd-sourced police and hazard alerts via local IPC. Dismissed alerts stay pinned on the map in a grayed-out style until passed (> 150 ft), and the map REPORT button hides automatically when WzSabre is absent."
        )
    ),
    HelpGuideTopic(
        key = "help_cockpit_map",
        titleRes = R.string.about_help_cockpit_title,
        subtitleRes = R.string.about_help_cockpit_subtitle,
        icon = Icons.Filled.Radar,
        badgeText = "Driving",
        testTag = "about_help_card_cockpit",
        bullets = listOf(
            "Live Telemetry & Risk Mute" to "Monitor live radar bands, directional arrows, MHz-normalized frequencies (including K 23.936 GHz), V1 K-Verifier junk filtering, and compact SESSION badges (Ka, K, L, X, M, W). Tap the Enforcement Risk circle for 2-way hardware/app mute & unmute, or watch explicit MUTED status badges.",
            "Map Views & 0.5-Mile Road Controls" to "Switch between Street, Satellite, and Hybrid map views in Settings or on the Phone Map (capability-gated by active provider), and optionally enable 0.5-mile Traffic Light & Stop Sign pins with passive 3-pass stop learning.",
            "Android Auto NEXT/THEN & Safe Rerouting" to "Follow the always-on Primary Turn Card with theme-aware NEXT/THEN cascading pills, inline Waze banner reasons (e.g., 0.9 mi • Turn Closed), live-GPS off-route recalculation, non-blocking Free OSRM notices when zero-key routing lacks toll/highway avoidance or live traffic, and CarHardware wheel-speed fallback when GPS drops.",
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
        bullets = listOf(
            "Garage vs. Guest Profiles" to "New installs include a pre-loaded Vapor Blue Mustang Mach-E as a ready-to-use example you can drive, customize, or test with (EV readouts never apply to ICE vehicles). Once you pair or add your own car in Garage, toggle Keep in Garage on, move it to #1 with ↑ / ↓ for standalone launches, and optionally delete the example starter car anytime via 1.5-second hold-to-forget. Unrecognized rentals appear in Guest and auto-prune after 45 days without connection, and all profiles can be backed up via SAF JSON export/import.",
            "Pinned Preview & Standardized Editor" to "Customize 10 vehicle bodies using the standardized editor order: Vehicle Model, Color & Finish (clean model-specific paint names across factory and generic models), Stripes (including Motorcycle), Roof/Trim & Cabin, Reactive Effects, and Map Scale & Storage.",
            "Custom .zip Themes & Scale Calibration" to "Import shareable .zip Custom Theme Packs with canonical car-body footprint calibration matching stock silhouettes across 1.0x–2.5x Map Icon Scale, or preview the Enthusiast Pit Wall suite with ephemeral preview chips.",
            "BLE Detectors, Modes & Full-Trip Cluster" to "Choose Auto-Detect, Uniden (R4/R4w, R8/R8w, R9/R9w), or Valentine One V1 Gen2 (also compatible with V1 Gen1 ESP via V1connection LE) in Devices. Switch V1 Analyzer Modes (All Bogeys, Logic, Advanced Logic), send remote mute, export/clear the 5 MB BLE hex log (.txt), check WzSabre status, and project 1 Hz Full-Trip guidance to your cluster."
        )
    ),
    HelpGuideTopic(
        key = "help_performance_gauges",
        titleRes = R.string.about_help_perf_title,
        subtitleRes = R.string.about_help_perf_subtitle,
        icon = Icons.Filled.Speed,
        badgeText = "Telemetry",
        testTag = "about_help_card_performance",
        bullets = listOf(
            "Dual-Unit GPS Benchmarks" to "Capture simultaneous Imperial (0–60, 0–100 mph, 1/8 & 1/4 mi, 0–X–0 Accel-Brake) and Metric runs, view Global record-owner mini avatars, and hold any record for 2 seconds to reset.",
            "Full-Bleed G-Meter & Altimeter" to "Display the unified barometer-filtered Altimeter and Full-Bleed Telemetry Grid G-Meter (with 4-way peak pips and directional edge glow) next to the speedometer—tap to swap when set to Both.",
            "L / 1 / 2 Trip Buckets & Zeroing" to "Use Live (L, clears 10s after trip end) or persistent Trip 1 / Trip 2 peak-hold slots (hold 1 or 2 to reset), tune the 0–5s G-force comet tail, and calibrate resting mount offsets while parked.",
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
        bullets = listOf(
            "Band & Timeframe Filtering" to "Filter historical radar and road alert clusters across Ka, K, X, MRCD, and Laser bands over 7-day, 30-day, 90-day, or All-Time windows.",
            "Lockouts & Auto-Mute Suggestions" to "Inspect cluster frequency signatures, review stationary K/X auto-mute suggestions, and manage directional (default ±45°, configurable 20°–60° for R8/R9) or omnidirectional (R4) mute zones while Ka, Laser, and POP stay protected.",
            "Heatmap JSON Backup & Voice Control" to "Export or import Curated (or optional Full) Room JSON backups—including encounter history, mute zones, GPS-loss mute zones, curated road controls, and traffic cameras—plus hands-free voice commands (\"mute\", \"unmute\", or \"lockout\" for K/X/MRCD with Ka/Laser safety refusal)."
        )
    ),
    HelpGuideTopic(
        key = "help_ai_copilot",
        titleRes = R.string.about_help_copilot_title,
        subtitleRes = R.string.about_help_copilot_subtitle,
        icon = Icons.Filled.AutoAwesome,
        badgeText = "AI",
        testTag = "about_help_card_copilot",
        bullets = listOf(
            "Live Drive Threat Briefs" to "Generate concise situational summaries combining active radar hits, active mute context, upcoming road alerts, enforcement risk, and route traffic via the direct Gemini REST API.",
            "Interactive Radar & Band Q&A" to "Ask natural-language questions about Ka 34.7/35.5 GHz, MRCD, K-band false filtering, corridor sizing, or detector behavior using your key from Settings or .env.",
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
        bullets = listOf(
            "Driver Mode (Enthusiast vs. Standard)" to "Switch between Enthusiast mode for full telemetry and granular radar controls or Standard mode for a calmer everyday display with separate saved profile snapshots.",
            "Direct OpenStreetMap Camera Cache & Road Controls" to "Toggle Speed & Red-Light Camera alerts and 0.5-mi road controls in Settings → Map, Cameras & Navigation. Offline regional OpenStreetMap camera caches refresh automatically in the background (with Weekly Wi-Fi updates) and merge seamlessly with live WzSabre cameras when installed.",
            "Lockout Sizing, IO Ka Tail & Filters" to "In Enthusiast mode, tune Default Lockout Radius (100–300 m), Default Heading Cone (20°–60°), and IO Ka Ghost Tail Duration (0–10 s, shared across Phone & Android Auto). Adjust the X-Band Alert Threshold slider (2–8 bars) and customize Waze Alert Filters across 7 categories (Stopped Car on Shoulder defaults to OFF).",
            "HUD Scaling, Quiet Ride & BSM Filters" to "Adjust Android Auto Top HUD Text Size (1.0x / 1.15x / 1.30x), grouped Speed-Limit Audio Suppression and Low-Speed Quiet Ride rules, manufacturer-aware K-band BSM suppression & V1 K-Verifier junk filtering, and >5 mph passenger confirmation locks."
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
    val sharedViewModel: RadarHudViewModel? = if (
        (hasMarkedSupportGiven == null || onMarkSupportGiven == null) &&
        hostActivity is MainActivity
    ) {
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
            AboutHeaderCard(onVersionTap = handleVersionRowTap)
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
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val context = LocalContext.current
    var creditsExpanded by remember { mutableStateOf(false) }
    val versionDisplay = stringResource(
        R.string.about_version_format,
        BuildConfig.VERSION_NAME,
        BuildConfig.VERSION_CODE
    )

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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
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
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = colors.accent,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(start = 8.dp)
                            .testTag("about_version_value")
                    )
                }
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
                            text = "Mapping & Live Routing: TomTom Maps, TomTom Orbis Live Traffic & Extended Routing.\n" +
                                "Speed Limits & Camera Data: OpenStreetMap (OSM) & Overpass API contributors.\n" +
                                "Radar Hardware Telemetry: Uniden R4/R8/R9 & Valentine One V1 Gen2 / V1 Gen1 ESP (V1connection LE) Bluetooth Low Energy (BLE) telemetry.\n" +
                                "Crowdsourced Road Alerts: WzSabre (SABRE v1.2 IPC) police, speed trap, camera & hazard feed.\n" +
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
        subtitle = stringResource(topic.subtitleRes),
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

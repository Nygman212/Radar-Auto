package com.example.phone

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme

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
            "API Keys (.env)" to "Configure TOMTOM_API_KEY in your .env file (or AI Studio Secrets) for TomTom maps, live traffic, speed limits, and POIs, alongside Firebase/Gemini keys for AI threat summaries.",
            "Required Permissions" to "Grant fine Location, Bluetooth Scan/Connect, Microphone (voice commands), and Notification permissions so the foreground HUD service runs seamlessly.",
            "Optional WzSabre Companion" to "Install WzSabre (app.sabre.wzsabre) to stream crowdsourced police, speed trap, camera, and hazard alerts over local broadcast IPC.",
            "Unrestricted Battery" to "Set Android Settings > Apps > Battery to Unrestricted for both RadarHUD and WzSabre to prevent background sleep during long drives."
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
            "Live Telemetry & Bogeys" to "Monitor real-time radar band, directional arrows, signal strength bars, GHz frequency readouts, and instant-on or ghost-tail holds.",
            "Enforcement Risk & Active Trip" to "Track the live 0–100 Enforcement Risk score with route risk tinting, plus the active trip bar with distance, duration, average speed, and alert counts.",
            "Route Search & Comparison Pills" to "Search destinations on the Map tab, compare alternative routes with live vs. typical traffic delay pills, and push guidance to Android Auto.",
            "Saved Trips & Instant Mute" to "Review completed drives in Cockpit Saved Trips with CSV/JSON export, and use the bottom-right INSTANT MUTE action to silence alerts for 30 seconds."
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
            "Garage vs. Guest Profiles" to "Garage vehicles are pinned permanently in custom order, while unrecognized rental or guest vehicles land in Guest and auto-prune after 45 days without connection.",
            "Avatar, Map Scale & Cluster TBT" to "Customize per-vehicle 3D-styled map avatars, factory paint, stripes, map icon scale, and Continuous Full-Trip instrument cluster turn-by-turn projection.",
            "BLE Radar Detector Pairing" to "Use Devices to scan, bond, and auto-reconnect your Uniden R8 over Bluetooth Low Energy, or drive in standalone GPS-only mode.",
            "WzSabre Plugin Status" to "Verify WzSabre companion status, trigger a manual poll, or wake the companion receiver directly from Devices."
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
            "GPS Benchmarks & Filtering" to "Measure 0–60 mph, 0–100 mph, rolling 30–50 / 50–70, and 1/8 or 1/4 mile trap runs with per-vehicle or Global filtering and a 2-second hold-to-reset on any record.",
            "G-Force & Altimeter Slot" to "Configure the single speedometer telemetry slot as Both (tap gauge to swap), G-Force only, Altimeter only, or None on phone and Android Auto.",
            "L / 1 / 2 Trip Modes & Comet Tail" to "Switch between Live (L, clears 10s after trip end) and persistent Trip 1 / Trip 2 peak-hold slots (hold 1 or 2 to reset), plus an adjustable 0–5s G-Force comet tail and parked zero calibration.",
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
            "Geofenced & Directional Lockouts" to "Inspect cluster frequency signatures and manage directional (±45°) or omnidirectional mute zones for stationary K/X false sources while Ka and Laser stay protected.",
            "JSON Backup Export & Import" to "Export your complete encounter history and lockout rules to a portable JSON backup file or restore from an existing backup."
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
            "Live Drive Threat Briefs" to "Generate concise situational summaries combining active radar hits, upcoming road alerts, enforcement risk, and route traffic.",
            "Interactive Radar & Band Q&A" to "Ask natural-language questions about Ka 34.7/35.5 GHz, MRCD, K-band false filtering, corridor sizing, or detector behavior.",
            "Automated Encounter Tagging" to "Classify recent radar encounters into likely enforcement vs. stationary false patterns to keep your history organized.",
            "Hands-Free Voice Briefings" to "Trigger spoken threat summaries or Co-Pilot answers with audio ducking so your eyes stay on the road."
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
            "Units & Active Vehicle Summary" to "Toggle Imperial (mph, mi, ft) or Metric (km/h, km, m) globally and view the read-only active vehicle, detector, and cluster mode summary card.",
            "BSM Filter & Speed-Limit Margins" to "Suppress automotive K-band Blind Spot Monitors by manufacturer window (with 24.125/24.150 GHz police safeguards), configure X/K and Ka auto-mute delays, and set speed-limit voice margins.",
            "Headlights, Auto-Zoom & Breadcrumbs" to "Control System/Day/Night cockpit themes, sunrise/sunset or car-dark-mode avatar headlights, speed-based map auto-zoom, and 7-day cyan-to-amber route breadcrumbs.",
            "21-Day Tile Cache, Mute Zones & Safety" to "Monitor API/data savings in the 21-day map tile cache, manage garage/GPS-loss mute zones, and rely on the >5 mph passenger confirmation check before editing vehicle setup in motion."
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
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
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
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f, fill = false)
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
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Text(
                        text = versionDisplay,
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = colors.accent,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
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
                        Text(
                            text = "Mapping & Live Routing: TomTom Maps, TomTom Orbis Live Traffic & Extended Routing.\n" +
                                "Speed Limits & Camera Data: OpenStreetMap (OSM) & Overpass API contributors.\n" +
                                "Radar Hardware Telemetry: Uniden R8 / R7 Bluetooth Low Energy (BLE) telemetry.\n" +
                                "Crowdsourced Road Alerts: WzSabre (SABRE v1.2 IPC) police, speed trap, camera & hazard feed.\n" +
                                "Weather & Aviation Overlays: Open-Meteo, NOAA / IEM NEXRAD weather radar & ADS-B Exchange.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            softWrap = true,
                            overflow = TextOverflow.Visible,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("about_attribution_expanded_text")
                        )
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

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
            "API Keys (.env / BYOK)" to "Configure TOMTOM_API_KEY in .env (or AI Studio Secrets) for TomTom maps, live Orbis traffic, speed limits, and POIs, and place your google-services.json in app/ for Firebase/Gemini AI threat summaries.",
            "Required Permissions" to "Grant Fine Location, Bluetooth Scan/Connect, Notification, and Microphone permissions so foreground telemetry, detector auto-reconnect, and hands-free voice commands work reliably.",
            "Unrestricted Battery" to "Set Android Settings > Apps > Battery to Unrestricted for RadarHUD and WzSabre to prevent background sleep during long drives.",
            "Optional WzSabre Companion" to "Install WzSabre (app.sabre.wzsabre) to stream ahead-on-my-road police, speed trap, camera, and road hazard alerts over local broadcast IPC with automatic corridor dismissal."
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
            "Live Telemetry & Risk Mute" to "Monitor live radar bands, directional arrows, MHz-normalized frequencies, and SESSION counters (Ka/K/LSR/X/MRCD/W). Tap the Enforcement Risk circle for quick 2-way mute/unmute, or watch explicit MUTED radar badges.",
            "Android Auto NEXT/THEN & Map Controls" to "Follow the always-on Primary Turn Card with theme-aware NEXT/THEN cascading pills, tap empty map space on Android Auto to wake hidden action controls, and rely on in-garage CarHardware wheel-speed fallback when GPS drops.",
            "Startup Chips & Entrance Pins" to "Use Smart Home/Work Startup Destination Chips for one-tap routing, and customize Favorite Entrance Pins via Pin Here or manual Lat/Lon coordinates for exact garage or highway ramp arrivals.",
            "Route Comparison & Saved Trips" to "Search destinations on the Map tab, compare traffic delay pills, push guidance to Android Auto, and export completed Cockpit Saved Trips to CSV or JSON."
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
            "Garage vs. Guest Profiles" to "Permanent Garage profiles stay pinned in custom order, while unrecognized rentals appear in Guest and auto-prune after 45 days without connection. Back up or restore all profiles via SAF JSON export/import.",
            "Pinned Preview & Collapsible Editor" to "Customize 10 vehicle bodies with a pinned live car preview and multi-open editor sections (Color & Finish, Stripes, Vehicle Model, Roof/Trim, Reactive Effects, Map Scale & Storage). Setting Alert Perimeter Halo to Off suppresses alert flashes across all themes.",
            "Custom .zip Themes & Pit Wall" to "Import shareable .zip Custom Theme Packs in both Standard and Enthusiast modes with live preview chips and independent Theme Car Avatar, Audio Cues, and Voice Prompts toggles—or switch to the Enthusiast-only Pit Wall motorsport suite.",
            "BLE Detectors & Full-Trip Cluster" to "Pair Uniden R4/R4w, R8/R8w, or R9/R9w detectors in Devices, inspect or export/clear the 5 MB BLE hex console (.txt), check WzSabre status, and project Continuous 1 Hz Full-Trip guidance to your instrument cluster."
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
            "Lockouts & Auto-Mute Suggestions" to "Inspect cluster frequency signatures, review stationary K/X auto-mute suggestions, and manage directional (±45° for R8/R9) or omnidirectional (R4) mute zones while Ka and Laser stay protected.",
            "Heatmap JSON Backup & Voice Control" to "Export or import encounter history and lockouts via JSON, and use hands-free voice commands (\"mute\", \"unmute\", or \"lockout\" for K/X/MRCD with Ka/Laser safety refusal)."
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
            "HUD Scaling & BSM / Speed Margins" to "Adjust Android Auto Top HUD Text Size (1.0x / 1.15x / 1.30x), manufacturer-aware K-band BSM suppression (24.125/24.150 GHz police safeguards), X/K and Ka auto-mute delays, and speed-limit voice margins.",
            "Solar + Rain Headlights & Auto-Zoom" to "Use System/Day/Night themes, solar sunrise/sunset plus rain-activated avatar headlights, speed-based map auto-zoom, and 7-day Satellite-cased breadcrumbs (20 MB FIFO cap with on-demand clear).",
            "21-Day Tile Cache, Mute Zones & Safety" to "Monitor API/data savings in the 21-day TomTom tile cache, export 24h GPX 1.1 / GeoJSON trips, manage GPS-loss mute zones, and confirm >5 mph passenger mode before editing setup in motion."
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

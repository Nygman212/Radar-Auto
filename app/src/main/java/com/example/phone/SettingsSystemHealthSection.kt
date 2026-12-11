package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.service.MapsConfig
import com.example.state.RadarHudSettings
import com.example.state.SabreStatus
import com.example.state.ThreatSummaryStatus
import com.example.state.TomTomHealthStatus
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import kotlinx.coroutines.delay

private enum class HealthBadgeTone {
    OK,
    WARN,
    ERROR,
    ACTIVE
}

private data class HealthTileModel(
    val title: String,
    val statusLabel: String,
    val metricLabel: String,
    val tone: HealthBadgeTone,
    val testTag: String
)

/**
 * Compact System & API Health status row placed at the bottom of Settings adjacent to
 * Trip History & Activity Log. Collects health flows locally so live heartbeats and API
 * latency updates never trigger full-screen Settings recompositions.
 */
@Composable
internal fun SettingsSystemApiHealthRow(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    onOpenDiagnostics: () -> Unit,
    diagnosticsUnlocked: Boolean = settings.diagnosticsUnlocked,
    embeddedInAccordion: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val sabreStatus by viewModel.sabreStatus.collectAsStateWithLifecycle()
    val sabreIpc by viewModel.sabreIpcDiagnostics.collectAsStateWithLifecycle()
    val lastSabrePollMs by viewModel.lastSabrePollMs.collectAsStateWithLifecycle()
    val tomTomHealth by viewModel.tomTomApiHealth.collectAsStateWithLifecycle()
    val aiHealth by viewModel.aiTriageHealth.collectAsStateWithLifecycle()
    val r8ThreatSummary by viewModel.r8ThreatSummaryState.collectAsStateWithLifecycle()

    // Refresh relative heartbeat age cleanly every 5 seconds while Settings is visible
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val lastSabreHeartbeatMs = maxOf(sabreIpc.lastResponseAtMs ?: 0L, lastSabrePollMs ?: 0L)
    val sabreAgeSec = if (lastSabreHeartbeatMs > 0L) {
        ((nowMs - lastSabreHeartbeatMs).coerceAtLeast(0L) / 1_000L).toInt()
    } else {
        null
    }
    val sabreStaleThresholdSec = maxOf(settings.sabrePollingIntervalSec * 3, 90)
    val sabreTile = when {
        sabreIpc.consecutiveFetchTimeouts > 0 ||
            sabreStatus == SabreStatus.ERROR ||
            (!sabreIpc.lastErrorMessage.isNullOrBlank() && !sabreIpc.handshakeConfirmed) -> {
            val detail = if (sabreIpc.consecutiveFetchTimeouts > 0) {
                "${sabreIpc.consecutiveFetchTimeouts}x timeout"
            } else {
                "IPC err"
            }
            HealthTileModel(
                title = stringResource(R.string.system_health_sabre_label),
                statusLabel = "Timeout",
                metricLabel = detail,
                tone = HealthBadgeTone.ERROR,
                testTag = "health_badge_sabre"
            )
        }
        (sabreStatus == SabreStatus.PLUGIN_ACTIVE || sabreIpc.handshakeConfirmed) &&
            (sabreAgeSec == null || sabreAgeSec <= sabreStaleThresholdSec) -> {
            val detail = sabreAgeSec?.let { formatAgeCompact(it) } ?: "Active"
            HealthTileModel(
                title = stringResource(R.string.system_health_sabre_label),
                statusLabel = "Connected",
                metricLabel = detail,
                tone = HealthBadgeTone.OK,
                testTag = "health_badge_sabre"
            )
        }
        else -> {
            val detail = sabreAgeSec?.let { formatAgeCompact(it) } ?: "No beat"
            HealthTileModel(
                title = stringResource(R.string.system_health_sabre_label),
                statusLabel = "Stale",
                metricLabel = detail,
                tone = HealthBadgeTone.WARN,
                testTag = "health_badge_sabre"
            )
        }
    }

    val hasTomTomKey = MapsConfig.hasConfiguredTomTomKey()
    val tomTomTile = when {
        tomTomHealth.status == TomTomHealthStatus.KEY_ERROR -> {
            HealthTileModel(
                title = stringResource(R.string.system_health_tomtom_label),
                statusLabel = "Key Error",
                metricLabel = tomTomHealth.lastHttpCode?.let { "HTTP $it" } ?: "Invalid key",
                tone = HealthBadgeTone.ERROR,
                testTag = "health_badge_tomtom"
            )
        }
        tomTomHealth.status == TomTomHealthStatus.RATE_LIMIT -> {
            HealthTileModel(
                title = stringResource(R.string.system_health_tomtom_label),
                statusLabel = "Rate Limit",
                metricLabel = "HTTP 429",
                tone = HealthBadgeTone.WARN,
                testTag = "health_badge_tomtom"
            )
        }
        tomTomHealth.status == TomTomHealthStatus.NETWORK_ERROR -> {
            HealthTileModel(
                title = stringResource(R.string.system_health_tomtom_label),
                statusLabel = "Net Error",
                metricLabel = tomTomHealth.lastHttpCode?.let { "HTTP $it" } ?: "Offline",
                tone = HealthBadgeTone.ERROR,
                testTag = "health_badge_tomtom"
            )
        }
        !hasTomTomKey && tomTomHealth.lastLatencyMs == null -> {
            HealthTileModel(
                title = stringResource(R.string.system_health_tomtom_label),
                statusLabel = "Key Error",
                metricLabel = tomTomHealth.lastHttpCode?.let { "HTTP $it" } ?: "No key",
                tone = HealthBadgeTone.ERROR,
                testTag = "health_badge_tomtom"
            )
        }
        else -> {
            val latencyText = tomTomHealth.lastLatencyMs?.let { "${it} ms" } ?: "Key OK"
            HealthTileModel(
                title = stringResource(R.string.system_health_tomtom_label),
                statusLabel = "OK",
                metricLabel = latencyText,
                tone = HealthBadgeTone.OK,
                testTag = "health_badge_tomtom"
            )
        }
    }

    val aiTile = when {
        aiHealth.isAnalyzing || r8ThreatSummary is ThreatSummaryStatus.Analyzing -> {
            HealthTileModel(
                title = stringResource(R.string.system_health_ai_label),
                statusLabel = "Active",
                metricLabel = "Triaging…",
                tone = HealthBadgeTone.ACTIVE,
                testTag = "health_badge_ai"
            )
        }
        aiHealth.lastError != null || r8ThreatSummary is ThreatSummaryStatus.Error -> {
            val latency = aiHealth.lastLatencyMs?.let { "${it} ms" } ?: "Retry"
            HealthTileModel(
                title = stringResource(R.string.system_health_ai_label),
                statusLabel = "Error",
                metricLabel = latency,
                tone = HealthBadgeTone.ERROR,
                testTag = "health_badge_ai"
            )
        }
        else -> {
            val latencyText = aiHealth.lastLatencyMs?.let { "${it} ms" } ?: "Standby"
            HealthTileModel(
                title = stringResource(R.string.system_health_ai_label),
                statusLabel = "Ready",
                metricLabel = latencyText,
                tone = HealthBadgeTone.OK,
                testTag = "health_badge_ai"
            )
        }
    }

    val cardShape = RoundedCornerShape(if (embeddedInAccordion) 14.dp else 18.dp)
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (embeddedInAccordion) colors.cardElevated else colors.card
        ),
        border = BorderStroke(1.dp, colors.outline),
        shape = cardShape,
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .then(
                if (diagnosticsUnlocked) {
                    Modifier.clickable(
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.system_health_open_diagnostics_cd),
                        onClick = onOpenDiagnostics
                    )
                } else {
                    Modifier
                }
            )
            .testTag("settings_system_api_health_row")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.MonitorHeart,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.system_health_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 2,
                        softWrap = true,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (diagnosticsUnlocked) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.nav_diagnostics),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = stringResource(R.string.system_health_open_diagnostics_cd),
                            tint = colors.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(sabreTile, tomTomTile, aiTile).forEach { tile ->
                    CompactHealthBadgeTile(
                        tile = tile,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactHealthBadgeTile(
    tile: HealthTileModel,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val dotColor: Color
    val badgeBg: Color
    val badgeFg: Color
    when (tile.tone) {
        HealthBadgeTone.OK -> {
            dotColor = colors.onSuccess
            badgeBg = colors.successBg
            badgeFg = colors.onSuccess
        }
        HealthBadgeTone.WARN -> {
            dotColor = colors.onWarning
            badgeBg = colors.warningBg
            badgeFg = colors.onWarning
        }
        HealthBadgeTone.ERROR -> {
            dotColor = colors.onDanger
            badgeBg = colors.dangerBg
            badgeFg = colors.onDanger
        }
        HealthBadgeTone.ACTIVE -> {
            dotColor = colors.onAccentContainer
            badgeBg = colors.accentContainer
            badgeFg = colors.onAccentContainer
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f)),
        modifier = modifier
            .heightIn(min = 66.dp)
            .testTag(tile.testTag)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = tile.title,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = colors.textSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = badgeBg
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = tile.statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = badgeFg,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                text = tile.metricLabel,
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = colors.textMuted,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatAgeCompact(ageSec: Int): String {
    return when {
        ageSec < 60 -> "${ageSec}s ago"
        ageSec < 3600 -> "${ageSec / 60}m ago"
        else -> ">1h ago"
    }
}

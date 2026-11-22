package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.state.NavSdkStatus
import com.example.ui.theme.RadarTheme

/**
 * Shared cockpit onboarding banner. Telemetry and road-alert card modules live in
 * [CockpitTelemetryCards.kt] and [CockpitRoadAlertsCards.kt].
 */
@Composable
internal fun OnboardingActionCard(
    navStatus: NavSdkStatus,
    navMessage: String,
    permissionsGranted: Boolean,
    onAcceptTerms: () -> Unit,
    onOpenDevices: () -> Unit
) {
    val tc = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = tc.warningAccent.copy(alpha = 0.14f)),
        border = BorderStroke(1.dp, tc.warningAccent.copy(alpha = 0.55f)),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = tc.warningAccent)
                Text(
                    text = "Pre-Drive Setup Required",
                    style = MaterialTheme.typography.titleMedium,
                    color = tc.warningAccent
                )
            }
            Text(
                text = navMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (navStatus == NavSdkStatus.TERMS_REQUIRED ||
                    navStatus == NavSdkStatus.UNINITIALIZED ||
                    navStatus == NavSdkStatus.ERROR
                ) {
                    Button(
                        onClick = onAcceptTerms,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("accept_terms_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tc.warningBg,
                            contentColor = tc.onWarning
                        )
                    ) {
                        Text(
                            if (navStatus == NavSdkStatus.ERROR) "Retry TomTom Nav"
                            else stringResource(R.string.accept_nav_terms)
                        )
                    }
                }
                if (!permissionsGranted) {
                    OutlinedButton(
                        onClick = onOpenDevices,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("open_permissions_button")
                    ) {
                        Text("Permissions")
                    }
                }
            }
        }
    }
}

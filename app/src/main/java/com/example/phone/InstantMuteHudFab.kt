package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.HudPlaqueDark
import com.example.ui.theme.HudPlaqueLight
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber

/**
 * Large, high-contrast HUD Floating Action Button for driving safety.
 * Single tap immediately silences active/incoming radar audio for 30 seconds (max mute cap)
 * with an unmistakable countdown readout; tapping while muted restores audio early.
 */
@Composable
fun InstantMuteHudFab(
    remainingSeconds: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isMuted = remainingSeconds > 0
    val containerColor = if (isMuted) LaserCrimson else RadarAmber
    val contentColor = if (isMuted) HudPlaqueLight else CockpitObsidian
    val borderColor = if (isMuted) HudPlaqueLight else HudPlaqueDark
    val a11yLabel = if (isMuted) {
        "Instant Mute active, $remainingSeconds seconds remaining. Tap to unmute radar audio."
    } else {
        "Instant Mute radar audio alerts for 30 seconds."
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = containerColor,
        contentColor = contentColor,
        shadowElevation = FloatingActionButtonDefaults.elevation().let { 8.dp },
        border = BorderStroke(2.dp, borderColor.copy(alpha = 0.9f)),
        modifier = modifier
            .heightIn(min = 64.dp)
            .semantics { contentDescription = a11yLabel }
            .testTag("instant_mute_fab")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = if (isMuted) Icons.Default.NotificationsOff else Icons.AutoMirrored.Filled.VolumeOff,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(
                    text = if (isMuted) "MUTED • ${remainingSeconds}s" else "INSTANT MUTE",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.ExtraBold,
                    style = MaterialTheme.typography.titleMedium,
                    color = contentColor,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = if (isMuted) "TAP TO UNMUTE EARLY" else "SILENCE RADAR 30s",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = contentColor.copy(alpha = 0.88f),
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

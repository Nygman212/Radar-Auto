package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EditLocationAlt
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.state.FavoriteDestination
import com.example.state.FavoriteDestinationsStore
import com.example.state.FavoriteEtaSummary
import com.example.state.FavoriteSlotType
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RouteDestination
import com.example.state.UnidenAlert
import java.util.Locale
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextSecondary
import com.example.uniden.RadarSignalIntelligence

internal sealed interface FavoriteCandidate {
    val displayName: String
    val displayAddress: String

    data class FromPrediction(val item: PlacePredictionItem) : FavoriteCandidate {
        override val displayName: String = item.primaryText
        override val displayAddress: String = item.secondaryText
    }

    data class FromDestination(val destination: RouteDestination) : FavoriteCandidate {
        override val displayName: String = destination.name
        override val displayAddress: String = destination.address
    }

    data object FromCurrentGps : FavoriteCandidate {
        override val displayName: String = "Current GPS Location"
        override val displayAddress: String = "Uses your live GPS coordinates"
    }
}

@Composable
internal fun FavoriteSpeedDialsSection(
    favorites: List<FavoriteDestination>,
    hasCurrentLocation: Boolean,
    onSelectFavorite: (FavoriteDestination) -> Unit,
    onRemoveFavorite: (String) -> Unit,
    onRequestAssignSlot: (FavoriteSlotType) -> Unit,
    favoriteEtas: Map<String, FavoriteEtaSummary> = emptyMap(),
    onEditEntrancePin: ((FavoriteDestination) -> Unit)? = null,
    evBadgeResolver: ((FavoriteDestination, FavoriteEtaSummary?) -> PhoneRouteEvBadgeModel?)? = null,
    isCompactEvBadge: Boolean = true,
    modifier: Modifier = Modifier
) {
    val homeFav = remember(favorites) { favorites.firstOrNull { it.slotType == FavoriteSlotType.HOME } }
    val workFav = remember(favorites) { favorites.firstOrNull { it.slotType == FavoriteSlotType.WORK } }
    val customFavs = remember(favorites) { favorites.filter { it.slotType == FavoriteSlotType.CUSTOM } }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("speed_dials_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.speed_dials_title),
                style = MaterialTheme.typography.titleMedium,
                color = TextSecondary
            )
            if (hasCurrentLocation) {
                TextButton(
                    onClick = { onRequestAssignSlot(FavoriteSlotType.CUSTOM) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("save_current_gps_favorite_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.AddLocationAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = ElectricCyan
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save Current Spot", color = ElectricCyan)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val homeEta = homeFav?.let { favoriteEtas[it.id] }
            SpeedDialSlotCard(
                slotLabel = stringResource(R.string.favorite_home),
                icon = Icons.Default.Home,
                accent = SignalEmerald,
                favorite = homeFav,
                etaSummary = homeEta,
                evBadge = homeFav?.let { evBadgeResolver?.invoke(it, homeEta) },
                onClick = {
                    if (homeFav != null) {
                        onSelectFavorite(homeFav)
                    } else {
                        onRequestAssignSlot(FavoriteSlotType.HOME)
                    }
                },
                onEditOrClear = {
                    if (homeFav != null) {
                        onRemoveFavorite(homeFav.id)
                    } else {
                        onRequestAssignSlot(FavoriteSlotType.HOME)
                    }
                },
                onEditEntrancePin = if (homeFav != null && onEditEntrancePin != null) {
                    { onEditEntrancePin(homeFav) }
                } else {
                    null
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("speed_dial_home")
            )

            val workEta = workFav?.let { favoriteEtas[it.id] }
            SpeedDialSlotCard(
                slotLabel = stringResource(R.string.favorite_work),
                icon = Icons.Default.Work,
                accent = ElectricCyan,
                favorite = workFav,
                etaSummary = workEta,
                evBadge = workFav?.let { evBadgeResolver?.invoke(it, workEta) },
                onClick = {
                    if (workFav != null) {
                        onSelectFavorite(workFav)
                    } else {
                        onRequestAssignSlot(FavoriteSlotType.WORK)
                    }
                },
                onEditOrClear = {
                    if (workFav != null) {
                        onRemoveFavorite(workFav.id)
                    } else {
                        onRequestAssignSlot(FavoriteSlotType.WORK)
                    }
                },
                onEditEntrancePin = if (workFav != null && onEditEntrancePin != null) {
                    { onEditEntrancePin(workFav) }
                } else {
                    null
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("speed_dial_work")
            )
        }

        if (customFavs.isNotEmpty()) {
            FlowWrapRow(
                horizontalSpacing = 8.dp,
                verticalSpacing = 8.dp
            ) {
                customFavs.forEach { fav ->
                    val eta = favoriteEtas[fav.id]
                    val etaTint = when {
                        eta == null -> RadarAmber
                        eta.delayMinutes >= 5 -> LaserCrimson
                        eta.delayMinutes >= 1 -> RadarAmber
                        else -> SignalEmerald
                    }
                    val customEvBadge = evBadgeResolver?.invoke(fav, eta)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, RadarAmber.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clickable { onSelectFavorite(fav) }
                            .testTag("speed_dial_custom_${fav.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = RadarAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = fav.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (fav.hasEntrancePin) {
                                    EntrancePinActiveBadge(
                                        modifier = Modifier.testTag("entrance_pin_active_badge_${fav.id}")
                                    )
                                }
                                if (customEvBadge != null) {
                                    PhoneEvRouteEstimateBadge(
                                        badge = customEvBadge,
                                        compact = isCompactEvBadge,
                                        modifier = Modifier.testTag("speed_dial_ev_badge_${fav.id}")
                                    )
                                }
                            }
                            if (eta != null) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = etaTint.copy(alpha = 0.18f),
                                    border = BorderStroke(1.dp, etaTint.copy(alpha = 0.5f)),
                                    modifier = Modifier.testTag("speed_dial_eta_${fav.id}")
                                ) {
                                    Text(
                                        text = eta.formattedEtaLabel(),
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = etaTint,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            if (onEditEntrancePin != null) {
                                IconButton(
                                    onClick = { onEditEntrancePin(fav) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("edit_entrance_pin_${fav.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.EditLocationAlt,
                                        contentDescription = "Edit Entrance Pin for ${fav.label}",
                                        tint = if (fav.hasEntrancePin) ElectricCyan else TextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onRemoveFavorite(fav.id) },
                                modifier = Modifier
                                    .size(40.dp)
                                    .testTag("remove_favorite_${fav.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Remove ${fav.label}",
                                    tint = TextSecondary,
                                    modifier = Modifier.size(16.dp)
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
private fun EntrancePinActiveBadge(
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = ElectricCyan.copy(alpha = 0.15f),
        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.55f)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(
                imageVector = Icons.Default.PushPin,
                contentDescription = null,
                tint = ElectricCyan,
                modifier = Modifier.size(10.dp)
            )
            Text(
                text = "Entrance Pin Active",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = ElectricCyan,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SpeedDialSlotCard(
    slotLabel: String,
    icon: ImageVector,
    accent: Color,
    favorite: FavoriteDestination?,
    etaSummary: FavoriteEtaSummary? = null,
    evBadge: PhoneRouteEvBadgeModel? = null,
    onClick: () -> Unit,
    onEditOrClear: () -> Unit,
    onEditEntrancePin: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(
            width = 1.dp,
            color = if (favorite != null) accent.copy(alpha = 0.65f) else CockpitOutline
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .heightIn(min = 64.dp)
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 10.dp, bottom = if (favorite != null && (onEditEntrancePin != null || favorite.hasEntrancePin || evBadge != null)) 2.dp else 10.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = accent.copy(alpha = if (favorite != null) 0.18f else 0.08f),
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = slotLabel,
                            tint = if (favorite != null) accent else TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = slotLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (etaSummary != null) {
                            val etaColor = when {
                                etaSummary.delayMinutes >= 5 -> LaserCrimson
                                etaSummary.delayMinutes >= 1 -> RadarAmber
                                else -> SignalEmerald
                            }
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = etaColor.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, etaColor.copy(alpha = 0.55f)),
                                modifier = Modifier.testTag("speed_dial_eta_${slotLabel.lowercase()}")
                            ) {
                                Text(
                                    text = etaSummary.formattedEtaLabel(),
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = etaColor,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = favorite?.destination?.name ?: stringResource(R.string.favorite_tap_to_set),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (favorite != null) accent else TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (favorite != null) {
                    IconButton(
                        onClick = onEditOrClear,
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("clear_${slotLabel.lowercase()}_favorite")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Clear $slotLabel",
                            tint = TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
            if (favorite != null && evBadge != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = if (onEditEntrancePin != null || favorite.hasEntrancePin) 2.dp else 8.dp)
                ) {
                    PhoneEvRouteEstimateBadge(
                        badge = evBadge,
                        compact = true,
                        modifier = Modifier.testTag("speed_dial_ev_${slotLabel.lowercase()}")
                    )
                }
            }
            if (favorite != null && (onEditEntrancePin != null || favorite.hasEntrancePin)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (favorite.hasEntrancePin) {
                        EntrancePinActiveBadge(
                            modifier = Modifier.testTag("entrance_pin_active_badge_${favorite.id}")
                        )
                    } else {
                        Text(
                            text = "Entrance Pin",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (onEditEntrancePin != null) {
                        IconButton(
                            onClick = onEditEntrancePin,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("edit_entrance_pin_${favorite.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.EditLocationAlt,
                                contentDescription = "Edit Entrance Pin for $slotLabel",
                                tint = if (favorite.hasEntrancePin) ElectricCyan else TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun EntrancePinEditorDialog(
    favorite: FavoriteDestination,
    pinHereCoordinates: LatLngPoint?,
    onDismiss: () -> Unit,
    onSavePin: (Double, Double) -> Unit,
    onClearPin: () -> Unit,
    onToggleGarageMuteZone: (Boolean) -> Unit = { enabled ->
        RadarAppState.requestToggleFavoriteGarageMuteZone(favorite, enabled)
    }
) {
    val gpsLossZones by RadarAppState.gpsLossZones.collectAsStateWithLifecycle()
    val currentSpeedMph by RadarAppState.currentSpeedMph.collectAsStateWithLifecycle()
    val passengerOverrideConfirmed by RadarAppState.passengerOverrideConfirmed.collectAsStateWithLifecycle()

    val isGarageMuteZoneEnabled = remember(favorite, gpsLossZones) {
        RadarAppState.hasEnabledGarageMuteZoneForFavorite(favorite, gpsLossZones)
    }
    val isMotionLocked = currentSpeedMph > RadarAppState.PASSENGER_LOCK_SPEED_THRESHOLD_MPH &&
        !passengerOverrideConfirmed

    var latInput by remember(favorite.id, favorite.entranceLat) {
        mutableStateOf(
            favorite.entranceLat?.let { String.format(Locale.US, "%.6f", it) }.orEmpty()
        )
    }
    var lonInput by remember(favorite.id, favorite.entranceLon) {
        mutableStateOf(
            favorite.entranceLon?.let { String.format(Locale.US, "%.6f", it) }.orEmpty()
        )
    }

    val parsedLat = latInput.trim().toDoubleOrNull()
    val parsedLon = lonInput.trim().toDoubleOrNull()
    val isValid = FavoriteDestinationsStore.isValidEntrancePin(parsedLat, parsedLon)
    val hasAnyInput = latInput.isNotBlank() || lonInput.isNotBlank()
    val isLatError = latInput.isNotBlank() && (parsedLat == null || !parsedLat.isFinite() || parsedLat !in -90.0..90.0)
    val isLonError = lonInput.isNotBlank() && (parsedLon == null || !parsedLon.isFinite() || parsedLon !in -180.0..180.0)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Entrance Pin • ${favorite.label}",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (favorite.hasEntrancePin) {
                    EntrancePinActiveBadge(
                        modifier = Modifier.testTag("entrance_pin_dialog_active_badge")
                    )
                }
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = CockpitCardElevated,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (isGarageMuteZoneEnabled) SignalEmerald.copy(alpha = 0.55f) else CockpitOutline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("favorite_garage_mute_card")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = if (isMotionLocked) Icons.Default.Lock else Icons.Default.Garage,
                            contentDescription = null,
                            tint = when {
                                isMotionLocked -> RadarAmber
                                isGarageMuteZoneEnabled -> SignalEmerald
                                else -> TextSecondary
                            },
                            modifier = Modifier.size(20.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Garage Mute Zone (150 m)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (isMotionLocked) {
                                    "Disabled while driving > 5 mph"
                                } else {
                                    "Auto-mutes inside 150 m at <= 12 mph"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isMotionLocked) RadarAmber else TextSecondary
                            )
                        }
                        Switch(
                            checked = isGarageMuteZoneEnabled,
                            onCheckedChange = { enabled ->
                                if (!isMotionLocked) {
                                    onToggleGarageMuteZone(enabled)
                                }
                            },
                            enabled = !isMotionLocked,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = CockpitObsidian,
                                checkedTrackColor = SignalEmerald
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .semantics {
                                    contentDescription = "Garage Mute Zone 150 meters for ${favorite.label}"
                                }
                                .testTag("favorite_garage_mute_toggle")
                        )
                    }
                }

                Text(
                    text = "Route directly to exact driveway or garage entrance coordinates while keeping \"${favorite.label}\" as the display name.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )

                OutlinedButton(
                    onClick = {
                        pinHereCoordinates?.let { pt ->
                            latInput = String.format(Locale.US, "%.6f", pt.lat)
                            lonInput = String.format(Locale.US, "%.6f", pt.lng)
                        }
                    },
                    enabled = pinHereCoordinates != null,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("entrance_pin_here_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.MyLocation,
                        contentDescription = null,
                        tint = if (pinHereCoordinates != null) ElectricCyan else TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (pinHereCoordinates != null) {
                            "Pin Here (${String.format(Locale.US, "%.5f, %.5f", pinHereCoordinates.lat, pinHereCoordinates.lng)})"
                        } else {
                            "Pin Here (Waiting for GPS fix)"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedTextField(
                    value = latInput,
                    onValueChange = { latInput = it },
                    label = { Text("Latitude (-90 to 90)") },
                    placeholder = { Text("e.g. 37.334606") },
                    singleLine = true,
                    isError = isLatError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("entrance_pin_lat_input")
                )

                OutlinedTextField(
                    value = lonInput,
                    onValueChange = { lonInput = it },
                    label = { Text("Longitude (-180 to 180)") },
                    placeholder = { Text("e.g. -122.009102") },
                    singleLine = true,
                    isError = isLonError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("entrance_pin_lon_input")
                )

                if (hasAnyInput && !isValid) {
                    Text(
                        text = "Enter valid coordinates: Latitude -90..90, Longitude -180..180.",
                        style = MaterialTheme.typography.bodySmall,
                        color = LaserCrimson,
                        modifier = Modifier.testTag("entrance_pin_validation_error")
                    )
                }

                if (favorite.hasEntrancePin) {
                    TextButton(
                        onClick = onClearPin,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("entrance_pin_clear_button")
                    ) {
                        Text(
                            text = "Clear Pin (Revert to Address)",
                            color = RadarAmber
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (parsedLat != null && parsedLon != null && isValid) {
                        onSavePin(parsedLat, parsedLon)
                    }
                },
                enabled = isValid,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("entrance_pin_save_button")
            ) {
                Text("Save Pin")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
internal fun AssignFavoriteDialog(
    candidate: FavoriteCandidate,
    initialSlot: FavoriteSlotType,
    onDismiss: () -> Unit,
    onConfirm: (FavoriteSlotType, String) -> Unit
) {
    var selectedSlot by remember(candidate, initialSlot) { mutableStateOf(initialSlot) }
    var customLabel by remember(candidate) {
        mutableStateOf(
            if (candidate is FavoriteCandidate.FromCurrentGps) "" else candidate.displayName
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.save_as_favorite),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = candidate.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = ElectricCyan,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (candidate.displayAddress.isNotBlank()) {
                    Text(
                        text = candidate.displayAddress,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedSlot == FavoriteSlotType.HOME,
                        onClick = { selectedSlot = FavoriteSlotType.HOME },
                        label = { Text("Home") },
                        leadingIcon = {
                            Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SignalEmerald.copy(alpha = 0.2f),
                            selectedLabelColor = SignalEmerald
                        ),
                        modifier = Modifier.testTag("dialog_slot_home")
                    )
                    FilterChip(
                        selected = selectedSlot == FavoriteSlotType.WORK,
                        onClick = { selectedSlot = FavoriteSlotType.WORK },
                        label = { Text("Work") },
                        leadingIcon = {
                            Icon(Icons.Default.Work, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyanDim,
                            selectedLabelColor = ElectricCyan
                        ),
                        modifier = Modifier.testTag("dialog_slot_work")
                    )
                    FilterChip(
                        selected = selectedSlot == FavoriteSlotType.CUSTOM,
                        onClick = { selectedSlot = FavoriteSlotType.CUSTOM },
                        label = { Text("Custom") },
                        leadingIcon = {
                            Icon(Icons.Default.Star, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RadarAmber.copy(alpha = 0.2f),
                            selectedLabelColor = RadarAmber
                        ),
                        modifier = Modifier.testTag("dialog_slot_custom")
                    )
                }
                if (selectedSlot == FavoriteSlotType.CUSTOM) {
                    OutlinedTextField(
                        value = customLabel,
                        onValueChange = { customLabel = it },
                        label = { Text("Favorite Name") },
                        placeholder = { Text("Gym, Mom's House, Track...") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dialog_custom_favorite_label")
                    )
                }
            }
        },
        confirmButton = {
            OutlinedButton(
                onClick = {
                    val label = when (selectedSlot) {
                        FavoriteSlotType.HOME -> "Home"
                        FavoriteSlotType.WORK -> "Work"
                        FavoriteSlotType.CUSTOM -> customLabel.trim().ifBlank { candidate.displayName }
                    }
                    onConfirm(selectedSlot, label)
                },
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("dialog_confirm_save_favorite")
            ) {
                Text("Save Speed Dial")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Cancel")
            }
        }
    )
}

/**
 * Oversized high-contrast radar alert banner overlaid at the top of the phone map view
 * whenever the Uniden R8 reports an active hit. Updates visually in real time even after
 * the one-time voice announcement completes.
 */
@Composable
internal fun EnlargedMapRadarAlertBanner(
    alert: UnidenAlert,
    isMuted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = when (alert.band) {
        RadarBand.LASER, RadarBand.KA -> LaserCrimson
        RadarBand.MRCD, RadarBand.POP, RadarBand.K -> RadarAmber
        else -> ElectricCyan
    }
    val gunFamily = remember(alert.band, alert.frequencyGhz) {
        RadarSignalIntelligence.identifyGunFamilyHint(alert.band, alert.frequencyGhz)
    }
    val directionIcon = when (alert.direction) {
        RadarDirection.FRONT -> Icons.Default.ArrowUpward
        RadarDirection.REAR -> Icons.Default.ArrowDownward
        RadarDirection.SIDE -> Icons.Default.SwapHoriz
        RadarDirection.UNKNOWN -> Icons.Default.GpsFixed
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = CockpitObsidian.copy(alpha = 0.94f),
        border = BorderStroke(2.5.dp, accent),
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("map_active_radar_banner")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${alert.band.displayName.uppercase()} ${alert.formattedFrequency()}",
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 22.sp,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val subtitle = buildString {
                        if (gunFamily != null) append(gunFamily)
                        if (isMuted) {
                            if (isNotEmpty()) append(" • ")
                            append("MUTED")
                        }
                    }
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = ElectricCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = accent.copy(alpha = 0.22f),
                    border = BorderStroke(1.5.dp, accent)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = directionIcon,
                            contentDescription = alert.direction.displayName,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = alert.direction.shortLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                    }
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
            ) {
                val maxBars = alert.maxBars.coerceAtLeast(1)
                val gap = 5.dp.toPx()
                val totalGap = gap * (maxBars - 1)
                val barWidth = (size.width - totalGap) / maxBars
                for (i in 0 until maxBars) {
                    val active = i < alert.signalBars
                    val barColor = when {
                        !active -> CockpitCardElevated
                        i >= maxBars - 2 -> LaserCrimson
                        i >= maxBars / 2 -> RadarAmber
                        else -> accent
                    }
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(x = i * (barWidth + gap), y = 0f),
                        size = Size(width = barWidth, height = size.height),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                }
            }
        }
    }
}

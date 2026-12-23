package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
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
import androidx.compose.material.icons.filled.Remove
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.MapThemeResolver
import com.example.service.MapTileCacheManager
import com.example.service.MapsConfig
import com.example.state.FavoriteDestination
import com.example.state.FavoriteDestinationsStore
import com.example.state.FavoriteEtaSummary
import com.example.state.FavoriteSlotType
import com.example.state.LatLngPoint
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RouteDestination
import com.example.state.UnidenAlert
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextSecondary
import com.example.uniden.RadarSignalIntelligence
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

private val COORDINATE_PAIR_DELIMITER_REGEX = Regex("[,;\\s]+")
private const val ENTRANCE_PIN_PICKER_INITIAL_ZOOM = 18.0
private const val REFERENCE_DOT_DARK_HALO_ARGB = 0xCC0F172A.toInt()
internal const val COMPACT_SLAB_WIDTH_DP: Int = 400

/**
 * Pure-JVM breakpoint helper for narrow folded cover / slab displays (`maxWidth < 400.dp`).
 */
internal fun isCompactSlabCoverWidth(widthDp: Int): Boolean = widthDp < COMPACT_SLAB_WIDTH_DP

/**
 * Pure-JVM parser for pasted coordinate pairs in comma- or whitespace-separated forms
 * (e.g., `"41.01694, -73.77447"`, `"41.01694,-73.77447"`, `"(41.01694, -73.77447)"`),
 * validated via [FavoriteDestinationsStore.isValidEntrancePin].
 */
internal fun parseCoordinatePairInput(raw: String): Pair<Double, Double>? {
    val cleaned = raw.trim()
        .trimStart('(', '[')
        .trimEnd(')', ']')
        .trim()
    if (cleaned.isEmpty()) return null
    val tokens = cleaned.split(COORDINATE_PAIR_DELIMITER_REGEX).filter { it.isNotEmpty() }
    if (tokens.size != 2) return null
    val lat = tokens[0].toDoubleOrNull() ?: return null
    val lon = tokens[1].toDoubleOrNull() ?: return null
    if (!FavoriteDestinationsStore.isValidEntrancePin(lat, lon)) return null
    return lat to lon
}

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

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .testTag("speed_dials_section")
    ) {
        val isCompactSlab = isCompactSlabCoverWidth(maxWidth.value.toInt())
        val chipMaxWidth = maxWidth
        val sectionSpacing = if (isCompactSlab) 8.dp else 10.dp
        val slotRowSpacing = if (isCompactSlab) 6.dp else 10.dp

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(sectionSpacing)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (isCompactSlab) 4.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.speed_dials_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = TextSecondary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (hasCurrentLocation) {
                    TextButton(
                        onClick = { onRequestAssignSlot(FavoriteSlotType.CUSTOM) },
                        contentPadding = if (isCompactSlab) {
                            PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        } else {
                            PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("save_current_gps_favorite_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AddLocationAlt,
                            contentDescription = null,
                            modifier = Modifier.size(if (isCompactSlab) 16.dp else 18.dp),
                            tint = ElectricCyan
                        )
                        Spacer(modifier = Modifier.width(if (isCompactSlab) 4.dp else 6.dp))
                        Text(
                            text = "Save Current Spot",
                            color = ElectricCyan,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(slotRowSpacing)
            ) {
                val homeEta = homeFav?.let { favoriteEtas[it.id] }
                SpeedDialSlotCard(
                    slotLabel = stringResource(R.string.favorite_home),
                    icon = Icons.Default.Home,
                    accent = SignalEmerald,
                    favorite = homeFav,
                    etaSummary = homeEta,
                    evBadge = homeFav?.let { evBadgeResolver?.invoke(it, homeEta) },
                    isCompactSlab = isCompactSlab,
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
                    isCompactSlab = isCompactSlab,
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
                    horizontalSpacing = if (isCompactSlab) 6.dp else 8.dp,
                    verticalSpacing = if (isCompactSlab) 6.dp else 8.dp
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
                                .widthIn(max = chipMaxWidth)
                                .heightIn(min = 48.dp)
                                .clickable { onSelectFavorite(fav) }
                                .testTag("speed_dial_custom_${fav.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(
                                    start = if (isCompactSlab) 8.dp else 12.dp,
                                    end = if (isCompactSlab) 2.dp else 4.dp,
                                    top = 4.dp,
                                    bottom = 4.dp
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(if (isCompactSlab) 4.dp else 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = null,
                                    tint = RadarAmber,
                                    modifier = Modifier.size(if (isCompactSlab) 14.dp else 16.dp)
                                )
                                Column(
                                    modifier = Modifier.weight(1f, fill = false),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = fav.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (fav.hasEntrancePin) {
                                        EntrancePinActiveBadge(
                                            isCompactSlab = isCompactSlab,
                                            modifier = Modifier.testTag("entrance_pin_active_badge_${fav.id}")
                                        )
                                    }
                                    if (customEvBadge != null) {
                                        PhoneEvRouteEstimateBadge(
                                            badge = customEvBadge,
                                            compact = isCompactEvBadge || isCompactSlab,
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
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(
                                                horizontal = if (isCompactSlab) 4.dp else 6.dp,
                                                vertical = 2.dp
                                            )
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
                                        .size(48.dp)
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
}

@Composable
private fun EntrancePinActiveBadge(
    isCompactSlab: Boolean = false,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = ElectricCyan.copy(alpha = 0.15f),
        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.55f)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (isCompactSlab) 4.dp else 5.dp,
                vertical = 1.dp
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isCompactSlab) 2.dp else 3.dp)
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
                softWrap = false,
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
    isCompactSlab: Boolean = false,
    onClick: () -> Unit,
    onEditOrClear: () -> Unit,
    onEditEntrancePin: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val startPad = if (isCompactSlab) 8.dp else 12.dp
    val endPad = if (isCompactSlab) 2.dp else 4.dp
    val rowGap = if (isCompactSlab) 6.dp else 10.dp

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
                    .padding(
                        start = startPad,
                        top = if (isCompactSlab) 8.dp else 10.dp,
                        bottom = if (favorite != null && (onEditEntrancePin != null || favorite.hasEntrancePin || evBadge != null)) 2.dp else if (isCompactSlab) 8.dp else 10.dp,
                        end = endPad
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(rowGap)
            ) {
                Surface(
                    shape = RoundedCornerShape(if (isCompactSlab) 8.dp else 10.dp),
                    color = accent.copy(alpha = if (favorite != null) 0.18f else 0.08f),
                    modifier = Modifier.size(if (isCompactSlab) 30.dp else 36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = slotLabel,
                            tint = if (favorite != null) accent else TextSecondary,
                            modifier = Modifier.size(if (isCompactSlab) 16.dp else 20.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (isCompactSlab) 4.dp else 6.dp)
                    ) {
                        Text(
                            text = slotLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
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
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(
                                        horizontal = if (isCompactSlab) 4.dp else 5.dp,
                                        vertical = 1.dp
                                    )
                                )
                            }
                        }
                    }
                    Text(
                        text = favorite?.destination?.name ?: stringResource(R.string.favorite_tap_to_set),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (favorite != null) accent else TextSecondary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (favorite != null) {
                    IconButton(
                        onClick = onEditOrClear,
                        modifier = Modifier
                            .size(48.dp)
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
                        .padding(
                            start = startPad,
                            end = startPad,
                            top = 2.dp,
                            bottom = if (onEditEntrancePin != null || favorite.hasEntrancePin) 2.dp else 8.dp
                        )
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
                        .padding(start = startPad, end = endPad, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (isCompactSlab) 4.dp else 6.dp)
                ) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (favorite.hasEntrancePin) {
                            EntrancePinActiveBadge(
                                isCompactSlab = isCompactSlab,
                                modifier = Modifier.testTag("entrance_pin_active_badge_${favorite.id}")
                            )
                        } else {
                            Text(
                                text = "Entrance Pin",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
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
    },
    onSaveStreetOverride: ((String?) -> Unit)? = null
) {
    val tc = RadarTheme.colors
    val gpsLossZones by RadarAppState.gpsLossZones.collectAsStateWithLifecycle()
    val currentSpeedMph by RadarAppState.currentSpeedMph.collectAsStateWithLifecycle()
    val passengerOverrideConfirmed by RadarAppState.passengerOverrideConfirmed.collectAsStateWithLifecycle()
    val settings by RadarAppState.settings.collectAsStateWithLifecycle()
    val tomTomKeyRevision by RadarAppState.tomTomKeyRevision.collectAsStateWithLifecycle()
    val hasTomTomKey = remember(tomTomKeyRevision) { MapsConfig.hasConfiguredTomTomKey() }
    val useDarkMap = when (settings.mapStyleMode) {
        MapStyleMode.DARK -> true
        MapStyleMode.LIGHT -> false
        MapStyleMode.AUTO -> tc.isDark
    }

    val isGarageMuteZoneEnabled = remember(favorite, gpsLossZones) {
        RadarAppState.hasEnabledGarageMuteZoneForFavorite(favorite, gpsLossZones)
    }
    val isMotionLocked = currentSpeedMph > RadarAppState.PASSENGER_LOCK_SPEED_THRESHOLD_MPH &&
        !passengerOverrideConfirmed

    val initialMapCenter = remember(
        favorite.id,
        favorite.entranceLat,
        favorite.entranceLon,
        favorite.destination.lat,
        favorite.destination.lng,
        pinHereCoordinates
    ) {
        when {
            FavoriteDestinationsStore.isValidEntrancePin(favorite.entranceLat, favorite.entranceLon) ->
                LatLngPoint(favorite.entranceLat!!, favorite.entranceLon!!)
            FavoriteDestinationsStore.isValidEntrancePin(favorite.destination.lat, favorite.destination.lng) ->
                LatLngPoint(favorite.destination.lat, favorite.destination.lng)
            pinHereCoordinates != null &&
                FavoriteDestinationsStore.isValidEntrancePin(pinHereCoordinates.lat, pinHereCoordinates.lng) ->
                pinHereCoordinates
            else -> LatLngPoint(34.0522, -118.2437)
        }
    }
    val favoriteReferencePoint = remember(favorite.destination.lat, favorite.destination.lng) {
        if (FavoriteDestinationsStore.isValidEntrancePin(favorite.destination.lat, favorite.destination.lng)) {
            LatLngPoint(favorite.destination.lat, favorite.destination.lng)
        } else {
            null
        }
    }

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
    var streetOverrideInput by remember(favorite.id, favorite.pinZoneStreetOverride) {
        mutableStateOf(favorite.cleanPinZoneStreetOverride.orEmpty())
    }
    var readoutCoords by remember(favorite.id, initialMapCenter) {
        mutableStateOf(initialMapCenter)
    }
    var recenterPoint by remember(favorite.id) { mutableStateOf<LatLngPoint?>(null) }
    var recenterTrigger by remember(favorite.id) { mutableIntStateOf(0) }

    fun requestSmoothMapRecenter(lat: Double, lon: Double) {
        if (FavoriteDestinationsStore.isValidEntrancePin(lat, lon)) {
            val target = LatLngPoint(lat, lon)
            readoutCoords = target
            recenterPoint = target
            recenterTrigger++
        }
    }

    val parsedLat = latInput.trim().toDoubleOrNull()
    val parsedLon = lonInput.trim().toDoubleOrNull()
    val isValid = FavoriteDestinationsStore.isValidEntrancePin(parsedLat, parsedLon)
    val hasAnyInput = latInput.isNotBlank() || lonInput.isNotBlank()
    val isLatError = latInput.isNotBlank() && (parsedLat == null || !parsedLat.isFinite() || parsedLat !in -90.0..90.0)
    val isLonError = lonInput.isNotBlank() && (parsedLon == null || !parsedLon.isFinite() || parsedLon !in -180.0..180.0)
    val trimmedStreetOverride = streetOverrideInput.trim().takeIf { it.isNotEmpty() }
    val streetOverrideChanged = trimmedStreetOverride != favorite.cleanPinZoneStreetOverride
    val canSaveCoordinates = isValid && parsedLat != null && parsedLon != null
    val canSaveStreetOverrideOnly = !hasAnyInput && streetOverrideChanged
    val canSave = !isMotionLocked && (canSaveCoordinates || canSaveStreetOverrideOnly)

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .widthIn(max = 520.dp),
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

                EntrancePinMapPicker(
                    initialCenter = initialMapCenter,
                    referencePoint = favoriteReferencePoint,
                    isHomeFavorite = favorite.slotType == FavoriteSlotType.HOME,
                    useDarkMap = useDarkMap,
                    hasTomTomKey = hasTomTomKey,
                    tomTomKeyRevision = tomTomKeyRevision,
                    recenterPoint = recenterPoint,
                    recenterTrigger = recenterTrigger,
                    onCenterScrolled = { lat, lon ->
                        readoutCoords = LatLngPoint(lat, lon)
                        latInput = String.format(Locale.US, "%.6f", lat)
                        lonInput = String.format(Locale.US, "%.6f", lon)
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                // Clean monospace coordinate readout below the map frame (never covering buttons)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "%.6f, %.6f",
                            readoutCoords.lat,
                            readoutCoords.lng
                        ),
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = ElectricCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("entrance_pin_map_readout")
                    )
                    Text(
                        text = if (favorite.slotType == FavoriteSlotType.HOME) "Green dot = Home" else "Amber dot = Address",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        maxLines = 1
                    )
                }

                Text(
                    text = "Pan map so the crosshair sits on the street at your driveway entrance.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )

                OutlinedButton(
                    onClick = {
                        pinHereCoordinates?.let { pt ->
                            latInput = String.format(Locale.US, "%.6f", pt.lat)
                            lonInput = String.format(Locale.US, "%.6f", pt.lng)
                            requestSmoothMapRecenter(pt.lat, pt.lng)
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
                            "Use Current GPS (${String.format(Locale.US, "%.5f, %.5f", pinHereCoordinates.lat, pinHereCoordinates.lng)})"
                        } else {
                            "Use Current GPS (Waiting for fix)"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = latInput,
                        onValueChange = { raw ->
                            val parsedPair = parseCoordinatePairInput(raw)
                            if (parsedPair != null) {
                                latInput = String.format(Locale.US, "%.6f", parsedPair.first)
                                lonInput = String.format(Locale.US, "%.6f", parsedPair.second)
                                requestSmoothMapRecenter(parsedPair.first, parsedPair.second)
                            } else {
                                latInput = raw
                                val nextLat = raw.trim().toDoubleOrNull()
                                val currentLon = lonInput.trim().toDoubleOrNull()
                                if (FavoriteDestinationsStore.isValidEntrancePin(nextLat, currentLon)) {
                                    requestSmoothMapRecenter(nextLat!!, currentLon!!)
                                }
                            }
                        },
                        label = { Text("Latitude") },
                        placeholder = { Text("41.016940") },
                        singleLine = true,
                        isError = isLatError,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("entrance_pin_lat_input")
                    )

                    OutlinedTextField(
                        value = lonInput,
                        onValueChange = { raw ->
                            val parsedPair = parseCoordinatePairInput(raw)
                            if (parsedPair != null) {
                                latInput = String.format(Locale.US, "%.6f", parsedPair.first)
                                lonInput = String.format(Locale.US, "%.6f", parsedPair.second)
                                requestSmoothMapRecenter(parsedPair.first, parsedPair.second)
                            } else {
                                lonInput = raw
                                val currentLat = latInput.trim().toDoubleOrNull()
                                val nextLon = raw.trim().toDoubleOrNull()
                                if (FavoriteDestinationsStore.isValidEntrancePin(currentLat, nextLon)) {
                                    requestSmoothMapRecenter(currentLat!!, nextLon!!)
                                }
                            }
                        },
                        label = { Text("Longitude") },
                        placeholder = { Text("-73.774470") },
                        singleLine = true,
                        isError = isLonError,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("entrance_pin_lon_input")
                    )
                }

                if (hasAnyInput && !isValid) {
                    Text(
                        text = "Enter valid coordinates: Latitude -90..90, Longitude -180..180.",
                        style = MaterialTheme.typography.bodySmall,
                        color = LaserCrimson,
                        modifier = Modifier.testTag("entrance_pin_validation_error")
                    )
                }

                OutlinedTextField(
                    value = streetOverrideInput,
                    onValueChange = { raw ->
                        if (!isMotionLocked) {
                            streetOverrideInput = raw
                        }
                    },
                    enabled = !isMotionLocked,
                    singleLine = true,
                    label = {
                        Text(
                            text = "Pin Zone Street Override (Optional)",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    placeholder = {
                        Text(
                            text = "Blank = Unknown in garage/driveway",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    supportingText = {
                        Text(
                            text = "Holds this street (e.g. Vermont Ave) until you reach a real road.",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isMotionLocked) RadarAmber else TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    trailingIcon = if (streetOverrideInput.isNotBlank()) {
                        {
                            IconButton(
                                onClick = {
                                    if (!isMotionLocked) {
                                        streetOverrideInput = ""
                                    }
                                },
                                enabled = !isMotionLocked,
                                modifier = Modifier.testTag("entrance_pin_street_override_clear_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Clear street override",
                                    tint = TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("entrance_pin_street_override_input")
                )

                if (favorite.hasEntrancePin) {
                    TextButton(
                        onClick = {
                            if (!isMotionLocked) {
                                onClearPin()
                            }
                        },
                        enabled = !isMotionLocked,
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
                    val latToSave = parsedLat
                    val lonToSave = parsedLon
                    if (!isMotionLocked) {
                        if (isValid && latToSave != null && lonToSave != null) {
                            onSavePin(latToSave, lonToSave)
                            if (streetOverrideChanged) {
                                onSaveStreetOverride?.invoke(trimmedStreetOverride)
                            }
                        } else if (canSaveStreetOverrideOnly) {
                            onSaveStreetOverride?.invoke(trimmedStreetOverride)
                        }
                    }
                },
                enabled = canSave,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("entrance_pin_save_button")
            ) {
                Text(if (canSaveCoordinates) "Save Pin" else "Save")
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
private fun EntrancePinMapPicker(
    initialCenter: LatLngPoint,
    referencePoint: LatLngPoint?,
    isHomeFavorite: Boolean,
    useDarkMap: Boolean,
    hasTomTomKey: Boolean,
    tomTomKeyRevision: Long,
    recenterPoint: LatLngPoint?,
    recenterTrigger: Int,
    onCenterScrolled: (Double, Double) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val latestOnCenterScrolled by rememberUpdatedState(onCenterScrolled)
    val isProgrammaticMove = remember { AtomicBoolean(true) }
    var selectedTheme by remember(hasTomTomKey) {
        mutableStateOf(if (hasTomTomKey) MapViewTheme.SATELLITE else MapViewTheme.AUTO_ADAPTIVE)
    }
    var labelsTileOverlay by remember { mutableStateOf<Overlay?>(null) }
    var referenceMarker by remember { mutableStateOf<Marker?>(null) }

    val mapView = remember {
        val initialStack = MapThemeResolver.resolveTileStack(
            isDark = useDarkMap,
            viewTheme = selectedTheme,
            preferCachedTilesWhenKeyMissing = true
        )
        val cachedProvider = MapTileCacheManager.createTileProvider(
            context,
            initialStack.baseTileSource
        )
        MapView(context, cachedProvider, null, null).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            clipChildren = true
            clipToPadding = true
            clipToOutline = true
            setUseDataConnection(true)
            isHorizontalMapRepetitionEnabled = true
            isVerticalMapRepetitionEnabled = false
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            minZoomLevel = 3.0
            maxZoomLevel = 19.5
            controller.setZoom(ENTRANCE_PIN_PICKER_INITIAL_ZOOM)
            controller.setCenter(GeoPoint(initialCenter.lat, initialCenter.lng))
            // Touch-lock so parent verticalScroll in AlertDialog never steals map drags or pinches
            setOnTouchListener { view, event ->
                when (event?.actionMasked) {
                    MotionEvent.ACTION_DOWN,
                    MotionEvent.ACTION_POINTER_DOWN,
                    MotionEvent.ACTION_MOVE -> {
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_UP,
                    MotionEvent.ACTION_CANCEL -> {
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                false
            }
            runCatching { onResume() }
            post { isProgrammaticMove.set(false) }
        }
    }

    // Apply MapThemeResolver tile stack (Satellite/Hybrid or Street) cleanly
    LaunchedEffect(mapView, useDarkMap, selectedTheme, tomTomKeyRevision) {
        applyTileStackToMapView(
            mapView = mapView,
            context = context,
            useDarkMap = useDarkMap,
            viewTheme = selectedTheme,
            existingLabelsOverlay = labelsTileOverlay,
            clearCache = false,
            forceTileSourceRefresh = false,
            onLabelsOverlayUpdated = { labelsTileOverlay = it }
        )
    }

    // Place adaptive Emerald (Home) / Amber (other) reference dot at Favorite's original destination
    LaunchedEffect(mapView, referencePoint, isHomeFavorite) {
        referenceMarker?.let { existing ->
            runCatching { existing.closeInfoWindow() }
            existing.setOnMarkerClickListener(null)
            existing.setInfoWindow(null)
            existing.relatedObject = null
            mapView.overlays.remove(existing)
            runCatching { existing.onDetach(mapView) }
            referenceMarker = null
        }
        val refPt = referencePoint ?: run {
            mapView.invalidate()
            return@LaunchedEffect
        }
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val dotMarker = Marker(mapView).apply {
            position = GeoPoint(refPt.lat, refPt.lng)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            isFlat = false
            setInfoWindow(null)
            icon = createFavoriteReferenceDotDrawable(
                context = context,
                isHomeFavorite = isHomeFavorite,
                density = density
            )
        }
        mapView.overlays.add(dotMarker)
        referenceMarker = dotMarker
        mapView.invalidate()
    }

    // Smoothly recenter keeping current zoom when coordinates are pasted, typed, or set via GPS
    LaunchedEffect(mapView, recenterTrigger) {
        if (recenterTrigger <= 0) return@LaunchedEffect
        val target = recenterPoint ?: return@LaunchedEffect
        val cur = mapView.mapCenter
        if (abs(cur.latitude - target.lat) < 1e-6 && abs(cur.longitude - target.lng) < 1e-6) {
            return@LaunchedEffect
        }
        isProgrammaticMove.set(true)
        val currentZoom = mapView.zoomLevelDouble.takeIf { it.isFinite() && it >= 3.0 }
            ?: ENTRANCE_PIN_PICKER_INITIAL_ZOOM
        mapView.controller.animateTo(
            GeoPoint(target.lat, target.lng),
            currentZoom,
            280L
        )
        mapView.postDelayed({ isProgrammaticMove.set(false) }, 380L)
    }

    // Attach MapListener for live pan-to-aim updates and ensure safe osmdroid teardown
    DisposableEffect(mapView) {
        val listener = object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean {
                if (!isProgrammaticMove.get()) {
                    val center = mapView.mapCenter
                    if (FavoriteDestinationsStore.isValidEntrancePin(center.latitude, center.longitude)) {
                        latestOnCenterScrolled(center.latitude, center.longitude)
                    }
                }
                return false
            }

            override fun onZoom(event: ZoomEvent?): Boolean = false
        }
        mapView.addMapListener(listener)
        onDispose {
            mapView.removeMapListener(listener)
            mapView.setOnTouchListener(null)
            referenceMarker?.let { marker ->
                runCatching { marker.closeInfoWindow() }
                marker.setOnMarkerClickListener(null)
                marker.setInfoWindow(null)
                marker.relatedObject = null
                mapView.overlays.remove(marker)
                runCatching { marker.onDetach(mapView) }
            }
            referenceMarker = null
            labelsTileOverlay?.let { overlay ->
                mapView.overlays.remove(overlay)
                runCatching { overlay.onDetach(mapView) }
            }
            labelsTileOverlay = null
            runCatching { mapView.setUseDataConnection(false) }
            runCatching { mapView.onPause() }
            runCatching { mapView.onDetach() }
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = CockpitObsidian,
        border = BorderStroke(1.dp, CockpitOutline),
        modifier = modifier
            .height(220.dp)
            .clip(RoundedCornerShape(14.dp))
            .testTag("entrance_pin_map_picker")
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
        ) {
            AndroidView(
                factory = { mapView },
                update = { view ->
                    view.clipChildren = true
                    view.clipToPadding = true
                    view.clipToOutline = true
                },
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
            )

            // Fixed non-interactive center crosshair + Electric Cyan pin tip overlay
            Canvas(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(56.dp)
            ) {
                val cx = size.width * 0.5f
                val cy = size.height * 0.5f
                val haloColor = Color(0xCC0F172A)
                val armOuter = 16.dp.toPx()
                val armInner = 6.dp.toPx()

                // Subtle dark contrast halo behind crosshair arms
                drawLine(
                    color = haloColor,
                    start = Offset(cx - armOuter, cy),
                    end = Offset(cx - armInner, cy),
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = haloColor,
                    start = Offset(cx + armInner, cy),
                    end = Offset(cx + armOuter, cy),
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = haloColor,
                    start = Offset(cx, cy - armOuter),
                    end = Offset(cx, cy - armInner),
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = haloColor,
                    start = Offset(cx, cy + armInner),
                    end = Offset(cx, cy + armOuter),
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // Crisp Electric Cyan crosshair lines
                drawLine(
                    color = ElectricCyan,
                    start = Offset(cx - armOuter, cy),
                    end = Offset(cx - armInner, cy),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = ElectricCyan,
                    start = Offset(cx + armInner, cy),
                    end = Offset(cx + armOuter, cy),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = ElectricCyan,
                    start = Offset(cx, cy - armOuter),
                    end = Offset(cx, cy - armInner),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = ElectricCyan,
                    start = Offset(cx, cy + armInner),
                    end = Offset(cx, cy + armOuter),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // Center bullseye target ring
                drawCircle(
                    color = haloColor,
                    radius = 4.5.dp.toPx(),
                    center = Offset(cx, cy),
                    style = Stroke(width = 2.8.dp.toPx())
                )
                drawCircle(
                    color = ElectricCyan,
                    radius = 3.2.dp.toPx(),
                    center = Offset(cx, cy)
                )

                // Cyan pin tip pointing down directly to the exact center pixel (cx, cy)
                val pinTipY = cy - 2.dp.toPx()
                val pinHeadCy = cy - 16.dp.toPx()
                val pinR = 7.dp.toPx()
                val pinPath = Path().apply {
                    moveTo(cx, pinTipY)
                    lineTo(cx - pinR * 0.78f, pinHeadCy + pinR * 0.35f)
                    lineTo(cx + pinR * 0.78f, pinHeadCy + pinR * 0.35f)
                    close()
                }
                drawPath(path = pinPath, color = haloColor, style = Stroke(width = 3.dp.toPx()))
                drawCircle(color = haloColor, radius = pinR + 1.8.dp.toPx(), center = Offset(cx, pinHeadCy))
                drawPath(path = pinPath, color = ElectricCyan)
                drawCircle(color = ElectricCyan, radius = pinR, center = Offset(cx, pinHeadCy))
                drawCircle(color = Color.White, radius = pinR, center = Offset(cx, pinHeadCy), style = Stroke(width = 1.2.dp.toPx()))
                drawCircle(color = CockpitObsidian, radius = 2.6.dp.toPx(), center = Offset(cx, pinHeadCy))
            }

            // Top-end compact Street / Sat toggle pill
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = CockpitObsidian.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, CockpitOutline),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isSatSelected = selectedTheme == MapViewTheme.SATELLITE && hasTomTomKey
                    Surface(
                        onClick = { selectedTheme = MapViewTheme.AUTO_ADAPTIVE },
                        shape = RoundedCornerShape(10.dp),
                        color = if (!isSatSelected) ElectricCyan.copy(alpha = 0.22f) else Color.Transparent,
                        border = if (!isSatSelected) BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.65f)) else null,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("entrance_pin_map_style_street")
                    ) {
                        Text(
                            text = "Street",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (!isSatSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (!isSatSelected) ElectricCyan else TextSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }
                    Surface(
                        onClick = {
                            if (hasTomTomKey) {
                                selectedTheme = MapViewTheme.SATELLITE
                            }
                        },
                        enabled = hasTomTomKey,
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSatSelected) ElectricCyan.copy(alpha = 0.22f) else Color.Transparent,
                        border = if (isSatSelected) BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.65f)) else null,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("entrance_pin_map_style_sat")
                    ) {
                        Text(
                            text = "Sat",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSatSelected) FontWeight.Bold else FontWeight.Medium,
                            color = when {
                                isSatSelected -> ElectricCyan
                                hasTomTomKey -> TextSecondary
                                else -> TextSecondary.copy(alpha = 0.45f)
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            // Bottom-end compact + / - zoom buttons (>= 48 dp touch targets)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                IconButton(
                    onClick = {
                        runCatching { mapView.controller.zoomIn() }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("entrance_pin_zoom_in_button")
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = CockpitObsidian.copy(alpha = 0.90f),
                        border = BorderStroke(1.dp, CockpitOutline),
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Zoom in map",
                                tint = ElectricCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
                IconButton(
                    onClick = {
                        runCatching { mapView.controller.zoomOut() }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("entrance_pin_zoom_out_button")
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = CockpitObsidian.copy(alpha = 0.90f),
                        border = BorderStroke(1.dp, CockpitOutline),
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Remove,
                                contentDescription = "Zoom out map",
                                tint = ElectricCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Renders a crisp reference dot for the Favorite's original geocoded address:
 * Signal Emerald (`#10B981`) for Home and Radar Amber (`#FFB300`) for other favorites,
 * framed by a `#CC0F172A` dark halo ring for Satellite and Street legibility.
 */
private fun createFavoriteReferenceDotDrawable(
    context: Context,
    isHomeFavorite: Boolean,
    density: Float
): Drawable {
    val sizePx = (18f * density.coerceAtLeast(1f)).roundToInt().coerceIn(18, 96)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bmp)
    val s = sizePx.toFloat()
    val cx = s * 0.5f
    val cy = s * 0.5f

    val haloPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = REFERENCE_DOT_DARK_HALO_ARGB
        style = AndroidPaint.Style.FILL
    }
    canvas.drawCircle(cx, cy, s * 0.48f, haloPaint)

    val whiteRimPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(248, 248, 250, 252)
        style = AndroidPaint.Style.FILL
    }
    canvas.drawCircle(cx, cy, s * 0.35f, whiteRimPaint)

    val dotFillPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = if (isHomeFavorite) {
            AndroidColor.rgb(16, 185, 129)  // Signal Emerald #10B981
        } else {
            AndroidColor.rgb(255, 179, 0)   // Radar Amber #FFB300
        }
        style = AndroidPaint.Style.FILL
    }
    canvas.drawCircle(cx, cy, s * 0.26f, dotFillPaint)

    return BitmapDrawable(context.resources, bmp)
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

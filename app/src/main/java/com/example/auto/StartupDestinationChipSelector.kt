package com.example.auto

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.state.FavoriteDestination
import com.example.state.FavoriteEtaSummary
import com.example.state.FavoriteSlotType
import com.example.state.RouteDestination
import com.example.theme.RuntimeThemeResolver
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Represents a single smart startup destination suggestion chip rendered on the Android Auto
 * Free-Drive HUD (Home, Work, or a fallback recent destination).
 */
data class StartupDestinationChip(
    val id: String,
    val slotType: FavoriteSlotType?,
    val label: String,
    val etaLabel: String? = null,
    val destination: RouteDestination
) {
    fun displayBadgeText(): String {
        val prefix = when (slotType) {
            FavoriteSlotType.HOME -> "⌂ "
            FavoriteSlotType.WORK -> "◫ "
            else -> "↪ "
        }
        val base = "$prefix$label"
        return if (!etaLabel.isNullOrBlank()) "$base · $etaLabel" else base
    }
}

sealed class StartupChipHit {
    data class SelectDestination(val chip: StartupDestinationChip) : StartupChipHit()
    data object Dismiss : StartupChipHit()
}

/**
 * Geofence-aware selector and session lifecycle tracker for Smart Home / Work Startup
 * Destination Chips on Android Auto (Phase 9.7, Step 9.7.4a).
 *
 * Filtering Rules:
 * - Reads saved **Home** and **Work** destinations from [FavoriteDestination] (plus recent
 *   destinations as fallback when only 0–1 of Home/Work qualifies).
 * - Omits **Home** if not configured OR if the vehicle's current/last known position is already
 *   within `500m` (`~0.3 mi`) of Home (so starting in a home garage suggests **Work** instead).
 * - Omits **Work** if not configured OR if already within `500m` of Work (suggesting **Home**).
 * - Caps the visible chip bar to at most **2 destination chips** (`Home`, `Work`, or a top
 *   recent destination) plus a compact dismiss `✕` chip.
 *
 * Auto-Show & Auto-Dismiss Lifecycle:
 * - Shows automatically on Android Auto session start while in **Free-Drive Mode** (no active route)
 *   when at least 1 qualifying destination exists.
 * - Auto-dismisses immediately and stays latched dismissed for the session when:
 *   (a) a route starts (or the user taps a startup chip),
 *   (b) the user taps `✕`,
 *   (c) the vehicle drives `>= 500m` from the session start position, or
 *   (d) `45s` elapse after session start.
 */
object StartupDestinationChipSelector {

    const val GEOFENCE_SUPPRESSION_RADIUS_METERS: Double = 500.0
    const val AUTO_DISMISS_DRIVE_DISTANCE_METERS: Double = 500.0
    const val AUTO_DISMISS_TIMEOUT_MS: Long = 45_000L
    const val MAX_DESTINATION_CHIPS: Int = 2
    private const val EARTH_RADIUS_METERS: Double = 6_371_000.0

    fun isValidCoordinate(lat: Double, lng: Double): Boolean {
        if (!lat.isFinite() || !lng.isFinite()) return false
        if (kotlin.math.abs(lat) < 0.0001 && kotlin.math.abs(lng) < 0.0001) return false
        return lat in -90.0..90.0 && lng in -180.0..180.0
    }

    fun haversineMeters(
        lat1: Double,
        lng1: Double,
        lat2: Double,
        lng2: Double
    ): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2.0) * sin(dLat / 2.0) +
            cos(rLat1) * cos(rLat2) * sin(dLng / 2.0) * sin(dLng / 2.0)
        val c = 2.0 * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
        return EARTH_RADIUS_METERS * c
    }

    fun isWithinGeofenceRadius(
        currentLat: Double?,
        currentLng: Double?,
        targetLat: Double,
        targetLng: Double,
        radiusMeters: Double = GEOFENCE_SUPPRESSION_RADIUS_METERS
    ): Boolean {
        if (currentLat == null || currentLng == null) return false
        if (!isValidCoordinate(currentLat, currentLng) || !isValidCoordinate(targetLat, targetLng)) {
            return false
        }
        return haversineMeters(currentLat, currentLng, targetLat, targetLng) <= radiusMeters
    }

    fun isWithinFavoriteGeofence(
        currentLat: Double?,
        currentLng: Double?,
        favorite: FavoriteDestination,
        radiusMeters: Double = GEOFENCE_SUPPRESSION_RADIUS_METERS
    ): Boolean {
        if (isWithinGeofenceRadius(
                currentLat = currentLat,
                currentLng = currentLng,
                targetLat = favorite.destination.lat,
                targetLng = favorite.destination.lng,
                radiusMeters = radiusMeters
            )
        ) {
            return true
        }
        val pinLat = favorite.entranceLat
        val pinLon = favorite.entranceLon
        return favorite.hasEntrancePin &&
            pinLat != null &&
            pinLon != null &&
            isWithinGeofenceRadius(
                currentLat = currentLat,
                currentLng = currentLng,
                targetLat = pinLat,
                targetLng = pinLon,
                radiusMeters = radiusMeters
            )
    }

    fun isSameDestination(a: RouteDestination, b: RouteDestination): Boolean {
        if (a.placeId.isNotBlank() && b.placeId.isNotBlank() && a.placeId == b.placeId) {
            return true
        }
        if (isValidCoordinate(a.lat, a.lng) && isValidCoordinate(b.lat, b.lng)) {
            if (haversineMeters(a.lat, a.lng, b.lat, b.lng) <= 120.0) {
                return true
            }
        }
        return a.name.trim().equals(b.name.trim(), ignoreCase = true) &&
            a.address.trim().equals(b.address.trim(), ignoreCase = true)
    }

    fun isSameDestinationAsFavorite(
        candidate: RouteDestination,
        favorite: FavoriteDestination
    ): Boolean {
        if (isSameDestination(candidate, favorite.destination)) {
            return true
        }
        return favorite.hasEntrancePin &&
            isSameDestination(candidate, favorite.toRoutingDestination())
    }

    fun isSameFavorite(a: FavoriteDestination, b: FavoriteDestination): Boolean {
        if (isSameDestinationAsFavorite(a.destination, b)) {
            return true
        }
        return a.hasEntrancePin && isSameDestinationAsFavorite(a.toRoutingDestination(), b)
    }

    fun compactDestinationName(rawName: String, maxChars: Int = 14): String {
        val cleaned = rawName.trim()
            .substringBefore(',')
            .trim()
            .ifBlank { rawName.trim() }
        if (cleaned.length <= maxChars) return cleaned
        return cleaned.take((maxChars - 1).coerceAtLeast(4)).trimEnd() + "…"
    }

    /**
     * Resolves up to [MAX_DESTINATION_CHIPS] (`2`) geofence-filtered startup destination chips.
     */
    fun resolveQualifyingChips(
        favorites: List<FavoriteDestination>,
        favoriteEtas: Map<String, FavoriteEtaSummary> = emptyMap(),
        recentDestinations: List<RouteDestination> = emptyList(),
        currentLat: Double? = null,
        currentLng: Double? = null,
        geofenceRadiusMeters: Double = GEOFENCE_SUPPRESSION_RADIUS_METERS
    ): List<StartupDestinationChip> {
        val selected = ArrayList<StartupDestinationChip>(MAX_DESTINATION_CHIPS)

        // 1. Check saved HOME destination (geofence checks both rooftop and entrance pin;
        //    emits entrance-pin routing destination when configured).
        val homeFav = favorites.firstOrNull {
            it.slotType == FavoriteSlotType.HOME &&
                isValidCoordinate(it.destination.lat, it.destination.lng) &&
                (it.destination.name.isNotBlank() || it.destination.address.isNotBlank())
        }
        if (homeFav != null &&
            !isWithinFavoriteGeofence(
                currentLat = currentLat,
                currentLng = currentLng,
                favorite = homeFav,
                radiusMeters = geofenceRadiusMeters
            )
        ) {
            val eta = favoriteEtas[homeFav.id]?.formattedDuration()
            selected.add(
                StartupDestinationChip(
                    id = homeFav.id.ifBlank { "fav_home" },
                    slotType = FavoriteSlotType.HOME,
                    label = "Home",
                    etaLabel = eta,
                    destination = homeFav.toRoutingDestination()
                )
            )
        }

        // 2. Check saved WORK destination (geofence & Home dedup check both rooftop and entrance pin;
        //    emits entrance-pin routing destination when configured).
        val workFav = favorites.firstOrNull {
            it.slotType == FavoriteSlotType.WORK &&
                isValidCoordinate(it.destination.lat, it.destination.lng) &&
                (it.destination.name.isNotBlank() || it.destination.address.isNotBlank())
        }
        val homeSelected = selected.any { it.slotType == FavoriteSlotType.HOME }
        if (workFav != null &&
            selected.size < MAX_DESTINATION_CHIPS &&
            !isWithinFavoriteGeofence(
                currentLat = currentLat,
                currentLng = currentLng,
                favorite = workFav,
                radiusMeters = geofenceRadiusMeters
            ) &&
            selected.none { isSameDestinationAsFavorite(it.destination, workFav) } &&
            (!homeSelected || homeFav == null || !isSameFavorite(homeFav, workFav))
        ) {
            val eta = favoriteEtas[workFav.id]?.formattedDuration()
            selected.add(
                StartupDestinationChip(
                    id = workFav.id.ifBlank { "fav_work" },
                    slotType = FavoriteSlotType.WORK,
                    label = "Work",
                    etaLabel = eta,
                    destination = workFav.toRoutingDestination()
                )
            )
        }

        // 3. If only 0–1 of Home/Work qualifies, optionally fill 1 top recent destination
        //    (capped so total destination chips never exceed MAX_DESTINATION_CHIPS = 2).
        //    Deduplicates against both rooftop and entrance-pin coordinates of saved Home/Work.
        if (selected.size < MAX_DESTINATION_CHIPS && recentDestinations.isNotEmpty()) {
            val allSavedHomeWork = listOfNotNull(homeFav, workFav)
            val customFavorites = favorites.filter { it.slotType == FavoriteSlotType.CUSTOM }
            val qualifyingRecent = recentDestinations.firstOrNull { recent ->
                val matchingCustomFav = customFavorites.firstOrNull { fav ->
                    isSameDestinationAsFavorite(recent, fav)
                }
                isValidCoordinate(recent.lat, recent.lng) &&
                    recent.name.isNotBlank() &&
                    !isWithinGeofenceRadius(
                        currentLat = currentLat,
                        currentLng = currentLng,
                        targetLat = recent.lat,
                        targetLng = recent.lng,
                        radiusMeters = geofenceRadiusMeters
                    ) &&
                    (matchingCustomFav == null || !isWithinFavoriteGeofence(
                        currentLat = currentLat,
                        currentLng = currentLng,
                        favorite = matchingCustomFav,
                        radiusMeters = geofenceRadiusMeters
                    )) &&
                    selected.none { isSameDestination(it.destination, recent) } &&
                    allSavedHomeWork.none { isSameDestinationAsFavorite(recent, it) }
            }
            if (qualifyingRecent != null) {
                val matchingCustomFav = customFavorites.firstOrNull { fav ->
                    isSameDestinationAsFavorite(qualifyingRecent, fav)
                }
                val effectiveDestination = if (matchingCustomFav != null && matchingCustomFav.hasEntrancePin) {
                    matchingCustomFav.toRoutingDestination()
                } else {
                    qualifyingRecent
                }
                selected.add(
                    StartupDestinationChip(
                        id = qualifyingRecent.placeId.ifBlank { "recent_${qualifyingRecent.name}" },
                        slotType = null,
                        label = compactDestinationName(qualifyingRecent.name),
                        etaLabel = null,
                        destination = effectiveDestination
                    )
                )
            }
        }

        return selected.take(MAX_DESTINATION_CHIPS)
    }
}

/**
 * Tracks the per-session auto-show and auto-dismiss state for the Android Auto startup
 * destination chip bar.
 */
class StartupDestinationChipsSessionTracker(
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() }
) {
    private var sessionStartElapsedMs: Long = clockElapsedMs()
    private var originLat: Double? = null
    private var originLng: Double? = null
    var isLatchedDismissed: Boolean = false
        private set
    var lastDismissReason: String? = null
        private set

    fun resetSession(nowElapsedMs: Long = clockElapsedMs()) {
        sessionStartElapsedMs = nowElapsedMs
        originLat = null
        originLng = null
        isLatchedDismissed = false
        lastDismissReason = null
    }

    fun dismissForRouteStart() {
        if (!isLatchedDismissed) {
            isLatchedDismissed = true
            lastDismissReason = "ROUTE_START"
        }
    }

    fun dismissManually() {
        if (!isLatchedDismissed) {
            isLatchedDismissed = true
            lastDismissReason = "USER_DISMISS"
        }
    }

    fun remainingTimeoutMs(nowElapsedMs: Long = clockElapsedMs()): Long {
        if (isLatchedDismissed) return 0L
        val elapsed = (nowElapsedMs - sessionStartElapsedMs).coerceAtLeast(0L)
        return (StartupDestinationChipSelector.AUTO_DISMISS_TIMEOUT_MS - elapsed).coerceAtLeast(0L)
    }

    /**
     * Evaluates whether the startup destination chips are still eligible to display in the
     * current Android Auto session, updating the latched dismissal state when any auto-dismiss
     * condition triggers.
     */
    fun evaluateSessionEligibility(
        isFreeDriveMode: Boolean,
        currentLat: Double?,
        currentLng: Double?,
        nowElapsedMs: Long = clockElapsedMs()
    ): Boolean {
        if (isLatchedDismissed) return false
        if (!isFreeDriveMode) {
            isLatchedDismissed = true
            lastDismissReason = "ROUTE_START"
            return false
        }
        val elapsedMs = (nowElapsedMs - sessionStartElapsedMs).coerceAtLeast(0L)
        if (elapsedMs >= StartupDestinationChipSelector.AUTO_DISMISS_TIMEOUT_MS) {
            isLatchedDismissed = true
            lastDismissReason = "TIMEOUT_45S"
            return false
        }
        if (currentLat != null && currentLng != null &&
            StartupDestinationChipSelector.isValidCoordinate(currentLat, currentLng)
        ) {
            val startLat = originLat
            val startLng = originLng
            if (startLat == null || startLng == null) {
                originLat = currentLat
                originLng = currentLng
            } else {
                val drivenMeters = StartupDestinationChipSelector.haversineMeters(
                    startLat,
                    startLng,
                    currentLat,
                    currentLng
                )
                if (drivenMeters >= StartupDestinationChipSelector.AUTO_DISMISS_DRIVE_DISTANCE_METERS) {
                    isLatchedDismissed = true
                    lastDismissReason = "DRIVEN_500M"
                    return false
                }
            }
        }
        return true
    }
}

/**
 * Compact horizontal pill bar anchored directly beneath the top-left Free-Drive Status Card
 * inside [TopLeftCascadingTurnStackView].
 *
 * Displays up to 2 qualifying destination chips (`Home`, `Work`, or a top recent destination)
 * plus a compact `✕` dismiss chip. Touch routing is strictly bounded to the visible chip views
 * via [hitTest] and [hitTestBarBounds] so empty-map taps outside the bar are never intercepted.
 */
class StartupDestinationChipsHudView(context: Context) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()

    private var isCompactLowDpi: Boolean = false
    private var lastIsNight: Boolean = true
    private var currentChips: List<StartupDestinationChip> = emptyList()

    private val chipButtonViews = listOf(
        TextView(context),
        TextView(context)
    )
    private val dismissButtonView = TextView(context)

    val displayedChips: List<StartupDestinationChip>
        get() = currentChips

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        clipChildren = false
        clipToPadding = false
        setPadding(0, 0, 0, 0)

        chipButtonViews.forEachIndexed { idx, tv ->
            tv.gravity = Gravity.CENTER_VERTICAL
            tv.isSingleLine = true
            tv.maxLines = 1
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            tv.visibility = View.GONE
            val lp = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (idx > 0) marginStart = dp(6f)
            }
            addView(tv, lp)
        }

        dismissButtonView.apply {
            text = "✕"
            gravity = Gravity.CENTER
            isSingleLine = true
            maxLines = 1
            typeface = Typeface.DEFAULT_BOLD
            visibility = View.GONE
        }
        addView(
            dismissButtonView,
            LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        )

        applySizingAndTheme()
        visibility = View.GONE
    }

    fun setCompactLowDpiMode(compact: Boolean) {
        if (isCompactLowDpi != compact) {
            isCompactLowDpi = compact
            applySizingAndTheme()
        }
    }

    fun refreshTheme(isNight: Boolean) {
        if (lastIsNight != isNight) {
            lastIsNight = isNight
            applySizingAndTheme()
        }
    }

    fun updateStartupChips(
        chips: List<StartupDestinationChip>,
        isNight: Boolean
    ) {
        val capped = chips.take(StartupDestinationChipSelector.MAX_DESTINATION_CHIPS)
        lastIsNight = isNight
        currentChips = capped

        if (capped.isEmpty()) {
            chipButtonViews.forEach { it.visibility = View.GONE }
            dismissButtonView.visibility = View.GONE
            if (visibility != View.GONE) {
                visibility = View.GONE
            }
            return
        }

        chipButtonViews.forEachIndexed { index, tv ->
            val chip = capped.getOrNull(index)
            if (chip != null) {
                tv.text = chip.displayBadgeText()
                tv.visibility = View.VISIBLE
            } else {
                tv.visibility = View.GONE
            }
        }
        dismissButtonView.visibility = View.VISIBLE
        applySizingAndTheme()
        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
        }
    }

    private fun applySizingAndTheme() {
        val resolvedTheme = RuntimeThemeResolver.current()
        val effectiveNight = lastIsNight || resolvedTheme.isBanditOverride
        val cornerPx = dp(if (isCompactLowDpi) 13f else 15f).toFloat()
        val strokePx = dp(1.2f).coerceAtLeast(1)
        val hPad = dp(if (isCompactLowDpi) 9f else 11f)
        val vPad = dp(if (isCompactLowDpi) 5f else 6f)
        val textSp = if (isCompactLowDpi) 11.5f else 12.5f
        val maxChipWidthPx = dp(if (isCompactLowDpi) 126f else 148f)
        val gapPx = dp(if (isCompactLowDpi) 4f else 6f)

        val pillBgColor = if (effectiveNight) {
            Color.argb(238, 12, 18, 28)
        } else {
            Color.argb(246, 245, 248, 253)
        }
        val primaryTextColor = if (effectiveNight) {
            Color.WHITE
        } else {
            Color.rgb(15, 23, 42)
        }
        val homeWorkStrokeColor = if (resolvedTheme.isBanditOverride || resolvedTheme.isCustomOrNonDefaultActive) {
            resolvedTheme.headerAccentArgb
        } else if (effectiveNight) {
            Color.argb(220, 56, 189, 248)
        } else {
            Color.argb(225, 2, 132, 199)
        }
        val recentStrokeColor = if (effectiveNight) {
            Color.argb(180, 148, 163, 184)
        } else {
            Color.argb(195, 100, 116, 139)
        }

        chipButtonViews.forEachIndexed { idx, tv ->
            val chip = currentChips.getOrNull(idx)
            val isHomeOrWork = chip?.slotType == FavoriteSlotType.HOME ||
                chip?.slotType == FavoriteSlotType.WORK
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
            tv.setTextColor(primaryTextColor)
            tv.setPadding(hPad, vPad, hPad, vPad)
            tv.maxWidth = maxChipWidthPx
            tv.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerPx
                setColor(pillBgColor)
                setStroke(strokePx, if (isHomeOrWork) homeWorkStrokeColor else recentStrokeColor)
            }
            (tv.layoutParams as? LayoutParams)?.let { lp ->
                val desiredStart = if (idx > 0) gapPx else 0
                if (lp.marginStart != desiredStart) {
                    lp.marginStart = desiredStart
                    tv.layoutParams = lp
                }
            }
        }

        val dismissPadH = dp(if (isCompactLowDpi) 8f else 9f)
        dismissButtonView.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompactLowDpi) 11f else 12f)
        dismissButtonView.setTextColor(
            if (effectiveNight) Color.rgb(203, 213, 225) else Color.rgb(71, 85, 105)
        )
        dismissButtonView.setPadding(dismissPadH, vPad, dismissPadH, vPad)
        dismissButtonView.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerPx
            setColor(
                if (effectiveNight) Color.argb(228, 22, 30, 44) else Color.argb(242, 226, 232, 240)
            )
            setStroke(strokePx, recentStrokeColor)
        }
        (dismissButtonView.layoutParams as? LayoutParams)?.let { lp ->
            if (lp.marginStart != gapPx) {
                lp.marginStart = gapPx
                dismissButtonView.layoutParams = lp
            }
        }
    }

    /**
     * Hit-tests the individual destination chip buttons and the `✕` dismiss button using screen
     * coordinates. Returns `null` when hidden or when the tap lands outside all active chips.
     */
    fun hitTest(screenX: Float, screenY: Float, padDp: Float = 4f): StartupChipHit? {
        if (!isEffectivelyVisible()) return null
        val padPx = dp(padDp)
        if (isPointInsideView(dismissButtonView, screenX, screenY, padPx)) {
            return StartupChipHit.Dismiss
        }
        for (i in currentChips.indices) {
            val view = chipButtonViews.getOrNull(i) ?: continue
            if (isPointInsideView(view, screenX, screenY, padPx)) {
                return StartupChipHit.SelectDestination(currentChips[i])
            }
        }
        return null
    }

    /**
     * Returns true only when this chip bar is effectively visible on screen and `(screenX, screenY)`
     * falls within the occupied bounding box of the visible chips (from the first chip's left edge
     * to the `✕` button's right edge). Empty map space to the right of the `✕` chip is never claimed.
     */
    fun hitTestBarBounds(screenX: Float, screenY: Float, padDp: Float = 4f): Boolean {
        if (hitTest(screenX, screenY, padDp) != null) return true
        if (!isEffectivelyVisible()) return false
        val firstChip = chipButtonViews.firstOrNull { it.visibility == View.VISIBLE } ?: return false
        if (firstChip.width <= 0 || firstChip.height <= 0 || dismissButtonView.width <= 0) return false
        val padPx = dp(padDp)
        val firstLoc = IntArray(2)
        val lastLoc = IntArray(2)
        firstChip.getLocationOnScreen(firstLoc)
        dismissButtonView.getLocationOnScreen(lastLoc)
        val left = firstLoc[0] - padPx
        val top = minOf(firstLoc[1], lastLoc[1]) - padPx
        val right = lastLoc[0] + dismissButtonView.width + padPx
        val bottom = maxOf(
            firstLoc[1] + firstChip.height,
            lastLoc[1] + dismissButtonView.height
        ) + padPx
        return screenX in left.toFloat()..right.toFloat() &&
            screenY in top.toFloat()..bottom.toFloat()
    }

    private fun isEffectivelyVisible(): Boolean {
        if (visibility != View.VISIBLE || currentChips.isEmpty()) return false
        var p: Any? = parent
        while (p is View) {
            if (p.visibility != View.VISIBLE) return false
            p = p.parent
        }
        return width > 0 && height > 0
    }

    private fun isPointInsideView(view: View, screenX: Float, screenY: Float, padPx: Int): Boolean {
        if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return false
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val left = loc[0] - padPx
        val top = loc[1] - padPx
        val right = loc[0] + view.width + padPx
        val bottom = loc[1] + view.height + padPx
        return screenX in left.toFloat()..right.toFloat() &&
            screenY in top.toFloat()..bottom.toFloat()
    }
}

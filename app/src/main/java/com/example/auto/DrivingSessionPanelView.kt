package com.example.auto

import android.content.Context
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.service.AddressDisplayFormatter
import com.example.service.DirectionProgressFormatter
import com.example.service.DrivingEnvironmentMode
import com.example.service.UniversalRoadFormatter
import com.example.state.ActiveTripTelemetry
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.FreeDriveLocationInfo
import com.example.state.GpsLossMuteState
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.StandaloneLockoutCue
import com.example.theme.ResolvedRuntimeTheme
import com.example.theme.RuntimeThemeResolver
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Expanded, high-glanceability Android Auto 'Driving Session' dashboard panel pinned inside
 * the fixed top-right HUD stack.
 *
 * Includes:
 * 1. Free-Drive Location Status Box (shown at the TOP when no active navigation destination is set):
 *    current street name, city, state, and altitude.
 * 2. Top-Right Summary Pill showing Average Speed (`AVG xx mph`) and, when enabled in Settings,
 *    current altitude (`ALT x,xxx ft`) alongside average speed.
 * 3. Cumulative stats row (TIME | AVG | MAX SPEED) + enlarged radar band badges (Ka, K, LSR, X, MRCD).
 * 4. Optional GPS-Loss Garage Mute status / 1-tap Save & Mute banner.
 * 5. Permanently positioned lower "Now Traveling" bar anchored inside this container so top-left
 *    radar popups never shift it horizontally.
 */
class DrivingSessionPanelView(context: Context) : LinearLayout(context) {

    companion object {
        fun formatSessionDuration(elapsedMs: Long): String {
            val totalSeconds = (elapsedMs.coerceAtLeast(0L) / 1_000L)
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return if (hours > 0L) {
                String.format(Locale.US, "%dh %02dm", hours, minutes)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            }
        }

        fun formatMaxSpeed(maxSpeedMph: Double): String {
            val rounded = maxSpeedMph.roundToInt()
            return if (rounded > 0) "$rounded mph" else "-- mph"
        }

        fun formatAvgSpeed(avgSpeedMph: Double): String {
            val rounded = avgSpeedMph.roundToInt()
            return if (rounded > 0) "$rounded mph" else "-- mph"
        }

        fun formatCompactSpeedNumber(speedMph: Double): String {
            val rounded = speedMph.roundToInt()
            return if (rounded > 0) "$rounded" else "--"
        }

        fun formatUltraCompactSingleRowSummary(
            elapsedMs: Long,
            avgSpeedMph: Double,
            maxSpeedMph: Double
        ): String {
            val duration = formatSessionDuration(elapsedMs)
            val avg = formatCompactSpeedNumber(avgSpeedMph)
            val max = formatCompactSpeedNumber(maxSpeedMph)
            return "$duration • AVG $avg • MAX $max"
        }

        fun formatAltitudeFeet(altitudeFeet: Int?): String {
            if (altitudeFeet == null) return "--"
            val formatted = NumberFormat.getIntegerInstance(Locale.US).format(altitudeFeet)
            return "$formatted ft"
        }

        fun formatStatusSummaryPill(
            avgSpeedMph: Double,
            altitudeFeet: Int?,
            showAltitude: Boolean
        ): String {
            val avgPart = "AVG ${formatAvgSpeed(avgSpeedMph)}"
            return if (showAltitude) {
                "$avgPart • ALT ${formatAltitudeFeet(altitudeFeet)}"
            } else {
                avgPart
            }
        }

        const val MAX_CARD_WIDTH_DP: Float = AutoViewportMetrics.UNIFORM_RIGHT_CARD_MAX_WIDTH_DP
        const val COMPACT_MAX_CARD_WIDTH_DP: Float = 204f
        const val BAND_PILL_MAX_SAMPLE_TEXT: String = "Ka 99+"

        fun formatSessionBandPillText(prefix: String, count: Int): String = when {
            count <= 0 -> "$prefix -"
            count <= 99 -> "$prefix $count"
            else -> "$prefix 99+"
        }

        fun computeLockedBandPillMinWidthPx(
            maxSampleTextWidthPx: Float,
            horizontalPaddingPx: Int,
            maxSlotWidthPx: Int
        ): Int {
            val safeSampleWidth = if (maxSampleTextWidthPx.isFinite()) {
                ceil(maxSampleTextWidthPx.coerceAtLeast(0f)).toInt()
            } else {
                0
            }
            return (safeSampleWidth + horizontalPaddingPx)
                .coerceAtMost(maxSlotWidthPx)
                .coerceAtLeast(0)
        }

        fun formatDistance(distanceMiles: Double): String {
            return String.format(Locale.US, "%.1f mi", distanceMiles.coerceAtLeast(0.0))
        }

        fun formatConciseGarageMuteBanner(rawZoneLabel: String?): String {
            val cleaned = rawZoneLabel
                ?.trim()
                ?.replace(Regex("(?i)\\s*[/•-]\\s*dead\\s+zone\\b.*"), "")
                ?.replace(Regex("(?i)\\b(?:parking\\s+)?garage\\s*/\\s*dead\\s+zone\\b"), "")
                ?.replace(Regex("(?i)\\b(?:parking\\s+)?garage\\s+dead\\s+zone\\b"), "")
                ?.replace(Regex("(?i)\\b(?:saved\\s+|gps\\s+)?dead\\s+zone\\b"), "")
                ?.replace(Regex("(?i)\\s+garage$"), "")
                ?.trim(' ', '•', '-', '/', '(', ')')
                .orEmpty()
            return if (cleaned.isNotEmpty() && !cleaned.equals("Garage", ignoreCase = true)) {
                "GARAGE MUTE • $cleaned"
            } else {
                "GARAGE MUTE"
            }
        }
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Int = (value * density).roundToInt()
    val maxCardWidthPx: Int
        get() {
            val baseDp = if (isCompactLowDpiMode) COMPACT_MAX_CARD_WIDTH_DP else MAX_CARD_WIDTH_DP
            val mult = AutoHudTextFit.resolveTopBoxWidthMultiplier(topHudFontScale)
            return dp(baseDp * mult)
        }

    // 1. Free-Drive Location Status Box (top of Driving Session when no route is active)
    private val freeDriveLocationBox: LinearLayout
    private val freeDriveStreetView: TextView
    private val freeDriveCityStateView: TextView
    private val freeDriveAltitudeView: TextView

    // 2. Header Row + Top-Right Summary Pill
    private val headerRow: LinearLayout
    private val headerDotView: View
    private val headerTitleView: TextView
    private val drivingModeBadgeView: TextView
    private val distanceView: TextView
    private val statusSummaryPillView: TextView

    // 3. Stats Row (TIME | AVG | MAX) + Ultra-Compact Single-Row Summary
    private val statsRow: LinearLayout
    private val ultraCompactSummaryView: TextView
    private val timeLabelView: TextView
    private val timeValueView: TextView
    private val avgLabelView: TextView
    private val avgValueView: TextView
    private val maxLabelView: TextView
    private val maxValueView: TextView
    private val dividerView: View

    // 4. Radar Band Frequency + Waze Counter Badges (Ka, K, LSR, X, MRCD, W)
    private val bandsRow: LinearLayout
    private val kaBadgeView: TextView
    private val kBadgeView: TextView
    private val laserBadgeView: TextView
    private val xBadgeView: TextView
    private val mrcdBadgeView: TextView
    private val wazeBadgeView: TextView

    // 5. GPS-Loss Garage Mute / 1-Tap Save Prompt Banner
    private val gpsLossBannerView: TextView

    // 5b. Phase 7 Step 7.3: STANDALONE_GPS "Known Lockout / Ignore" calm muted-contrast banner
    private val standaloneLockoutBannerView: TextView

    // 6. Permanently positioned lower "Now Traveling" bar
    private val nowTravelingBarView: TextView

    private val cardBackgroundDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(15f).toFloat()
    }
    private val freeDriveBoxDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10f).toFloat()
    }
    private val statusPillDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(8f).toFloat()
    }
    private val nowTravelingBarDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(9f).toFloat()
    }
    private val gpsLossBannerDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(9f).toFloat()
    }
    private val standaloneLockoutBannerDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(9f).toFloat()
    }
    private val drivingModeBadgeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f).toFloat()
    }
    private val kaBadgeDrawable = createBadgeDrawable()
    private val kBadgeDrawable = createBadgeDrawable()
    private val laserBadgeDrawable = createBadgeDrawable()
    private val xBadgeDrawable = createBadgeDrawable()
    private val mrcdBadgeDrawable = createBadgeDrawable()
    private val wazeBadgeDrawable = createBadgeDrawable()

    private fun createBadgeDrawable(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(7f).toFloat()
    }

    private var lastTrip: ActiveTripTelemetry = ActiveTripTelemetry()
    private var lastIsNight: Boolean = true
    private var lastStyledIsNight: Boolean? = null
    private var lastStyledBanditMode: Boolean? = null
    private var lastStyledThemeSig: String? = null
    private var lastMaxSpeedHigh: Boolean? = null
    private var lastDrivingMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY
    private var lastNowMs: Long = System.currentTimeMillis()
    private var lastIsFreeDrive: Boolean = true
    private var lastFreeDriveLocation: FreeDriveLocationInfo = FreeDriveLocationInfo()
    private var lastShowAltitudeInPill: Boolean = false
    private var lastBearingDeg: Double? = null
    private var lastCurrentRoadName: String? = null
    private var lastGpsLossState: GpsLossMuteState = GpsLossMuteState()
    private var lastActiveRadarBand: RadarBand? = null
    private var lastDriverMode: DriverMode = DriverMode.ENTHUSIAST
    private var lastStandaloneLockoutCue: StandaloneLockoutCue? = null
    private var lastIsWazeAlertLive: Boolean = false
    private var compactTopBarMode: Boolean = false
    private var ultraCompactSingleRowMode: Boolean = false
    private var isCompactLowDpiMode: Boolean = false
    private var topHudFontScale: Float = AutoHudTextFit.STANDARD_TEXT_SCALE
    private var satelliteHaloOverride: Boolean? = null
    private var lastFreeDriveStreetShieldKey: String = ""
    private var lastNowTravelingShieldKey: String = ""
    private val isSatelliteHalo: Boolean
        get() = satelliteHaloOverride ?: (RadarAppState.settings.value.mapViewTheme == MapViewTheme.SATELLITE)
    val isCompactTopBarMode: Boolean get() = compactTopBarMode
    val isUltraCompactSingleRow: Boolean get() = ultraCompactSingleRowMode
    val isCompactLowDpi: Boolean get() = isCompactLowDpiMode
    val currentTopHudFontScale: Float get() = topHudFontScale
    val ultraCompactSummaryText: String get() = ultraCompactSummaryView.text.toString()
    val isHeaderRowVisible: Boolean get() = headerRow.visibility == View.VISIBLE
    val isUltraCompactSummaryVisible: Boolean get() = ultraCompactSummaryView.visibility == View.VISIBLE

    val durationText: String get() = timeValueView.text.toString()
    val avgSpeedText: String get() = avgValueView.text.toString()
    val maxSpeedText: String get() = maxValueView.text.toString()
    val distanceText: String get() = distanceView.text.toString()
    val drivingModeText: String get() = drivingModeBadgeView.text.toString()
    val statusSummaryPillText: String get() = statusSummaryPillView.text.toString()
    val nowTravelingBarText: String get() = nowTravelingBarView.text.toString()
    val isFreeDriveBoxVisible: Boolean get() = freeDriveLocationBox.visibility == View.VISIBLE
    val freeDriveStreetText: String get() = freeDriveStreetView.text.toString()
    val freeDriveCityStateText: String get() = freeDriveCityStateView.text.toString()
    val freeDriveAltitudeText: String get() = freeDriveAltitudeView.text.toString()
    val isGpsLossBannerVisible: Boolean get() = gpsLossBannerView.visibility == View.VISIBLE
    val gpsLossBannerText: String get() = gpsLossBannerView.text.toString()
    val isStandaloneLockoutBannerVisible: Boolean get() = standaloneLockoutBannerView.visibility == View.VISIBLE
    val standaloneLockoutBannerText: String get() = standaloneLockoutBannerView.text.toString()
    val isBandsRowVisible: Boolean get() = bandsRow.visibility == View.VISIBLE
    val kaBadgeText: String get() = kaBadgeView.text.toString()
    val kBadgeText: String get() = kBadgeView.text.toString()
    val laserBadgeText: String get() = laserBadgeView.text.toString()
    val xBadgeText: String get() = xBadgeView.text.toString()
    val mrcdBadgeText: String get() = mrcdBadgeView.text.toString()
    val wazeBadgeText: String get() = wazeBadgeView.text.toString()
    val isMrcdBadgeVisible: Boolean get() = mrcdBadgeView.visibility == View.VISIBLE
    val isWazeBadgeVisible: Boolean get() = wazeBadgeView.visibility == View.VISIBLE

    init {
        orientation = VERTICAL
        setPadding(dp(13f), dp(10f), dp(13f), dp(11f))
        elevation = dp(6f).toFloat()

        // ── 1. Free-Drive Location Status Box (Top of Driving Session when no route active) ──
        freeDriveStreetView = TextView(context).apply {
            text = "Locating road..."
            textSize = 17.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        val freeDriveMetaRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3f)
            }
        }

        freeDriveCityStateView = TextView(context).apply {
            text = "GPS Searching..."
            textSize = 13.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        freeDriveAltitudeView = TextView(context).apply {
            text = "ALT --"
            textSize = 13.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8f)
            }
        }

        freeDriveMetaRow.addView(freeDriveCityStateView)
        freeDriveMetaRow.addView(freeDriveAltitudeView)

        freeDriveLocationBox = LinearLayout(context).apply {
            orientation = VERTICAL
            background = freeDriveBoxDrawable
            setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 0
            }
            addView(freeDriveStreetView)
            addView(freeDriveMetaRow)
            visibility = View.GONE
        }

        // ── 2. Header Row: live status dot + DRIVING SESSION + mode + distance ──
        headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 0
            }
        }

        headerDotView = View(context).apply {
            layoutParams = LayoutParams(dp(8f), dp(8f)).apply {
                marginEnd = dp(6f)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(16, 185, 129))
            }
        }

        headerTitleView = TextView(context).apply {
            text = "DRIVING SESSION"
            textSize = 11.5f
            letterSpacing = 0.06f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        drivingModeBadgeView = TextView(context).apply {
            text = "CITY"
            textSize = 11f
            letterSpacing = 0.05f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            setTextColor(Color.WHITE)
            setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
            background = drivingModeBadgeDrawable
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
        }

        distanceView = TextView(context).apply {
            text = "0.0 mi"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8f)
            }
        }

        headerRow.addView(headerDotView)
        headerRow.addView(headerTitleView)
        headerRow.addView(drivingModeBadgeView)
        headerRow.addView(distanceView)

        // ── Top-Right Summary Pill: AVG Speed (+ optional ALT when toggled in Settings) ──
        statusSummaryPillView = TextView(context).apply {
            text = "AVG -- mph"
            textSize = 13f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = statusPillDrawable
            setPadding(dp(9f), dp(4f), dp(9f), dp(4f))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        }

        // ── 3. Core Cumulative Stats Row: TIME | AVG | MAX SPEED ──
        statsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(7f)
            }
        }

        timeLabelView = createStatLabel(context, "TIME")
        timeValueView = createStatValue(context, "00:00")
        val timeCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(timeLabelView)
            addView(timeValueView)
        }

        avgLabelView = createStatLabel(context, "AVG SPEED")
        avgValueView = createStatValue(context, "-- mph")
        val avgCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(avgLabelView)
            addView(avgValueView)
        }

        maxLabelView = createStatLabel(context, "MAX SPEED")
        maxValueView = createStatValue(context, "-- mph")
        val maxCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(maxLabelView)
            addView(maxValueView)
        }

        statsRow.addView(timeCol)
        statsRow.addView(avgCol)
        statsRow.addView(maxCol)

        ultraCompactSummaryView = TextView(context).apply {
            text = formatUltraCompactSingleRowSummary(elapsedMs = 0L, avgSpeedMph = 0.0, maxSpeedMph = 0.0)
            textSize = 11.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 1
            isSingleLine = true
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        dividerView = View(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1f).coerceAtLeast(1)
            ).apply {
                topMargin = dp(7f)
                bottomMargin = dp(7f)
            }
        }

        // ── 4. Radar Band Frequency + Waze Counter Row: Ka, K, L, X, M, W ──
        bandsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        kaBadgeView = createBandBadge(context, formatSessionBandPillText("Ka", 0), endMarginDp = 3f)
        kBadgeView = createBandBadge(context, formatSessionBandPillText("K", 0), endMarginDp = 3f)
        laserBadgeView = createBandBadge(context, formatSessionBandPillText("L", 0), endMarginDp = 3f)
        xBadgeView = createBandBadge(context, formatSessionBandPillText("X", 0), endMarginDp = 3f)
        mrcdBadgeView = createBandBadge(context, formatSessionBandPillText("M", 0), endMarginDp = 3f)
        wazeBadgeView = createBandBadge(context, formatSessionBandPillText("W", 0), endMarginDp = 0f)

        bandsRow.addView(kaBadgeView)
        bandsRow.addView(kBadgeView)
        bandsRow.addView(laserBadgeView)
        bandsRow.addView(xBadgeView)
        bandsRow.addView(mrcdBadgeView)
        bandsRow.addView(wazeBadgeView)

        // ── 5. GPS-Loss Garage Mute / 1-Tap Save Banner ──
        gpsLossBannerView = TextView(context).apply {
            text = ""
            textSize = 11f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            isSingleLine = true
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.END
            background = gpsLossBannerDrawable
            setPadding(dp(7f), dp(3.5f), dp(7f), dp(3.5f))
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4f)
            }
        }

        // ── 5b. Phase 7 Step 7.3: STANDALONE_GPS "Known Lockout / Ignore" Banner ──
        standaloneLockoutBannerView = TextView(context).apply {
            text = ""
            textSize = 11.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            isSingleLine = true
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.END
            background = standaloneLockoutBannerDrawable
            setPadding(dp(9f), dp(4.5f), dp(9f), dp(4.5f))
            visibility = View.GONE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        }

        // ── 6. Fixed lower "Now Traveling" bar (never shifts when top-left radar pops up) ──
        nowTravelingBarView = TextView(context).apply {
            text = "Now traveling"
            textSize = 13.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = nowTravelingBarDrawable
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8f)
            }
        }

        kaBadgeView.background = kaBadgeDrawable
        kBadgeView.background = kBadgeDrawable
        laserBadgeView.background = laserBadgeDrawable
        xBadgeView.background = xBadgeDrawable
        mrcdBadgeView.background = mrcdBadgeDrawable
        wazeBadgeView.background = wazeBadgeDrawable
        background = cardBackgroundDrawable

        addView(freeDriveLocationBox)
        addView(headerRow)
        addView(statusSummaryPillView)
        addView(statsRow)
        addView(ultraCompactSummaryView)
        addView(dividerView)
        addView(bandsRow)
        addView(gpsLossBannerView)
        addView(standaloneLockoutBannerView)
        addView(nowTravelingBarView)

        applyDensityTypographyAndPadding()
        applyThemeAndValues(
            trip = ActiveTripTelemetry(),
            isNight = true,
            nowMs = lastNowMs,
            drivingMode = DrivingEnvironmentMode.CITY,
            isFreeDrive = true,
            freeDriveLocation = FreeDriveLocationInfo(),
            showAltitudeInStatusPill = false,
            bearingDeg = null,
            currentRoadName = null,
            gpsLossMuteState = GpsLossMuteState(),
            activeRadarBand = null,
            driverMode = DriverMode.ENTHUSIAST,
            standaloneLockoutCue = null,
            isWazeAlertLive = false
        )
    }

    /**
     * Enables compact/low-DPI 1.2x text enlargement with tightened 5-6dp card padding and
     * single-line auto-fit sizing so telemetry readouts stay crisp and never clip on 800x480 SYNC 3.
     */
    fun setCompactLowDpiMode(enabled: Boolean) {
        if (isCompactLowDpiMode == enabled) return
        isCompactLowDpiMode = enabled
        applyDensityTypographyAndPadding()
    }

    /**
     * Applies user Top HUD Text Size preset (`1.0x`, `1.15x`, `1.30x`) to all typography inside
     * the top-right `SESSION` panel and scales its max width ceiling accordingly.
     */
    fun setTopHudFontScale(scale: Float) {
        val snapped = com.example.state.TopHudFontScale.snap(scale)
        topHudFontScale = snapped
        applyDensityTypographyAndPadding()
    }

    /**
     * Switches the Driving Session card into a slim horizontal top-bar layout so it sits cleanly
     * side-by-side next to [TurnManeuverHudView] across the full width of the portrait display
     * without extending down into the center of the map.
     */
    fun setCompactTopBarMode(compact: Boolean) {
        compactTopBarMode = compact
        applyDensityTypographyAndPadding()
    }

    fun setSatelliteHaloEnabled(enabled: Boolean) {
        if (satelliteHaloOverride == enabled) return
        satelliteHaloOverride = enabled
        lastFreeDriveStreetShieldKey = ""
        lastNowTravelingShieldKey = ""
        bindFreeDriveStreetView(
            freeDriveLocation = lastFreeDriveLocation,
            currentRoadName = lastCurrentRoadName,
            bearingDeg = lastBearingDeg
        )
        bindNowTravelingBarView(
            freeDriveLocation = lastFreeDriveLocation,
            currentRoadName = lastCurrentRoadName,
            bearingDeg = lastBearingDeg
        )
    }

    /**
     * Switches the Driving Session card into an ultra-compact single-row strip for short/compact-height
     * Android Auto viewports: hides the title row and alert counter badges, placing
     * `<duration> • AVG <avg> • MAX <max>` on a single right-aligned row with compact 4dp top/bottom
     * padding and in-place transient banner swapping.
     */
    fun setUltraCompactSingleRowMode(enabled: Boolean) {
        if (ultraCompactSingleRowMode == enabled) return
        ultraCompactSingleRowMode = enabled
        applyDensityTypographyAndPadding()
        applyThemeAndValues(
            trip = lastTrip,
            isNight = lastIsNight,
            nowMs = lastNowMs,
            drivingMode = lastDrivingMode,
            isFreeDrive = lastIsFreeDrive,
            freeDriveLocation = lastFreeDriveLocation,
            showAltitudeInStatusPill = lastShowAltitudeInPill,
            bearingDeg = lastBearingDeg,
            currentRoadName = lastCurrentRoadName,
            gpsLossMuteState = lastGpsLossState,
            activeRadarBand = lastActiveRadarBand,
            driverMode = lastDriverMode,
            standaloneLockoutCue = lastStandaloneLockoutCue,
            isWazeAlertLive = lastIsWazeAlertLive
        )
    }

    private fun fitUltraCompactSummaryTextSize() {
        val lowDpi = isCompactLowDpiMode
        val fontScale = topHudFontScale
        AutoHudTextFit.applyScaledSingleLineText(
            textView = ultraCompactSummaryView,
            baseSp = 11.5f,
            isCompactLowDpi = lowDpi,
            minSpRatio = 0.72f,
            topHudFontScale = fontScale
        )
        ultraCompactSummaryView.isSingleLine = true
        ultraCompactSummaryView.maxLines = 1
        ultraCompactSummaryView.ellipsize = TextUtils.TruncateAt.END
        val text = ultraCompactSummaryView.text?.toString().orEmpty()
        if (text.isEmpty()) return
        val availableWidthPx = (maxCardWidthPx - paddingLeft - paddingRight)
            .coerceAtLeast(dp(120f))
            .toFloat()
        val desiredPx = ultraCompactSummaryView.textSize
        val minPx = (8.5f * density).coerceAtMost(desiredPx)
        val fittedPx = AutoHudTextFit.fitSingleLinePaintTextSize(
            paint = ultraCompactSummaryView.paint,
            text = text,
            desiredSizePx = desiredPx,
            minSizePx = minPx,
            maxWidthPx = availableWidthPx
        )
        ultraCompactSummaryView.setTextSize(TypedValue.COMPLEX_UNIT_PX, fittedPx)
    }

    private fun syncUltraCompactTransientSwap(
        isGpsLossActive: Boolean,
        isStandaloneLockoutActive: Boolean
    ) {
        if (!ultraCompactSingleRowMode) return
        headerRow.visibility = View.GONE
        statusSummaryPillView.visibility = View.GONE
        statsRow.visibility = View.GONE
        dividerView.visibility = View.GONE
        bandsRow.visibility = View.GONE
        nowTravelingBarView.visibility = View.GONE
        when {
            isGpsLossActive -> {
                if (gpsLossBannerView.visibility != View.VISIBLE) gpsLossBannerView.visibility = View.VISIBLE
                if (standaloneLockoutBannerView.visibility != View.GONE) standaloneLockoutBannerView.visibility = View.GONE
                if (ultraCompactSummaryView.visibility != View.GONE) ultraCompactSummaryView.visibility = View.GONE
            }
            isStandaloneLockoutActive -> {
                if (gpsLossBannerView.visibility != View.GONE) gpsLossBannerView.visibility = View.GONE
                if (standaloneLockoutBannerView.visibility != View.VISIBLE) standaloneLockoutBannerView.visibility = View.VISIBLE
                if (ultraCompactSummaryView.visibility != View.GONE) ultraCompactSummaryView.visibility = View.GONE
            }
            else -> {
                if (gpsLossBannerView.visibility != View.GONE) gpsLossBannerView.visibility = View.GONE
                if (standaloneLockoutBannerView.visibility != View.GONE) standaloneLockoutBannerView.visibility = View.GONE
                if (ultraCompactSummaryView.visibility != View.VISIBLE) ultraCompactSummaryView.visibility = View.VISIBLE
            }
        }
    }

    private fun applyDensityTypographyAndPadding() {
        val compact = compactTopBarMode
        val ultraCompact = ultraCompactSingleRowMode
        val lowDpi = isCompactLowDpiMode
        val fontScale = topHudFontScale
        val allCounterBadges = listOf(
            kaBadgeView,
            kBadgeView,
            laserBadgeView,
            xBadgeView,
            mrcdBadgeView,
            wazeBadgeView
        )
        if (ultraCompact) {
            val hPadPx = dp(if (lowDpi) 6f else 8f)
            val vPadPx = dp(4f)
            setPadding(hPadPx, vPadPx, hPadPx, vPadPx)
            (freeDriveLocationBox.layoutParams as? LayoutParams)?.bottomMargin = 0
            freeDriveLocationBox.visibility = View.GONE
            headerRow.visibility = View.GONE
            statusSummaryPillView.visibility = View.GONE
            statsRow.visibility = View.GONE
            dividerView.visibility = View.GONE
            bandsRow.visibility = View.GONE
            nowTravelingBarView.visibility = View.GONE

            AutoHudTextFit.applyScaledSingleLineText(gpsLossBannerView, 10f, lowDpi, topHudFontScale = fontScale)
            gpsLossBannerView.isSingleLine = true
            gpsLossBannerView.setPadding(
                dp(if (lowDpi) 5f else 6f),
                dp(2f),
                dp(if (lowDpi) 5f else 6f),
                dp(2f)
            )
            (gpsLossBannerView.layoutParams as? LayoutParams)?.topMargin = 0

            AutoHudTextFit.applyScaledSingleLineText(standaloneLockoutBannerView, 10f, lowDpi, topHudFontScale = fontScale)
            standaloneLockoutBannerView.isSingleLine = true
            standaloneLockoutBannerView.setPadding(
                dp(if (lowDpi) 5f else 6f),
                dp(2f),
                dp(if (lowDpi) 5f else 6f),
                dp(2f)
            )
            (standaloneLockoutBannerView.layoutParams as? LayoutParams)?.topMargin = 0

            fitUltraCompactSummaryTextSize()
            syncUltraCompactTransientSwap(
                isGpsLossActive = lastGpsLossState.isMutedForGpsLoss || lastGpsLossState.shouldPromptSaveZone,
                isStandaloneLockoutActive = lastStandaloneLockoutCue != null
            )
            requestLayout()
            return
        }

        headerRow.visibility = View.VISIBLE
        statsRow.visibility = View.VISIBLE
        ultraCompactSummaryView.visibility = View.GONE

        if (compact) {
            if (lowDpi) {
                setPadding(dp(5f), dp(3.5f), dp(5f), dp(3.5f))
                freeDriveLocationBox.setPadding(dp(5f), dp(3f), dp(5f), dp(3f))
            } else {
                setPadding(dp(6f), dp(4.5f), dp(6f), dp(4.5f))
                freeDriveLocationBox.setPadding(dp(6f), dp(3f), dp(6f), dp(3f))
            }
            (freeDriveLocationBox.layoutParams as? LayoutParams)?.bottomMargin = 0
            freeDriveLocationBox.visibility = View.GONE
            AutoHudTextFit.applyScaledSingleLineText(freeDriveStreetView, 13.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(freeDriveCityStateView, 11f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(freeDriveAltitudeView, 11f, lowDpi, topHudFontScale = fontScale)

            headerTitleView.text = resolveSessionHeaderTitle(compact = true, runtime = RuntimeThemeResolver.current())
            AutoHudTextFit.applyScaledSingleLineText(headerTitleView, 10f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(drivingModeBadgeView, 9.5f, lowDpi, topHudFontScale = fontScale)
            drivingModeBadgeView.setPadding(dp(4f), dp(1f), dp(4f), dp(1f))
            AutoHudTextFit.applyScaledSingleLineText(distanceView, 11f, lowDpi, topHudFontScale = fontScale)

            statusSummaryPillView.visibility = View.GONE
            nowTravelingBarView.visibility = View.GONE

            (statsRow.layoutParams as? LayoutParams)?.topMargin = dp(2.5f)
            AutoHudTextFit.applyScaledSingleLineText(timeLabelView, 9f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(avgLabelView, 9f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(maxLabelView, 9f, lowDpi, topHudFontScale = fontScale)
            timeLabelView.text = "TIME"
            avgLabelView.text = "AVG"
            maxLabelView.text = "MAX"
            AutoHudTextFit.applyScaledSingleLineText(timeValueView, 13.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(avgValueView, 13.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(maxValueView, 13.5f, lowDpi, topHudFontScale = fontScale)

            (dividerView.layoutParams as? LayoutParams)?.apply {
                topMargin = dp(2.5f)
                bottomMargin = dp(2.5f)
            }
            val compactBadgeGapPx = dp(1.5f)
            allCounterBadges.forEachIndexed { idx, badge ->
                AutoHudTextFit.applyScaledSingleLineText(
                    textView = badge,
                    baseSp = 9f,
                    isCompactLowDpi = lowDpi,
                    minSpRatio = 0.68f,
                    topHudFontScale = fontScale
                )
                val hPadDp = if (lowDpi) 1.5f else 2f
                badge.setPadding(dp(hPadDp), dp(1f), dp(hPadDp), dp(1f))
                (badge.layoutParams as? LayoutParams)?.let { lp ->
                    lp.width = 0
                    lp.weight = 1f
                    lp.marginStart = 0
                    lp.marginEnd = if (idx < allCounterBadges.lastIndex) compactBadgeGapPx else 0
                }
            }
            applyLockedBandPillMinWidths(allCounterBadges, compactBadgeGapPx)
            AutoHudTextFit.applyScaledSingleLineText(gpsLossBannerView, 10f, lowDpi, topHudFontScale = fontScale)
            gpsLossBannerView.setPadding(
                dp(if (lowDpi) 5f else 6f),
                dp(if (lowDpi) 2.5f else 3f),
                dp(if (lowDpi) 5f else 6f),
                dp(if (lowDpi) 2.5f else 3f)
            )
            (gpsLossBannerView.layoutParams as? LayoutParams)?.topMargin = dp(3f)
            AutoHudTextFit.applyScaledSingleLineText(standaloneLockoutBannerView, 10f, lowDpi, topHudFontScale = fontScale)
            standaloneLockoutBannerView.setPadding(
                dp(if (lowDpi) 5f else 6f),
                dp(if (lowDpi) 2.5f else 3f),
                dp(if (lowDpi) 5f else 6f),
                dp(if (lowDpi) 2.5f else 3f)
            )
            (standaloneLockoutBannerView.layoutParams as? LayoutParams)?.topMargin = dp(3f)
        } else {
            if (lowDpi) {
                setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
                freeDriveLocationBox.setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
                statusSummaryPillView.setPadding(dp(6f), dp(3.5f), dp(6f), dp(3.5f))
                nowTravelingBarView.setPadding(dp(6f), dp(4.5f), dp(6f), dp(4.5f))
                standaloneLockoutBannerView.setPadding(dp(6f), dp(3.5f), dp(6f), dp(3.5f))
            } else {
                setPadding(dp(11f), dp(10f), dp(11f), dp(11f))
                freeDriveLocationBox.setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
                statusSummaryPillView.setPadding(dp(9f), dp(4f), dp(9f), dp(4f))
                nowTravelingBarView.setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                standaloneLockoutBannerView.setPadding(dp(9f), dp(4.5f), dp(9f), dp(4.5f))
            }
            (freeDriveLocationBox.layoutParams as? LayoutParams)?.bottomMargin = 0
            freeDriveLocationBox.visibility = View.GONE
            AutoHudTextFit.applyScaledSingleLineText(freeDriveStreetView, 17.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(freeDriveCityStateView, 13.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(freeDriveAltitudeView, 13.5f, lowDpi, topHudFontScale = fontScale)

            headerTitleView.text = resolveSessionHeaderTitle(compact = false, runtime = RuntimeThemeResolver.current())
            AutoHudTextFit.applyScaledSingleLineText(headerTitleView, 11.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(drivingModeBadgeView, 11f, lowDpi, topHudFontScale = fontScale)
            drivingModeBadgeView.setPadding(dp(if (lowDpi) 5f else 7f), dp(2.5f), dp(if (lowDpi) 5f else 7f), dp(2.5f))
            AutoHudTextFit.applyScaledSingleLineText(distanceView, 12.5f, lowDpi, topHudFontScale = fontScale)

            statusSummaryPillView.visibility = View.VISIBLE
            nowTravelingBarView.visibility = View.VISIBLE
            AutoHudTextFit.applyScaledSingleLineText(statusSummaryPillView, 13f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(nowTravelingBarView, 13f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(gpsLossBannerView, 11f, lowDpi, topHudFontScale = fontScale)
            gpsLossBannerView.setPadding(dp(7f), dp(3.5f), dp(7f), dp(3.5f))
            (gpsLossBannerView.layoutParams as? LayoutParams)?.topMargin = dp(4f)
            AutoHudTextFit.applyScaledSingleLineText(standaloneLockoutBannerView, 11.5f, lowDpi, topHudFontScale = fontScale)
            (standaloneLockoutBannerView.layoutParams as? LayoutParams)?.topMargin = dp(if (lowDpi) 4f else 6f)

            (statsRow.layoutParams as? LayoutParams)?.topMargin = dp(if (lowDpi) 5f else 7f)
            AutoHudTextFit.applyScaledSingleLineText(timeLabelView, 11f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(avgLabelView, 11f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(maxLabelView, 11f, lowDpi, topHudFontScale = fontScale)
            avgLabelView.text = "AVG SPEED"
            maxLabelView.text = "MAX SPEED"
            AutoHudTextFit.applyScaledSingleLineText(timeValueView, 17.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(avgValueView, 17.5f, lowDpi, topHudFontScale = fontScale)
            AutoHudTextFit.applyScaledSingleLineText(maxValueView, 17.5f, lowDpi, topHudFontScale = fontScale)

            (dividerView.layoutParams as? LayoutParams)?.apply {
                topMargin = dp(if (lowDpi) 5f else 7f)
                bottomMargin = dp(if (lowDpi) 5f else 7f)
            }
            val normalBadgeGapPx = dp(2.5f)
            allCounterBadges.forEachIndexed { idx, badge ->
                AutoHudTextFit.applyScaledSingleLineText(
                    textView = badge,
                    baseSp = 10f,
                    isCompactLowDpi = lowDpi,
                    minSpRatio = 0.68f,
                    topHudFontScale = fontScale
                )
                val hPadDp = if (lowDpi) 3.5f else 4f
                badge.setPadding(dp(hPadDp), dp(2.5f), dp(hPadDp), dp(2.5f))
                (badge.layoutParams as? LayoutParams)?.let { lp ->
                    lp.width = 0
                    lp.weight = 1f
                    lp.marginStart = 0
                    lp.marginEnd = if (idx < allCounterBadges.lastIndex) normalBadgeGapPx else 0
                }
            }
            applyLockedBandPillMinWidths(allCounterBadges, normalBadgeGapPx)
        }
        lastFreeDriveStreetShieldKey = ""
        lastNowTravelingShieldKey = ""
        bindFreeDriveStreetView(
            freeDriveLocation = lastFreeDriveLocation,
            currentRoadName = lastCurrentRoadName,
            bearingDeg = lastBearingDeg
        )
        bindNowTravelingBarView(
            freeDriveLocation = lastFreeDriveLocation,
            currentRoadName = lastCurrentRoadName,
            bearingDeg = lastBearingDeg
        )
        requestLayout()
    }

    private fun applyLockedBandPillMinWidths(badges: List<TextView>, badgeGapPx: Int) {
        val horizontalCardPadding = paddingLeft + paddingRight
        val maxSlotWidthPx = ((maxCardWidthPx - horizontalCardPadding - 5 * badgeGapPx) / 6).coerceAtLeast(0)
        badges.forEach { badge ->
            badge.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            badge.fontFeatureSettings = "tnum"
            badge.gravity = Gravity.CENTER
            val sampleWidthPx = badge.paint.measureText(BAND_PILL_MAX_SAMPLE_TEXT)
            val lockedMinWidthPx = computeLockedBandPillMinWidthPx(
                maxSampleTextWidthPx = sampleWidthPx,
                horizontalPaddingPx = badge.paddingLeft + badge.paddingRight,
                maxSlotWidthPx = maxSlotWidthPx
            )
            badge.minWidth = lockedMinWidthPx
            badge.minimumWidth = lockedMinWidthPx
        }
    }

    private fun createStatLabel(context: Context, title: String): TextView {
        return TextView(context).apply {
            text = title
            textSize = 11f
            letterSpacing = 0.05f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
        }
    }

    private fun createStatValue(context: Context, initial: String): TextView {
        return TextView(context).apply {
            text = initial
            textSize = 17.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
        }
    }

    private fun createBandBadge(context: Context, initial: String, endMarginDp: Float): TextView {
        return TextView(context).apply {
            text = initial
            textSize = 10f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            gravity = Gravity.CENTER
            val hPadPx = dp(4f)
            setPadding(hPadPx, dp(2.5f), hPadPx, dp(2.5f))
            val horizontalCardPadding =
                this@DrivingSessionPanelView.paddingLeft + this@DrivingSessionPanelView.paddingRight
            val badgeGapPx = dp(3f)
            val maxSlotWidthPx =
                ((maxCardWidthPx - horizontalCardPadding - 5 * badgeGapPx) / 6).coerceAtLeast(0)
            val lockedMinWidthPx = computeLockedBandPillMinWidthPx(
                maxSampleTextWidthPx = paint.measureText(BAND_PILL_MAX_SAMPLE_TEXT),
                horizontalPaddingPx = hPadPx * 2,
                maxSlotWidthPx = maxSlotWidthPx
            )
            minWidth = lockedMinWidthPx
            minimumWidth = lockedMinWidthPx
            layoutParams = LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                if (endMarginDp > 0f) {
                    marginEnd = dp(endMarginDp)
                }
            }
        }
    }

    private fun resolveViewScreenBounds(target: View): RectF {
        val loc = IntArray(2)
        target.getLocationInWindow(loc)
        var left = loc[0].toFloat()
        var top = loc[1].toFloat()
        if (left == 0f && top == 0f && (target.left != 0 || target.top != 0 || target.parent is View)) {
            var cur: View? = target
            var accX = 0f
            var accY = 0f
            while (cur != null) {
                accX += cur.left - cur.scrollX
                accY += cur.top - cur.scrollY
                cur = cur.parent as? View
            }
            left = accX
            top = accY
        }
        return RectF(left, top, left + target.width, top + target.height)
    }

    /**
     * Returns the exact rendered screen-space bounding box of this top-right `SESSION` dock.
     */
    fun getRenderedScreenBounds(): RectF = resolveViewScreenBounds(this)

    /**
     * Hit-tests whether a screen-space tap landed inside the rendered `SESSION` card bounds.
     */
    fun hitTestSessionBounds(screenX: Float, screenY: Float): Boolean {
        if (visibility != View.VISIBLE || width <= 0 || height <= 0) return false
        val bounds = getRenderedScreenBounds()
        return screenX in bounds.left..bounds.right && screenY in bounds.top..bounds.bottom
    }

    /**
     * Hit-tests whether a screen-space tap landed on the GPS-Loss 1-tap Save & Mute prompt banner,
     * clamped strictly within this `SESSION` panel's rendered bounds so it never collides with
     * `AutoRightActionRailView` or `TopRightAlertHudView`.
     */
    fun hitTestGpsLossSaveBanner(screenX: Float, screenY: Float): Boolean {
        if (visibility != View.VISIBLE ||
            gpsLossBannerView.visibility != View.VISIBLE ||
            !lastGpsLossState.shouldPromptSaveZone
        ) {
            return false
        }
        val sessionBounds = getRenderedScreenBounds()
        if (screenX !in sessionBounds.left..sessionBounds.right ||
            screenY !in sessionBounds.top..sessionBounds.bottom
        ) {
            return false
        }
        val bannerBounds = resolveViewScreenBounds(gpsLossBannerView)
        val pad = 4f * density
        val left = maxOf(sessionBounds.left, bannerBounds.left - pad)
        val right = minOf(sessionBounds.right, bannerBounds.right + pad)
        val top = maxOf(sessionBounds.top, bannerBounds.top - pad)
        val bottom = minOf(sessionBounds.bottom, bannerBounds.bottom + pad)
        return screenX in left..right && screenY in top..bottom
    }

    fun updateSession(
        trip: ActiveTripTelemetry,
        isNight: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        drivingMode: DrivingEnvironmentMode = lastDrivingMode,
        isFreeDrive: Boolean = lastIsFreeDrive,
        freeDriveLocation: FreeDriveLocationInfo = lastFreeDriveLocation,
        showAltitudeInStatusPill: Boolean = lastShowAltitudeInPill,
        bearingDeg: Double? = lastBearingDeg,
        currentRoadName: String? = lastCurrentRoadName,
        gpsLossMuteState: GpsLossMuteState = lastGpsLossState,
        activeRadarBand: RadarBand? = lastActiveRadarBand,
        driverMode: DriverMode = lastDriverMode,
        standaloneLockoutCue: StandaloneLockoutCue? = lastStandaloneLockoutCue,
        isWazeAlertLive: Boolean = lastIsWazeAlertLive
    ) {
        lastTrip = trip
        lastIsNight = isNight
        lastNowMs = nowMs
        lastDrivingMode = drivingMode
        lastIsFreeDrive = isFreeDrive
        lastFreeDriveLocation = freeDriveLocation
        lastShowAltitudeInPill = showAltitudeInStatusPill
        lastBearingDeg = bearingDeg
        lastCurrentRoadName = currentRoadName
        lastGpsLossState = gpsLossMuteState
        lastActiveRadarBand = activeRadarBand
        lastDriverMode = driverMode
        lastStandaloneLockoutCue = standaloneLockoutCue
        lastIsWazeAlertLive = isWazeAlertLive
        applyThemeAndValues(
            trip = trip,
            isNight = isNight,
            nowMs = nowMs,
            drivingMode = drivingMode,
            isFreeDrive = isFreeDrive,
            freeDriveLocation = freeDriveLocation,
            showAltitudeInStatusPill = showAltitudeInStatusPill,
            bearingDeg = bearingDeg,
            currentRoadName = currentRoadName,
            gpsLossMuteState = gpsLossMuteState,
            activeRadarBand = activeRadarBand,
            driverMode = driverMode,
            standaloneLockoutCue = standaloneLockoutCue,
            isWazeAlertLive = isWazeAlertLive
        )
    }

    private fun resolveSessionHeaderTitle(compact: Boolean, runtime: ResolvedRuntimeTheme): String {
        if (!runtime.isBanditOverride && runtime.isCustomOrNonDefaultActive) {
            return runtime.sessionCardTitle
        }
        return if (compact) "SESSION" else "DRIVING SESSION"
    }

    private fun withAlpha(argb: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(argb), Color.green(argb), Color.blue(argb))
    }

    private fun darkenAccentForDay(argb: Int): Int {
        val r = Color.red(argb)
        val g = Color.green(argb)
        val b = Color.blue(argb)
        val luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        return if (luma > 0.55f) {
            Color.rgb((r * 0.52f).roundToInt(), (g * 0.52f).roundToInt(), (b * 0.52f).roundToInt())
        } else {
            Color.rgb(r, g, b)
        }
    }

    fun refreshTheme(isNight: Boolean) {
        val currentSig = RuntimeThemeResolver.current().signature
        if (lastIsNight == isNight && lastStyledThemeSig == currentSig) return
        lastIsNight = isNight
        applyThemeAndValues(
            trip = lastTrip,
            isNight = isNight,
            nowMs = lastNowMs,
            drivingMode = lastDrivingMode,
            isFreeDrive = lastIsFreeDrive,
            freeDriveLocation = lastFreeDriveLocation,
            showAltitudeInStatusPill = lastShowAltitudeInPill,
            bearingDeg = lastBearingDeg,
            currentRoadName = lastCurrentRoadName,
            gpsLossMuteState = lastGpsLossState,
            activeRadarBand = lastActiveRadarBand,
            driverMode = lastDriverMode,
            standaloneLockoutCue = lastStandaloneLockoutCue,
            isWazeAlertLive = lastIsWazeAlertLive
        )
    }

    private fun applyThemeAndValues(
        trip: ActiveTripTelemetry,
        isNight: Boolean,
        nowMs: Long,
        drivingMode: DrivingEnvironmentMode,
        isFreeDrive: Boolean,
        freeDriveLocation: FreeDriveLocationInfo,
        showAltitudeInStatusPill: Boolean,
        bearingDeg: Double?,
        currentRoadName: String?,
        gpsLossMuteState: GpsLossMuteState,
        activeRadarBand: RadarBand?,
        driverMode: DriverMode,
        standaloneLockoutCue: StandaloneLockoutCue?,
        isWazeAlertLive: Boolean = false
    ) {
        val modeCode = drivingMode.shortCode
        if (drivingModeBadgeView.text != modeCode) {
            drivingModeBadgeView.text = modeCode
        }
        drivingModeBadgeDrawable.setColor(
            if (drivingMode == DrivingEnvironmentMode.HIGHWAY) {
                Color.rgb(3, 105, 161)
            } else {
                Color.rgb(6, 95, 70)
            }
        )

        val runtimeTheme = RuntimeThemeResolver.current()
        val isBandit = runtimeTheme.isBanditOverride
        val isCustomTheme = !isBandit && runtimeTheme.isCustomOrNonDefaultActive
        val effectiveNight = isNight || isBandit
        val banditGold = Color.rgb(212, 175, 55)         // #D4AF37
        val banditGlossBlack = Color.argb(244, 9, 9, 11) // #09090B

        val desiredTitle = resolveSessionHeaderTitle(compactTopBarMode, runtimeTheme)
        if (headerTitleView.text != desiredTitle) {
            headerTitleView.text = desiredTitle
        }

        val themeChanged = lastStyledIsNight != isNight ||
            lastStyledBanditMode != isBandit ||
            lastStyledThemeSig != runtimeTheme.signature
        if (themeChanged) {
            lastStyledIsNight = isNight
            lastStyledBanditMode = isBandit
            lastStyledThemeSig = runtimeTheme.signature

            val cardRadiusPx = if (isCustomTheme) {
                dp(runtimeTheme.cornerRadiusDp.toFloat()).toFloat()
            } else {
                dp(15f).toFloat()
            }
            cardBackgroundDrawable.cornerRadius = cardRadiusPx
            val customStrokePx = dp(runtimeTheme.borderWidthDp).coerceAtLeast(1)

            when {
                isBandit -> {
                    cardBackgroundDrawable.setColor(banditGlossBlack)
                    cardBackgroundDrawable.setStroke(dp(2.5f).coerceAtLeast(1), banditGold)
                    freeDriveBoxDrawable.setColor(Color.argb(230, 20, 20, 23))
                    freeDriveBoxDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.argb(150, 212, 175, 55))
                    statusPillDrawable.setColor(Color.argb(230, 20, 20, 23))
                    statusPillDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.argb(150, 212, 175, 55))
                    nowTravelingBarDrawable.setColor(Color.argb(230, 20, 20, 23))
                    nowTravelingBarDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.argb(150, 212, 175, 55))
                }
                isCustomTheme && isNight -> {
                    val cardBg = withAlpha(runtimeTheme.cardSurfaceArgb, 236)
                    val innerBg = withAlpha(runtimeTheme.backgroundArgb, 224)
                    val borderCol = withAlpha(runtimeTheme.borderArgb, 220)
                    val accentCol = withAlpha(runtimeTheme.headerAccentArgb, 180)
                    cardBackgroundDrawable.setColor(cardBg)
                    cardBackgroundDrawable.setStroke(customStrokePx, borderCol)
                    freeDriveBoxDrawable.setColor(innerBg)
                    freeDriveBoxDrawable.setStroke(dp(1f).coerceAtLeast(1), accentCol)
                    statusPillDrawable.setColor(innerBg)
                    statusPillDrawable.setStroke(dp(1f).coerceAtLeast(1), accentCol)
                    nowTravelingBarDrawable.setColor(innerBg)
                    nowTravelingBarDrawable.setStroke(dp(1f).coerceAtLeast(1), accentCol)
                }
                isCustomTheme -> {
                    // Glare-safe Day fallback: crisp light surfaces with readable theme accent/border
                    val dayAccent = darkenAccentForDay(runtimeTheme.headerAccentArgb)
                    cardBackgroundDrawable.setColor(Color.argb(242, 241, 245, 249))
                    cardBackgroundDrawable.setStroke(customStrokePx, withAlpha(dayAccent, 200))
                    freeDriveBoxDrawable.setColor(Color.argb(235, 226, 232, 240))
                    freeDriveBoxDrawable.setStroke(dp(1f).coerceAtLeast(1), withAlpha(dayAccent, 130))
                    statusPillDrawable.setColor(Color.argb(230, 226, 232, 240))
                    statusPillDrawable.setStroke(dp(1f).coerceAtLeast(1), withAlpha(dayAccent, 130))
                    nowTravelingBarDrawable.setColor(Color.argb(235, 226, 232, 240))
                    nowTravelingBarDrawable.setStroke(dp(1f).coerceAtLeast(1), withAlpha(dayAccent, 130))
                }
                isNight -> {
                    cardBackgroundDrawable.setColor(Color.argb(230, 11, 17, 30))
                    cardBackgroundDrawable.setStroke(dp(1.3f).coerceAtLeast(1), Color.argb(180, 0, 229, 255))
                    freeDriveBoxDrawable.setColor(Color.argb(215, 20, 32, 52))
                    freeDriveBoxDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.argb(120, 56, 189, 248))
                    statusPillDrawable.setColor(Color.argb(200, 18, 30, 48))
                    statusPillDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.argb(115, 0, 229, 255))
                    nowTravelingBarDrawable.setColor(Color.argb(210, 15, 25, 42))
                    nowTravelingBarDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.argb(120, 56, 189, 248))
                }
                else -> {
                    cardBackgroundDrawable.setColor(Color.argb(242, 241, 245, 249))
                    cardBackgroundDrawable.setStroke(dp(1.3f).coerceAtLeast(1), Color.argb(185, 15, 23, 42))
                    freeDriveBoxDrawable.setColor(Color.argb(235, 226, 232, 240))
                    freeDriveBoxDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.argb(110, 3, 105, 161))
                    statusPillDrawable.setColor(Color.argb(230, 226, 232, 240))
                    statusPillDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.argb(110, 15, 23, 42))
                    nowTravelingBarDrawable.setColor(Color.argb(235, 226, 232, 240))
                    nowTravelingBarDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.argb(115, 3, 105, 161))
                }
            }

            val customHeaderAccent = if (isNight) {
                runtimeTheme.headerAccentArgb
            } else {
                darkenAccentForDay(runtimeTheme.headerAccentArgb)
            }

            freeDriveStreetView.setTextColor(if (effectiveNight) Color.WHITE else Color.rgb(15, 23, 42))
            freeDriveCityStateView.setTextColor(
                when {
                    isBandit -> Color.rgb(229, 216, 176)
                    isNight -> Color.rgb(203, 213, 225)
                    else -> Color.rgb(51, 65, 85)
                }
            )
            freeDriveAltitudeView.setTextColor(if (effectiveNight) Color.rgb(110, 231, 183) else Color.rgb(4, 120, 87))
            statusSummaryPillView.setTextColor(
                when {
                    isBandit -> Color.rgb(229, 216, 176)
                    isNight -> Color.rgb(224, 242, 254)
                    else -> Color.rgb(15, 23, 42)
                }
            )
            nowTravelingBarView.setTextColor(
                when {
                    isBandit -> banditGold
                    isCustomTheme -> customHeaderAccent
                    isNight -> Color.rgb(125, 211, 252)
                    else -> Color.rgb(3, 105, 161)
                }
            )

            headerTitleView.setTextColor(
                when {
                    isBandit -> banditGold
                    isCustomTheme -> customHeaderAccent
                    isNight -> Color.rgb(0, 229, 255)
                    else -> Color.rgb(3, 105, 161)
                }
            )
            distanceView.setTextColor(
                when {
                    isBandit -> Color.rgb(229, 216, 176)
                    isNight -> Color.rgb(203, 213, 225)
                    else -> Color.rgb(51, 65, 85)
                }
            )
            val labelColor = when {
                isBandit -> Color.rgb(212, 175, 55)
                isNight -> Color.rgb(148, 163, 184)
                else -> Color.rgb(71, 85, 105)
            }
            val primaryValueColor = if (effectiveNight) Color.WHITE else Color.rgb(15, 23, 42)
            timeLabelView.setTextColor(labelColor)
            avgLabelView.setTextColor(labelColor)
            maxLabelView.setTextColor(labelColor)
            timeValueView.setTextColor(primaryValueColor)
            ultraCompactSummaryView.setTextColor(primaryValueColor)
            avgValueView.setTextColor(
                when {
                    isBandit -> banditGold
                    isCustomTheme -> customHeaderAccent
                    isNight -> Color.rgb(125, 211, 252)
                    else -> Color.rgb(3, 105, 161)
                }
            )
            dividerView.setBackgroundColor(
                when {
                    isBandit -> Color.argb(120, 212, 175, 55)
                    isCustomTheme -> withAlpha(runtimeTheme.borderArgb, 105)
                    isNight -> Color.argb(65, 148, 163, 184)
                    else -> Color.argb(60, 15, 23, 42)
                }
            )
        }

        // Populate Free-Drive text fields for internal inspection, but keep freeDriveLocationBox hidden
        // (View.GONE) so redundant street/city/altitude header lines never appear in the top-right SESSION card
        // (that location header lives exclusively in the top-left Free-Drive Status Card).
        bindFreeDriveStreetView(
            freeDriveLocation = freeDriveLocation,
            currentRoadName = currentRoadName,
            bearingDeg = bearingDeg
        )
        val cityStateDisplay = listOf(freeDriveLocation.city, freeDriveLocation.state)
            .filter { it.isNotBlank() }
            .joinToString(", ")
            .ifBlank { "Locating city & state..." }
        val altDisplay = "ALT ${formatAltitudeFeet(freeDriveLocation.altitudeFeet)}"

        if (freeDriveCityStateView.text != cityStateDisplay) freeDriveCityStateView.text = cityStateDisplay
        if (freeDriveAltitudeView.text != altDisplay) freeDriveAltitudeView.text = altDisplay
        if (freeDriveLocationBox.visibility != View.GONE) {
            freeDriveLocationBox.visibility = View.GONE
        }

        // Top-Right Summary Pill: Average Speed (+ optional Altitude)
        val avgMph = trip.averageSpeedMph
        val nextSummaryPill = formatStatusSummaryPill(
            avgSpeedMph = avgMph,
            altitudeFeet = freeDriveLocation.altitudeFeet,
            showAltitude = showAltitudeInStatusPill
        )
        if (statusSummaryPillView.text != nextSummaryPill) {
            statusSummaryPillView.text = nextSummaryPill
        }

        val isHighSpeed = trip.maxSpeedMph >= 85.0
        if (themeChanged || lastMaxSpeedHigh != isHighSpeed) {
            lastMaxSpeedHigh = isHighSpeed
            val primaryValueColor = if (effectiveNight) Color.WHITE else Color.rgb(15, 23, 42)
            maxValueView.setTextColor(
                if (isHighSpeed) {
                    if (effectiveNight) Color.rgb(255, 128, 145) else Color.rgb(185, 28, 28)
                } else {
                    primaryValueColor
                }
            )
        }

        val nextDist = formatDistance(trip.distanceMiles)
        if (distanceView.text != nextDist) distanceView.text = nextDist
        val elapsedMs = trip.elapsedMs(nowMs)
        val nextDuration = formatSessionDuration(elapsedMs)
        if (timeValueView.text != nextDuration) timeValueView.text = nextDuration
        val nextAvg = formatAvgSpeed(avgMph)
        if (avgValueView.text != nextAvg) avgValueView.text = nextAvg
        val nextMax = formatMaxSpeed(trip.maxSpeedMph)
        if (maxValueView.text != nextMax) maxValueView.text = nextMax
        val nextUltraCompact = formatUltraCompactSingleRowSummary(
            elapsedMs = elapsedMs,
            avgSpeedMph = avgMph,
            maxSpeedMph = trip.maxSpeedMph
        )
        if (ultraCompactSummaryView.text != nextUltraCompact) {
            ultraCompactSummaryView.text = nextUltraCompact
            if (ultraCompactSingleRowMode) {
                fitUltraCompactSummaryTextSize()
            }
        }

        val ka = trip.kaBandCount
        val k = trip.kBandCount
        val laser = trip.laserBandCount
        val x = trip.xBandCount
        val mrcd = trip.mrcdPopCount
        val wazeCount = maxOf(trip.hazardAlertsCount, trip.speedTrapsCount)

        val kaLive = activeRadarBand == RadarBand.KA
        val kLive = activeRadarBand == RadarBand.K
        val laserLive = activeRadarBand == RadarBand.LASER
        val xLive = activeRadarBand == RadarBand.X
        val mrcdLive = activeRadarBand == RadarBand.MRCD || activeRadarBand == RadarBand.POP

        val activeRedBg = Color.rgb(239, 68, 68)        // #EF4444
        val activeRedBorder = Color.rgb(252, 165, 165)  // #FCA5A5
        val activeAmberBg = Color.rgb(245, 158, 11)     // #F59E0B
        val activeAmberBorder = Color.rgb(253, 230, 138) // #FDE68A
        val activeWazeBg = Color.rgb(14, 165, 233)      // #0EA5E9 Waze cyan-blue accent
        val activeWazeBorder = Color.rgb(125, 211, 252) // #7DD3FC

        styleBandBadge(
            view = kaBadgeView,
            drawable = kaBadgeDrawable,
            prefix = "Ka",
            count = ka,
            active = ka > 0 || kaLive,
            activeBgColor = activeRedBg,
            activeBorderColor = activeRedBorder,
            activeTextColor = Color.WHITE,
            isNight = isNight
        )
        styleBandBadge(
            view = kBadgeView,
            drawable = kBadgeDrawable,
            prefix = "K",
            count = k,
            active = k > 0 || kLive,
            activeBgColor = activeAmberBg,
            activeBorderColor = activeAmberBorder,
            activeTextColor = Color.rgb(15, 23, 42),
            isNight = isNight
        )
        styleBandBadge(
            view = laserBadgeView,
            drawable = laserBadgeDrawable,
            prefix = "L",
            count = laser,
            active = laser > 0 || laserLive,
            activeBgColor = activeRedBg,
            activeBorderColor = activeRedBorder,
            activeTextColor = Color.WHITE,
            isNight = isNight
        )
        styleBandBadge(
            view = xBadgeView,
            drawable = xBadgeDrawable,
            prefix = "X",
            count = x,
            active = x > 0 || xLive,
            activeBgColor = activeAmberBg,
            activeBorderColor = activeAmberBorder,
            activeTextColor = Color.rgb(15, 23, 42),
            isNight = isNight
        )

        if (mrcdBadgeView.visibility != View.VISIBLE) mrcdBadgeView.visibility = View.VISIBLE
        styleBandBadge(
            view = mrcdBadgeView,
            drawable = mrcdBadgeDrawable,
            prefix = "M",
            count = mrcd,
            active = mrcd > 0 || mrcdLive,
            activeBgColor = activeAmberBg,
            activeBorderColor = activeAmberBorder,
            activeTextColor = Color.rgb(15, 23, 42),
            isNight = isNight
        )

        if (wazeBadgeView.visibility != View.VISIBLE) wazeBadgeView.visibility = View.VISIBLE
        styleBandBadge(
            view = wazeBadgeView,
            drawable = wazeBadgeDrawable,
            prefix = "W",
            count = wazeCount,
            active = wazeCount > 0 || isWazeAlertLive,
            activeBgColor = activeWazeBg,
            activeBorderColor = activeWazeBorder,
            activeTextColor = Color.WHITE,
            isNight = isNight
        )

        val uiPolicy = DriverModeSilo.uiPolicyFor(driverMode)
        val bandRowVis = if (!ultraCompactSingleRowMode && uiPolicy.showSessionBandHitCounterBadges) View.VISIBLE else View.GONE
        if (dividerView.visibility != bandRowVis) dividerView.visibility = bandRowVis
        if (bandsRow.visibility != bandRowVis) bandsRow.visibility = bandRowVis

        // GPS-Loss Garage Mute Status / Prompt Banner
        when {
            gpsLossMuteState.isMutedForGpsLoss -> {
                val text = formatConciseGarageMuteBanner(gpsLossMuteState.matchedZoneLabel)
                if (gpsLossBannerView.text != text) gpsLossBannerView.text = text
                gpsLossBannerView.setTextColor(Color.WHITE)
                gpsLossBannerDrawable.setColor(Color.rgb(6, 95, 70))
                gpsLossBannerDrawable.setStroke(dp(1f).coerceAtLeast(1), Color.rgb(52, 211, 153))
                if (gpsLossBannerView.visibility != View.VISIBLE) gpsLossBannerView.visibility = View.VISIBLE
            }
            gpsLossMuteState.shouldPromptSaveZone -> {
                val text = "GPS LOST • Tap to Save Garage Mute"
                if (gpsLossBannerView.text != text) gpsLossBannerView.text = text
                gpsLossBannerView.setTextColor(Color.WHITE)
                gpsLossBannerDrawable.setColor(Color.rgb(194, 94, 0))
                gpsLossBannerDrawable.setStroke(dp(1.2f).coerceAtLeast(1), Color.rgb(253, 224, 71))
                if (gpsLossBannerView.visibility != View.VISIBLE) gpsLossBannerView.visibility = View.VISIBLE
            }
            else -> {
                if (gpsLossBannerView.visibility != View.GONE) gpsLossBannerView.visibility = View.GONE
            }
        }

        // Phase 7 Step 7.3: STANDALONE_GPS "Known Lockout / Ignore" calm muted-contrast banner
        if (standaloneLockoutCue != null) {
            val lockoutText = DriverModeSilo.formatStandaloneLockoutPillText(driverMode, standaloneLockoutCue)
            if (standaloneLockoutBannerView.text != lockoutText) {
                standaloneLockoutBannerView.text = lockoutText
            }
            standaloneLockoutBannerView.setTextColor(
                if (isNight) Color.rgb(226, 232, 240) else Color.rgb(30, 41, 59)
            )
            standaloneLockoutBannerDrawable.setColor(
                if (isNight) Color.argb(215, 22, 34, 48) else Color.argb(235, 226, 232, 240)
            )
            standaloneLockoutBannerDrawable.setStroke(
                dp(1f).coerceAtLeast(1),
                if (isNight) Color.rgb(100, 116, 139) else Color.rgb(71, 85, 105)
            )
            if (standaloneLockoutBannerView.visibility != View.VISIBLE) {
                standaloneLockoutBannerView.visibility = View.VISIBLE
            }
        } else if (standaloneLockoutBannerView.visibility != View.GONE) {
            standaloneLockoutBannerView.visibility = View.GONE
        }

        if (ultraCompactSingleRowMode) {
            syncUltraCompactTransientSwap(
                isGpsLossActive = gpsLossMuteState.isMutedForGpsLoss || gpsLossMuteState.shouldPromptSaveZone,
                isStandaloneLockoutActive = standaloneLockoutCue != null
            )
        }

        // Permanently positioned lower "Now Traveling" bar
        bindNowTravelingBarView(
            freeDriveLocation = freeDriveLocation,
            currentRoadName = currentRoadName,
            bearingDeg = bearingDeg
        )
    }

    private fun bindFreeDriveStreetView(
        freeDriveLocation: FreeDriveLocationInfo,
        currentRoadName: String?,
        bearingDeg: Double?
    ) {
        val rawStreet = freeDriveLocation.streetName.ifBlank {
            currentRoadName?.takeIf { it.isNotBlank() }
        }
        val streetDisplay = AddressDisplayFormatter.formatFreeDriveStreetDisplay(
            streetRaw = rawStreet,
            bearingDeg = bearingDeg
        ).ifBlank { "Free Drive" }
        val formatted = UniversalRoadFormatter.formatRoad(
            raw = streetDisplay,
            supportsRouteShields = true,
            preserveHouseNumber = true
        )
        freeDriveStreetView.isSingleLine = true
        freeDriveStreetView.maxLines = 1
        freeDriveStreetView.ellipsize = TextUtils.TruncateAt.END
        val textSizePx = freeDriveStreetView.textSize.coerceAtLeast(12f)
        val halo = isSatelliteHalo
        val displayPlain = formatted.plainText.ifBlank { streetDisplay }
        val renderKey = "$displayPlain|${formatted.badges.size}|$halo|${textSizePx.roundToInt()}"
        if (renderKey != lastFreeDriveStreetShieldKey || freeDriveStreetView.text.isEmpty()) {
            val rendered: CharSequence = if (formatted.badges.isNotEmpty()) {
                RouteShieldDrawableFactory.buildAaSpannable(
                    context = context,
                    display = formatted,
                    textSizePx = textSizePx,
                    isSatelliteHalo = halo
                )
            } else {
                displayPlain
            }
            freeDriveStreetView.text = rendered
            lastFreeDriveStreetShieldKey = renderKey
        }
    }

    private fun bindNowTravelingBarView(
        freeDriveLocation: FreeDriveLocationInfo,
        currentRoadName: String?,
        bearingDeg: Double?
    ) {
        val effectiveRoad = currentRoadName?.takeIf { it.isNotBlank() }
            ?: freeDriveLocation.streetName.takeIf { it.isNotBlank() }
        val formattedRoad = effectiveRoad?.let {
            UniversalRoadFormatter.formatRoad(
                raw = it,
                supportsRouteShields = true,
                preserveHouseNumber = false
            )
        }
        val plainRoad = formattedRoad?.plainText?.takeIf { it.isNotBlank() } ?: effectiveRoad
        val plainNowTraveling = DirectionProgressFormatter.formatNowTraveling(
            bearingDeg = bearingDeg,
            roadName = plainRoad
        )
        nowTravelingBarView.isSingleLine = true
        nowTravelingBarView.maxLines = 1
        nowTravelingBarView.ellipsize = TextUtils.TruncateAt.END
        val textSizePx = nowTravelingBarView.textSize.coerceAtLeast(12f)
        val halo = isSatelliteHalo
        val badgeCount = formattedRoad?.badges?.size ?: 0
        val renderKey = "$plainNowTraveling|$badgeCount|$halo|${textSizePx.roundToInt()}"
        if (renderKey != lastNowTravelingShieldKey || nowTravelingBarView.text.isEmpty()) {
            val rendered: CharSequence = if (
                formattedRoad != null &&
                formattedRoad.badges.isNotEmpty() &&
                plainRoad != null &&
                plainNowTraveling.endsWith(plainRoad)
            ) {
                val prefix = plainNowTraveling.removeSuffix(plainRoad)
                val roadSpannable = RouteShieldDrawableFactory.buildAaSpannable(
                    context = context,
                    display = formattedRoad,
                    textSizePx = textSizePx,
                    isSatelliteHalo = halo
                )
                SpannableStringBuilder().apply {
                    append(prefix)
                    append(roadSpannable)
                }
            } else {
                plainNowTraveling
            }
            nowTravelingBarView.text = rendered
            lastNowTravelingShieldKey = renderKey
        }
    }

    private fun styleBandBadge(
        view: TextView,
        drawable: GradientDrawable,
        prefix: String,
        count: Int,
        active: Boolean,
        activeBgColor: Int,
        activeBorderColor: Int,
        activeTextColor: Int,
        isNight: Boolean
    ) {
        val text = formatSessionBandPillText(prefix, count)
        if (view.text != text) {
            view.text = text
        }
        val stateTag = (if (active) 2 else 0) or (if (isNight) 1 else 0)
        if (view.tag == stateTag) return
        view.tag = stateTag
        val strokePx = dp(1f).coerceAtLeast(1)
        if (active) {
            view.setTextColor(activeTextColor)
            drawable.setColor(activeBgColor)
            drawable.setStroke(strokePx, activeBorderColor)
        } else {
            view.setTextColor(
                if (isNight) Color.rgb(203, 213, 225) else Color.rgb(51, 65, 85) // #CBD5E1 at night
            )
            drawable.setColor(
                if (isNight) Color.argb(185, 15, 23, 42) else Color.argb(215, 226, 232, 240)
            )
            drawable.setStroke(
                strokePx,
                if (isNight) Color.rgb(71, 85, 105) else Color.rgb(100, 116, 139) // #475569 1dp border
            )
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val capPx = maxCardWidthPx
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val cappedWidthSpec = when (mode) {
            MeasureSpec.EXACTLY -> MeasureSpec.makeMeasureSpec(minOf(size, capPx), MeasureSpec.EXACTLY)
            MeasureSpec.AT_MOST -> MeasureSpec.makeMeasureSpec(minOf(size, capPx), MeasureSpec.AT_MOST)
            else -> MeasureSpec.makeMeasureSpec(capPx, MeasureSpec.AT_MOST)
        }
        super.onMeasure(cappedWidthSpec, heightMeasureSpec)
    }
}

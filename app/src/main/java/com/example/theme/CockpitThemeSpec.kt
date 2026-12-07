package com.example.theme

import android.graphics.Color
import com.example.state.HeadlightTemp
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * High-contrast navigation polyline route color presets allowed by Universal Theme Engine v1.
 * Tactical threat colors (Ka/K/X/Laser red/amber, RISK >= 70 red, END TRIP red, emerald live-detector)
 * are intentionally non-themeable and excluded from [CockpitThemeSpec].
 */
enum class ThemeRouteColorPreset(
    val jsonKey: String,
    val displayName: String,
    val hex: String,
    val argb: Int
) {
    ELECTRIC_CYAN(
        jsonKey = "electric_cyan",
        displayName = "Electric Cyan",
        hex = "#00E5FF",
        argb = 0xFF00E5FF.toInt()
    ),
    ICE_WHITE(
        jsonKey = "ice_white",
        displayName = "Ice White",
        hex = "#F8FAFC",
        argb = 0xFFF8FAFC.toInt()
    ),
    NEON_MINT(
        jsonKey = "neon_mint",
        displayName = "Neon Mint",
        hex = "#2DD4BF",
        argb = 0xFF2DD4BF.toInt()
    ),
    ELECTRIC_VIOLET(
        jsonKey = "electric_violet",
        displayName = "Electric Violet",
        hex = "#A855F7",
        argb = 0xFFA855F7.toInt()
    );

    companion object {
        fun fromJsonKey(raw: String?): ThemeRouteColorPreset {
            val clean = raw?.trim()?.lowercase(Locale.US).orEmpty()
            return entries.firstOrNull {
                it.jsonKey == clean || it.name.equals(clean, ignoreCase = true)
            } ?: ELECTRIC_CYAN
        }
    }
}

/**
 * Bundled font family choices allowed by Universal Theme Engine v1.
 */
enum class ThemeFontFamily(
    val jsonKey: String,
    val displayName: String
) {
    INTER("inter", "Inter"),
    SPACE_GROTESK("space_grotesk", "Space Grotesk"),
    JETBRAINS_MONO("jetbrains_mono", "JetBrains Mono");

    companion object {
        fun fromJsonKey(raw: String?, default: ThemeFontFamily): ThemeFontFamily {
            val clean = raw?.trim()?.lowercase(Locale.US).orEmpty()
            return entries.firstOrNull {
                it.jsonKey == clean || it.name.equals(clean, ignoreCase = true)
            } ?: default
        }
    }
}

/**
 * Headlight beam color temperature for ephemeral theme vehicle rendering.
 */
enum class ThemeHeadlightTemp(
    val jsonKey: String,
    val displayName: String
) {
    COOL_LED("cool_led", "Cool LED"),
    WARM_HALOGEN("warm_halogen", "Warm Halogen"),
    FRENCH_YELLOW("french_yellow", "French Yellow");

    fun toAvatarHeadlightTemp(): HeadlightTemp = when (this) {
        COOL_LED -> HeadlightTemp.COOL_LED
        WARM_HALOGEN -> HeadlightTemp.WARM_HALOGEN
        FRENCH_YELLOW -> HeadlightTemp.FRENCH_YELLOW
    }

    companion object {
        fun fromJsonKey(raw: String?): ThemeHeadlightTemp {
            val clean = raw?.trim()?.lowercase(Locale.US).orEmpty()
            return entries.firstOrNull {
                it.jsonKey == clean || it.name.equals(clean, ignoreCase = true)
            } ?: COOL_LED
        }
    }
}

/**
 * Built-in procedural pre-cue (<= 500 ms) and post-cue (<= 1000 ms) presets available to theme packs
 * and fallback playback.
 */
enum class ThemeAudioCuePreset(
    val jsonKey: String,
    val displayName: String,
    val supportsPreCue: Boolean,
    val supportsPostCue: Boolean,
    val nominalDurationMs: Int
) {
    NONE("none", "None", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 0),
    CB_MIC_CLICK("cb_mic_click", "CB Mic Click", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 45),
    CB_ROGER_BEEP("cb_roger_beep", "CB Roger Beep", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 80),
    SQUELCH_TAIL("squelch_tail", "Squelch Tail", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 150),
    PIT_RADIO_CHIRP("pit_radio_chirp", "Pit Radio Chirp", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 135),
    PIT_RADIO_SQUELCH("pit_radio_squelch", "Pit Radio Squelch", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 165),
    RWR_CHIRP("rwr_chirp", "RWR Chirp", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 180),
    SONAR_PING("sonar_ping", "Sonar Ping", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 260),
    INTERCOM_CLICK("intercom_click", "Intercom Click", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 55),
    TELEMETRY_DOUBLE_BEEP("telemetry_double_beep", "Telemetry Double Beep", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 170),
    GEIGER_BURST("geiger_burst", "Geiger Burst", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 220),
    LASER_ZAP("laser_zap", "Laser Zap", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 210),
    ARCADE_BLIP("arcade_blip", "Arcade Blip", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 130),
    RETRO_CHIME("retro_chime", "Retro Chime", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 280),
    UK_TWO_TONE("uk_two_tone", "UK Two-Tone", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 420),
    EURO_HILO("euro_hilo", "Euro Hi-Lo", supportsPreCue = true, supportsPostCue = true, nominalDurationMs = 440),
    SIREN_WAIL("siren_wail", "Siren Wail", supportsPreCue = false, supportsPostCue = true, nominalDurationMs = 760),
    SIREN_YELP("siren_yelp", "Siren Yelp", supportsPreCue = false, supportsPostCue = true, nominalDurationMs = 680);

    companion object {
        fun fromJsonKey(
            raw: String?,
            default: ThemeAudioCuePreset = NONE
        ): ThemeAudioCuePreset {
            val clean = raw?.trim()?.lowercase(Locale.US).orEmpty()
            if (clean.isEmpty()) return default
            return entries.firstOrNull {
                it.jsonKey == clean || it.name.equals(clean, ignoreCase = true)
            } ?: default
        }
    }
}

data class ThemeGaugesSpec(
    val gForceTrailColor: String = DEFAULT_G_FORCE_TRAIL_COLOR,
    val altimeterLineColor: String = DEFAULT_ALTIMETER_LINE_COLOR,
    val altimeterFillColor: String = DEFAULT_ALTIMETER_FILL_COLOR
) {
    fun sanitized(): ThemeGaugesSpec = ThemeGaugesSpec(
        gForceTrailColor = ThemeColorUtils.normalizeHex(
            gForceTrailColor,
            DEFAULT_G_FORCE_TRAIL_COLOR,
            allowAlpha = false
        ),
        altimeterLineColor = ThemeColorUtils.normalizeHex(
            altimeterLineColor,
            DEFAULT_ALTIMETER_LINE_COLOR,
            allowAlpha = false
        ),
        altimeterFillColor = ThemeColorUtils.normalizeHex(
            altimeterFillColor,
            DEFAULT_ALTIMETER_FILL_COLOR,
            allowAlpha = true
        )
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("gForceTrailColor", gForceTrailColor)
        put("altimeterLineColor", altimeterLineColor)
        put("altimeterFillColor", altimeterFillColor)
    }

    companion object {
        const val DEFAULT_G_FORCE_TRAIL_COLOR = "#00E5FF"
        const val DEFAULT_ALTIMETER_LINE_COLOR = "#00E5FF"
        const val DEFAULT_ALTIMETER_FILL_COLOR = "#3300E5FF"

        fun fromJson(obj: JSONObject?): ThemeGaugesSpec {
            if (obj == null) return ThemeGaugesSpec()
            return ThemeGaugesSpec(
                gForceTrailColor = obj.optStringAny("gForceTrailColor", "g_force_trail_color")
                    ?: DEFAULT_G_FORCE_TRAIL_COLOR,
                altimeterLineColor = obj.optStringAny("altimeterLineColor", "altimeter_line_color")
                    ?: DEFAULT_ALTIMETER_LINE_COLOR,
                altimeterFillColor = obj.optStringAny("altimeterFillColor", "altimeter_fill_color")
                    ?: DEFAULT_ALTIMETER_FILL_COLOR
            ).sanitized()
        }
    }
}

data class ThemeUiSpec(
    val backgroundColor: String = DEFAULT_BACKGROUND_COLOR,
    val cardSurfaceColor: String = DEFAULT_CARD_SURFACE_COLOR,
    val borderColor: String = DEFAULT_BORDER_COLOR,
    val borderWidthDp: Float = DEFAULT_BORDER_WIDTH_DP,
    val cornerRadiusDp: Int = DEFAULT_CORNER_RADIUS_DP,
    val headerAccentColor: String = DEFAULT_HEADER_ACCENT_COLOR,
    val routeColorPreset: ThemeRouteColorPreset = ThemeRouteColorPreset.ELECTRIC_CYAN,
    val headerFont: ThemeFontFamily = ThemeFontFamily.SPACE_GROTESK,
    val telemetryFont: ThemeFontFamily = ThemeFontFamily.JETBRAINS_MONO,
    val gauges: ThemeGaugesSpec = ThemeGaugesSpec()
) {
    fun sanitized(): ThemeUiSpec = ThemeUiSpec(
        backgroundColor = ThemeColorUtils.normalizeHex(backgroundColor, DEFAULT_BACKGROUND_COLOR),
        cardSurfaceColor = ThemeColorUtils.normalizeHex(cardSurfaceColor, DEFAULT_CARD_SURFACE_COLOR),
        borderColor = ThemeColorUtils.normalizeHex(borderColor, DEFAULT_BORDER_COLOR),
        borderWidthDp = borderWidthDp
            .takeIf { it.isFinite() }
            ?.coerceIn(MIN_BORDER_WIDTH_DP, MAX_BORDER_WIDTH_DP)
            ?: DEFAULT_BORDER_WIDTH_DP,
        cornerRadiusDp = cornerRadiusDp.coerceIn(MIN_CORNER_RADIUS_DP, MAX_CORNER_RADIUS_DP),
        headerAccentColor = ThemeColorUtils.normalizeHex(headerAccentColor, DEFAULT_HEADER_ACCENT_COLOR),
        routeColorPreset = routeColorPreset,
        headerFont = headerFont,
        telemetryFont = telemetryFont,
        gauges = gauges.sanitized()
    )

    /**
     * Returns true when this UI specification materially differs from the Default theme palette,
     * geometry, typography, route preset, or gauge styling.
     */
    fun materiallyDiffersFromDefault(): Boolean {
        val clean = sanitized()
        val def = CockpitThemeSpec.DEFAULT.ui.sanitized()
        return clean.backgroundColor != def.backgroundColor ||
            clean.cardSurfaceColor != def.cardSurfaceColor ||
            clean.borderColor != def.borderColor ||
            kotlin.math.abs(clean.borderWidthDp - def.borderWidthDp) >= 0.05f ||
            clean.cornerRadiusDp != def.cornerRadiusDp ||
            clean.headerAccentColor != def.headerAccentColor ||
            clean.routeColorPreset != def.routeColorPreset ||
            clean.headerFont != def.headerFont ||
            clean.telemetryFont != def.telemetryFont ||
            clean.gauges != def.gauges
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("backgroundColor", backgroundColor)
        put("cardSurfaceColor", cardSurfaceColor)
        put("borderColor", borderColor)
        put("borderWidthDp", borderWidthDp.toDouble())
        put("cornerRadiusDp", cornerRadiusDp)
        put("headerAccentColor", headerAccentColor)
        put("routeColorPreset", routeColorPreset.jsonKey)
        put("headerFont", headerFont.jsonKey)
        put("telemetryFont", telemetryFont.jsonKey)
        put("gauges", gauges.toJson())
    }

    companion object {
        const val DEFAULT_BACKGROUND_COLOR = "#090E18"
        const val DEFAULT_CARD_SURFACE_COLOR = "#161F30"
        const val DEFAULT_BORDER_COLOR = "#2B3952"
        const val DEFAULT_HEADER_ACCENT_COLOR = "#00E5FF"
        const val MIN_BORDER_WIDTH_DP = 1.0f
        const val MAX_BORDER_WIDTH_DP = 3.0f
        const val DEFAULT_BORDER_WIDTH_DP = 1.0f
        const val MIN_CORNER_RADIUS_DP = 4
        const val MAX_CORNER_RADIUS_DP = 20
        const val DEFAULT_CORNER_RADIUS_DP = 12

        fun fromJson(obj: JSONObject?): ThemeUiSpec {
            if (obj == null) return ThemeUiSpec()
            val borderWidth = obj.optDoubleAny("borderWidthDp", "border_width_dp")
                ?.toFloat()
                ?: DEFAULT_BORDER_WIDTH_DP
            val cornerRadius = obj.optIntAny("cornerRadiusDp", "corner_radius_dp")
                ?: DEFAULT_CORNER_RADIUS_DP
            return ThemeUiSpec(
                backgroundColor = obj.optStringAny("backgroundColor", "background_color")
                    ?: DEFAULT_BACKGROUND_COLOR,
                cardSurfaceColor = obj.optStringAny("cardSurfaceColor", "card_surface_color")
                    ?: DEFAULT_CARD_SURFACE_COLOR,
                borderColor = obj.optStringAny("borderColor", "border_color")
                    ?: DEFAULT_BORDER_COLOR,
                borderWidthDp = borderWidth,
                cornerRadiusDp = cornerRadius,
                headerAccentColor = obj.optStringAny("headerAccentColor", "header_accent_color")
                    ?: DEFAULT_HEADER_ACCENT_COLOR,
                routeColorPreset = ThemeRouteColorPreset.fromJsonKey(
                    obj.optStringAny("routeColorPreset", "route_color_preset")
                ),
                headerFont = ThemeFontFamily.fromJsonKey(
                    obj.optStringAny("headerFont", "header_font"),
                    ThemeFontFamily.SPACE_GROTESK
                ),
                telemetryFont = ThemeFontFamily.fromJsonKey(
                    obj.optStringAny("telemetryFont", "telemetry_font"),
                    ThemeFontFamily.JETBRAINS_MONO
                ),
                gauges = ThemeGaugesSpec.fromJson(obj.optJSONObject("gauges"))
            ).sanitized()
        }
    }
}

data class ThemeLabelsSpec(
    val sessionCardTitle: String = DEFAULT_SESSION_CARD_TITLE,
    val diagnosticsQuips: List<String> = emptyList()
) {
    fun sanitized(): ThemeLabelsSpec {
        val cleanTitle = sessionCardTitle
            .trim()
            .take(MAX_SESSION_CARD_TITLE_CHARS)
            .ifEmpty { DEFAULT_SESSION_CARD_TITLE }
        val cleanQuips = diagnosticsQuips
            .asSequence()
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .filter { it.isNotEmpty() }
            .map { it.take(MAX_DIAGNOSTICS_QUIP_CHARS) }
            .take(MAX_DIAGNOSTICS_QUIPS)
            .toList()
        return ThemeLabelsSpec(
            sessionCardTitle = cleanTitle,
            diagnosticsQuips = cleanQuips
        )
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("sessionCardTitle", sessionCardTitle)
        put("diagnosticsQuips", JSONArray().apply { diagnosticsQuips.forEach { put(it) } })
    }

    companion object {
        const val DEFAULT_SESSION_CARD_TITLE = "SESSION"
        const val MAX_SESSION_CARD_TITLE_CHARS = 10
        const val MAX_DIAGNOSTICS_QUIPS = 20
        const val MAX_DIAGNOSTICS_QUIP_CHARS = 80

        fun fromJson(obj: JSONObject?): ThemeLabelsSpec {
            if (obj == null) return ThemeLabelsSpec()
            val quipsArray = obj.optJSONArray("diagnosticsQuips")
                ?: obj.optJSONArray("diagnostics_quips")
            val quips = buildList {
                if (quipsArray != null) {
                    for (i in 0 until quipsArray.length()) {
                        val value = quipsArray.optString(i, "").trim()
                        if (value.isNotEmpty()) add(value)
                    }
                }
            }
            return ThemeLabelsSpec(
                sessionCardTitle = obj.optStringAny("sessionCardTitle", "session_card_title")
                    ?: DEFAULT_SESSION_CARD_TITLE,
                diagnosticsQuips = quips
            ).sanitized()
        }
    }
}

data class ThemeVehicleLayers(
    val base: String? = null,
    val roofDown: String? = null,
    val sunroofOpen: String? = null,
    val stripes: String? = null,
    val alertFlash: String? = null
) {
    fun sanitized(): ThemeVehicleLayers = ThemeVehicleLayers(
        base = base?.trim()?.takeIf { it.isNotEmpty() },
        roofDown = roofDown?.trim()?.takeIf { it.isNotEmpty() },
        sunroofOpen = sunroofOpen?.trim()?.takeIf { it.isNotEmpty() },
        stripes = stripes?.trim()?.takeIf { it.isNotEmpty() },
        alertFlash = alertFlash?.trim()?.takeIf { it.isNotEmpty() }
    )

    fun allReferencedAssets(): List<String> = listOfNotNull(
        base,
        roofDown,
        sunroofOpen,
        stripes,
        alertFlash
    ).distinct()

    fun toJson(): JSONObject = JSONObject().apply {
        base?.let { put("base", it) }
        roofDown?.let { put("roofDown", it) }
        sunroofOpen?.let { put("sunroofOpen", it) }
        stripes?.let { put("stripes", it) }
        alertFlash?.let { put("alertFlash", it) }
    }

    companion object {
        fun fromJson(obj: JSONObject?): ThemeVehicleLayers {
            if (obj == null) return ThemeVehicleLayers()
            return ThemeVehicleLayers(
                base = obj.optStringAny("base"),
                roofDown = obj.optStringAny("roofDown", "roof_down"),
                sunroofOpen = obj.optStringAny("sunroofOpen", "sunroof_open"),
                stripes = obj.optStringAny("stripes"),
                alertFlash = obj.optStringAny("alertFlash", "alert_flash")
            ).sanitized()
        }
    }
}

data class ThemeColorSwatch(
    val name: String,
    val hex: String,
    val asset: String? = null
) {
    fun sanitized(fallbackIndex: Int = 0): ThemeColorSwatch = ThemeColorSwatch(
        name = name.trim().take(MAX_SWATCH_NAME_CHARS).ifEmpty { "Swatch ${fallbackIndex + 1}" },
        hex = ThemeColorUtils.normalizeHex(hex, DEFAULT_SWATCH_HEX),
        asset = asset?.trim()?.takeIf { it.isNotEmpty() }
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("hex", hex)
        asset?.let { put("asset", it) }
    }

    companion object {
        const val MAX_SWATCH_NAME_CHARS = 32
        const val DEFAULT_SWATCH_HEX = "#94A3B8"

        fun fromJson(obj: JSONObject?, fallbackIndex: Int = 0): ThemeColorSwatch? {
            if (obj == null) return null
            val rawHex = obj.optStringAny("hex") ?: return null
            val normalizedHex = ThemeColorUtils.normalizeHexOrNull(rawHex, allowAlpha = false) ?: return null
            val rawName = obj.optStringAny("name") ?: "Swatch ${fallbackIndex + 1}"
            val rawAsset = obj.optStringAny("asset")
            return ThemeColorSwatch(
                name = rawName,
                hex = normalizedHex,
                asset = rawAsset
            ).sanitized(fallbackIndex)
        }
    }
}

data class ThemeVehicleSpec(
    val ephemeralOverride: Boolean = true,
    val headlightTemp: ThemeHeadlightTemp = ThemeHeadlightTemp.COOL_LED,
    val alertFlashColor: String = DEFAULT_ALERT_FLASH_COLOR,
    val alertFlashHz: Float = DEFAULT_ALERT_FLASH_HZ,
    val layers: ThemeVehicleLayers = ThemeVehicleLayers(),
    val colorSwatches: List<ThemeColorSwatch> = emptyList()
) {
    /**
     * Locked Artwork Rule: when [colorSwatches] is empty, Step 9.6.6b hides the swatch picker
     * and renders [layers.base] in its exact baked-in colors.
     */
    val isLockedArtwork: Boolean get() = colorSwatches.isEmpty()

    fun sanitized(): ThemeVehicleSpec = ThemeVehicleSpec(
        // Always strictly ephemeral: themes must NEVER mutate saved Garage VehicleProfile records.
        ephemeralOverride = true,
        headlightTemp = headlightTemp,
        alertFlashColor = ThemeColorUtils.normalizeHex(alertFlashColor, DEFAULT_ALERT_FLASH_COLOR),
        alertFlashHz = alertFlashHz
            .takeIf { it.isFinite() }
            ?.coerceIn(MIN_ALERT_FLASH_HZ, MAX_ALERT_FLASH_HZ)
            ?: DEFAULT_ALERT_FLASH_HZ,
        layers = layers.sanitized(),
        // Preserve empty list verbatim (do NOT substitute a default paint palette).
        colorSwatches = colorSwatches
            .take(MAX_COLOR_SWATCHES)
            .mapIndexed { idx, swatch -> swatch.sanitized(idx) }
    )

    fun allReferencedImageAssets(): List<String> = buildList {
        addAll(layers.allReferencedAssets())
        colorSwatches.forEach { swatch ->
            swatch.asset?.let { add(it) }
        }
    }.distinct()

    /**
     * Resolves the vehicle PNG relative asset path for [swatchIndex], falling back to [layers.base]
     * whenever the swatch omits its optional [ThemeColorSwatch.asset] override or swatches are empty.
     */
    fun resolveAssetForSwatch(swatchIndex: Int): String? {
        val swatchAsset = colorSwatches.getOrNull(swatchIndex)?.asset
        return swatchAsset ?: layers.base
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("ephemeralOverride", true)
        put("headlightTemp", headlightTemp.jsonKey)
        put("alertFlashColor", alertFlashColor)
        put("alertFlashHz", alertFlashHz.toDouble())
        put("layers", layers.toJson())
        put(
            "colorSwatches",
            JSONArray().apply { colorSwatches.forEach { put(it.toJson()) } }
        )
    }

    companion object {
        const val DEFAULT_ALERT_FLASH_COLOR = "#00E5FF"
        const val MIN_ALERT_FLASH_HZ = 1.5f
        const val MAX_ALERT_FLASH_HZ = 3.5f
        const val DEFAULT_ALERT_FLASH_HZ = 2.5f
        const val MAX_COLOR_SWATCHES = 10

        fun fromJson(obj: JSONObject?): ThemeVehicleSpec {
            if (obj == null) return ThemeVehicleSpec()
            val swatchesArray = obj.optJSONArray("colorSwatches")
                ?: obj.optJSONArray("color_swatches")
            val swatches = buildList {
                if (swatchesArray != null) {
                    val limit = minOf(swatchesArray.length(), MAX_COLOR_SWATCHES)
                    for (i in 0 until limit) {
                        val parsed = ThemeColorSwatch.fromJson(swatchesArray.optJSONObject(i), i)
                        if (parsed != null) add(parsed)
                    }
                }
            }
            val flashHz = obj.optDoubleAny("alertFlashHz", "alert_flash_hz")
                ?.toFloat()
                ?: DEFAULT_ALERT_FLASH_HZ
            return ThemeVehicleSpec(
                ephemeralOverride = true,
                headlightTemp = ThemeHeadlightTemp.fromJsonKey(
                    obj.optStringAny("headlightTemp", "headlight_temp")
                ),
                alertFlashColor = obj.optStringAny("alertFlashColor", "alert_flash_color")
                    ?: DEFAULT_ALERT_FLASH_COLOR,
                alertFlashHz = flashHz,
                layers = ThemeVehicleLayers.fromJson(obj.optJSONObject("layers")),
                colorSwatches = swatches
            ).sanitized()
        }
    }
}

data class ThemeTtsTemplates(
    val radarFront: String? = null,
    val radarRear: String? = null,
    val radarSide: String? = null,
    val radarOmni: String? = null,
    val instantOnKa: String? = null,
    val laser: String? = null,
    val policeReport: String? = null,
    val correlatedThreat: String? = null,
    val aircraft: String? = null,
    val camera: String? = null,
    val useSystemVoice: Boolean = true
) {
    fun sanitized(): ThemeTtsTemplates = ThemeTtsTemplates(
        radarFront = sanitizeTemplate(radarFront),
        radarRear = sanitizeTemplate(radarRear),
        radarSide = sanitizeTemplate(radarSide),
        radarOmni = sanitizeTemplate(radarOmni),
        instantOnKa = sanitizeTemplate(instantOnKa),
        laser = sanitizeTemplate(laser),
        policeReport = sanitizeTemplate(policeReport),
        correlatedThreat = sanitizeTemplate(correlatedThreat),
        aircraft = sanitizeTemplate(aircraft),
        camera = sanitizeTemplate(camera),
        useSystemVoice = useSystemVoice
    )

    fun toJson(): JSONObject = JSONObject().apply {
        radarFront?.let { put("radar_front", it) }
        radarRear?.let { put("radar_rear", it) }
        radarSide?.let { put("radar_side", it) }
        radarOmni?.let { put("radar_omni", it) }
        instantOnKa?.let { put("instant_on_ka", it) }
        laser?.let { put("laser", it) }
        policeReport?.let { put("police_report", it) }
        correlatedThreat?.let { put("correlated_threat", it) }
        aircraft?.let { put("aircraft", it) }
        camera?.let { put("camera", it) }
        put("use_system_voice", useSystemVoice)
    }

    companion object {
        const val MAX_TEMPLATE_CHARS = 160

        private fun sanitizeTemplate(raw: String?): String? =
            raw?.trim()
                ?.replace(Regex("\\s+"), " ")
                ?.take(MAX_TEMPLATE_CHARS)
                ?.takeIf { it.isNotEmpty() }

        fun fromJson(obj: JSONObject?): ThemeTtsTemplates {
            if (obj == null) return ThemeTtsTemplates()
            val useSystemVoice = when {
                obj.has("use_system_voice") -> obj.optBoolean("use_system_voice", true)
                obj.has("useSystemVoice") -> obj.optBoolean("useSystemVoice", true)
                else -> true
            }
            return ThemeTtsTemplates(
                radarFront = obj.optStringAny("radar_front", "radarFront"),
                radarRear = obj.optStringAny("radar_rear", "radarRear"),
                radarSide = obj.optStringAny("radar_side", "radarSide"),
                radarOmni = obj.optStringAny("radar_omni", "radarOmni"),
                instantOnKa = obj.optStringAny("instant_on_ka", "instantOnKa"),
                laser = obj.optStringAny("laser"),
                policeReport = obj.optStringAny("police_report", "policeReport"),
                correlatedThreat = obj.optStringAny("correlated_threat", "correlatedThreat"),
                aircraft = obj.optStringAny("aircraft"),
                camera = obj.optStringAny("camera"),
                useSystemVoice = useSystemVoice
            ).sanitized()
        }
    }
}

data class ThemeAudioSpec(
    val preCuePreset: ThemeAudioCuePreset = ThemeAudioCuePreset.NONE,
    val postCuePreset: ThemeAudioCuePreset = ThemeAudioCuePreset.NONE,
    val preCueFile: String? = null,
    val postCueFile: String? = null,
    val ttsTemplates: ThemeTtsTemplates = ThemeTtsTemplates()
) {
    fun sanitized(): ThemeAudioSpec = ThemeAudioSpec(
        preCuePreset = preCuePreset,
        postCuePreset = postCuePreset,
        preCueFile = preCueFile?.trim()?.takeIf { it.isNotEmpty() },
        postCueFile = postCueFile?.trim()?.takeIf { it.isNotEmpty() },
        ttsTemplates = ttsTemplates.sanitized()
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("preCuePreset", preCuePreset.jsonKey)
        put("postCuePreset", postCuePreset.jsonKey)
        preCueFile?.let { put("preCueFile", it) }
        postCueFile?.let { put("postCueFile", it) }
        put("ttsTemplates", ttsTemplates.toJson())
    }

    companion object {
        fun fromJson(obj: JSONObject?): ThemeAudioSpec {
            if (obj == null) return ThemeAudioSpec()
            val ttsObj = obj.optJSONObject("ttsTemplates")
                ?: obj.optJSONObject("tts_templates")
                ?: obj.optJSONObject("tts")
            return ThemeAudioSpec(
                preCuePreset = ThemeAudioCuePreset.fromJsonKey(
                    obj.optStringAny("preCuePreset", "pre_cue_preset"),
                    ThemeAudioCuePreset.NONE
                ),
                postCuePreset = ThemeAudioCuePreset.fromJsonKey(
                    obj.optStringAny("postCuePreset", "post_cue_preset"),
                    ThemeAudioCuePreset.NONE
                ),
                preCueFile = obj.optStringAny("preCueFile", "pre_cue_file"),
                postCueFile = obj.optStringAny("postCueFile", "post_cue_file"),
                ttsTemplates = ThemeTtsTemplates.fromJson(ttsObj)
            ).sanitized()
        }
    }
}

/**
 * Schema v1 Universal Theme Engine descriptor.
 * All themes are strictly ephemeral and never mutate Garage [com.example.state.VehicleProfile] records.
 */
data class CockpitThemeSpec(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val id: String,
    val name: String,
    val author: String = "RadarHUD",
    val version: String = "1.0.0",
    val isBuiltIn: Boolean = false,
    val ui: ThemeUiSpec = ThemeUiSpec(),
    val labels: ThemeLabelsSpec = ThemeLabelsSpec(),
    val vehicle: ThemeVehicleSpec = ThemeVehicleSpec(),
    val audio: ThemeAudioSpec = ThemeAudioSpec()
) {
    fun sanitized(): CockpitThemeSpec = CockpitThemeSpec(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id.trim(),
        name = name.trim().take(MAX_THEME_NAME_CHARS).ifEmpty { id.trim().ifEmpty { "Custom Theme" } },
        author = author.trim().take(MAX_THEME_AUTHOR_CHARS).ifEmpty { "Unknown" },
        version = version.trim().take(MAX_THEME_VERSION_CHARS).ifEmpty { "1.0.0" },
        isBuiltIn = isBuiltIn,
        ui = ui.sanitized(),
        labels = labels.sanitized(),
        vehicle = vehicle.sanitized(),
        audio = audio.sanitized()
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("id", id)
        put("name", name)
        put("author", author)
        put("version", version)
        put("ui", ui.toJson())
        put("labels", labels.toJson())
        put("vehicle", vehicle.toJson())
        put("audio", audio.toJson())
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MAX_THEME_NAME_CHARS = 48
        const val MAX_THEME_AUTHOR_CHARS = 48
        const val MAX_THEME_VERSION_CHARS = 24
        const val MAX_CUSTOM_THEMES = 10

        const val DEFAULT_THEME_ID = "default"
        const val PIT_WALL_THEME_ID = "pit_wall"

        /**
         * Strict `<username>.<theme_name>` dot-namespaced lowercase format:
         * 5..24 char username + '.' + 5..30 char theme name.
         */
        val CUSTOM_THEME_ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]{4,23}\\.[a-z0-9][a-z0-9_-]{4,29}$")

        val RESERVED_THEME_IDS: Set<String> = setOf(
            "default",
            "standard",
            "pit_wall",
            "motorsport",
            "bandit",
            "channel_19",
            "system",
            "builtin"
        )

        val RESERVED_THEME_ID_PREFIXES: List<String> = listOf(
            "system.",
            "builtin."
        )

        fun isReservedThemeId(rawId: String): Boolean {
            val lowered = rawId.trim().lowercase(Locale.US)
            if (lowered in RESERVED_THEME_IDS) return true
            return RESERVED_THEME_ID_PREFIXES.any { lowered.startsWith(it) }
        }

        fun isValidCustomThemeId(rawId: String): Boolean {
            if (rawId != rawId.trim()) return false
            if (isReservedThemeId(rawId)) return false
            return CUSTOM_THEME_ID_REGEX.matches(rawId)
        }

        val DEFAULT = CockpitThemeSpec(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            id = DEFAULT_THEME_ID,
            name = "Default",
            author = "RadarHUD",
            version = "1.0.0",
            isBuiltIn = true,
            ui = ThemeUiSpec(
                backgroundColor = "#090E18",
                cardSurfaceColor = "#161F30",
                borderColor = "#2B3952",
                borderWidthDp = 1.0f,
                cornerRadiusDp = 12,
                headerAccentColor = "#00E5FF",
                routeColorPreset = ThemeRouteColorPreset.ELECTRIC_CYAN,
                headerFont = ThemeFontFamily.SPACE_GROTESK,
                telemetryFont = ThemeFontFamily.JETBRAINS_MONO,
                gauges = ThemeGaugesSpec(
                    gForceTrailColor = "#00E5FF",
                    altimeterLineColor = "#00E5FF",
                    altimeterFillColor = "#3300E5FF"
                )
            ),
            labels = ThemeLabelsSpec(
                sessionCardTitle = "SESSION",
                diagnosticsQuips = emptyList()
            ),
            vehicle = ThemeVehicleSpec(
                ephemeralOverride = true,
                headlightTemp = ThemeHeadlightTemp.COOL_LED,
                alertFlashColor = "#00E5FF",
                alertFlashHz = 2.5f,
                layers = ThemeVehicleLayers(),
                colorSwatches = emptyList()
            ),
            audio = ThemeAudioSpec(
                preCuePreset = ThemeAudioCuePreset.NONE,
                postCuePreset = ThemeAudioCuePreset.NONE,
                preCueFile = null,
                postCueFile = null,
                ttsTemplates = ThemeTtsTemplates(useSystemVoice = true)
            )
        )

        val PIT_WALL = CockpitThemeSpec(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            id = PIT_WALL_THEME_ID,
            name = "Pit Wall",
            author = "RadarHUD Motorsport",
            version = "1.0.0",
            isBuiltIn = true,
            ui = ThemeUiSpec(
                backgroundColor = "#0B0D11",
                cardSurfaceColor = "#151921",
                borderColor = "#334155",
                borderWidthDp = 1.5f,
                cornerRadiusDp = 8,
                headerAccentColor = "#F59E0B",
                routeColorPreset = ThemeRouteColorPreset.ICE_WHITE,
                headerFont = ThemeFontFamily.JETBRAINS_MONO,
                telemetryFont = ThemeFontFamily.JETBRAINS_MONO,
                gauges = ThemeGaugesSpec(
                    gForceTrailColor = "#F59E0B",
                    altimeterLineColor = "#38BDF8",
                    altimeterFillColor = "#3338BDF8"
                )
            ),
            labels = ThemeLabelsSpec(
                sessionCardTitle = "STINT",
                diagnosticsQuips = listOf(
                    "Box this lap only if you need coffee.",
                    "Telemetry channel green. Push when clear.",
                    "Track temp nominal. Keep it between the white lines.",
                    "Pit wall confirms clean air ahead.",
                    "Sector delta looking sharp. Stay smooth on inputs."
                )
            ),
            vehicle = ThemeVehicleSpec(
                ephemeralOverride = true,
                headlightTemp = ThemeHeadlightTemp.COOL_LED,
                alertFlashColor = "#F59E0B",
                alertFlashHz = 2.5f,
                layers = ThemeVehicleLayers(),
                colorSwatches = emptyList()
            ),
            audio = ThemeAudioSpec(
                preCuePreset = ThemeAudioCuePreset.PIT_RADIO_SQUELCH,
                postCuePreset = ThemeAudioCuePreset.NONE,
                preCueFile = null,
                postCueFile = null,
                ttsTemplates = ThemeTtsTemplates(
                    radarFront = "Pit wall, {band} radar ahead.",
                    radarRear = "Pit wall, {band} radar closing behind.",
                    radarSide = "Pit wall, {band} radar alongside.",
                    radarOmni = "Pit wall, {band} radar nearby.",
                    instantOnKa = "Heads up, instant on K A radar!",
                    laser = "Laser alert! Check speed now.",
                    policeReport = "Marshals reported ahead.",
                    correlatedThreat = "Confirmed radar ahead, box speed now.",
                    aircraft = "Spotter overhead, aerial patrol.",
                    camera = "Speed trap camera ahead.",
                    useSystemVoice = true
                )
            )
        )

        /**
         * User-selectable built-in themes. Bandit Mode is strictly ephemeral and excluded here.
         */
        val BUILT_IN_THEMES: List<CockpitThemeSpec> = listOf(
            DEFAULT,
            PIT_WALL
        )

        fun builtInById(themeId: String): CockpitThemeSpec? =
            BUILT_IN_THEMES.firstOrNull { it.id == themeId }

        fun fromJson(obj: JSONObject, isBuiltIn: Boolean = false): CockpitThemeSpec {
            val schemaVersion = obj.optIntAny("schemaVersion", "schema_version") ?: -1
            val id = obj.optStringAny("id").orEmpty()
            val name = obj.optStringAny("name").orEmpty()
            val author = obj.optStringAny("author") ?: "Unknown"
            val version = obj.optStringAny("version") ?: "1.0.0"
            return CockpitThemeSpec(
                schemaVersion = schemaVersion,
                id = id,
                name = name,
                author = author,
                version = version,
                isBuiltIn = isBuiltIn,
                ui = ThemeUiSpec.fromJson(obj.optJSONObject("ui")),
                labels = ThemeLabelsSpec.fromJson(obj.optJSONObject("labels")),
                vehicle = ThemeVehicleSpec.fromJson(obj.optJSONObject("vehicle")),
                audio = ThemeAudioSpec.fromJson(obj.optJSONObject("audio"))
            ).sanitized().copy(schemaVersion = schemaVersion)
        }
    }
}

/**
 * Hex color normalization and ARGB parsing helpers for [CockpitThemeSpec].
 */
object ThemeColorUtils {
    private val HEX_6_REGEX = Regex("^#[0-9A-F]{6}$")
    private val HEX_8_REGEX = Regex("^#[0-9A-F]{8}$")

    fun normalizeHexOrNull(raw: String?, allowAlpha: Boolean = false): String? {
        val cleaned = raw?.trim()?.uppercase(Locale.US)?.let {
            if (it.startsWith("#")) it else "#$it"
        } ?: return null
        return when {
            HEX_6_REGEX.matches(cleaned) -> cleaned
            allowAlpha && HEX_8_REGEX.matches(cleaned) -> cleaned
            !allowAlpha && HEX_8_REGEX.matches(cleaned) -> "#${cleaned.substring(3)}"
            else -> null
        }
    }

    fun normalizeHex(raw: String?, fallback: String, allowAlpha: Boolean = false): String =
        normalizeHexOrNull(raw, allowAlpha = allowAlpha) ?: fallback

    fun parseArgb(hex: String?, fallbackArgb: Int): Int {
        val normalized = normalizeHexOrNull(hex, allowAlpha = true) ?: return fallbackArgb
        return runCatching { Color.parseColor(normalized) }.getOrDefault(fallbackArgb)
    }
}

private fun JSONObject.optStringAny(vararg keys: String): String? {
    for (key in keys) {
        if (!has(key) || isNull(key)) continue
        val value = optString(key, "")
        if (value.isNotEmpty()) return value
    }
    return null
}

private fun JSONObject.optDoubleAny(vararg keys: String): Double? {
    for (key in keys) {
        if (!has(key) || isNull(key)) continue
        val value = optDouble(key, Double.NaN)
        if (!value.isNaN()) return value
    }
    return null
}

private fun JSONObject.optIntAny(vararg keys: String): Int? {
    for (key in keys) {
        if (!has(key) || isNull(key)) continue
        val raw = opt(key)
        if (raw is Number) return raw.toInt()
        if (raw is String) raw.trim().toIntOrNull()?.let { return it }
    }
    return null
}

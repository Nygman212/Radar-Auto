package com.example.state

/**
 * Mustang body style selector: hardtop Fastback vs. soft-top Convertible.
 */
enum class MustangBodyStyle(
    val displayName: String,
    val shortLabel: String
) {
    FASTBACK("Fastback", "Fastback"),
    CONVERTIBLE("Convertible", "Convertible");

    companion object {
        fun fromStorageName(raw: String?): MustangBodyStyle =
            entries.firstOrNull { it.name == raw } ?: FASTBACK
    }
}

/**
 * Mustang Convertible soft-top fabric roof color options.
 * Never shown for BMW E93 (whose retractable hardtop always matches exterior paint).
 */
enum class ConvertibleSoftTopColor(
    val displayName: String,
    val shortLabel: String,
    val baseArgb: Int,
    val highlightArgb: Int,
    val seamArgb: Int,
    val isLightFabric: Boolean = false
) {
    BLACK(
        displayName = "Black",
        shortLabel = "Black",
        baseArgb = 0xFF1A1E26.toInt(),
        highlightArgb = 0xFF2D3442.toInt(),
        seamArgb = 0xFF0B0E14.toInt()
    ),
    TAN_SADDLE(
        displayName = "Tan / Saddle",
        shortLabel = "Tan / Saddle",
        baseArgb = 0xFFB58E63.toInt(),
        highlightArgb = 0xFFCDA87E.toInt(),
        seamArgb = 0xFF7B5B38.toInt(),
        isLightFabric = true
    ),
    WHITE(
        displayName = "White",
        shortLabel = "White",
        baseArgb = 0xFFE5EAF0.toInt(),
        highlightArgb = 0xFFF8FAFC.toInt(),
        seamArgb = 0xFF94A3B8.toInt(),
        isLightFabric = true
    ),
    BURGUNDY_RED(
        displayName = "Burgundy / Red",
        shortLabel = "Burgundy / Red",
        baseArgb = 0xFF6E1924.toInt(),
        highlightArgb = 0xFF8F2432.toInt(),
        seamArgb = 0xFF420D14.toInt()
    );

    companion object {
        fun fromStorageName(raw: String?): ConvertibleSoftTopColor =
            entries.firstOrNull { it.name == raw } ?: BLACK
    }
}

/**
 * Shared convertible cabin interior color rendered when the roof is retracted
 * on Mustang Convertible or BMW E93.
 */
enum class ConvertibleInteriorColor(
    val displayName: String,
    val shortLabel: String,
    val seatBaseArgb: Int,
    val seatBolsterArgb: Int,
    val carpetArgb: Int,
    val swatchArgb: Int,
    val isLightLeather: Boolean = false
) {
    BLACK(
        displayName = "Black",
        shortLabel = "Black",
        seatBaseArgb = 0xFF242A36.toInt(),
        seatBolsterArgb = 0xFF384152.toInt(),
        carpetArgb = 0xFF11151C.toInt(),
        swatchArgb = 0xFF1F242D.toInt()
    ),
    CORAL_CARMINE_RED(
        displayName = "Coral / Carmine Red",
        shortLabel = "Coral / Red",
        seatBaseArgb = 0xFFB82935.toInt(),
        seatBolsterArgb = 0xFFD93F4C.toInt(),
        carpetArgb = 0xFF1A1E26.toInt(),
        swatchArgb = 0xFFC52B38.toInt()
    ),
    TAN_CREAM(
        displayName = "Tan / Cream",
        shortLabel = "Tan / Cream",
        seatBaseArgb = 0xFFD9C3A3.toInt(),
        seatBolsterArgb = 0xFFEBDAC0.toInt(),
        carpetArgb = 0xFF2B241E.toInt(),
        swatchArgb = 0xFFD8BF9A.toInt(),
        isLightLeather = true
    );

    companion object {
        val CORAL_RED: ConvertibleInteriorColor get() = CORAL_CARMINE_RED
        val TAN: ConvertibleInteriorColor get() = TAN_CREAM

        fun fromStorageName(raw: String?): ConvertibleInteriorColor? {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return null
            return when (clean.uppercase(java.util.Locale.US)) {
                "BLACK" -> BLACK
                "CORAL_CARMINE_RED", "CORAL_RED", "RED" -> CORAL_CARMINE_RED
                "TAN_CREAM", "TAN", "CREAM" -> TAN_CREAM
                else -> entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
            }
        }

        fun defaultForModel(model: VehicleAvatarModel): ConvertibleInteriorColor =
            if (model == VehicleAvatarModel.BMW_E93) CORAL_CARMINE_RED else BLACK
    }
}

/**
 * Roof actuation mode for Mustang Convertible, BMW E93, generic Convertible, and weather-actuated Sunroofs.
 */
enum class ConvertibleRoofMode(
    val displayName: String,
    val shortLabel: String
) {
    AUTO_WEATHER("Auto (Weather)", "Auto (Weather)"),
    TOP_DOWN("Top Down", "Top Down"),
    TOP_UP("Top Up", "Top Up");

    fun labelFor(isSunroof: Boolean): String = when (this) {
        AUTO_WEATHER -> displayName
        TOP_DOWN -> if (isSunroof) "Open" else displayName
        TOP_UP -> if (isSunroof) "Closed" else displayName
    }

    companion object {
        val OPEN: ConvertibleRoofMode get() = TOP_DOWN
        val CLOSED: ConvertibleRoofMode get() = TOP_UP

        fun fromStorageName(raw: String?): ConvertibleRoofMode {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return AUTO_WEATHER
            return when (clean.uppercase(java.util.Locale.US)) {
                "AUTO_WEATHER", "AUTO" -> AUTO_WEATHER
                "TOP_DOWN", "OPEN" -> TOP_DOWN
                "TOP_UP", "CLOSED" -> TOP_UP
                else -> entries.firstOrNull { it.name.equals(clean, ignoreCase = true) } ?: AUTO_WEATHER
            }
        }
    }
}

/**
 * Ford Flex roof cap finish: Body-Color with 4-pane tri-row Vista Roof skylights vs.
 * solid Gloss Black Appearance Package roof cap.
 */
enum class FlexRoofFinish(
    val displayName: String,
    val shortLabel: String
) {
    BODY_COLOR_VISTA("Body-Color", "Body-Color"),
    GLOSS_BLACK("Gloss Black", "Gloss Black");

    companion object {
        fun fromStorageName(raw: String?): FlexRoofFinish =
            entries.firstOrNull { it.name == raw } ?: BODY_COLOR_VISTA
    }
}

/**
 * Ford Flex longitudinal roof rail finish (defaults to None).
 */
enum class FlexRoofRails(
    val displayName: String,
    val shortLabel: String
) {
    NONE("None", "None"),
    BLACK("Black", "Black"),
    SILVER("Silver", "Silver");

    companion object {
        fun fromStorageName(raw: String?): FlexRoofRails =
            entries.firstOrNull { it.name == raw } ?: NONE
    }
}

/**
 * Lucid Air roof panel configuration.
 */
enum class LucidRoofStyle(
    val displayName: String,
    val shortLabel: String
) {
    GLASS_CANOPY("Glass Canopy", "Glass Canopy"),
    SOLID_METAL("Solid Metal (Body-Color)", "Solid Metal");

    companion object {
        fun fromStorageName(raw: String?): LucidRoofStyle =
            entries.firstOrNull { it.name == raw } ?: GLASS_CANOPY
    }
}

/**
 * Lucid Air signature cant-rail / pillar two-tone trim finish.
 */
enum class LucidRoofArchTrim(
    val displayName: String,
    val shortLabel: String
) {
    PLATINUM_CHROME("Platinum Chrome", "Platinum Chrome"),
    STEALTH_DARK("Stealth Dark", "Stealth Dark");

    companion object {
        fun fromStorageName(raw: String?): LucidRoofArchTrim =
            entries.firstOrNull { it.name == raw } ?: PLATINUM_CHROME
    }
}

/**
 * Ephemeral live ambient weather snapshot used to automate convertible roofs in AUTO_WEATHER mode.
 * Never persisted inside [VehicleProfile].
 */
data class AmbientWeatherSnapshot(
    val temperatureF: Double,
    val isPrecipitating: Boolean,
    val weatherCode: Int = 0,
    val updatedAtMs: Long = 0L,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0
)

/**
 * Model-aware paint swatch mapping a canonical [VehiclePaintColor] storage key to a
 * model-authentic factory color label and metallic paint gradient.
 */
data class ModelPaintSwatch(
    val paintColor: VehiclePaintColor,
    val displayName: String,
    val baseArgb: Int,
    val highlightArgb: Int,
    val midtoneArgb: Int,
    val shadowArgb: Int,
    val isLightPaint: Boolean
)

/**
 * Provides model-filtered paint palettes and authentic factory names for Lucid Air (8 colors),
 * BMW E93 (10 colors), and standard 10-color vehicles.
 */
object ModelPaintCatalog {

    private val standardSwatches: List<ModelPaintSwatch> = VehiclePaintColor.factoryEntries.map { paint ->
        ModelPaintSwatch(
            paintColor = paint,
            displayName = paint.displayName,
            baseArgb = paint.baseArgb,
            highlightArgb = paint.highlightArgb,
            midtoneArgb = paint.midtoneArgb,
            shadowArgb = paint.shadowArgb,
            isLightPaint = paint.isLightPaint
        )
    }

    /**
     * Lucid Air: 8 authentic Lucid factory colors mapped from existing swatches
     * (bright yellows, oranges, and greens are hidden/excluded).
     */
    private val lucidAirSwatches: List<ModelPaintSwatch> = listOf(
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            displayName = "Stellar White",
            baseArgb = 0xFFEDF1F5.toInt(),
            highlightArgb = 0xFFFFFFFF.toInt(),
            midtoneArgb = 0xFFDDE4EC.toInt(),
            shadowArgb = 0xFF94A3B8.toInt(),
            isLightPaint = true
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.ICONIC_SILVER,
            displayName = "Cosmos Silver",
            baseArgb = 0xFFBDC6D1.toInt(),
            highlightArgb = 0xFFE6ECF2.toInt(),
            midtoneArgb = 0xFFCBD4DE.toInt(),
            shadowArgb = 0xFF64748B.toInt(),
            isLightPaint = true
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.CARBONIZED_GRAY,
            displayName = "Quantum Grey",
            baseArgb = 0xFF4B5563.toInt(),
            highlightArgb = 0xFF7B8798.toInt(),
            midtoneArgb = 0xFF596575.toInt(),
            shadowArgb = 0xFF1F2937.toInt(),
            isLightPaint = false
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.SHADOW_BLACK,
            displayName = "Infinite Black",
            baseArgb = 0xFF14181F.toInt(),
            highlightArgb = 0xFF333B4A.toInt(),
            midtoneArgb = 0xFF1D232E.toInt(),
            shadowArgb = 0xFF07090D.toInt(),
            isLightPaint = false
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.RAPID_RED,
            displayName = "Zenith Red",
            baseArgb = 0xFF9F1B24.toInt(),
            highlightArgb = 0xFFD93842.toInt(),
            midtoneArgb = 0xFFB8242E.toInt(),
            shadowArgb = 0xFF4F0B10.toInt(),
            isLightPaint = false
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.GRABBER_BLUE,
            displayName = "Fathom Blue",
            baseArgb = 0xFF2C4D6E.toInt(),
            highlightArgb = 0xFF547CA3.toInt(),
            midtoneArgb = 0xFF3A6087.toInt(),
            shadowArgb = 0xFF15293E.toInt(),
            isLightPaint = false
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.VELOCITY_BLUE,
            displayName = "Sapphire Blue",
            baseArgb = 0xFF123B82.toInt(),
            highlightArgb = 0xFF2865C7.toInt(),
            midtoneArgb = 0xFF194B9E.toInt(),
            shadowArgb = 0xFF081B42.toInt(),
            isLightPaint = false
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.GRABBER_YELLOW,
            displayName = "Eureka Gold",
            baseArgb = 0xFFB9A173.toInt(),
            highlightArgb = 0xFFDFCC9F.toInt(),
            midtoneArgb = 0xFFCBB486.toInt(),
            shadowArgb = 0xFF6B5939.toInt(),
            isLightPaint = true
        )
    )

    /**
     * BMW E93: 10 authentic BMW factory labels mapped from the 10 swatches.
     */
    private val bmwE93Swatches: List<ModelPaintSwatch> = listOf(
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.ICONIC_SILVER,
            displayName = "Titanium Silver",
            baseArgb = 0xFFBEC7D2.toInt(),
            highlightArgb = 0xFFE5ECF3.toInt(),
            midtoneArgb = 0xFFCDD6E0.toInt(),
            shadowArgb = 0xFF64748B.toInt(),
            isLightPaint = true
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            displayName = "Alpine White",
            baseArgb = 0xFFEDF2F7.toInt(),
            highlightArgb = 0xFFFFFFFF.toInt(),
            midtoneArgb = 0xFFDCE4EE.toInt(),
            shadowArgb = 0xFF94A3B8.toInt(),
            isLightPaint = true
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.SHADOW_BLACK,
            displayName = "Black Sapphire",
            baseArgb = 0xFF161A22.toInt(),
            highlightArgb = 0xFF384152.toInt(),
            midtoneArgb = 0xFF1F2531.toInt(),
            shadowArgb = 0xFF080A0F.toInt(),
            isLightPaint = false
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.RAPID_RED,
            displayName = "Crimson Red",
            baseArgb = 0xFFB91C1C.toInt(),
            highlightArgb = 0xFFEF4444.toInt(),
            midtoneArgb = 0xFFDC2626.toInt(),
            shadowArgb = 0xFF5C0A0A.toInt(),
            isLightPaint = false
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.GRABBER_BLUE,
            displayName = "Le Mans Blue",
            baseArgb = 0xFF1A4FA3.toInt(),
            highlightArgb = 0xFF3B7EE0.toInt(),
            midtoneArgb = 0xFF2360BD.toInt(),
            shadowArgb = 0xFF0D2859.toInt(),
            isLightPaint = false
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.VELOCITY_BLUE,
            displayName = "Deep Sea Blue",
            baseArgb = 0xFF132C59.toInt(),
            highlightArgb = 0xFF295194.toInt(),
            midtoneArgb = 0xFF1B3A73.toInt(),
            shadowArgb = 0xFF08142E.toInt(),
            isLightPaint = false
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.CARBONIZED_GRAY,
            displayName = "Space Gray",
            baseArgb = 0xFF56606E.toInt(),
            highlightArgb = 0xFF8893A2.toInt(),
            midtoneArgb = 0xFF687382.toInt(),
            shadowArgb = 0xFF272E38.toInt(),
            isLightPaint = false
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.CYBER_ORANGE,
            displayName = "Vermilion Red",
            baseArgb = 0xFF98212A.toInt(),
            highlightArgb = 0xFFCC3B46.toInt(),
            midtoneArgb = 0xFFB02A34.toInt(),
            shadowArgb = 0xFF4D0D13.toInt(),
            isLightPaint = false
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.GRABBER_YELLOW,
            displayName = "Atacama Yellow",
            baseArgb = 0xFFEAB308.toInt(),
            highlightArgb = 0xFFFDE047.toInt(),
            midtoneArgb = 0xFFFACC15.toInt(),
            shadowArgb = 0xFF854D0E.toInt(),
            isLightPaint = true
        ),
        ModelPaintSwatch(
            paintColor = VehiclePaintColor.ERUPTION_GREEN,
            displayName = "Tasman Green",
            baseArgb = 0xFF3F5B4F.toInt(),
            highlightArgb = 0xFF698B7C.toInt(),
            midtoneArgb = 0xFF4E6F61.toInt(),
            shadowArgb = 0xFF1F3029.toInt(),
            isLightPaint = false
        )
    )

    /**
     * Generic / Custom Archetypes: 10 clean, non-branded generic paint names mapped from the
     * exact same underlying [VehiclePaintColor] storage keys and hex/ARGB values.
     */
    private val genericArchetypeSwatches: List<ModelPaintSwatch> = VehiclePaintColor.factoryEntries.map { paint ->
        val genericLabel = when (paint) {
            VehiclePaintColor.OXFORD_WHITE -> "Glacier White"
            VehiclePaintColor.ICONIC_SILVER -> "Silver Metallic"
            VehiclePaintColor.CARBONIZED_GRAY -> "Charcoal Gray"
            VehiclePaintColor.SHADOW_BLACK -> "Jet Black"
            VehiclePaintColor.RAPID_RED -> "Crimson Red"
            VehiclePaintColor.VELOCITY_BLUE -> "Royal Blue"
            VehiclePaintColor.GRABBER_BLUE -> "Cobalt Blue"
            VehiclePaintColor.GRABBER_YELLOW -> "Sunburst Yellow"
            VehiclePaintColor.CYBER_ORANGE -> "Tangerine Orange"
            VehiclePaintColor.ERUPTION_GREEN -> "Racing Green"
            VehiclePaintColor.CUSTOM -> paint.displayName
        }
        ModelPaintSwatch(
            paintColor = paint,
            displayName = genericLabel,
            baseArgb = paint.baseArgb,
            highlightArgb = paint.highlightArgb,
            midtoneArgb = paint.midtoneArgb,
            shadowArgb = paint.shadowArgb,
            isLightPaint = paint.isLightPaint
        )
    }

    fun swatchesFor(model: VehicleAvatarModel): List<ModelPaintSwatch> = when {
        model == VehicleAvatarModel.LUCID_AIR -> lucidAirSwatches
        model == VehicleAvatarModel.BMW_E93 -> bmwE93Swatches
        model.isGenericArchetype -> genericArchetypeSwatches
        else -> standardSwatches
    }

    fun normalizePaintForModel(
        model: VehicleAvatarModel,
        paintColor: VehiclePaintColor
    ): VehiclePaintColor {
        if (paintColor == VehiclePaintColor.CUSTOM) {
            return VehiclePaintColor.CUSTOM
        }
        val allowed = swatchesFor(model)
        return if (allowed.any { it.paintColor == paintColor }) {
            paintColor
        } else {
            allowed.first().paintColor
        }
    }

    fun resolveSwatch(
        model: VehicleAvatarModel,
        paintColor: VehiclePaintColor,
        customBodyColorHex: String? = null
    ): ModelPaintSwatch {
        val normalizedCustomHex = CustomColorHexUtils.normalizeHex(customBodyColorHex)
        if (paintColor == VehiclePaintColor.CUSTOM || normalizedCustomHex != null) {
            val hexToUse = normalizedCustomHex ?: CustomColorHexUtils.DEFAULT_CUSTOM_BODY_HEX
            return CustomColorHexUtils.derivePaintSwatch(hexToUse)
        }
        val normalized = normalizePaintForModel(model, paintColor)
        return swatchesFor(model).firstOrNull { it.paintColor == normalized }
            ?: standardSwatches.first()
    }
}

/**
 * Top-down vehicle paint finish option (`GLOSS` | `MATTE` | `METALLIC`, default `GLOSS`).
 */
enum class PaintFinish(
    val displayName: String,
    val shortLabel: String
) {
    GLOSS("Gloss", "Gloss"),
    MATTE("Matte", "Matte"),
    METALLIC("Metallic", "Metallic");

    companion object {
        fun fromStorageName(raw: String?): PaintFinish =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: GLOSS
    }
}

typealias VehiclePaintFinish = PaintFinish

/**
 * Pure utility for validating `#RRGGBB` hex strings, converting between RGB/HSV/Hex,
 * and deriving 4-tone top-down vehicle paint swatches (`highlight`, `midtone`, `base`, `shadow`)
 * from custom hex colors.
 */
object CustomColorHexUtils {
    const val DEFAULT_CUSTOM_BODY_HEX: String = "#2563EB"
    const val DEFAULT_CUSTOM_STRIPE_HEX: String = "#38BDF8"

    private val HEX_6_REGEX = Regex("^[0-9A-Fa-f]{6}$")

    fun normalizeHex(raw: String?): String? {
        val clean = raw?.trim()?.removePrefix("#")?.trim().orEmpty()
        if (!HEX_6_REGEX.matches(clean)) return null
        return "#${clean.uppercase(java.util.Locale.US)}"
    }

    fun isValidHex(raw: String?): Boolean = normalizeHex(raw) != null

    fun parseHexToArgb(raw: String?): Int? {
        val norm = normalizeHex(raw) ?: return null
        val rgb = norm.substring(1).toIntOrNull(16) ?: return null
        return (0xFF shl 24) or (rgb and 0xFFFFFF)
    }

    fun formatArgbToHex(argb: Int): String =
        String.format(java.util.Locale.US, "#%06X", argb and 0xFFFFFF)

    fun isLightArgb(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        return luminance >= 0.58
    }

    private fun blendRgb(fromArgb: Int, toArgb: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val inv = 1f - t
        val r = (((fromArgb shr 16) and 0xFF) * inv + ((toArgb shr 16) and 0xFF) * t).toInt().coerceIn(0, 255)
        val g = (((fromArgb shr 8) and 0xFF) * inv + ((toArgb shr 8) and 0xFF) * t).toInt().coerceIn(0, 255)
        val b = ((fromArgb and 0xFF) * inv + (toArgb and 0xFF) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun derivePaintSwatch(rawHex: String?): ModelPaintSwatch {
        val normHex = normalizeHex(rawHex) ?: DEFAULT_CUSTOM_BODY_HEX
        val baseArgb = parseHexToArgb(normHex) ?: VehiclePaintColor.CUSTOM.baseArgb
        val highlightArgb = blendRgb(baseArgb, 0xFFFFFFFF.toInt(), 0.30f)
        val midtoneArgb = blendRgb(baseArgb, 0xFFFFFFFF.toInt(), 0.12f)
        val shadowArgb = blendRgb(baseArgb, 0xFF06090F.toInt(), 0.48f)
        return ModelPaintSwatch(
            paintColor = VehiclePaintColor.CUSTOM,
            displayName = "Custom ($normHex)",
            baseArgb = baseArgb,
            highlightArgb = highlightArgb,
            midtoneArgb = midtoneArgb,
            shadowArgb = shadowArgb,
            isLightPaint = isLightArgb(baseArgb)
        )
    }

    /**
     * Converts HSV (`hueDeg` in `0..360`, `saturation` in `0..1`, `value` in `0..1`) to opaque ARGB.
     */
    fun hsvToArgb(hueDeg: Float, saturation: Float, value: Float): Int {
        val h = ((hueDeg % 360f) + 360f) % 360f
        val s = saturation.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1f - kotlin.math.abs(((h / 60f) % 2f) - 1f))
        val m = v - c
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = kotlin.math.round((r1 + m) * 255f).toInt().coerceIn(0, 255)
        val g = kotlin.math.round((g1 + m) * 255f).toInt().coerceIn(0, 255)
        val b = kotlin.math.round((b1 + m) * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Converts an ARGB color to HSV (`Triple(hueDeg, saturation, value)`).
     */
    fun argbToHsv(argb: Int): Triple<Float, Float, Float> {
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val delta = max - min
        val hue = when {
            delta < 1e-5f -> 0f
            max == r -> 60f * (((g - b) / delta) % 6f)
            max == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val sat = if (max <= 1e-5f) 0f else (delta / max).coerceIn(0f, 1f)
        val value = max.coerceIn(0f, 1f)
        return Triple(hue, sat, value)
    }
}

/**
 * Five novelty top-down avatars available under the primary "?" (Mystery) vehicle slot.
 */
enum class MysteryVehicleVariant(
    val displayName: String,
    val shortLabel: String,
    val usesAutomotiveHeadlights: Boolean = true
) {
    BATMOBILE("1966 Batmobile", "Batmobile", usesAutomotiveHeadlights = true),
    BLUESMOBILE("1974 Bluesmobile", "Bluesmobile", usesAutomotiveHeadlights = true),
    WIENERMOBILE("Wienermobile", "Wienermobile", usesAutomotiveHeadlights = true),
    UFO("UFO Flying Saucer", "UFO", usesAutomotiveHeadlights = false),
    TIME_MACHINE("DeLorean Time Machine", "Time Machine", usesAutomotiveHeadlights = true);

    companion object {
        fun fromStorageName(raw: String?): MysteryVehicleVariant =
            entries.firstOrNull { it.name == raw } ?: BATMOBILE
    }
}

/**
 * 3-stage speed tier driving Batmobile rear afterburner plumes and Time Machine flux surges.
 */
enum class MysterySpeedStage {
    /** <= 50 mph: subtle steady warm amber-orange turbine pilot glow on Batmobile. */
    PILOT_LOW,
    /** 51–74 mph: active orange-red rear jet afterburner flame plume on Batmobile. */
    AFTERBURNER_MID,
    /** > 74 mph (or Test Animations in Settings): elongated flickering blue-white/orange shock-diamond plume & Time Machine flux surge. */
    SHOCK_DIAMOND_HIGH
}

/**
 * Quantized Mystery avatar animation frame embedded in the bitmap LRU cache key.
 * Collapses [phaseStep] to 0 whenever the active state is static to keep zero animation overhead.
 */
data class MysteryAnimationFrame(
    val speedStage: MysterySpeedStage = MysterySpeedStage.PILOT_LOW,
    val alertActive: Boolean = false,
    val phaseStep: Int = 0
) {
    /** True on alternating 165 ms ticks to produce a crisp ~3 Hz strobe beacon. */
    val isBeaconFlashOn: Boolean
        get() = alertActive && (phaseStep % 2 == 0)

    /** Ketchup-red (#DC2626) phase for Wienermobile alternating alert flash (~3 Hz). */
    val isKetchupFlashPhase: Boolean
        get() = alertActive && (phaseStep % 2 == 0)

    /** Mustard-amber (#F59E0B) phase for Wienermobile alternating alert flash (~3 Hz). */
    val isMustardFlashPhase: Boolean
        get() = alertActive && (phaseStep % 2 != 0)

    companion object {
        val STATIC = MysteryAnimationFrame()
        const val PHASE_STEP_COUNT: Int = 6
        const val TICK_INTERVAL_MS: Long = 165L
        const val MID_AFTERBURNER_MIN_MPH: Double = 50.0
        const val HIGH_OVERDRIVE_MIN_MPH: Double = 74.0
        const val TEST_SIMULATED_SPEED_MPH: Double = 88.0

        /**
         * Returns true when an active Uniden R8 radar/laser bogey, an active 6-second
         * IO Ghost Tail hold, OR a nearby WzSabre police / speed-trap alert is present.
         */
        fun hasActiveBogeyOrPoliceAlert(
            activeRadarAlert: UnidenAlert?,
            bandDashboard: RadarBandDashboardState?,
            sabreAlerts: List<RoadAlert>,
            activeThreatUiState: ActiveThreatUiState? = null
        ): Boolean {
            if (activeRadarAlert != null) return true
            val primaryThreat = activeThreatUiState?.primaryThreat
            if (primaryThreat != null && (primaryThreat.isGhostTail || primaryThreat.isRadar)) {
                return true
            }
            if (bandDashboard != null && (bandDashboard.hasAnyActiveBand || bandDashboard.bogeyCount > 0)) {
                return true
            }
            return sabreAlerts.any { alert ->
                alert.type == SabreAlertType.POLICE || alert.type == SabreAlertType.SPEED_TRAP
            }
        }

        fun resolveSpeedStage(speedMph: Double): MysterySpeedStage = when {
            speedMph > HIGH_OVERDRIVE_MIN_MPH -> MysterySpeedStage.SHOCK_DIAMOND_HIGH
            speedMph > MID_AFTERBURNER_MIN_MPH -> MysterySpeedStage.AFTERBURNER_MID
            else -> MysterySpeedStage.PILOT_LOW
        }

        fun needsAnimationTicker(
            appearance: VehicleAvatarAppearance,
            speedMph: Double,
            hasLiveBogeyOrPoliceAlert: Boolean,
            headlightsOn: Boolean,
            isPreviewCard: Boolean
        ): Boolean {
            if (appearance.model != VehicleAvatarModel.MYSTERY) {
                return if (!isPreviewCard) {
                    ReactiveAvatarEffectsState.needsAnimationTicker(
                        appearance = appearance,
                        speedMph = speedMph,
                        hasLiveBogeyOrPoliceAlert = hasLiveBogeyOrPoliceAlert
                    )
                } else {
                    false
                }
            }
            val simulateTest = isPreviewCard && appearance.mysteryTestAnimationsEnabled
            val effectiveSpeed = if (simulateTest) TEST_SIMULATED_SPEED_MPH else speedMph.coerceAtLeast(0.0)
            val effectiveAlert = appearance.isAlertFlashesAllowed &&
                (simulateTest || hasLiveBogeyOrPoliceAlert)
            val stage = resolveSpeedStage(effectiveSpeed)
            return needsAnimationForVariant(
                variant = appearance.mysteryVehicleVariant,
                speedStage = stage,
                alertActive = effectiveAlert,
                headlightsOn = headlightsOn
            )
        }

        fun needsAnimationForVariant(
            variant: MysteryVehicleVariant,
            speedStage: MysterySpeedStage,
            alertActive: Boolean,
            headlightsOn: Boolean
        ): Boolean = when (variant) {
            MysteryVehicleVariant.BATMOBILE ->
                speedStage != MysterySpeedStage.PILOT_LOW || alertActive
            MysteryVehicleVariant.BLUESMOBILE ->
                alertActive
            MysteryVehicleVariant.WIENERMOBILE ->
                alertActive
            MysteryVehicleVariant.UFO ->
                headlightsOn // Night mode pulses dome ring (faster on alert); Day mode is brushed silver disc
            MysteryVehicleVariant.TIME_MACHINE ->
                speedStage == MysterySpeedStage.SHOCK_DIAMOND_HIGH || alertActive
        }

        fun resolve(
            appearance: VehicleAvatarAppearance,
            speedMph: Double = 0.0,
            hasLiveBogeyOrPoliceAlert: Boolean = false,
            headlightsOn: Boolean = true,
            rawPhaseTick: Int = 0,
            isPreviewCard: Boolean = false
        ): MysteryAnimationFrame {
            if (appearance.model != VehicleAvatarModel.MYSTERY) return STATIC
            val simulateTest = isPreviewCard && appearance.mysteryTestAnimationsEnabled
            val effectiveSpeed = if (simulateTest) TEST_SIMULATED_SPEED_MPH else speedMph.coerceAtLeast(0.0)
            val effectiveAlert = appearance.isAlertFlashesAllowed &&
                (simulateTest || hasLiveBogeyOrPoliceAlert)
            val stage = resolveSpeedStage(effectiveSpeed)
            val animated = needsAnimationForVariant(
                variant = appearance.mysteryVehicleVariant,
                speedStage = stage,
                alertActive = effectiveAlert,
                headlightsOn = headlightsOn
            )
            val normalizedPhase = if (animated) {
                ((rawPhaseTick % PHASE_STEP_COUNT) + PHASE_STEP_COUNT) % PHASE_STEP_COUNT
            } else {
                0
            }
            return MysteryAnimationFrame(
                speedStage = stage,
                alertActive = effectiveAlert,
                phaseStep = normalizedPhase
            )
        }
    }
}

/**
 * Complete, immutable visual configuration for rendering a vehicle avatar on the phone preview,
 * phone map, and Android Auto map. Stored per-vehicle inside [VehicleProfile].
 */
typealias VehicleRoofRails = FlexRoofRails

/**
 * Generic archetype roof configuration (`SOLID` | `GLOSS_BLACK` | `SUNROOF` | `PANO`).
 */
enum class GenericRoofStyle(
    val displayName: String,
    val shortLabel: String
) {
    SOLID("Solid Body-Color", "Solid"),
    GLOSS_BLACK("Gloss Black Cap", "Gloss Black"),
    SUNROOF("Sunroof", "Sunroof"),
    PANO("Panoramic Glass", "Pano Glass");

    companion object {
        fun fromStorageName(raw: String?): GenericRoofStyle =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SOLID
    }
}

/**
 * Sunroof panel fill option (`GLASS` | `BODY_COLOR`).
 */
enum class SunroofPanelType(
    val displayName: String,
    val shortLabel: String
) {
    GLASS("Tinted Glass", "Glass"),
    BODY_COLOR("Body-Color", "Body-Color");

    companion object {
        fun fromStorageName(raw: String?): SunroofPanelType =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: GLASS
    }
}

/**
 * Roof cargo box / ski box configuration (`NONE` | `GLOSS_BLACK` | `BODY_COLOR`).
 */
enum class RoofCargoBoxStyle(
    val displayName: String,
    val shortLabel: String
) {
    NONE("None", "None"),
    GLOSS_BLACK("Gloss Black", "Gloss Black"),
    BODY_COLOR("Body-Color", "Body-Color");

    companion object {
        fun fromStorageName(raw: String?): RoofCargoBoxStyle =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: NONE
    }
}

/**
 * Headlight beam color temperature (`COOL_LED` | `WARM_HALOGEN` | `FRENCH_YELLOW`).
 */
enum class HeadlightTemp(
    val displayName: String,
    val shortLabel: String,
    val beamCoreArgb: Int,
    val beamMidArgb: Int,
    val noseGlowArgb: Int,
    val noseCoreArgb: Int,
    val drlArgb: Int
) {
    COOL_LED(
        displayName = "Cool LED (6000K)",
        shortLabel = "Cool LED",
        beamCoreArgb = 0xFFE0F8FF.toInt(),
        beamMidArgb = 0xFF7DE1FF.toInt(),
        noseGlowArgb = 0xC87DEBFF.toInt(),
        noseCoreArgb = 0xFFFFFFFF.toInt(),
        drlArgb = 0xB9D2E8FA.toInt()
    ),
    WARM_HALOGEN(
        displayName = "Warm Halogen (3200K)",
        shortLabel = "Warm Halogen",
        beamCoreArgb = 0xFFFFF4D6.toInt(),
        beamMidArgb = 0xFFFCD34D.toInt(),
        noseGlowArgb = 0xC8FBBF24.toInt(),
        noseCoreArgb = 0xFFFFFAEB.toInt(),
        drlArgb = 0xB9FDE68A.toInt()
    ),
    FRENCH_YELLOW(
        displayName = "French Yellow (2800K)",
        shortLabel = "French Yellow",
        beamCoreArgb = 0xFFFEF08A.toInt(),
        beamMidArgb = 0xFFEAB308.toInt(),
        noseGlowArgb = 0xD0FACC15.toInt(),
        noseCoreArgb = 0xFFFEF9C3.toInt(),
        drlArgb = 0xC2FACC15.toInt()
    );

    companion object {
        fun fromStorageName(raw: String?): HeadlightTemp =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: COOL_LED
    }
}

/**
 * Pickup Truck cab configuration (`CREW_CAB` | `REGULAR_CAB`).
 */
enum class PickupCabStyle(
    val displayName: String,
    val shortLabel: String
) {
    CREW_CAB("Crew Cab (4-Door)", "Crew Cab"),
    REGULAR_CAB("Regular Cab (2-Door)", "Regular Cab");

    companion object {
        fun fromStorageName(raw: String?): PickupCabStyle =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: CREW_CAB
    }
}

/**
 * Pickup Truck cargo bed length (`SHORT_BED` | `LONG_BED`).
 */
enum class PickupBedLength(
    val displayName: String,
    val shortLabel: String
) {
    SHORT_BED("Short Bed", "Short Bed"),
    LONG_BED("Long Bed", "Long Bed");

    companion object {
        fun fromStorageName(raw: String?): PickupBedLength =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SHORT_BED
    }
}

/**
 * Motorcycle rider helmet color key (`MATCHING_ACCENT` or `WHITE` / `BLACK` / `RED` / `BLUE` / `SILVER`).
 */
enum class RiderHelmetColor(
    val displayName: String,
    val shortLabel: String,
    val fixedArgb: Int?
) {
    MATCHING_ACCENT("Body Match", "Match", null),
    WHITE("Pearl White", "White", 0xFFF8FAFC.toInt()),
    BLACK("Stealth Black", "Black", 0xFF1E293B.toInt()),
    RED("Racing Red", "Red", 0xFFDC2626.toInt()),
    BLUE("Cobalt Blue", "Blue", 0xFF2563EB.toInt()),
    SILVER("Titanium Silver", "Silver", 0xFFCBD5E1.toInt());

    fun resolveArgb(bodyPaintSwatch: ModelPaintSwatch): Int =
        fixedArgb ?: bodyPaintSwatch.highlightArgb

    companion object {
        fun fromStorageName(raw: String?): RiderHelmetColor {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return MATCHING_ACCENT
            return entries.firstOrNull {
                it.name.equals(clean, ignoreCase = true) ||
                    it.shortLabel.equals(clean, ignoreCase = true)
            } ?: MATCHING_ACCENT
        }
    }
}

/**
 * Per-vehicle reactive perimeter halo mode (`OFF` | `ALERT_PULSE` | `NIGHT_GLOW_AND_ALERT`).
 * Opt-in (default `OFF`) and Android Auto SA-1 safe.
 */
enum class ReactiveAlertHaloMode(
    val displayName: String,
    val shortLabel: String
) {
    OFF("Off", "Off"),
    ALERT_PULSE("Alert Pulse", "Alert Pulse"),
    NIGHT_GLOW_AND_ALERT("Night Glow + Alert", "Night + Alert");

    companion object {
        fun fromStorageName(raw: String?): ReactiveAlertHaloMode {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return OFF
            return entries.firstOrNull {
                it.name.equals(clean, ignoreCase = true) ||
                    it.displayName.equals(clean, ignoreCase = true) ||
                    it.shortLabel.equals(clean, ignoreCase = true)
            } ?: OFF
        }
    }
}

/**
 * Quantized render stages for the reactive perimeter halo so bitmap caching remains bounded.
 */
enum class ReactiveAlertHaloStage {
    NONE,
    NIGHT_AMBIENT,
    ALERT_PULSE_A,
    ALERT_PULSE_B
}

/**
 * Stateful longitudinal G-force hysteresis latch (`-0.15G` engage / `-0.08G` release)
 * with a strict `> 3.0 mph` moving gate so stationary idle jitter never flickers brake lights.
 */
object BrakeLightHysteresisGate {
    const val ENGAGE_LONG_G_THRESHOLD: Float = -0.15f
    const val RELEASE_LONG_G_THRESHOLD: Float = -0.08f
    const val MIN_MOVING_SPEED_MPH: Double = 3.0

    @Volatile
    private var latchedBraking: Boolean = false

    fun resolveLiveBraking(
        longitudinalG: Float,
        speedMph: Double
    ): Boolean {
        if (!speedMph.isFinite() || speedMph <= MIN_MOVING_SPEED_MPH || !longitudinalG.isFinite()) {
            latchedBraking = false
            return false
        }
        latchedBraking = when {
            longitudinalG <= ENGAGE_LONG_G_THRESHOLD -> true
            longitudinalG >= RELEASE_LONG_G_THRESHOLD -> false
            else -> latchedBraking
        }
        return latchedBraking
    }

    fun evaluateStateless(
        longitudinalG: Float,
        speedMph: Double,
        previouslyEngaged: Boolean = false
    ): Boolean {
        if (!speedMph.isFinite() || speedMph <= MIN_MOVING_SPEED_MPH || !longitudinalG.isFinite()) {
            return false
        }
        return when {
            longitudinalG <= ENGAGE_LONG_G_THRESHOLD -> true
            longitudinalG >= RELEASE_LONG_G_THRESHOLD -> false
            else -> previouslyEngaged
        }
    }

    fun reset() {
        latchedBraking = false
    }
}

/**
 * Resolved frame state for Featured & Generic vehicle reactive telemetry effects.
 * Quantized into discrete values so [com.example.overlays.MachEVehicleDrawable] LRU bitmap cache
 * hits cleanly with zero per-frame heap churn.
 */
data class ReactiveAvatarEffectsState(
    val brakeLightsActive: Boolean = false,
    val alertHaloStage: ReactiveAlertHaloStage = ReactiveAlertHaloStage.NONE,
    val slipstreamPhase: Int = 0
) {
    val hasAnyActiveEffect: Boolean
        get() = brakeLightsActive ||
            alertHaloStage != ReactiveAlertHaloStage.NONE ||
            slipstreamPhase > 0

    companion object {
        val INACTIVE = ReactiveAvatarEffectsState()

        /**
         * Returns true when an active Uniden R8 radar/laser bogey, IO Ghost Tail hold,
         * OR an active WzSabre alert is present for reactive perimeter halo pulsing.
         */
        fun hasActiveBogeyOrSabreAlert(
            activeRadarAlert: UnidenAlert?,
            bandDashboard: RadarBandDashboardState?,
            sabreAlerts: List<RoadAlert>,
            activeThreatUiState: ActiveThreatUiState? = null
        ): Boolean {
            if (MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(
                    activeRadarAlert = activeRadarAlert,
                    bandDashboard = bandDashboard,
                    sabreAlerts = sabreAlerts,
                    activeThreatUiState = activeThreatUiState
                )
            ) {
                return true
            }
            return sabreAlerts.isNotEmpty()
        }

        fun needsAnimationTicker(
            appearance: VehicleAvatarAppearance,
            speedMph: Double,
            hasLiveBogeyOrPoliceAlert: Boolean,
            testEffectsOverride: Boolean = false,
            banditOverrideActive: Boolean = false
        ): Boolean {
            if (banditOverrideActive || appearance.model == VehicleAvatarModel.MYSTERY) return false
            val effectiveSpeed = if (testEffectsOverride) 95.0 else speedMph.coerceAtLeast(0.0)
            val effectiveAlert = testEffectsOverride || hasLiveBogeyOrPoliceAlert
            val haloNeedsPulse = appearance.reactiveAlertHaloMode != ReactiveAlertHaloMode.OFF && effectiveAlert
            val slipstreamNeedsTick = appearance.reactiveSlipstreamEnabled &&
                effectiveSpeed.isFinite() &&
                effectiveSpeed >= appearance.clampedReactiveSlipstreamMinMph.toDouble()
            return haloNeedsPulse || slipstreamNeedsTick
        }

        fun resolve(
            appearance: VehicleAvatarAppearance,
            speedMph: Double,
            longitudinalG: Float,
            hasLiveBogeyOrPoliceAlert: Boolean,
            headlightsOn: Boolean,
            rawPhaseTick: Int = 0,
            testEffectsOverride: Boolean = false,
            banditOverrideActive: Boolean = false
        ): ReactiveAvatarEffectsState {
            // Reactive effects never override or interfere with Bandit Mode or Mystery ("?")
            if (banditOverrideActive || appearance.model == VehicleAvatarModel.MYSTERY) {
                return INACTIVE
            }

            val effectiveSpeedMph = if (testEffectsOverride) 95.0 else speedMph
            val effectiveLongG = if (testEffectsOverride) -0.32f else longitudinalG
            val effectiveAlert = if (testEffectsOverride) true else hasLiveBogeyOrPoliceAlert

            val brakeActive = if (!appearance.reactiveBrakeLightsEnabled) {
                false
            } else if (testEffectsOverride) {
                true
            } else {
                BrakeLightHysteresisGate.resolveLiveBraking(
                    longitudinalG = effectiveLongG,
                    speedMph = effectiveSpeedMph
                )
            }

            val haloStage = when (appearance.reactiveAlertHaloMode) {
                ReactiveAlertHaloMode.OFF -> ReactiveAlertHaloStage.NONE
                ReactiveAlertHaloMode.ALERT_PULSE -> {
                    if (effectiveAlert) {
                        if ((rawPhaseTick and 1) == 0) {
                            ReactiveAlertHaloStage.ALERT_PULSE_A
                        } else {
                            ReactiveAlertHaloStage.ALERT_PULSE_B
                        }
                    } else {
                        ReactiveAlertHaloStage.NONE
                    }
                }
                ReactiveAlertHaloMode.NIGHT_GLOW_AND_ALERT -> {
                    if (effectiveAlert) {
                        if ((rawPhaseTick and 1) == 0) {
                            ReactiveAlertHaloStage.ALERT_PULSE_A
                        } else {
                            ReactiveAlertHaloStage.ALERT_PULSE_B
                        }
                    } else if (headlightsOn || testEffectsOverride) {
                        ReactiveAlertHaloStage.NIGHT_AMBIENT
                    } else {
                        ReactiveAlertHaloStage.NONE
                    }
                }
            }

            val minSlipstreamMph = appearance.clampedReactiveSlipstreamMinMph.toDouble()
            val slipstreamPhase = if (
                appearance.reactiveSlipstreamEnabled &&
                effectiveSpeedMph.isFinite() &&
                effectiveSpeedMph >= minSlipstreamMph
            ) {
                ((rawPhaseTick.coerceAtLeast(0)) % 3) + 1
            } else {
                0
            }

            return ReactiveAvatarEffectsState(
                brakeLightsActive = brakeActive,
                alertHaloStage = haloStage,
                slipstreamPhase = slipstreamPhase
            )
        }
    }
}

data class VehicleAvatarAppearance(
    val model: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
    val paintColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
    val stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE,
    val mustangBodyStyle: MustangBodyStyle = MustangBodyStyle.FASTBACK,
    val convertibleSoftTopColor: ConvertibleSoftTopColor = ConvertibleSoftTopColor.BLACK,
    val convertibleInteriorColor: ConvertibleInteriorColor = ConvertibleInteriorColor.BLACK,
    val convertibleRoofMode: ConvertibleRoofMode = ConvertibleRoofMode.AUTO_WEATHER,
    val convertibleMinTempF: Int = DEFAULT_CONVERTIBLE_MIN_TEMP_F,
    val flexRoofFinish: FlexRoofFinish = FlexRoofFinish.BODY_COLOR_VISTA,
    val flexRoofRails: FlexRoofRails = FlexRoofRails.NONE,
    val lucidRoofStyle: LucidRoofStyle = LucidRoofStyle.GLASS_CANOPY,
    val lucidRoofArchTrim: LucidRoofArchTrim = LucidRoofArchTrim.PLATINUM_CHROME,
    val mysteryVehicleVariant: MysteryVehicleVariant = MysteryVehicleVariant.BATMOBILE,
    val mysteryTestAnimationsEnabled: Boolean = false,
    val genericRoofStyle: GenericRoofStyle = GenericRoofStyle.SOLID,
    val sunroofPanelType: SunroofPanelType = SunroofPanelType.GLASS,
    val roofCargoBoxStyle: RoofCargoBoxStyle = RoofCargoBoxStyle.NONE,
    val headlightTemp: HeadlightTemp = HeadlightTemp.COOL_LED,
    val pickupCabStyle: PickupCabStyle = PickupCabStyle.CREW_CAB,
    val pickupBedLength: PickupBedLength = PickupBedLength.SHORT_BED,
    val specialModEnabled: Boolean = false,
    val riderHelmetColor: RiderHelmetColor = RiderHelmetColor.MATCHING_ACCENT,
    val customBodyColorHex: String? = null,
    val customStripeColorHex: String? = null,
    val paintFinish: PaintFinish = PaintFinish.GLOSS,
    val reactiveBrakeLightsEnabled: Boolean = DEFAULT_REACTIVE_BRAKE_LIGHTS_ENABLED,
    val reactiveAlertHaloMode: ReactiveAlertHaloMode = ReactiveAlertHaloMode.OFF,
    val reactiveSlipstreamEnabled: Boolean = DEFAULT_REACTIVE_SLIPSTREAM_ENABLED,
    val reactiveSlipstreamMinMph: Int = DEFAULT_REACTIVE_SLIPSTREAM_MIN_MPH
) {
    /** Alias for `flexRoofRails` reused across Ford Flex and generic wagons/SUVs/CUVs/vans. */
    val roofRails: VehicleRoofRails
        get() = flexRoofRails

    /** Alias for `convertibleRoofMode` reused across Mustang Convertible, BMW E93, generic Convertible, and Sunroof opening. */
    val roofMode: ConvertibleRoofMode
        get() = convertibleRoofMode

    /** Alias for `convertibleMinTempF` (45°F–80°F, default 56°F). */
    val openRoofMinTempF: Int
        get() = clampedConvertibleMinTempF

    /** Alias for `convertibleSoftTopColor`. */
    val softTopColor: ConvertibleSoftTopColor
        get() = convertibleSoftTopColor

    /** Alias for `convertibleInteriorColor`. */
    val interiorColor: ConvertibleInteriorColor
        get() = convertibleInteriorColor

    /** Alias for `stripeStyle`. */
    val stripeColor: VehicleStripeStyle
        get() = effectiveStripeStyle

    val clampedReactiveSlipstreamMinMph: Int
        get() = normalizeSlipstreamMinMph(reactiveSlipstreamMinMph)

    val supportsReactiveEffects: Boolean
        get() = true

    val isAlertFlashesAllowed: Boolean
        get() = reactiveAlertHaloMode != ReactiveAlertHaloMode.OFF

    val normalizedCustomBodyColorHex: String?
        get() = CustomColorHexUtils.normalizeHex(customBodyColorHex)

    val normalizedCustomStripeColorHex: String?
        get() = if (model.supportsStripes) {
            CustomColorHexUtils.normalizeHex(customStripeColorHex)
        } else {
            null
        }

    val isCustomBodyColorActive: Boolean
        get() = paintColor == VehiclePaintColor.CUSTOM || normalizedCustomBodyColorHex != null

    val isCustomStripeColorActive: Boolean
        get() = model.supportsStripes && (
            stripeStyle == VehicleStripeStyle.CUSTOM || normalizedCustomStripeColorHex != null
            )

    val effectiveStripeStyle: VehicleStripeStyle
        get() = if (!model.supportsStripes) {
            VehicleStripeStyle.NONE
        } else if (isCustomStripeColorActive) {
            VehicleStripeStyle.CUSTOM
        } else {
            VehicleStripeStyle.normalizeForModel(model, stripeStyle)
        }

    val effectivePaintColor: VehiclePaintColor
        get() = if (isCustomBodyColorActive) {
            VehiclePaintColor.CUSTOM
        } else {
            ModelPaintCatalog.normalizePaintForModel(model, paintColor)
        }

    val resolvedPaintSwatch: ModelPaintSwatch
        get() = ModelPaintCatalog.resolveSwatch(
            model = model,
            paintColor = effectivePaintColor,
            customBodyColorHex = if (isCustomBodyColorActive) {
                normalizedCustomBodyColorHex ?: CustomColorHexUtils.DEFAULT_CUSTOM_BODY_HEX
            } else {
                null
            }
        )

    val resolvedStripeArgb: Int?
        get() = when {
            !model.supportsStripes || effectiveStripeStyle == VehicleStripeStyle.NONE -> null
            effectiveStripeStyle == VehicleStripeStyle.CUSTOM -> {
                val hex = normalizedCustomStripeColorHex ?: CustomColorHexUtils.DEFAULT_CUSTOM_STRIPE_HEX
                CustomColorHexUtils.parseHexToArgb(hex) ?: VehicleStripeStyle.CUSTOM.stripeArgb
            }
            else -> effectiveStripeStyle.stripeArgb
        }

    val resolvedStripeDisplayName: String
        get() = if (effectiveStripeStyle == VehicleStripeStyle.CUSTOM) {
            val hex = normalizedCustomStripeColorHex ?: CustomColorHexUtils.DEFAULT_CUSTOM_STRIPE_HEX
            "Custom ($hex)"
        } else {
            effectiveStripeStyle.displayName
        }

    val resolvedStripeShortLabel: String
        get() = if (effectiveStripeStyle == VehicleStripeStyle.CUSTOM) {
            val hex = normalizedCustomStripeColorHex ?: CustomColorHexUtils.DEFAULT_CUSTOM_STRIPE_HEX
            "Custom ($hex)"
        } else {
            effectiveStripeStyle.shortLabel
        }

    val effectiveGenericRoofStyle: GenericRoofStyle
        get() {
            val allowed = model.supportedGenericRoofStyles
            if (allowed.isEmpty()) return GenericRoofStyle.SOLID
            return if (genericRoofStyle in allowed) genericRoofStyle else GenericRoofStyle.SOLID
        }

    val effectiveRoofRails: FlexRoofRails
        get() = if (model == VehicleAvatarModel.FLEX || model.supportsGenericRoofRails) {
            flexRoofRails
        } else {
            FlexRoofRails.NONE
        }

    val effectiveRoofCargoBoxStyle: RoofCargoBoxStyle
        get() = if (model.supportsRoofCargoBox) roofCargoBoxStyle else RoofCargoBoxStyle.NONE

    val isConvertibleActive: Boolean
        get() = model == VehicleAvatarModel.BMW_E93 ||
            model == VehicleAvatarModel.CONVERTIBLE ||
            (model == VehicleAvatarModel.MUSTANG && mustangBodyStyle == MustangBodyStyle.CONVERTIBLE)

    val isSunroofWeatherActive: Boolean
        get() = model.supportsGenericRoofSelector &&
            !isConvertibleActive &&
            effectiveGenericRoofStyle == GenericRoofStyle.SUNROOF

    /**
     * Collision Guard: True whenever an active Roof Cargo Box (`GLOSS_BLACK` or `BODY_COLOR`)
     * is mounted over a sunroof-equipped vehicle, forcing the sunroof visually closed beneath the box.
     */
    val isRoofCargoBoxBlockingSunroof: Boolean
        get() = isSunroofWeatherActive && effectiveRoofCargoBoxStyle != RoofCargoBoxStyle.NONE

    /**
     * True when the temporary "Preview Open" toggle chip should be displayed in the Phone Garage editor
     * (strictly for generic SUNROOF vehicles and generic Convertible / Roadster; never for Featured Models).
     */
    val supportsPreviewOpenToggle: Boolean
        get() = model == VehicleAvatarModel.CONVERTIBLE || isSunroofWeatherActive

    val isOpenRoofWeatherApplicable: Boolean
        get() = isConvertibleActive || isSunroofWeatherActive

    val clampedConvertibleMinTempF: Int
        get() = convertibleMinTempF.coerceIn(MIN_CONVERTIBLE_TEMP_F, MAX_CONVERTIBLE_TEMP_F)

    /**
     * Resolves whether the convertible roof (or weather-actuated sunroof) should be rendered open/retracted.
     * In [ConvertibleRoofMode.AUTO_WEATHER], opens ONLY when ambient temperature is
     * strictly greater than [clampedConvertibleMinTempF] AND there is no active precipitation.
     * When [isRoofCargoBoxBlockingSunroof] is true, always returns false so the cargo box never floats
     * over exposed interior seats.
     */
    fun isConvertibleTopDown(weather: AmbientWeatherSnapshot?): Boolean {
        if (!isOpenRoofWeatherApplicable) return false
        if (isRoofCargoBoxBlockingSunroof) return false
        return when (convertibleRoofMode) {
            ConvertibleRoofMode.TOP_DOWN -> true
            ConvertibleRoofMode.TOP_UP -> false
            ConvertibleRoofMode.AUTO_WEATHER -> {
                weather != null &&
                    weather.temperatureF > clampedConvertibleMinTempF.toDouble() &&
                    !weather.isPrecipitating
            }
        }
    }

    /**
     * Resolves whether the convertible top or weather-actuated sunroof is effectively open for rendering,
     * honoring the Roof Cargo Box collision guard.
     */
    fun isRoofEffectivelyOpen(rawOpenRequest: Boolean): Boolean {
        if (!rawOpenRequest) return false
        if (isConvertibleActive) return true
        if (isSunroofWeatherActive && !isRoofCargoBoxBlockingSunroof) return true
        return false
    }

    fun normalized(): VehicleAvatarAppearance {
        val nextBodyHex = if (isCustomBodyColorActive) {
            normalizedCustomBodyColorHex ?: CustomColorHexUtils.DEFAULT_CUSTOM_BODY_HEX
        } else {
            null
        }
        val nextStripeHex = if (isCustomStripeColorActive) {
            normalizedCustomStripeColorHex ?: CustomColorHexUtils.DEFAULT_CUSTOM_STRIPE_HEX
        } else {
            null
        }
        return copy(
            paintColor = effectivePaintColor,
            stripeStyle = effectiveStripeStyle,
            genericRoofStyle = if (model.supportsGenericRoofSelector) effectiveGenericRoofStyle else genericRoofStyle,
            convertibleMinTempF = clampedConvertibleMinTempF,
            customBodyColorHex = nextBodyHex,
            customStripeColorHex = nextStripeHex,
            reactiveSlipstreamMinMph = clampedReactiveSlipstreamMinMph
        )
    }

    companion object {
        const val MIN_CONVERTIBLE_TEMP_F: Int = 45
        const val MAX_CONVERTIBLE_TEMP_F: Int = 80
        const val DEFAULT_CONVERTIBLE_MIN_TEMP_F: Int = 56

        const val DEFAULT_REACTIVE_BRAKE_LIGHTS_ENABLED: Boolean = true
        const val DEFAULT_REACTIVE_SLIPSTREAM_ENABLED: Boolean = false
        const val MIN_REACTIVE_SLIPSTREAM_MPH: Int = 55
        const val MAX_REACTIVE_SLIPSTREAM_MPH: Int = 90
        const val REACTIVE_SLIPSTREAM_MPH_STEP: Int = 5
        const val DEFAULT_REACTIVE_SLIPSTREAM_MIN_MPH: Int = 75
        val REACTIVE_SLIPSTREAM_MPH_OPTIONS: List<Int> = (MIN_REACTIVE_SLIPSTREAM_MPH..MAX_REACTIVE_SLIPSTREAM_MPH step REACTIVE_SLIPSTREAM_MPH_STEP).toList()

        fun normalizeSlipstreamMinMph(raw: Int): Int {
            val clamped = raw.coerceIn(MIN_REACTIVE_SLIPSTREAM_MPH, MAX_REACTIVE_SLIPSTREAM_MPH)
            val snapped = ((clamped - MIN_REACTIVE_SLIPSTREAM_MPH + REACTIVE_SLIPSTREAM_MPH_STEP / 2) / REACTIVE_SLIPSTREAM_MPH_STEP) *
                REACTIVE_SLIPSTREAM_MPH_STEP + MIN_REACTIVE_SLIPSTREAM_MPH
            return snapped.coerceIn(MIN_REACTIVE_SLIPSTREAM_MPH, MAX_REACTIVE_SLIPSTREAM_MPH)
        }
    }
}


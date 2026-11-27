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
        fun fromStorageName(raw: String?): ConvertibleInteriorColor? =
            entries.firstOrNull { it.name == raw }

        fun defaultForModel(model: VehicleAvatarModel): ConvertibleInteriorColor =
            if (model == VehicleAvatarModel.BMW_E93) CORAL_CARMINE_RED else BLACK
    }
}

/**
 * Roof actuation mode for Mustang Convertible and BMW E93.
 */
enum class ConvertibleRoofMode(
    val displayName: String,
    val shortLabel: String
) {
    AUTO_WEATHER("Auto (Weather)", "Auto (Weather)"),
    TOP_DOWN("Top Down", "Top Down"),
    TOP_UP("Top Up", "Top Up");

    companion object {
        fun fromStorageName(raw: String?): ConvertibleRoofMode =
            entries.firstOrNull { it.name == raw } ?: AUTO_WEATHER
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

    private val standardSwatches: List<ModelPaintSwatch> = VehiclePaintColor.entries.map { paint ->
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

    fun swatchesFor(model: VehicleAvatarModel): List<ModelPaintSwatch> = when (model) {
        VehicleAvatarModel.LUCID_AIR -> lucidAirSwatches
        VehicleAvatarModel.BMW_E93 -> bmwE93Swatches
        else -> standardSwatches
    }

    fun normalizePaintForModel(
        model: VehicleAvatarModel,
        paintColor: VehiclePaintColor
    ): VehiclePaintColor {
        val allowed = swatchesFor(model)
        return if (allowed.any { it.paintColor == paintColor }) {
            paintColor
        } else {
            allowed.first().paintColor
        }
    }

    fun resolveSwatch(
        model: VehicleAvatarModel,
        paintColor: VehiclePaintColor
    ): ModelPaintSwatch {
        val normalized = normalizePaintForModel(model, paintColor)
        return swatchesFor(model).firstOrNull { it.paintColor == normalized }
            ?: standardSwatches.first()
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
            if (appearance.model != VehicleAvatarModel.MYSTERY) return false
            val simulateTest = isPreviewCard && appearance.mysteryTestAnimationsEnabled
            val effectiveSpeed = if (simulateTest) TEST_SIMULATED_SPEED_MPH else speedMph.coerceAtLeast(0.0)
            val effectiveAlert = simulateTest || hasLiveBogeyOrPoliceAlert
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
                false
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
            val effectiveAlert = simulateTest || hasLiveBogeyOrPoliceAlert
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
    val mysteryTestAnimationsEnabled: Boolean = false
) {
    val effectiveStripeStyle: VehicleStripeStyle
        get() = VehicleStripeStyle.normalizeForModel(model, stripeStyle)

    val effectivePaintColor: VehiclePaintColor
        get() = ModelPaintCatalog.normalizePaintForModel(model, paintColor)

    val resolvedPaintSwatch: ModelPaintSwatch
        get() = ModelPaintCatalog.resolveSwatch(model, effectivePaintColor)

    val isConvertibleActive: Boolean
        get() = model == VehicleAvatarModel.BMW_E93 ||
            (model == VehicleAvatarModel.MUSTANG && mustangBodyStyle == MustangBodyStyle.CONVERTIBLE)

    val clampedConvertibleMinTempF: Int
        get() = convertibleMinTempF.coerceIn(MIN_CONVERTIBLE_TEMP_F, MAX_CONVERTIBLE_TEMP_F)

    /**
     * Resolves whether the convertible roof should be rendered retracted (Top Down).
     * In [ConvertibleRoofMode.AUTO_WEATHER], retracts ONLY when ambient temperature is
     * strictly greater than [clampedConvertibleMinTempF] AND there is no active precipitation.
     */
    fun isConvertibleTopDown(weather: AmbientWeatherSnapshot?): Boolean {
        if (!isConvertibleActive) return false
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

    fun normalized(): VehicleAvatarAppearance = copy(
        paintColor = ModelPaintCatalog.normalizePaintForModel(model, paintColor),
        stripeStyle = VehicleStripeStyle.normalizeForModel(model, stripeStyle),
        convertibleMinTempF = clampedConvertibleMinTempF
    )

    companion object {
        const val MIN_CONVERTIBLE_TEMP_F: Int = 45
        const val MAX_CONVERTIBLE_TEMP_F: Int = 80
        const val DEFAULT_CONVERTIBLE_MIN_TEMP_F: Int = 56
    }
}

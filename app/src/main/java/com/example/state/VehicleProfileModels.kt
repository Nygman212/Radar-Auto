package com.example.state

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Per-vehicle instrument cluster telemetry projection mode stored inside each [VehicleProfile].
 * Every vehicle runs Continuous Full-Trip projection at 1 Hz.
 */
enum class ClusterTelemetryMode(
    val label: String,
    val shortLabel: String,
    val description: String
) {
    CONTINUOUS_FULL_TRIP(
        label = "Continuous Full-Trip",
        shortLabel = "Full-Trip",
        description = "Streams street, miles to go, ETA & next turn continuously at 1 Hz"
    );

    companion object {
        fun fromStorageName(raw: String?): ClusterTelemetryMode {
            return CONTINUOUS_FULL_TRIP
        }
    }
}

/**
 * Resolved runtime cluster projection mode actually executed by [com.example.auto.ClusterNavigationController].
 */
enum class EffectiveClusterEmissionMode(val label: String) {
    CONTINUOUS_FULL_TRIP("Continuous Full-Trip")
}

/**
 * Ephemeral per-session Uniden R8 detector presence state.
 * Never persisted inside [VehicleProfile].
 */
enum class DetectorSessionMode(
    val label: String,
    val shortPillLabel: String
) {
    SCANNING("Scanning for Detector", "SCAN R8"),
    R8_ACTIVE("Uniden R8 Active", "R8"),
    STANDALONE_GPS("NO DETECTOR / GPS ONLY", "GPS ONLY")
}

/**
 * Secondary upcoming maneuver preview attached to [NavStepPreview] so Android Auto
 * [androidx.car.app.navigation.model.Trip.Builder] can populate both the primary Step
 * and secondary preview Step on SYNC 3 and SYNC 4A instrument clusters.
 */
data class NextNavStepPreview(
    val instruction: String,
    val roadName: String,
    val distanceMeters: Int,
    val maneuverDirection: ManeuverDirection = ManeuverDirection.STRAIGHT,
    val exitNumber: String? = null,
    val isHighwayRoad: Boolean? = null
)

/**
 * Live vehicle hardware / Bluetooth HFP identity detected for the current drive.
 */
data class VehicleIdentity(
    val bluetoothAddress: String? = null,
    val bluetoothName: String? = null,
    val carMake: String? = null,
    val carModel: String? = null,
    val carYear: Int? = null
) {
    val hasVehicleSignal: Boolean
        get() = !bluetoothAddress.isNullOrBlank() ||
            !bluetoothName.isNullOrBlank() ||
            !carMake.isNullOrBlank() ||
            !carModel.isNullOrBlank()

    /**
     * Generates a stable, normalized storage key prioritizing Bluetooth HFP MAC address,
     * then Bluetooth friendly name, then Android Auto CarInfo make/model/year.
     */
    fun toProfileKey(): String {
        val cleanMac = bluetoothAddress?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
        if (cleanMac != null) {
            return "bt:$cleanMac"
        }
        val cleanBtName = bluetoothName?.trim()?.lowercase(Locale.US)
            ?.replace(Regex("[^a-z0-9]+"), "_")
            ?.trim('_')
            ?.takeIf { it.isNotEmpty() }
        if (cleanBtName != null) {
            return "btname:$cleanBtName"
        }
        val carSlug = listOfNotNull(
            carMake?.trim()?.takeIf { it.isNotEmpty() },
            carModel?.trim()?.takeIf { it.isNotEmpty() },
            carYear?.takeIf { it > 1990 }?.toString()
        ).joinToString("_")
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        if (carSlug.isNotEmpty()) {
            return "car:$carSlug"
        }
        return VehicleProfile.DEFAULT_STANDALONE_ID
    }

    fun displayLabel(): String {
        val carDesc = listOfNotNull(
            carYear?.takeIf { it > 1990 }?.toString(),
            carMake?.trim()?.takeIf { it.isNotEmpty() },
            carModel?.trim()?.takeIf { it.isNotEmpty() }
        ).joinToString(" ").trim()
        if (carDesc.isNotEmpty()) return carDesc
        val bt = bluetoothName?.trim()?.takeIf { it.isNotEmpty() }
        if (bt != null) return bt
        return VehicleProfile.DEFAULT_STANDALONE_LABEL
    }
}

/**
 * Per-vehicle EV telemetry configuration stored in canonical imperial units with safe defaults.
 *
 * - [isElectricVehicle]: `null` = Auto-detect from known EV model presets (`MACH_E`, `LUCID_AIR`,
 *   `CROSSOVER_CUV`) or live Android Auto CarHardware `ENERGY_PROFILE == ELECTRIC`;
 *   `true`/`false` = explicit user override.
 * - [evAmberRangeMiles]: Remaining-range Amber warning threshold in miles (clamped `15..150`).
 * - [evRedRangeMiles]: Remaining-range Red warning threshold in miles (clamped `5..100`,
 *   strictly enforced `< evAmberRangeMiles`).
 * - [evUsableBatteryKwh]: Optional usable battery pack capacity in kWh (`null` = Auto, falling
 *   back to built-in pack defaults for known EV models when the car omits `rangeRemainingMeters`).
 * - [evBaselineMiPerKwh]: Fallback efficiency in mi/kWh when the car omits `rangeRemainingMeters`
 *   (clamped `1.0..6.5`).
 */
data class EvVehicleConfig(
    val isElectricVehicle: Boolean? = null,
    val evAmberRangeMiles: Int = DEFAULT_AMBER_RANGE_MILES,
    val evRedRangeMiles: Int = DEFAULT_RED_RANGE_MILES,
    val evUsableBatteryKwh: Double? = null,
    val evBaselineMiPerKwh: Double = DEFAULT_BASELINE_MI_PER_KWH
) {
    fun normalized(): EvVehicleConfig {
        val clampedAmber = evAmberRangeMiles.coerceIn(MIN_AMBER_RANGE_MILES, MAX_AMBER_RANGE_MILES)
        val maxRed = minOf(MAX_RED_RANGE_MILES, clampedAmber - 1)
        val clampedRed = evRedRangeMiles.coerceIn(MIN_RED_RANGE_MILES, maxRed)
        val cleanKwh = evUsableBatteryKwh?.takeIf { it.isFinite() && it > 0.0 }
        val clampedBaseline = if (evBaselineMiPerKwh.isFinite()) {
            evBaselineMiPerKwh.coerceIn(MIN_BASELINE_MI_PER_KWH, MAX_BASELINE_MI_PER_KWH)
        } else {
            DEFAULT_BASELINE_MI_PER_KWH
        }
        return copy(
            evAmberRangeMiles = clampedAmber,
            evRedRangeMiles = clampedRed,
            evUsableBatteryKwh = cleanKwh,
            evBaselineMiPerKwh = clampedBaseline
        )
    }

    fun isResolvedElectric(
        avatarModel: VehicleAvatarModel,
        carHardwareIsElectric: Boolean? = null
    ): Boolean {
        isElectricVehicle?.let { return it }
        carHardwareIsElectric?.let { return it }
        return isAutoElectricModel(avatarModel)
    }

    fun resolvedUsableBatteryKwh(avatarModel: VehicleAvatarModel): Double? {
        val clean = evUsableBatteryKwh?.takeIf { it.isFinite() && it > 0.0 }
        return clean ?: defaultUsableBatteryKwhForModel(avatarModel)
    }

    companion object {
        const val DEFAULT_AMBER_RANGE_MILES: Int = 50
        const val MIN_AMBER_RANGE_MILES: Int = 15
        const val MAX_AMBER_RANGE_MILES: Int = 150

        const val DEFAULT_RED_RANGE_MILES: Int = 20
        const val MIN_RED_RANGE_MILES: Int = 5
        const val MAX_RED_RANGE_MILES: Int = 100

        const val DEFAULT_BASELINE_MI_PER_KWH: Double = 3.0
        const val MIN_BASELINE_MI_PER_KWH: Double = 1.0
        const val MAX_BASELINE_MI_PER_KWH: Double = 6.5

        const val DEFAULT_MACH_E_USABLE_KWH: Double = 91.0
        const val DEFAULT_LUCID_AIR_USABLE_KWH: Double = 92.0
        const val DEFAULT_CROSSOVER_EV_USABLE_KWH: Double = 75.0

        fun isAutoElectricModel(model: VehicleAvatarModel): Boolean = when (model) {
            VehicleAvatarModel.MACH_E,
            VehicleAvatarModel.LUCID_AIR,
            VehicleAvatarModel.CROSSOVER_CUV -> true
            else -> false
        }

        fun defaultUsableBatteryKwhForModel(model: VehicleAvatarModel): Double? = when (model) {
            VehicleAvatarModel.MACH_E -> DEFAULT_MACH_E_USABLE_KWH
            VehicleAvatarModel.LUCID_AIR -> DEFAULT_LUCID_AIR_USABLE_KWH
            VehicleAvatarModel.CROSSOVER_CUV -> DEFAULT_CROSSOVER_EV_USABLE_KWH
            else -> null
        }
    }
}

/**
 * Per-vehicle EV efficiency display unit.
 * Internal calculations and baselines remain in canonical `mi/kWh`, converting at UI boundaries.
 */
enum class EvEfficiencyUnit(
    val label: String,
    val lowerIsBetter: Boolean,
    val isMetric: Boolean
) {
    MI_PER_KWH(label = "mi/kWh", lowerIsBetter = false, isMetric = false),
    WH_PER_MI(label = "Wh/mi", lowerIsBetter = true, isMetric = false),
    KWH_PER_100KM(label = "kWh/100km", lowerIsBetter = true, isMetric = true),
    WH_PER_KM(label = "Wh/km", lowerIsBetter = true, isMetric = true),
    KM_PER_KWH(label = "km/kWh", lowerIsBetter = false, isMetric = true);

    companion object {
        fun defaultForMetric(useMetricUnits: Boolean): EvEfficiencyUnit =
            if (useMetricUnits) KWH_PER_100KM else MI_PER_KWH

        fun optionsForMetric(useMetricUnits: Boolean): List<EvEfficiencyUnit> =
            entries.filter { it.isMetric == useMetricUnits }

        fun fromStorageName(raw: String?): EvEfficiencyUnit? {
            val token = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.name.equals(token, ignoreCase = true) }
        }

        fun resolve(
            preferred: EvEfficiencyUnit?,
            useMetricUnits: Boolean
        ): EvEfficiencyUnit {
            return if (preferred != null && preferred.isMetric == useMetricUnits) {
                preferred
            } else {
                defaultForMetric(useMetricUnits)
            }
        }
    }
}

/**
 * Per-vehicle preferred parking orientation inside the user's Home garage.
 */
enum class HomeGarageParkingOrientation {
    NOSE_IN_FORWARD,
    BACKED_IN_NOSE_OUT;

    companion object {
        fun fromStorageName(raw: String?): HomeGarageParkingOrientation {
            val token = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return NOSE_IN_FORWARD
            return entries.firstOrNull { it.name.equals(token, ignoreCase = true) } ?: NOSE_IN_FORWARD
        }
    }
}

/**
 * Last recorded parked GPS location for a specific vehicle profile.
 * Persisted per [vehicleId] in [SettingsStore] and never mutated by standalone phone-only app opens.
 */
data class ParkedVehiclePin(
    val vehicleId: String,
    val lat: Double,
    val lon: Double,
    val entryBearingDeg: Float?,
    val savedAtMs: Long,
    val isAtHomeGarage: Boolean,
    val altitudeMeters: Double? = null,
    val isNoGpsParkingSpot: Boolean = false
) {
    fun isValid(): Boolean =
        vehicleId.isNotBlank() &&
            lat.isFinite() && lat in -90.0..90.0 &&
            lon.isFinite() && lon in -180.0..180.0 &&
            !(kotlin.math.abs(lat) < 1e-5 && kotlin.math.abs(lon) < 1e-5)

    fun normalized(): ParkedVehiclePin {
        val cleanBearing = entryBearingDeg?.takeIf { it.isFinite() }?.let { raw ->
            val mod = raw % 360f
            if (mod < 0f) mod + 360f else mod
        }
        return copy(
            vehicleId = vehicleId.trim(),
            entryBearingDeg = cleanBearing,
            savedAtMs = savedAtMs.coerceAtLeast(0L),
            altitudeMeters = altitudeMeters?.takeIf { it.isFinite() && it in -500.0..6000.0 },
            isNoGpsParkingSpot = isNoGpsParkingSpot
        )
    }
}

/**
 * Backward-compatible JSON codec for per-vehicle [ParkedVehiclePin] persistence in [SettingsStore].
 */
object ParkedVehiclePinJsonCodec {
    fun encode(pins: Map<String, ParkedVehiclePin>): String {
        val arr = JSONArray()
        pins.values.forEach { rawPin ->
            val pin = rawPin.normalized()
            if (!pin.isValid()) return@forEach
            val obj = JSONObject()
            obj.put("vehicleId", pin.vehicleId)
            obj.put("lat", pin.lat)
            obj.put("lon", pin.lon)
            pin.entryBearingDeg?.let { obj.put("entryBearingDeg", it.toDouble()) }
            obj.put("savedAtMs", pin.savedAtMs)
            obj.put("isAtHomeGarage", pin.isAtHomeGarage)
            pin.altitudeMeters?.let { obj.put("altitudeMeters", it) }
            obj.put("isNoGpsParkingSpot", pin.isNoGpsParkingSpot)
            arr.put(obj)
        }
        return arr.toString()
    }

    fun decode(rawJson: String?): Map<String, ParkedVehiclePin> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        return runCatching {
            val arr = JSONArray(rawJson)
            val result = LinkedHashMap<String, ParkedVehiclePin>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val vehicleId = obj.optString("vehicleId").trim()
                if (vehicleId.isEmpty()) continue
                val lat = obj.optDouble("lat", Double.NaN)
                val lon = obj.optDouble("lon", Double.NaN)
                val bearing = if (obj.has("entryBearingDeg") && !obj.isNull("entryBearingDeg")) {
                    obj.optDouble("entryBearingDeg", Double.NaN).takeIf { it.isFinite() }?.toFloat()
                } else {
                    null
                }
                val savedAtMs = obj.optLong("savedAtMs", 0L).coerceAtLeast(0L)
                val isAtHomeGarage = obj.optBoolean("isAtHomeGarage", false)
                val altitudeMeters = if (obj.has("altitudeMeters") && !obj.isNull("altitudeMeters")) {
                    obj.optDouble("altitudeMeters", Double.NaN).takeIf { it.isFinite() }
                } else {
                    null
                }
                val isNoGpsParkingSpot = obj.optBoolean("isNoGpsParkingSpot", false)
                val pin = ParkedVehiclePin(
                    vehicleId = vehicleId,
                    lat = lat,
                    lon = lon,
                    entryBearingDeg = bearing,
                    savedAtMs = savedAtMs,
                    isAtHomeGarage = isAtHomeGarage,
                    altitudeMeters = altitudeMeters,
                    isNoGpsParkingSpot = isNoGpsParkingSpot
                ).normalized()
                if (pin.isValid()) {
                    result[pin.vehicleId] = pin
                }
            }
            result
        }.getOrElse { emptyMap() }
    }
}

/**
 * Per-vehicle configuration profile storing ONLY vehicle-specific preferences
 * (avatar appearance, EV telemetry thresholds, and instrument cluster telemetry preference).
 *
 * Explicitly excludes radar detector MAC addresses or last-connected detector state so
 * detector presence remains 100% ephemeral per driving session.
 */
data class VehicleProfile(
    val id: String,
    val displayName: String,
    val avatarModel: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
    val paintColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
    val stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE,
    val clusterTelemetryMode: ClusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
    val bluetoothAddress: String? = null,
    val bluetoothName: String? = null,
    val carMake: String? = null,
    val carModel: String? = null,
    val carYear: Int? = null,
    val isBuiltInPreset: Boolean = false,
    val mustangBodyStyle: MustangBodyStyle = MustangBodyStyle.FASTBACK,
    val convertibleSoftTopColor: ConvertibleSoftTopColor = ConvertibleSoftTopColor.BLACK,
    val convertibleInteriorColor: ConvertibleInteriorColor = ConvertibleInteriorColor.defaultForModel(avatarModel),
    val convertibleRoofMode: ConvertibleRoofMode = ConvertibleRoofMode.AUTO_WEATHER,
    val convertibleMinTempF: Int = VehicleAvatarAppearance.DEFAULT_CONVERTIBLE_MIN_TEMP_F,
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
    val reactiveBrakeLightsEnabled: Boolean = VehicleAvatarAppearance.DEFAULT_REACTIVE_BRAKE_LIGHTS_ENABLED,
    val reactiveAlertHaloMode: ReactiveAlertHaloMode = ReactiveAlertHaloMode.OFF,
    val reactiveSlipstreamEnabled: Boolean = VehicleAvatarAppearance.DEFAULT_REACTIVE_SLIPSTREAM_ENABLED,
    val reactiveSlipstreamMinMph: Int = VehicleAvatarAppearance.DEFAULT_REACTIVE_SLIPSTREAM_MIN_MPH,
    val hasCustomName: Boolean = false,
    val isRentalGuest: Boolean = false,
    val mapIconScale: Float = defaultMapIconScaleForModel(avatarModel),
    val hazardIconScale: Float = DEFAULT_HAZARD_ICON_SCALE,
    val sortOrder: Int = 0,
    val lastConnectedAtMs: Long = 0L,
    val lastDetectorUsed: String? = null,
    val associatedDetectorAddress: String? = null,
    val isElectricVehicle: Boolean? = null,
    val evAmberRangeMiles: Int = EvVehicleConfig.DEFAULT_AMBER_RANGE_MILES,
    val evRedRangeMiles: Int = EvVehicleConfig.DEFAULT_RED_RANGE_MILES,
    val evUsableBatteryKwh: Double? = null,
    val evBaselineMiPerKwh: Double = EvVehicleConfig.DEFAULT_BASELINE_MI_PER_KWH,
    val evRollingMilesPerPercent: Double? = null,
    val lastKnownEvBatteryPercent: Float? = null,
    val lastKnownEvBatteryUpdatedAtMs: Long = 0L,
    val evEfficiencyUnit: EvEfficiencyUnit? = null,
    val homeGarageParkingOrientation: HomeGarageParkingOrientation = HomeGarageParkingOrientation.NOSE_IN_FORWARD,
    val homeGarageOrientationPrompted: Boolean = false,
    val aaDisplayShapeOverride: AaDisplayShapeOverride = AaDisplayShapeOverride.AUTO,
    val aaSessionBarMode: AaSessionBarMode = AaSessionBarMode.AUTO,
    val aaRightControlsLayout: AaRightControlsLayout = AaRightControlsLayout.AUTO,
    val aaTopTrimDp: Int = 0,
    val aaLeftTrimDp: Int = 0,
    val aaRightTrimDp: Int = 0,
    val aaBottomTrimDp: Int = 0,
    val aaDialogOffsetXDp: Int = 0,
    val aaDialogOffsetYDp: Int = 0,
    val aaAutoWingConfirmed: Boolean = false,
    val aaCarVerticalAnchorPct: Int = 68
) {
    fun resolvedEvEfficiencyUnit(useMetricUnits: Boolean): EvEfficiencyUnit =
        EvEfficiencyUnit.resolve(evEfficiencyUnit, useMetricUnits)

    fun toEvConfig(): EvVehicleConfig = EvVehicleConfig(
        isElectricVehicle = isElectricVehicle,
        evAmberRangeMiles = evAmberRangeMiles,
        evRedRangeMiles = evRedRangeMiles,
        evUsableBatteryKwh = evUsableBatteryKwh,
        evBaselineMiPerKwh = evBaselineMiPerKwh
    ).normalized()

    fun withEvConfig(config: EvVehicleConfig): VehicleProfile {
        val norm = config.normalized()
        return copy(
            isElectricVehicle = norm.isElectricVehicle,
            evAmberRangeMiles = norm.evAmberRangeMiles,
            evRedRangeMiles = norm.evRedRangeMiles,
            evUsableBatteryKwh = norm.evUsableBatteryKwh,
            evBaselineMiPerKwh = norm.evBaselineMiPerKwh
        )
    }

    fun toAaDisplayConfig(): AaVehicleDisplayConfig = AaVehicleDisplayConfig(
        shapeOverride = aaDisplayShapeOverride,
        sessionBarMode = aaSessionBarMode,
        rightControlsLayout = aaRightControlsLayout,
        topTrimDp = aaTopTrimDp,
        leftTrimDp = aaLeftTrimDp,
        rightTrimDp = aaRightTrimDp,
        bottomTrimDp = aaBottomTrimDp,
        dialogOffsetXDp = aaDialogOffsetXDp,
        dialogOffsetYDp = aaDialogOffsetYDp,
        autoWingConfirmed = aaAutoWingConfirmed,
        carVerticalAnchorPct = aaCarVerticalAnchorPct
    ).normalized()

    fun withAaDisplayConfig(config: AaVehicleDisplayConfig): VehicleProfile {
        val norm = config.normalized()
        return copy(
            aaDisplayShapeOverride = norm.shapeOverride,
            aaSessionBarMode = norm.sessionBarMode,
            aaRightControlsLayout = norm.rightControlsLayout,
            aaTopTrimDp = norm.topTrimDp,
            aaLeftTrimDp = norm.leftTrimDp,
            aaRightTrimDp = norm.rightTrimDp,
            aaBottomTrimDp = norm.bottomTrimDp,
            aaDialogOffsetXDp = norm.dialogOffsetXDp,
            aaDialogOffsetYDp = norm.dialogOffsetYDp,
            aaAutoWingConfirmed = norm.autoWingConfirmed,
            aaCarVerticalAnchorPct = norm.carVerticalAnchorPct
        )
    }

    /**
     * Resolves whether this vehicle profile should be treated as electric:
     * 1. Explicit user override ([isElectricVehicle] = `true` / `false`)
     * 2. Live Android Auto CarHardware `ENERGY_PROFILE` signal ([carHardwareIsElectric])
     * 3. Known EV avatar model preset (`MACH_E`, `LUCID_AIR`, `CROSSOVER_CUV`)
     */
    fun isResolvedElectricVehicle(carHardwareIsElectric: Boolean? = null): Boolean =
        toEvConfig().isResolvedElectric(
            avatarModel = avatarModel,
            carHardwareIsElectric = carHardwareIsElectric
        )

    fun resolvedEvUsableBatteryKwh(): Double? =
        toEvConfig().resolvedUsableBatteryKwh(avatarModel)

    /** Alias for `flexRoofRails` (`NONE` | `BLACK` | `SILVER`). */
    val roofRails: VehicleRoofRails
        get() = flexRoofRails

    /** Alias for `convertibleRoofMode` (`AUTO_WEATHER` | `OPEN` | `CLOSED`). */
    val roofMode: ConvertibleRoofMode
        get() = convertibleRoofMode

    /** Alias for `convertibleMinTempF` (45°F–80°F, default 56°F). */
    val openRoofMinTempF: Int
        get() = convertibleMinTempF.coerceIn(
            VehicleAvatarAppearance.MIN_CONVERTIBLE_TEMP_F,
            VehicleAvatarAppearance.MAX_CONVERTIBLE_TEMP_F
        )

    /** Alias for `convertibleSoftTopColor`. */
    val softTopColor: ConvertibleSoftTopColor
        get() = convertibleSoftTopColor

    /** Alias for `convertibleInteriorColor` (`BLACK` | `CORAL_RED` | `TAN`). */
    val interiorColor: ConvertibleInteriorColor
        get() = convertibleInteriorColor

    /** Alias for `effectiveStripeStyle` (None + Gold, Blue, White, Black, Red, Silver, Custom). */
    val stripeColor: VehicleStripeStyle
        get() = effectiveStripeStyle

    val normalizedCustomBodyColorHex: String?
        get() = CustomColorHexUtils.normalizeHex(customBodyColorHex)

    val normalizedCustomStripeColorHex: String?
        get() = if (avatarModel.supportsStripes) {
            CustomColorHexUtils.normalizeHex(customStripeColorHex)
        } else {
            null
        }

    val effectiveStripeStyle: VehicleStripeStyle
        get() = if (!avatarModel.supportsStripes) {
            VehicleStripeStyle.NONE
        } else if (stripeStyle == VehicleStripeStyle.CUSTOM || normalizedCustomStripeColorHex != null) {
            VehicleStripeStyle.CUSTOM
        } else {
            VehicleStripeStyle.normalizeForModel(avatarModel, stripeStyle)
        }

    val effectivePaintColor: VehiclePaintColor
        get() = if (paintColor == VehiclePaintColor.CUSTOM || normalizedCustomBodyColorHex != null) {
            VehiclePaintColor.CUSTOM
        } else {
            ModelPaintCatalog.normalizePaintForModel(avatarModel, paintColor)
        }

    val isStandaloneDefault: Boolean
        get() = id == DEFAULT_STANDALONE_ID

    val isGaragePinned: Boolean
        get() = !isRentalGuest

    /**
     * True when this profile uses the archetype/model default name (rather than a user-authored
     * custom nickname), so changing the body/model updates [displayName] automatically.
     */
    val usesArchetypeDefaultName: Boolean
        get() = !isStandaloneDefault && (
            !hasCustomName || isAutoGeneratedOrArchetypeName(displayName, bluetoothName)
            )

    fun effectiveMapIconScale(): Float = normalizeMapIconScale(mapIconScale, avatarModel)

    fun effectiveHazardIconScale(): Float = normalizeHazardIconScale(hazardIconScale)

    fun isGuestExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!isRentalGuest || lastConnectedAtMs <= 0L) return false
        return (nowMs - lastConnectedAtMs) >= GUEST_AUTO_PRUNE_MS
    }

    fun guestDaysRemaining(nowMs: Long = System.currentTimeMillis()): Int? {
        if (!isRentalGuest) return null
        if (lastConnectedAtMs <= 0L) return GUEST_AUTO_PRUNE_DAYS
        val elapsedMs = (nowMs - lastConnectedAtMs).coerceAtLeast(0L)
        val remainingMs = (GUEST_AUTO_PRUNE_MS - elapsedMs).coerceAtLeast(0L)
        return ((remainingMs + ONE_DAY_MS - 1L) / ONE_DAY_MS).toInt().coerceIn(0, GUEST_AUTO_PRUNE_DAYS)
    }

    fun toAvatarAppearance(): VehicleAvatarAppearance = VehicleAvatarAppearance(
        model = avatarModel,
        paintColor = paintColor,
        stripeStyle = stripeStyle,
        mustangBodyStyle = mustangBodyStyle,
        convertibleSoftTopColor = convertibleSoftTopColor,
        convertibleInteriorColor = convertibleInteriorColor,
        convertibleRoofMode = convertibleRoofMode,
        convertibleMinTempF = convertibleMinTempF,
        flexRoofFinish = flexRoofFinish,
        flexRoofRails = flexRoofRails,
        lucidRoofStyle = lucidRoofStyle,
        lucidRoofArchTrim = lucidRoofArchTrim,
        mysteryVehicleVariant = mysteryVehicleVariant,
        mysteryTestAnimationsEnabled = mysteryTestAnimationsEnabled,
        genericRoofStyle = genericRoofStyle,
        sunroofPanelType = sunroofPanelType,
        roofCargoBoxStyle = roofCargoBoxStyle,
        headlightTemp = headlightTemp,
        pickupCabStyle = pickupCabStyle,
        pickupBedLength = pickupBedLength,
        specialModEnabled = specialModEnabled,
        riderHelmetColor = riderHelmetColor,
        customBodyColorHex = normalizedCustomBodyColorHex,
        customStripeColorHex = normalizedCustomStripeColorHex,
        paintFinish = paintFinish,
        reactiveBrakeLightsEnabled = reactiveBrakeLightsEnabled,
        reactiveAlertHaloMode = reactiveAlertHaloMode,
        reactiveSlipstreamEnabled = reactiveSlipstreamEnabled,
        reactiveSlipstreamMinMph = VehicleAvatarAppearance.normalizeSlipstreamMinMph(reactiveSlipstreamMinMph)
    ).normalized()

    fun withAvatarAppearance(appearance: VehicleAvatarAppearance): VehicleProfile {
        val norm = appearance.normalized()
        val modelChanged = norm.model != avatarModel
        val mysteryVariantChanged = norm.model == VehicleAvatarModel.MYSTERY &&
            norm.mysteryVehicleVariant != mysteryVehicleVariant
        val shouldSyncDefaultName = (modelChanged || mysteryVariantChanged || displayName.isBlank()) &&
            usesArchetypeDefaultName
        val nextDisplayName = if (shouldSyncDefaultName) {
            defaultDisplayNameForModel(norm.model, norm.mysteryVehicleVariant)
        } else {
            displayName.trim().ifEmpty {
                defaultDisplayNameForModel(norm.model, norm.mysteryVehicleVariant)
            }
        }
        return copy(
            displayName = nextDisplayName,
            avatarModel = norm.model,
            paintColor = norm.paintColor,
            stripeStyle = norm.stripeStyle,
            mustangBodyStyle = norm.mustangBodyStyle,
            convertibleSoftTopColor = norm.convertibleSoftTopColor,
            convertibleInteriorColor = norm.convertibleInteriorColor,
            convertibleRoofMode = norm.convertibleRoofMode,
            convertibleMinTempF = norm.convertibleMinTempF,
            flexRoofFinish = norm.flexRoofFinish,
            flexRoofRails = norm.flexRoofRails,
            lucidRoofStyle = norm.lucidRoofStyle,
            lucidRoofArchTrim = norm.lucidRoofArchTrim,
            mysteryVehicleVariant = norm.mysteryVehicleVariant,
            mysteryTestAnimationsEnabled = norm.mysteryTestAnimationsEnabled,
            genericRoofStyle = norm.genericRoofStyle,
            sunroofPanelType = norm.sunroofPanelType,
            roofCargoBoxStyle = norm.roofCargoBoxStyle,
            headlightTemp = norm.headlightTemp,
            pickupCabStyle = norm.pickupCabStyle,
            pickupBedLength = norm.pickupBedLength,
            specialModEnabled = norm.specialModEnabled,
            riderHelmetColor = norm.riderHelmetColor,
            customBodyColorHex = norm.customBodyColorHex,
            customStripeColorHex = norm.customStripeColorHex,
            paintFinish = norm.paintFinish,
            reactiveBrakeLightsEnabled = norm.reactiveBrakeLightsEnabled,
            reactiveAlertHaloMode = norm.reactiveAlertHaloMode,
            reactiveSlipstreamEnabled = norm.reactiveSlipstreamEnabled,
            reactiveSlipstreamMinMph = norm.clampedReactiveSlipstreamMinMph
        )
    }

    /**
     * Applies a user name edit from the Garage name input field:
     * - If [rawName] is blank/cleared, falls back immediately to the selected archetype/model
     *   display name and resets [hasCustomName] to `false` so subsequent body/model changes
     *   continue updating the default name automatically.
     * - If [rawName] matches an archetype/model default name, keeps [hasCustomName] `false`.
     * - Otherwise stores the trimmed custom name and marks [hasCustomName] `true`.
     */
    fun withEditedDisplayName(rawName: String): VehicleProfile {
        val trimmed = rawName.trim()
        val fallbackName = if (isStandaloneDefault) {
            DEFAULT_STANDALONE_LABEL
        } else {
            defaultDisplayNameForModel(avatarModel, mysteryVehicleVariant)
        }
        if (trimmed.isEmpty()) {
            return copy(
                displayName = fallbackName,
                hasCustomName = false
            )
        }
        val isDefaultArchetypeLabel = isAutoGeneratedOrArchetypeName(trimmed, bluetoothName = null)
        return copy(
            displayName = trimmed,
            hasCustomName = !isDefaultArchetypeLabel
        )
    }

    /**
     * Selectable preset vehicle template offered in the Garage "Add Vehicle" picker
     * without pre-populating the fresh-install Garage.
     */
    data class PresetTemplate(
        val presetId: String,
        val title: String,
        val subtitle: String,
        val factory: () -> VehicleProfile
    )

    companion object {
        const val DEFAULT_STANDALONE_ID = "default_standalone"
        const val DEFAULT_STANDALONE_LABEL = "Default / Standalone"
        const val PRESET_MACH_E_ID = "preset_mustang_mach_e"
        const val PRESET_MUSTANG_ID = "preset_ford_mustang"
        const val PRESET_FORD_FLEX_ID = "preset_2018_ford_flex"
        const val PRESET_BMW_E93_ID = "preset_bmw_e93"
        const val PRESET_LUCID_AIR_ID = "preset_lucid_air"

        private val LEGACY_AUTO_VEHICLE_NAME_REGEX = Regex("^My Vehicle\\s+\\d+$", RegexOption.IGNORE_CASE)

        private val KNOWN_ARCHETYPE_DEFAULT_NAMES: Set<String> by lazy {
            buildSet {
                VehicleAvatarModel.entries.forEach { model ->
                    add(model.displayName.lowercase(Locale.US))
                    add(model.shortName.lowercase(Locale.US))
                }
                MysteryVehicleVariant.entries.forEach { variant ->
                    add(variant.displayName.lowercase(Locale.US))
                    add(variant.shortLabel.lowercase(Locale.US))
                }
                add("generic sedan")
                add("generic suv")
                add("generic pickup truck")
                add("generic pickup")
                add("mustang mach-e")
                add("2018 ford flex")
                add("ford mustang fastback")
                add("ford mustang convertible")
            }
        }

        fun defaultDisplayNameForModel(
            model: VehicleAvatarModel,
            mysteryVariant: MysteryVehicleVariant = MysteryVehicleVariant.BATMOBILE
        ): String = when (model) {
            VehicleAvatarModel.MYSTERY -> mysteryVariant.displayName
            else -> model.displayName
        }

        fun isAutoGeneratedOrArchetypeName(
            name: String?,
            bluetoothName: String? = null
        ): Boolean {
            val clean = name?.trim().orEmpty()
            if (clean.isEmpty()) return true
            if (LEGACY_AUTO_VEHICLE_NAME_REGEX.matches(clean)) return true
            if (clean.lowercase(Locale.US) in KNOWN_ARCHETYPE_DEFAULT_NAMES) return true
            val cleanBt = bluetoothName?.trim().orEmpty()
            if (cleanBt.isNotEmpty() && clean.equals(cleanBt, ignoreCase = true)) return true
            return false
        }

        const val GUEST_AUTO_PRUNE_DAYS: Int = 45
        const val ONE_DAY_MS: Long = 24L * 60L * 60L * 1000L
        const val GUEST_AUTO_PRUNE_MS: Long = GUEST_AUTO_PRUNE_DAYS * ONE_DAY_MS
        const val MAP_ICON_SCALE_STANDARD: Float = 1.0f
        const val MAP_ICON_SCALE_MEDIUM: Float = 1.25f
        const val MAP_ICON_SCALE_LARGE: Float = 1.5f
        const val MAP_ICON_SCALE_XL: Float = 2.0f
        const val MAP_ICON_SCALE_XXL: Float = 2.5f
        val MAP_ICON_SCALE_OPTIONS: List<Float> = listOf(
            MAP_ICON_SCALE_STANDARD,
            MAP_ICON_SCALE_MEDIUM,
            MAP_ICON_SCALE_LARGE,
            MAP_ICON_SCALE_XL,
            MAP_ICON_SCALE_XXL
        )

        fun defaultMapIconScaleForModel(model: VehicleAvatarModel): Float =
            if (model == VehicleAvatarModel.MACH_E) MAP_ICON_SCALE_LARGE else MAP_ICON_SCALE_STANDARD

        fun normalizeMapIconScale(
            raw: Float,
            fallbackModel: VehicleAvatarModel = VehicleAvatarModel.MACH_E
        ): Float {
            if (!raw.isFinite() || raw <= 0f) return defaultMapIconScaleForModel(fallbackModel)
            return MAP_ICON_SCALE_OPTIONS.minByOrNull { kotlin.math.abs(it - raw) }
                ?: defaultMapIconScaleForModel(fallbackModel)
        }

        fun formatMapIconScale(
            raw: Float,
            fallbackModel: VehicleAvatarModel = VehicleAvatarModel.MACH_E
        ): String {
            val norm = normalizeMapIconScale(raw, fallbackModel)
            val hundredths = kotlin.math.round(norm * 100f).toInt()
            return if (hundredths % 25 == 0 && hundredths % 50 != 0) {
                String.format(Locale.US, "%.2fx", norm)
            } else {
                String.format(Locale.US, "%.1fx", norm)
            }
        }

        const val MIN_HAZARD_ICON_SCALE: Float = 1.0f
        const val MAX_HAZARD_ICON_SCALE: Float = 4.0f
        const val HAZARD_ICON_SCALE_STEP: Float = 0.25f
        const val DEFAULT_HAZARD_ICON_SCALE: Float = 2.0f
        val HAZARD_ICON_SCALE_OPTIONS: List<Float> = listOf(
            1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.25f, 2.5f, 2.75f, 3.0f, 3.25f, 3.5f, 3.75f, 4.0f
        )

        fun normalizeHazardIconScale(raw: Float): Float {
            if (!raw.isFinite() || raw <= 0f) return DEFAULT_HAZARD_ICON_SCALE
            val clamped = raw.coerceIn(MIN_HAZARD_ICON_SCALE, MAX_HAZARD_ICON_SCALE)
            val stepped = (kotlin.math.round(clamped / HAZARD_ICON_SCALE_STEP) * HAZARD_ICON_SCALE_STEP)
                .coerceIn(MIN_HAZARD_ICON_SCALE, MAX_HAZARD_ICON_SCALE)
            return HAZARD_ICON_SCALE_OPTIONS.minByOrNull { kotlin.math.abs(it - stepped) } ?: stepped
        }

        fun formatHazardIconScale(raw: Float): String {
            val norm = normalizeHazardIconScale(raw)
            val hundredths = kotlin.math.round(norm * 100f).toInt()
            return if (hundredths % 25 == 0 && hundredths % 50 != 0) {
                String.format(Locale.US, "%.2fx", norm)
            } else {
                String.format(Locale.US, "%.1fx", norm)
            }
        }

        val BUILT_IN_PRESET_IDS: Set<String> = setOf(
            DEFAULT_STANDALONE_ID,
            PRESET_MACH_E_ID,
            PRESET_MUSTANG_ID,
            PRESET_FORD_FLEX_ID,
            PRESET_BMW_E93_ID,
            PRESET_LUCID_AIR_ID
        )

        fun defaultStandalone(
            avatarModel: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
            paintColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
            stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE,
            clusterTelemetryMode: ClusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP
        ): VehicleProfile = VehicleProfile(
            id = DEFAULT_STANDALONE_ID,
            displayName = DEFAULT_STANDALONE_LABEL,
            avatarModel = avatarModel,
            paintColor = paintColor,
            stripeStyle = VehicleStripeStyle.normalizeForModel(avatarModel, stripeStyle),
            clusterTelemetryMode = clusterTelemetryMode,
            isBuiltInPreset = true,
            hasCustomName = true,
            mapIconScale = defaultMapIconScaleForModel(avatarModel),
            sortOrder = 0
        )

        fun presetMachE(
            paintColor: VehiclePaintColor = VehiclePaintColor.VAPOR_BLUE,
            stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE,
            paintFinish: PaintFinish = PaintFinish.METALLIC
        ): VehicleProfile = VehicleProfile(
            id = PRESET_MACH_E_ID,
            displayName = "Mustang Mach-E",
            avatarModel = VehicleAvatarModel.MACH_E,
            paintColor = paintColor,
            stripeStyle = VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.MACH_E, stripeStyle),
            paintFinish = paintFinish,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            carMake = "Ford",
            carModel = "Mustang Mach-E",
            isBuiltInPreset = true,
            hasCustomName = false,
            mapIconScale = MAP_ICON_SCALE_LARGE,
            sortOrder = 0
        )

        fun presetMustang(
            paintColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
            stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE
        ): VehicleProfile = VehicleProfile(
            id = PRESET_MUSTANG_ID,
            displayName = "Ford Mustang",
            avatarModel = VehicleAvatarModel.MUSTANG,
            paintColor = paintColor,
            stripeStyle = VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.MUSTANG, stripeStyle),
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            carMake = "Ford",
            carModel = "Mustang",
            isBuiltInPreset = true,
            hasCustomName = false,
            mapIconScale = MAP_ICON_SCALE_STANDARD,
            sortOrder = 2
        )

        fun presetFordFlex(
            paintColor: VehiclePaintColor = VehiclePaintColor.CARBONIZED_GRAY
        ): VehicleProfile = VehicleProfile(
            id = PRESET_FORD_FLEX_ID,
            displayName = "2018 Ford Flex",
            avatarModel = VehicleAvatarModel.FLEX,
            paintColor = paintColor,
            stripeStyle = VehicleStripeStyle.NONE,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            carMake = "Ford",
            carModel = "Flex",
            carYear = 2018,
            isBuiltInPreset = true,
            hasCustomName = false,
            mapIconScale = MAP_ICON_SCALE_STANDARD,
            sortOrder = 3
        )

        fun presetBmwE93(
            paintColor: VehiclePaintColor = VehiclePaintColor.ICONIC_SILVER
        ): VehicleProfile = VehicleProfile(
            id = PRESET_BMW_E93_ID,
            displayName = "BMW E93",
            avatarModel = VehicleAvatarModel.BMW_E93,
            paintColor = paintColor,
            stripeStyle = VehicleStripeStyle.NONE,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            carMake = "BMW",
            carModel = "335i E93",
            convertibleInteriorColor = ConvertibleInteriorColor.defaultForModel(VehicleAvatarModel.BMW_E93),
            isBuiltInPreset = true,
            hasCustomName = false,
            mapIconScale = MAP_ICON_SCALE_STANDARD,
            sortOrder = 4
        )

        fun presetLucidAir(
            paintColor: VehiclePaintColor = VehiclePaintColor.OXFORD_WHITE
        ): VehicleProfile = VehicleProfile(
            id = PRESET_LUCID_AIR_ID,
            displayName = "Lucid Air",
            avatarModel = VehicleAvatarModel.LUCID_AIR,
            paintColor = ModelPaintCatalog.normalizePaintForModel(VehicleAvatarModel.LUCID_AIR, paintColor),
            stripeStyle = VehicleStripeStyle.NONE,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            carMake = "Lucid",
            carModel = "Air",
            isBuiltInPreset = true,
            hasCustomName = false,
            mapIconScale = MAP_ICON_SCALE_STANDARD,
            sortOrder = 5
        )

        val ADD_VEHICLE_PRESET_TEMPLATES: List<PresetTemplate> = listOf(
            PresetTemplate(
                presetId = PRESET_MACH_E_ID,
                title = "Mustang Mach-E",
                subtitle = "Vapor Blue • 1.5x Map Scale",
                factory = { presetMachE() }
            ),
            PresetTemplate(
                presetId = PRESET_MUSTANG_ID,
                title = "Ford Mustang",
                subtitle = "Velocity Blue • Fastback / Convertible",
                factory = { presetMustang() }
            ),
            PresetTemplate(
                presetId = PRESET_FORD_FLEX_ID,
                title = "2018 Ford Flex",
                subtitle = "Carbonized Gray • Vista Roof",
                factory = { presetFordFlex() }
            ),
            PresetTemplate(
                presetId = PRESET_BMW_E93_ID,
                title = "BMW E93",
                subtitle = "Titanium Silver • Hardtop Convertible",
                factory = { presetBmwE93() }
            ),
            PresetTemplate(
                presetId = PRESET_LUCID_AIR_ID,
                title = "Lucid Air",
                subtitle = "Stellar White • Glass Canopy",
                factory = { presetLucidAir() }
            )
        )

        fun createPresetById(presetId: String): VehicleProfile? =
            ADD_VEHICLE_PRESET_TEMPLATES.firstOrNull { it.presetId == presetId }?.factory?.invoke()
    }
}

/**
 * Pure deterministic classifier for vehicle auto-detection and cluster emission mode resolution.
 * Every vehicle runs [EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP] (1 Hz continuous stream).
 */
object VehicleProfileClassifier {

    /** Android BluetoothClass.Device.Major.WEARABLE (0x0700). */
    const val BLUETOOTH_MAJOR_CLASS_WEARABLE: Int = 0x0700

    private val WEARABLE_NAME_KEYWORDS: List<String> = listOf(
        "watch",
        "galaxy watch",
        "pixel watch",
        "apple watch",
        "garmin",
        "fitbit",
        "wear os",
        "wearos",
        "smartwatch",
        "amazfit",
        "ticwatch",
        "whoop",
        "oura",
        "mi band",
        "galaxy fit"
    )

    fun isWearableOrWatchName(name: String?): Boolean {
        val clean = name?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return false
        return WEARABLE_NAME_KEYWORDS.any { keyword -> clean.contains(keyword) }
    }

    fun isWearableDevice(
        majorDeviceClass: Int?,
        deviceName: String?
    ): Boolean {
        if (majorDeviceClass == BLUETOOTH_MAJOR_CLASS_WEARABLE) return true
        return isWearableOrWatchName(deviceName)
    }

    fun isWatchVehicleProfile(profile: VehicleProfile): Boolean {
        if (profile.id in VehicleProfile.BUILT_IN_PRESET_IDS) return false
        return isWearableOrWatchName(profile.displayName) ||
            isWearableOrWatchName(profile.bluetoothName) ||
            isWearableOrWatchName(profile.carModel)
    }

    fun isWhitelistedBluetoothMac(
        macAddress: String?,
        profiles: Map<String, VehicleProfile>
    ): Boolean {
        val cleanMac = macAddress?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return false
        return profiles.values.any {
            !isWatchVehicleProfile(it) && it.bluetoothAddress?.equals(cleanMac, ignoreCase = true) == true
        }
    }

    private fun combinedTokens(
        profile: VehicleProfile?,
        identity: VehicleIdentity?
    ): String {
        return listOfNotNull(
            identity?.carMake,
            identity?.carModel,
            identity?.carYear?.toString(),
            identity?.bluetoothName,
            profile?.carMake,
            profile?.carModel,
            profile?.carYear?.toString(),
            profile?.bluetoothName,
            profile?.displayName
        ).joinToString(" ").lowercase(Locale.US)
    }

    fun isMustangMachEOrSync4(
        profile: VehicleProfile? = null,
        identity: VehicleIdentity? = null
    ): Boolean {
        val text = combinedTokens(profile, identity)
        if (text.contains("mach-e") || text.contains("mach e") || text.contains("mache")) return true
        if (text.contains("sync 4") || text.contains("sync4")) return true
        if (profile?.id == VehicleProfile.PRESET_MACH_E_ID) return true
        if (identity == null && profile?.isStandaloneDefault == false && profile.avatarModel == VehicleAvatarModel.MACH_E) {
            return true
        }
        return false
    }

    fun isFordFlexOrSync3(
        profile: VehicleProfile? = null,
        identity: VehicleIdentity? = null
    ): Boolean {
        val text = combinedTokens(profile, identity)
        if (text.contains("flex")) return true
        if (text.contains("sync 3") || text.contains("sync3")) return true
        if (profile?.id == VehicleProfile.PRESET_FORD_FLEX_ID) return true
        if (profile?.avatarModel == VehicleAvatarModel.FLEX) return true
        return false
    }

    fun resolveEffectiveClusterMode(
        telemetryMode: ClusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
        profile: VehicleProfile? = null,
        identity: VehicleIdentity? = null
    ): EffectiveClusterEmissionMode {
        return EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP
    }

    /**
     * Recognizes the 5 family garage vehicles from Bluetooth HFP / Android Auto CarInfo tokens.
     * Returns null for any unrecognized rental or guest vehicle so it is automatically isolated
     * into a dedicated Rental/Guest profile without ever overwriting a family vehicle profile.
     */
    fun recognizeFamilyVehicleModel(identity: VehicleIdentity): VehicleAvatarModel? {
        val text = combinedTokens(profile = null, identity = identity)
        if (text.isBlank()) return null
        return when {
            text.contains("mach-e") || text.contains("mach e") || text.contains("mache") ||
                text.contains("sync 4") || text.contains("sync4") -> VehicleAvatarModel.MACH_E
            text.contains("flex") || text.contains("sync 3") || text.contains("sync3") ->
                VehicleAvatarModel.FLEX
            text.contains("mustang") -> VehicleAvatarModel.MUSTANG
            text.contains("e93") || text.contains("bmw") -> VehicleAvatarModel.BMW_E93
            text.contains("lucid") -> VehicleAvatarModel.LUCID_AIR
            else -> null
        }
    }

    fun suggestAvatarModel(identity: VehicleIdentity): VehicleAvatarModel {
        return recognizeFamilyVehicleModel(identity) ?: VehicleAvatarModel.SEDAN
    }

    /**
     * Resolves a connected [VehicleIdentity] against the saved [profiles] map:
     * 1. Exact key match (BT HFP MAC -> BT name -> CarInfo slug)
     * 2. Matching Bluetooth MAC on any saved profile (including bound built-in presets)
     * 3. Matching Bluetooth name on any non-standalone saved profile
     * 4. Matching one of the 5 family vehicles (Mach-E, Mustang, Ford Flex, BMW E93, Lucid Air):
     *    binds to an existing unbound family preset/profile or creates a dedicated family profile
     * 5. Otherwise (unrecognized rental/guest vehicle): automatically creates a dedicated profile
     *    keyed to that vehicle's CarInfo/Bluetooth ID defaulting to Sedan + Continuous
     *    Full-Trip cluster telemetry (`isRentalGuest = true`) without overwriting any family profile.
     *    New vehicles default their `displayName` to the selected archetype/model display name
     *    (never raw Bluetooth device names), while keeping the paired Bluetooth device name in
     *    `bluetoothName` binding metadata only.
     */
    private const val RECONNECT_STAMP_MIN_INTERVAL_MS = 60_000L

    fun matchOrCreateProfile(
        identity: VehicleIdentity,
        profiles: Map<String, VehicleProfile>,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<VehicleProfile, Boolean> {
        if (!identity.hasVehicleSignal) {
            val standalone = profiles[VehicleProfile.DEFAULT_STANDALONE_ID]
                ?: profiles.values.firstOrNull()
                ?: VehicleProfile.defaultStandalone()
            return standalone to false
        }

        val key = identity.toProfileKey()
        val exact = profiles[key]
        if (exact != null) {
            val enriched = enrichMetadataAndStampConnection(exact, identity, nowMs)
            return enriched to (enriched != exact)
        }

        val cleanMac = identity.bluetoothAddress?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
        if (cleanMac != null) {
            val byMac = profiles.values.firstOrNull {
                it.bluetoothAddress?.equals(cleanMac, ignoreCase = true) == true
            }
            if (byMac != null) {
                val enriched = enrichMetadataAndStampConnection(byMac, identity, nowMs)
                return enriched to (enriched != byMac)
            }
        }

        val cleanBtName = identity.bluetoothName?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanBtName != null) {
            val byName = profiles.values.firstOrNull {
                !it.isStandaloneDefault && it.bluetoothName?.equals(cleanBtName, ignoreCase = true) == true
            }
            if (byName != null) {
                val enriched = enrichMetadataAndStampConnection(byName, identity, nowMs)
                return enriched to (enriched != byName)
            }
        }

        // Bind to recognized family vehicle preset / existing unbound family profile
        val familyModel = recognizeFamilyVehicleModel(identity)
        if (familyModel != null) {
            val matchingPresetId = when (familyModel) {
                VehicleAvatarModel.MACH_E -> VehicleProfile.PRESET_MACH_E_ID
                VehicleAvatarModel.MUSTANG -> VehicleProfile.PRESET_MUSTANG_ID
                VehicleAvatarModel.FLEX -> VehicleProfile.PRESET_FORD_FLEX_ID
                VehicleAvatarModel.BMW_E93 -> VehicleProfile.PRESET_BMW_E93_ID
                VehicleAvatarModel.LUCID_AIR -> VehicleProfile.PRESET_LUCID_AIR_ID
                else -> null
            }
            if (matchingPresetId != null) {
                val preset = profiles[matchingPresetId]
                if (preset != null && (preset.bluetoothAddress.isNullOrBlank() || preset.bluetoothAddress.equals(cleanMac, ignoreCase = true))) {
                    val bound = enrichMetadataAndStampConnection(preset, identity, nowMs)
                    return bound to true
                }
            }
            // Match any previously saved unbound non-rental family profile of the same model (Mustang, BMW E93, Lucid Air)
            val savedUnboundFamily = profiles.values.firstOrNull { existing ->
                !existing.isStandaloneDefault &&
                    !existing.isRentalGuest &&
                    existing.avatarModel == familyModel &&
                    (existing.bluetoothAddress.isNullOrBlank() || existing.bluetoothAddress.equals(cleanMac, ignoreCase = true))
            }
            if (savedUnboundFamily != null) {
                val bound = enrichMetadataAndStampConnection(savedUnboundFamily, identity, nowMs)
                return bound to true
            }

            val defaultFamilyPaint = when (familyModel) {
                VehicleAvatarModel.FLEX -> VehiclePaintColor.CARBONIZED_GRAY
                VehicleAvatarModel.BMW_E93 -> VehiclePaintColor.ICONIC_SILVER
                VehicleAvatarModel.LUCID_AIR -> VehiclePaintColor.OXFORD_WHITE
                else -> VehiclePaintColor.VELOCITY_BLUE
            }
            val nextGarageOrder = nextSortOrderForSection(profiles.values, isGuestSection = false)
            val createdFamily = VehicleProfile(
                id = key,
                displayName = VehicleProfile.defaultDisplayNameForModel(familyModel),
                avatarModel = familyModel,
                paintColor = ModelPaintCatalog.normalizePaintForModel(familyModel, defaultFamilyPaint),
                stripeStyle = VehicleStripeStyle.NONE,
                clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
                bluetoothAddress = cleanMac,
                bluetoothName = cleanBtName,
                carMake = identity.carMake?.trim()?.takeIf { it.isNotEmpty() },
                carModel = identity.carModel?.trim()?.takeIf { it.isNotEmpty() },
                carYear = identity.carYear?.takeIf { it > 1990 },
                isBuiltInPreset = false,
                hasCustomName = false,
                isRentalGuest = false,
                mapIconScale = VehicleProfile.defaultMapIconScaleForModel(familyModel),
                sortOrder = nextGarageOrder,
                lastConnectedAtMs = nowMs
            )
            return createdFamily to true
        }

        // Unrecognized vehicle -> Auto-create dedicated Rental / Guest profile keyed to CarInfo/Bluetooth ID
        // Defaults to Sedan + Continuous Full-Trip without overwriting any saved family profile.
        // Display name defaults to the archetype display name ("Sedan"), never raw Bluetooth device names.
        val nextGuestOrder = nextSortOrderForSection(profiles.values, isGuestSection = true)
        val defaultGuestModel = VehicleAvatarModel.SEDAN
        val createdRental = VehicleProfile(
            id = key,
            displayName = VehicleProfile.defaultDisplayNameForModel(defaultGuestModel),
            avatarModel = defaultGuestModel,
            paintColor = VehiclePaintColor.ICONIC_SILVER,
            stripeStyle = VehicleStripeStyle.NONE,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            bluetoothAddress = cleanMac,
            bluetoothName = cleanBtName,
            carMake = identity.carMake?.trim()?.takeIf { it.isNotEmpty() },
            carModel = identity.carModel?.trim()?.takeIf { it.isNotEmpty() },
            carYear = identity.carYear?.takeIf { it > 1990 },
            isBuiltInPreset = false,
            hasCustomName = false,
            isRentalGuest = true,
            mapIconScale = VehicleProfile.MAP_ICON_SCALE_STANDARD,
            sortOrder = nextGuestOrder,
            lastConnectedAtMs = nowMs
        )
        return createdRental to true
    }

    /**
     * Strict runtime auto-activation resolver:
     * - Bluetooth devices ONLY auto-activate when their MAC address is explicitly whitelisted
     *   (bound to a saved non-watch vehicle profile). Unwhitelisted Bluetooth devices never
     *   auto-activate or auto-create a vehicle entry.
     * - Wearable/watch identities are always ignored.
     * - When connected via pure Android Auto CarInfo without a Bluetooth MAC, matches an
     *   existing saved profile if available, otherwise stays on Standalone default.
     */
    fun resolveActiveProfileForConnection(
        identity: VehicleIdentity,
        profiles: Map<String, VehicleProfile>,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<VehicleProfile, Boolean> {
        val fallback = profiles[VehicleProfile.DEFAULT_STANDALONE_ID]
            ?: profiles.values.firstOrNull { !isWatchVehicleProfile(it) }
            ?: VehicleProfile.defaultStandalone()

        if (!identity.hasVehicleSignal) {
            return fallback to false
        }
        if (isWearableOrWatchName(identity.bluetoothName) || isWearableOrWatchName(identity.carModel)) {
            return fallback to false
        }

        val cleanMac = identity.bluetoothAddress?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
        if (cleanMac != null) {
            val whitelisted = profiles.values.firstOrNull {
                !isWatchVehicleProfile(it) && it.bluetoothAddress?.equals(cleanMac, ignoreCase = true) == true
            }
            if (whitelisted != null) {
                val enriched = enrichMetadataAndStampConnection(whitelisted, identity, nowMs)
                return enriched to (enriched != whitelisted)
            }
            // MAC is NOT whitelisted -> do not auto-activate or auto-create via Bluetooth
            return fallback to false
        }

        // No Bluetooth MAC: if only a Bluetooth name is present (unwhitelisted), do not auto-activate
        val hasCarInfo = !identity.carMake.isNullOrBlank() || !identity.carModel.isNullOrBlank()
        if (!hasCarInfo) {
            return fallback to false
        }

        // Android Auto CarInfo without BT MAC: match existing saved family/car profile only
        val familyModel = recognizeFamilyVehicleModel(identity)
        if (familyModel != null) {
            val matchingPresetId = when (familyModel) {
                VehicleAvatarModel.MACH_E -> VehicleProfile.PRESET_MACH_E_ID
                VehicleAvatarModel.MUSTANG -> VehicleProfile.PRESET_MUSTANG_ID
                VehicleAvatarModel.FLEX -> VehicleProfile.PRESET_FORD_FLEX_ID
                VehicleAvatarModel.BMW_E93 -> VehicleProfile.PRESET_BMW_E93_ID
                VehicleAvatarModel.LUCID_AIR -> VehicleProfile.PRESET_LUCID_AIR_ID
                else -> null
            }
            val matched = matchingPresetId?.let { profiles[it] }
                ?: profiles.values.firstOrNull {
                    !it.isStandaloneDefault && !isWatchVehicleProfile(it) && it.avatarModel == familyModel
                }
            if (matched != null) {
                val enriched = enrichMetadataAndStampConnection(matched, identity, nowMs)
                return enriched to (enriched != matched)
            }
        }

        return fallback to false
    }

    /**
     * Establishes or updates a Garage vehicle entry from an explicitly chosen Bluetooth device,
     * whitelisting its MAC address and associating any currently connected radar detector.
     *
     * New vehicles default `displayName` to the selected archetype/model display name
     * (e.g., "Sedan"), keeping the paired Bluetooth device name strictly in `bluetoothName`
     * binding metadata only.
     */
    fun establishVehicleFromBluetooth(
        deviceAddress: String,
        deviceName: String,
        profiles: Map<String, VehicleProfile>,
        connectedDetectorName: String? = null,
        connectedDetectorAddress: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): VehicleProfile {
        val cleanMac = deviceAddress.trim().uppercase(Locale.US)
        val cleanName = deviceName.trim().ifEmpty { cleanMac }
        val cleanDetectorName = connectedDetectorName?.trim()?.takeIf { it.isNotEmpty() }
        val cleanDetectorAddr = connectedDetectorAddress?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }

        // 1. Existing profile already bound to this MAC -> refresh metadata & associate detector
        val existingByMac = profiles.values.firstOrNull {
            !isWatchVehicleProfile(it) && it.bluetoothAddress?.equals(cleanMac, ignoreCase = true) == true
        }
        if (existingByMac != null) {
            return existingByMac.copy(
                bluetoothAddress = cleanMac,
                bluetoothName = cleanName,
                lastConnectedAtMs = nowMs,
                lastDetectorUsed = cleanDetectorName ?: existingByMac.lastDetectorUsed,
                associatedDetectorAddress = cleanDetectorAddr ?: existingByMac.associatedDetectorAddress
            )
        }

        // 2. Recognized family vehicle name matching an unbound family preset
        val syntheticIdentity = VehicleIdentity(bluetoothAddress = cleanMac, bluetoothName = cleanName)
        val familyModel = recognizeFamilyVehicleModel(syntheticIdentity)
        if (familyModel != null) {
            val matchingPresetId = when (familyModel) {
                VehicleAvatarModel.MACH_E -> VehicleProfile.PRESET_MACH_E_ID
                VehicleAvatarModel.MUSTANG -> VehicleProfile.PRESET_MUSTANG_ID
                VehicleAvatarModel.FLEX -> VehicleProfile.PRESET_FORD_FLEX_ID
                VehicleAvatarModel.BMW_E93 -> VehicleProfile.PRESET_BMW_E93_ID
                VehicleAvatarModel.LUCID_AIR -> VehicleProfile.PRESET_LUCID_AIR_ID
                else -> null
            }
            val unboundPreset = matchingPresetId?.let { profiles[it] }
                ?.takeIf { it.bluetoothAddress.isNullOrBlank() }
            if (unboundPreset != null) {
                return unboundPreset.copy(
                    bluetoothAddress = cleanMac,
                    bluetoothName = cleanName,
                    isRentalGuest = false,
                    lastConnectedAtMs = nowMs,
                    lastDetectorUsed = cleanDetectorName ?: unboundPreset.lastDetectorUsed,
                    associatedDetectorAddress = cleanDetectorAddr ?: unboundPreset.associatedDetectorAddress
                )
            }
        }

        // 3. Create new permanently pinned Garage vehicle whitelisted to this Bluetooth MAC.
        // Default displayName to the archetype/model display name (never raw Bluetooth device names),
        // keeping the Bluetooth device name strictly in bluetoothName metadata.
        val suggestedModel = familyModel ?: VehicleAvatarModel.SEDAN
        val defaultPaint = when (suggestedModel) {
            VehicleAvatarModel.FLEX -> VehiclePaintColor.CARBONIZED_GRAY
            VehicleAvatarModel.BMW_E93 -> VehiclePaintColor.ICONIC_SILVER
            VehicleAvatarModel.LUCID_AIR -> VehiclePaintColor.OXFORD_WHITE
            else -> VehiclePaintColor.VELOCITY_BLUE
        }
        val nextGarageOrder = nextSortOrderForSection(profiles.values, isGuestSection = false)
        return VehicleProfile(
            id = syntheticIdentity.toProfileKey(),
            displayName = VehicleProfile.defaultDisplayNameForModel(suggestedModel),
            avatarModel = suggestedModel,
            paintColor = ModelPaintCatalog.normalizePaintForModel(suggestedModel, defaultPaint),
            stripeStyle = VehicleStripeStyle.NONE,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            bluetoothAddress = cleanMac,
            bluetoothName = cleanName,
            isBuiltInPreset = false,
            hasCustomName = false,
            isRentalGuest = false,
            mapIconScale = VehicleProfile.defaultMapIconScaleForModel(suggestedModel),
            sortOrder = nextGarageOrder,
            lastConnectedAtMs = nowMs,
            lastDetectorUsed = cleanDetectorName,
            associatedDetectorAddress = cleanDetectorAddr
        )
    }

    private fun enrichMetadataAndStampConnection(
        profile: VehicleProfile,
        identity: VehicleIdentity,
        nowMs: Long
    ): VehicleProfile {
        val nextMac = identity.bluetoothAddress?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
            ?: profile.bluetoothAddress
        val nextBtName = identity.bluetoothName?.trim()?.takeIf { it.isNotEmpty() }
            ?: profile.bluetoothName
        val nextMake = identity.carMake?.trim()?.takeIf { it.isNotEmpty() } ?: profile.carMake
        val nextModel = identity.carModel?.trim()?.takeIf { it.isNotEmpty() } ?: profile.carModel
        val nextYear = identity.carYear?.takeIf { it > 1990 } ?: profile.carYear
        val shouldStampReconnect = profile.lastConnectedAtMs <= 0L ||
            (nowMs - profile.lastConnectedAtMs) >= RECONNECT_STAMP_MIN_INTERVAL_MS
        val nextLastConnected = if (shouldStampReconnect) nowMs else profile.lastConnectedAtMs
        return profile.copy(
            bluetoothAddress = nextMac,
            bluetoothName = nextBtName,
            carMake = nextMake,
            carModel = nextModel,
            carYear = nextYear,
            lastConnectedAtMs = nextLastConnected
        )
    }

    fun nextSortOrderForSection(
        profiles: Collection<VehicleProfile>,
        isGuestSection: Boolean
    ): Int {
        val maxExisting = profiles
            .filter { it.isRentalGuest == isGuestSection }
            .maxOfOrNull { it.sortOrder }
        return if (maxExisting == null) 0 else maxExisting + 1
    }

    fun orderedSectionProfiles(
        profiles: Collection<VehicleProfile>,
        isGuestSection: Boolean
    ): List<VehicleProfile> {
        return profiles
            .withIndex()
            .filter { it.value.isRentalGuest == isGuestSection }
            .sortedWith(compareBy<IndexedValue<VehicleProfile>>({ it.value.sortOrder }, { it.index }))
            .map { it.value }
    }

    /**
     * Shifts [profileId] by one slot (`directionDelta = -1` for up, `+1` for down) strictly
     * within its own section (Garage or Guest). Returns the updated ordered map with contiguous
     * `sortOrder` indices per section.
     */
    fun moveProfileWithinSection(
        profiles: Map<String, VehicleProfile>,
        profileId: String,
        directionDelta: Int
    ): Map<String, VehicleProfile> {
        val target = profiles[profileId] ?: return profiles
        if (directionDelta == 0) return profiles
        val step = if (directionDelta < 0) -1 else 1
        val garage = orderedSectionProfiles(profiles.values, isGuestSection = false).toMutableList()
        val guests = orderedSectionProfiles(profiles.values, isGuestSection = true).toMutableList()
        val list = if (target.isRentalGuest) guests else garage
        val idx = list.indexOfFirst { it.id == profileId }
        if (idx < 0) return profiles
        val swapIdx = idx + step
        if (swapIdx !in list.indices) return profiles
        val moved = list.removeAt(idx)
        list.add(swapIdx, moved)
        return rebuildNormalizedOrderMap(garage, guests)
    }

    /**
     * Moves a vehicle between Garage (pinned permanently) and Guest (45-day auto-prune),
     * placing it at the end of the target section (first-come-first-served) and stamping
     * `lastConnectedAtMs` when moved to Guest so it receives a full 45-day window.
     */
    fun toggleGaragePin(
        profiles: Map<String, VehicleProfile>,
        profileId: String,
        pinToGarage: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, VehicleProfile> {
        val existing = profiles[profileId] ?: return profiles
        val targetIsGuest = !pinToGarage
        if (existing.isRentalGuest == targetIsGuest) return profiles

        val garage = orderedSectionProfiles(profiles.values, isGuestSection = false)
            .filterNot { it.id == profileId }
            .toMutableList()
        val guests = orderedSectionProfiles(profiles.values, isGuestSection = true)
            .filterNot { it.id == profileId }
            .toMutableList()

        val updated = existing.copy(
            isRentalGuest = targetIsGuest,
            lastConnectedAtMs = if (targetIsGuest && existing.lastConnectedAtMs <= 0L) {
                nowMs
            } else {
                existing.lastConnectedAtMs
            }
        )
        if (targetIsGuest) {
            guests.add(updated)
        } else {
            garage.add(updated)
        }
        return rebuildNormalizedOrderMap(garage, guests)
    }

    fun pruneExpiredAndWatchProfiles(
        profiles: Map<String, VehicleProfile>,
        nowMs: Long = System.currentTimeMillis(),
        activeProfileId: String? = null
    ): Map<String, VehicleProfile> {
        val kept = profiles.values.filterNot { profile ->
            isWatchVehicleProfile(profile) || (profile.id != activeProfileId && profile.isGuestExpired(nowMs))
        }
        if (kept.size == profiles.size) return profiles
        val garage = orderedSectionProfiles(kept, isGuestSection = false)
        val guests = orderedSectionProfiles(kept, isGuestSection = true)
        return rebuildNormalizedOrderMap(garage, guests)
    }

    fun pruneExpiredGuestProfiles(
        profiles: Map<String, VehicleProfile>,
        nowMs: Long = System.currentTimeMillis(),
        activeProfileId: String? = null
    ): Map<String, VehicleProfile> = pruneExpiredAndWatchProfiles(profiles, nowMs, activeProfileId)

    private fun rebuildNormalizedOrderMap(
        garage: List<VehicleProfile>,
        guests: List<VehicleProfile>
    ): Map<String, VehicleProfile> {
        val out = LinkedHashMap<String, VehicleProfile>(garage.size + guests.size)
        garage.forEachIndexed { index, profile ->
            out[profile.id] = profile.copy(sortOrder = index)
        }
        guests.forEachIndexed { index, profile ->
            out[profile.id] = profile.copy(sortOrder = index)
        }
        return out
    }

    /**
     * Builds the single-vehicle fresh-install default Garage seed:
     * Mustang Mach-E in Vapor Blue Metallic (active by default on brand-new installs).
     */
    fun freshInstallSeedProfiles(
        legacyModel: VehicleAvatarModel? = null,
        legacyColor: VehiclePaintColor? = null,
        legacyStripe: VehicleStripeStyle? = null
    ): Map<String, VehicleProfile> {
        val useLegacyForMachE = legacyModel == null || legacyModel == VehicleAvatarModel.MACH_E
        val resolvedColor = if (useLegacyForMachE) {
            legacyColor ?: VehiclePaintColor.VAPOR_BLUE
        } else {
            VehiclePaintColor.VAPOR_BLUE
        }
        val resolvedStripe = if (useLegacyForMachE) {
            legacyStripe ?: VehicleStripeStyle.NONE
        } else {
            VehicleStripeStyle.NONE
        }
        val resolvedFinish = if (resolvedColor == VehiclePaintColor.VAPOR_BLUE && legacyColor == null) {
            PaintFinish.METALLIC
        } else {
            PaintFinish.GLOSS
        }
        val machE = VehicleProfile.presetMachE(
            paintColor = resolvedColor,
            stripeStyle = resolvedStripe,
            paintFinish = resolvedFinish
        ).copy(sortOrder = 0)
        return linkedMapOf(machE.id to machE)
    }

    fun ensureBaseProfiles(
        stored: Map<String, VehicleProfile>,
        legacyModel: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
        legacyColor: VehiclePaintColor? = null,
        legacyStripe: VehicleStripeStyle = VehicleStripeStyle.NONE,
        forgottenPresetIds: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        activeProfileId: String? = null,
        isGarageInitialized: Boolean = stored.isNotEmpty() || forgottenPresetIds.isNotEmpty()
    ): Map<String, VehicleProfile> {
        val combined = LinkedHashMap<String, VehicleProfile>()

        // Preserve stored order first, stripping any watch entries and expired Guest profiles.
        // Existing non-empty garages are never wiped, overwritten, or backfilled with extra presets.
        stored.forEach { (id, profile) ->
            if (!isWatchVehicleProfile(profile) && (profile.id == activeProfileId || !profile.isGuestExpired(nowMs))) {
                combined[id] = profile
                    .withEvConfig(profile.toEvConfig())
                    .withAaDisplayConfig(profile.toAaDisplayConfig())
                    .copy(
                        mapIconScale = profile.effectiveMapIconScale(),
                        hazardIconScale = profile.effectiveHazardIconScale()
                    )
            }
        }

        // Seed ONLY the single Vapor Blue Mustang Mach-E when the persisted garage is
        // genuinely uninitialized and empty on a brand-new install.
        if (!isGarageInitialized && combined.isEmpty()) {
            val seeded = freshInstallSeedProfiles(
                legacyModel = legacyModel,
                legacyColor = legacyColor,
                legacyStripe = legacyStripe
            )
            seeded.forEach { (id, profile) ->
                if (id !in forgottenPresetIds) {
                    combined[id] = profile
                }
            }
        }

        // Last-resort safety net so the app always has at least one active vehicle profile
        // even if storage was externally corrupted or cleared to zero profiles.
        if (combined.isEmpty()) {
            val fallback = VehicleProfile.presetMachE(
                paintColor = legacyColor ?: VehiclePaintColor.VAPOR_BLUE,
                stripeStyle = if (legacyModel == VehicleAvatarModel.MACH_E) legacyStripe else VehicleStripeStyle.NONE,
                paintFinish = if (legacyColor == null) PaintFinish.METALLIC else PaintFinish.GLOSS
            ).copy(sortOrder = 0)
            combined[fallback.id] = fallback
        }
        val garage = orderedSectionProfiles(combined.values, isGuestSection = false)
        val guests = orderedSectionProfiles(combined.values, isGuestSection = true)
        return rebuildNormalizedOrderMap(garage, guests)
    }
}

/**
 * Pure JSON codec for persisting the per-vehicle profile map in DataStore.
 * Strictly serializes vehicle appearance & cluster telemetry preference only
 * (never radar detector MAC addresses or R8 state).
 */
object VehicleProfileJsonCodec {

    internal fun encodeToValArray(profiles: Map<String, VehicleProfile>): PureAaJson.Val.Arr {
        val items = ArrayList<PureAaJson.Val>(profiles.size)
        profiles.values.forEach { p ->
            val obj = PureAaJson.buildObj {
                put("id", p.id)
                put("displayName", p.displayName)
                put("avatarModel", p.avatarModel.name)
                put("paintColor", p.effectivePaintColor.name)
                put("stripeStyle", p.effectiveStripeStyle.name)
                put("stripeColor", p.effectiveStripeStyle.name)
                put("clusterTelemetryMode", p.clusterTelemetryMode.name)
                p.bluetoothAddress?.let { put("bluetoothAddress", it) }
                p.bluetoothName?.let { put("bluetoothName", it) }
                p.carMake?.let { put("carMake", it) }
                p.carModel?.let { put("carModel", it) }
                p.carYear?.let { put("carYear", it) }
                put("isBuiltInPreset", p.isBuiltInPreset)
                put("mustangBodyStyle", p.mustangBodyStyle.name)
                put("convertibleSoftTopColor", p.convertibleSoftTopColor.name)
                put("softTopColor", p.convertibleSoftTopColor.name)
                put("convertibleInteriorColor", p.convertibleInteriorColor.name)
                put("interiorColor", p.convertibleInteriorColor.name)
                put("convertibleRoofMode", p.convertibleRoofMode.name)
                put("roofMode", p.convertibleRoofMode.name)
                val clampedTemp = p.convertibleMinTempF.coerceIn(
                    VehicleAvatarAppearance.MIN_CONVERTIBLE_TEMP_F,
                    VehicleAvatarAppearance.MAX_CONVERTIBLE_TEMP_F
                )
                put("convertibleMinTempF", clampedTemp)
                put("openRoofMinTempF", clampedTemp)
                put("flexRoofFinish", p.flexRoofFinish.name)
                put("flexRoofRails", p.flexRoofRails.name)
                put("roofRails", p.flexRoofRails.name)
                put("lucidRoofStyle", p.lucidRoofStyle.name)
                put("lucidRoofArchTrim", p.lucidRoofArchTrim.name)
                put("mysteryVehicleVariant", p.mysteryVehicleVariant.name)
                put("mysteryTestAnimationsEnabled", p.mysteryTestAnimationsEnabled)
                put("genericRoofStyle", p.genericRoofStyle.name)
                put("sunroofPanelType", p.sunroofPanelType.name)
                put("roofCargoBoxStyle", p.roofCargoBoxStyle.name)
                put("headlightTemp", p.headlightTemp.name)
                put("pickupCabStyle", p.pickupCabStyle.name)
                put("pickupBedLength", p.pickupBedLength.name)
                put("specialModEnabled", p.specialModEnabled)
                put("riderHelmetColor", p.riderHelmetColor.name)
                p.normalizedCustomBodyColorHex?.let {
                    put("customBodyColorHex", it)
                    put("customPaintHex", it)
                }
                p.normalizedCustomStripeColorHex?.let {
                    put("customStripeColorHex", it)
                    put("customStripeHex", it)
                }
                put("paintFinish", p.paintFinish.name)
                put("reactiveBrakeLightsEnabled", p.reactiveBrakeLightsEnabled)
                put("reactiveAlertHaloMode", p.reactiveAlertHaloMode.name)
                put("reactiveSlipstreamEnabled", p.reactiveSlipstreamEnabled)
                put(
                    "reactiveSlipstreamMinMph",
                    VehicleAvatarAppearance.normalizeSlipstreamMinMph(p.reactiveSlipstreamMinMph)
                )
                put("hasCustomName", p.hasCustomName)
                put("isRentalGuest", p.isRentalGuest)
                put("mapIconScale", p.effectiveMapIconScale().toDouble())
                put("hazardIconScale", p.effectiveHazardIconScale().toDouble())
                put("sortOrder", p.sortOrder)
                if (p.lastConnectedAtMs > 0L) {
                    put("lastConnectedAtMs", p.lastConnectedAtMs)
                }
                p.lastDetectorUsed?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    put("lastDetectorUsed", it)
                }
                p.associatedDetectorAddress?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    put("associatedDetectorAddress", it)
                }
                val evConfig = p.toEvConfig()
                evConfig.isElectricVehicle?.let { put("isElectricVehicle", it) }
                put("evAmberRangeMiles", evConfig.evAmberRangeMiles)
                put("evRedRangeMiles", evConfig.evRedRangeMiles)
                evConfig.evUsableBatteryKwh?.let { put("evUsableBatteryKwh", it) }
                put("evBaselineMiPerKwh", evConfig.evBaselineMiPerKwh)
                p.evRollingMilesPerPercent?.takeIf {
                    it.isFinite() &&
                        it in EvRangeEstimator.MIN_PLAUSIBLE_MILES_PER_PERCENT..EvRangeEstimator.MAX_PLAUSIBLE_MILES_PER_PERCENT
                }?.let { put("evRollingMilesPerPercent", it) }
                p.lastKnownEvBatteryPercent?.takeIf { it.isFinite() && it in 0f..100f }?.let {
                    put("lastKnownEvBatteryPercent", it.toDouble())
                }
                if (p.lastKnownEvBatteryUpdatedAtMs > 0L) {
                    put("lastKnownEvBatteryUpdatedAtMs", p.lastKnownEvBatteryUpdatedAtMs)
                }
                p.evEfficiencyUnit?.let { put("evEfficiencyUnit", it.name) }
                put("homeGarageParkingOrientation", p.homeGarageParkingOrientation.name)
                put("homeGarageOrientationPrompted", p.homeGarageOrientationPrompted)
                val aaDisplayConfig = p.toAaDisplayConfig()
                put("aaDisplayShapeOverride", aaDisplayConfig.shapeOverride.name)
                put("aaSessionBarMode", aaDisplayConfig.sessionBarMode.name)
                put("aaRightControlsLayout", aaDisplayConfig.rightControlsLayout.name)
                put("aaTopTrimDp", aaDisplayConfig.topTrimDp)
                put("aaLeftTrimDp", aaDisplayConfig.leftTrimDp)
                put("aaRightTrimDp", aaDisplayConfig.rightTrimDp)
                put("aaBottomTrimDp", aaDisplayConfig.bottomTrimDp)
                put("aaDialogOffsetXDp", aaDisplayConfig.dialogOffsetXDp)
                put("aaDialogOffsetYDp", aaDisplayConfig.dialogOffsetYDp)
                put("aaAutoWingConfirmed", aaDisplayConfig.autoWingConfirmed)
                put("aaCarVerticalAnchorPct", aaDisplayConfig.carVerticalAnchorPct)
            }
            items.add(obj)
        }
        return PureAaJson.Val.Arr(items)
    }

    fun encode(profiles: Map<String, VehicleProfile>): String =
        PureAaJson.stringifyCompact(encodeToValArray(profiles))

    fun decode(rawJson: String?): Map<String, VehicleProfile> {
        val trimmed = rawJson?.trimStart('\uFEFF')?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyMap()
        return runCatching {
            val arr = PureAaJson.parseArray(trimmed) ?: return emptyMap()
            decodeArray(arr)
        }.getOrElse { emptyMap() }
    }

    internal fun decodeArray(arr: PureAaJson.Val.Arr): Map<String, VehicleProfile> {
        return runCatching {
            val result = LinkedHashMap<String, VehicleProfile>()
            for ((i, elem) in arr.items.withIndex()) {
                val obj = elem as? PureAaJson.Val.Obj ?: continue
                val id = obj.lenientString("id").trim()
                if (id.isEmpty()) continue
                val rawModelToken = obj.lenientString("avatarModel")
                val model = VehicleAvatarModel.fromStorageName(rawModelToken)
                val rawCustomBodyHex = obj.lenientString("customBodyColorHex").ifBlank {
                    obj.lenientString("customPaintHex")
                }
                val normalizedBodyHex = CustomColorHexUtils.normalizeHex(rawCustomBodyHex)
                val parsedPaintColor = VehiclePaintColor.fromStorageName(obj.lenientString("paintColor"))
                val color = if (parsedPaintColor == VehiclePaintColor.CUSTOM || normalizedBodyHex != null) {
                    VehiclePaintColor.CUSTOM
                } else {
                    ModelPaintCatalog.normalizePaintForModel(
                        model = model,
                        paintColor = parsedPaintColor
                    )
                }
                val rawCustomStripeHex = obj.lenientString("customStripeColorHex").ifBlank {
                    obj.lenientString("customStripeHex")
                }
                val normalizedStripeHex = if (model.supportsStripes) {
                    CustomColorHexUtils.normalizeHex(rawCustomStripeHex)
                } else {
                    null
                }
                val rawStripeToken = obj.lenientString("stripeStyle").ifBlank {
                    obj.lenientString("stripeColor")
                }
                val parsedStripe = VehicleStripeStyle.fromStorageName(rawStripeToken)
                val stripe = if (!model.supportsStripes) {
                    VehicleStripeStyle.NONE
                } else if (parsedStripe == VehicleStripeStyle.CUSTOM || normalizedStripeHex != null) {
                    VehicleStripeStyle.CUSTOM
                } else {
                    VehicleStripeStyle.normalizeForModel(
                        model = model,
                        stripe = parsedStripe
                    )
                }
                val paintFinish = PaintFinish.fromStorageName(obj.lenientString("paintFinish"))
                val clusterMode = ClusterTelemetryMode.fromStorageName(obj.lenientString("clusterTelemetryMode"))
                val mysteryVariant = MysteryVehicleVariant.fromStorageName(obj.lenientString("mysteryVehicleVariant"))
                val bluetoothName = obj.lenientString("bluetoothName").trim().ifEmpty { null }
                val rawDisplayName = obj.lenientString("displayName").trim()
                val migratedDisplayName = when (rawDisplayName) {
                    "Generic Sedan" -> VehicleAvatarModel.SEDAN.displayName
                    "Generic SUV" -> VehicleAvatarModel.SUV_4X4.displayName
                    "Generic Pickup Truck", "Generic Pickup" -> VehicleAvatarModel.PICKUP_TRUCK.displayName
                    "" -> if (id == VehicleProfile.DEFAULT_STANDALONE_ID) {
                        VehicleProfile.DEFAULT_STANDALONE_LABEL
                    } else {
                        VehicleProfile.defaultDisplayNameForModel(model, mysteryVariant)
                    }
                    else -> rawDisplayName
                }
                val hasCustomName = if (obj.hasNonNull("hasCustomName")) {
                    obj.lenientBoolean("hasCustomName", false) &&
                        !VehicleProfile.isAutoGeneratedOrArchetypeName(migratedDisplayName, bluetoothName)
                } else {
                    !VehicleProfile.isAutoGeneratedOrArchetypeName(migratedDisplayName, bluetoothName)
                }
                val year = if (obj.hasNonNull("carYear")) {
                    obj.lenientInt("carYear", 0).takeIf { it > 1990 }
                } else {
                    null
                }
                val rawInteriorToken = obj.lenientString("convertibleInteriorColor").ifBlank {
                    obj.lenientString("interiorColor")
                }
                val interiorColor = ConvertibleInteriorColor.fromStorageName(
                    rawInteriorToken.takeIf { it.isNotBlank() }
                ) ?: ConvertibleInteriorColor.defaultForModel(model)
                val rawSoftTopToken = obj.lenientString("convertibleSoftTopColor").ifBlank {
                    obj.lenientString("softTopColor")
                }
                val rawRoofModeToken = obj.lenientString("convertibleRoofMode").ifBlank {
                    obj.lenientString("roofMode")
                }
                val minTemp = (if (obj.hasKey("convertibleMinTempF")) {
                    obj.lenientInt("convertibleMinTempF", VehicleAvatarAppearance.DEFAULT_CONVERTIBLE_MIN_TEMP_F)
                } else {
                    obj.lenientInt("openRoofMinTempF", VehicleAvatarAppearance.DEFAULT_CONVERTIBLE_MIN_TEMP_F)
                }).coerceIn(
                    VehicleAvatarAppearance.MIN_CONVERTIBLE_TEMP_F,
                    VehicleAvatarAppearance.MAX_CONVERTIBLE_TEMP_F
                )
                val rawRailsToken = obj.lenientString("flexRoofRails").ifBlank {
                    obj.lenientString("roofRails")
                }
                val rawScale = if (obj.hasNonNull("mapIconScale")) {
                    obj.lenientDouble("mapIconScale", VehicleProfile.defaultMapIconScaleForModel(model).toDouble()).toFloat()
                } else {
                    VehicleProfile.defaultMapIconScaleForModel(model)
                }
                val rawHazardScale = if (obj.hasNonNull("hazardIconScale")) {
                    obj.lenientDouble("hazardIconScale", VehicleProfile.DEFAULT_HAZARD_ICON_SCALE.toDouble()).toFloat()
                } else {
                    VehicleProfile.DEFAULT_HAZARD_ICON_SCALE
                }
                val sortOrder = if (obj.hasNonNull("sortOrder")) {
                    obj.lenientInt("sortOrder", i)
                } else {
                    i
                }
                val lastConnectedAtMs = obj.lenientLong("lastConnectedAtMs", 0L).coerceAtLeast(0L)
                val lastDetectorUsed = obj.lenientString("lastDetectorUsed").trim().ifEmpty { null }
                val associatedDetectorAddress = obj.lenientString("associatedDetectorAddress").trim().ifEmpty { null }
                val parsedIsElectric: Boolean? = if (obj.hasNonNull("isElectricVehicle")) {
                    obj.lenientBoolean("isElectricVehicle", false)
                } else {
                    null
                }
                val parsedEvAmber = if (obj.hasNonNull("evAmberRangeMiles")) {
                    obj.lenientInt("evAmberRangeMiles", EvVehicleConfig.DEFAULT_AMBER_RANGE_MILES)
                } else {
                    EvVehicleConfig.DEFAULT_AMBER_RANGE_MILES
                }
                val parsedEvRed = if (obj.hasNonNull("evRedRangeMiles")) {
                    obj.lenientInt("evRedRangeMiles", EvVehicleConfig.DEFAULT_RED_RANGE_MILES)
                } else {
                    EvVehicleConfig.DEFAULT_RED_RANGE_MILES
                }
                val parsedEvUsableKwh: Double? = if (obj.hasNonNull("evUsableBatteryKwh")) {
                    obj.lenientDouble("evUsableBatteryKwh", Double.NaN).takeIf { it.isFinite() && it > 0.0 }
                } else {
                    null
                }
                val parsedEvBaseline = if (obj.hasNonNull("evBaselineMiPerKwh")) {
                    obj.lenientDouble("evBaselineMiPerKwh", EvVehicleConfig.DEFAULT_BASELINE_MI_PER_KWH)
                } else {
                    EvVehicleConfig.DEFAULT_BASELINE_MI_PER_KWH
                }
                val normalizedEvConfig = EvVehicleConfig(
                    isElectricVehicle = parsedIsElectric,
                    evAmberRangeMiles = parsedEvAmber,
                    evRedRangeMiles = parsedEvRed,
                    evUsableBatteryKwh = parsedEvUsableKwh,
                    evBaselineMiPerKwh = parsedEvBaseline
                ).normalized()
                val parsedEvRollingMiPerPct: Double? = if (obj.hasNonNull("evRollingMilesPerPercent")) {
                    obj.lenientDouble("evRollingMilesPerPercent", Double.NaN).takeIf {
                        it.isFinite() &&
                            it in EvRangeEstimator.MIN_PLAUSIBLE_MILES_PER_PERCENT..EvRangeEstimator.MAX_PLAUSIBLE_MILES_PER_PERCENT
                    }
                } else {
                    null
                }
                val parsedLastKnownEvBattPct: Float? = if (obj.hasNonNull("lastKnownEvBatteryPercent")) {
                    obj.lenientDouble("lastKnownEvBatteryPercent", Double.NaN).takeIf {
                        it.isFinite() && it in 0.0..100.0
                    }?.toFloat()
                } else {
                    null
                }
                val parsedLastKnownEvBattAtMs: Long = obj.lenientLong("lastKnownEvBatteryUpdatedAtMs", 0L).coerceAtLeast(0L)
                val parsedEvEfficiencyUnit: EvEfficiencyUnit? = if (obj.hasNonNull("evEfficiencyUnit")) {
                    EvEfficiencyUnit.fromStorageName(obj.lenientString("evEfficiencyUnit"))
                } else {
                    null
                }
                val parsedHomeGarageOrientation: HomeGarageParkingOrientation =
                    HomeGarageParkingOrientation.fromStorageName(obj.lenientString("homeGarageParkingOrientation"))
                val parsedHomeGarageOrientationPrompted: Boolean =
                    obj.lenientBoolean("homeGarageOrientationPrompted", false)
                val nestedAaObj = obj.fields["aaDisplayConfig"] as? PureAaJson.Val.Obj
                val parsedAaCarVerticalAnchorPct = when {
                    obj.hasNonNull("aaCarVerticalAnchorPct") ->
                        obj.lenientInt(
                            "aaCarVerticalAnchorPct",
                            AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT
                        )
                    obj.hasNonNull("carVerticalAnchorPct") ->
                        obj.lenientInt(
                            "carVerticalAnchorPct",
                            AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT
                        )
                    nestedAaObj != null && nestedAaObj.hasNonNull("carVerticalAnchorPct") ->
                        nestedAaObj.lenientInt(
                            "carVerticalAnchorPct",
                            AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT
                        )
                    else -> AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT
                }
                val parsedAaDisplayConfig = AaVehicleDisplayConfig(
                    shapeOverride = AaDisplayShapeOverride.fromStorageName(obj.lenientString("aaDisplayShapeOverride")),
                    sessionBarMode = AaSessionBarMode.fromStorageName(obj.lenientString("aaSessionBarMode")),
                    rightControlsLayout = AaRightControlsLayout.fromStorageName(obj.lenientString("aaRightControlsLayout")),
                    topTrimDp = obj.lenientInt("aaTopTrimDp", 0),
                    leftTrimDp = obj.lenientInt("aaLeftTrimDp", 0),
                    rightTrimDp = obj.lenientInt("aaRightTrimDp", 0),
                    bottomTrimDp = obj.lenientInt("aaBottomTrimDp", 0),
                    dialogOffsetXDp = obj.lenientInt("aaDialogOffsetXDp", 0),
                    dialogOffsetYDp = obj.lenientInt("aaDialogOffsetYDp", 0),
                    autoWingConfirmed = obj.lenientBoolean("aaAutoWingConfirmed", false),
                    carVerticalAnchorPct = parsedAaCarVerticalAnchorPct
                ).normalized()
                result[id] = VehicleProfile(
                    id = id,
                    displayName = migratedDisplayName,
                    avatarModel = model,
                    paintColor = color,
                    stripeStyle = stripe,
                    clusterTelemetryMode = clusterMode,
                    bluetoothAddress = obj.lenientString("bluetoothAddress").trim().ifEmpty { null },
                    bluetoothName = bluetoothName,
                    carMake = obj.lenientString("carMake").trim().ifEmpty { null },
                    carModel = obj.lenientString("carModel").trim().ifEmpty { null },
                    carYear = year,
                    isBuiltInPreset = obj.lenientBoolean("isBuiltInPreset", false),
                    mustangBodyStyle = MustangBodyStyle.fromStorageName(obj.lenientString("mustangBodyStyle")),
                    convertibleSoftTopColor = ConvertibleSoftTopColor.fromStorageName(rawSoftTopToken),
                    convertibleInteriorColor = interiorColor,
                    convertibleRoofMode = ConvertibleRoofMode.fromStorageName(rawRoofModeToken),
                    convertibleMinTempF = minTemp,
                    flexRoofFinish = FlexRoofFinish.fromStorageName(obj.lenientString("flexRoofFinish")),
                    flexRoofRails = FlexRoofRails.fromStorageName(rawRailsToken),
                    lucidRoofStyle = LucidRoofStyle.fromStorageName(obj.lenientString("lucidRoofStyle")),
                    lucidRoofArchTrim = LucidRoofArchTrim.fromStorageName(obj.lenientString("lucidRoofArchTrim")),
                    mysteryVehicleVariant = mysteryVariant,
                    mysteryTestAnimationsEnabled = obj.lenientBoolean("mysteryTestAnimationsEnabled", false),
                    genericRoofStyle = GenericRoofStyle.fromStorageName(obj.lenientString("genericRoofStyle")),
                    sunroofPanelType = SunroofPanelType.fromStorageName(obj.lenientString("sunroofPanelType")),
                    roofCargoBoxStyle = RoofCargoBoxStyle.fromStorageName(obj.lenientString("roofCargoBoxStyle")),
                    headlightTemp = HeadlightTemp.fromStorageName(obj.lenientString("headlightTemp")),
                    pickupCabStyle = PickupCabStyle.fromStorageName(obj.lenientString("pickupCabStyle")),
                    pickupBedLength = PickupBedLength.fromStorageName(obj.lenientString("pickupBedLength")),
                    specialModEnabled = obj.lenientBoolean("specialModEnabled", false),
                    riderHelmetColor = RiderHelmetColor.fromStorageName(obj.lenientString("riderHelmetColor")),
                    customBodyColorHex = if (color == VehiclePaintColor.CUSTOM) {
                        normalizedBodyHex ?: CustomColorHexUtils.DEFAULT_CUSTOM_BODY_HEX
                    } else {
                        null
                    },
                    customStripeColorHex = if (stripe == VehicleStripeStyle.CUSTOM) {
                        normalizedStripeHex ?: CustomColorHexUtils.DEFAULT_CUSTOM_STRIPE_HEX
                    } else {
                        null
                    },
                    paintFinish = paintFinish,
                    reactiveBrakeLightsEnabled = obj.lenientBoolean(
                        "reactiveBrakeLightsEnabled",
                        VehicleAvatarAppearance.DEFAULT_REACTIVE_BRAKE_LIGHTS_ENABLED
                    ),
                    reactiveAlertHaloMode = ReactiveAlertHaloMode.fromStorageName(
                        obj.lenientString("reactiveAlertHaloMode")
                    ),
                    reactiveSlipstreamEnabled = obj.lenientBoolean(
                        "reactiveSlipstreamEnabled",
                        VehicleAvatarAppearance.DEFAULT_REACTIVE_SLIPSTREAM_ENABLED
                    ),
                    reactiveSlipstreamMinMph = VehicleAvatarAppearance.normalizeSlipstreamMinMph(
                        obj.lenientInt(
                            "reactiveSlipstreamMinMph",
                            VehicleAvatarAppearance.DEFAULT_REACTIVE_SLIPSTREAM_MIN_MPH
                        )
                    ),
                    hasCustomName = hasCustomName,
                    isRentalGuest = obj.lenientBoolean("isRentalGuest", false),
                    mapIconScale = VehicleProfile.normalizeMapIconScale(rawScale, model),
                    hazardIconScale = VehicleProfile.normalizeHazardIconScale(rawHazardScale),
                    sortOrder = sortOrder,
                    lastConnectedAtMs = lastConnectedAtMs,
                    lastDetectorUsed = lastDetectorUsed,
                    associatedDetectorAddress = associatedDetectorAddress,
                    isElectricVehicle = normalizedEvConfig.isElectricVehicle,
                    evAmberRangeMiles = normalizedEvConfig.evAmberRangeMiles,
                    evRedRangeMiles = normalizedEvConfig.evRedRangeMiles,
                    evUsableBatteryKwh = normalizedEvConfig.evUsableBatteryKwh,
                    evBaselineMiPerKwh = normalizedEvConfig.evBaselineMiPerKwh,
                    evRollingMilesPerPercent = parsedEvRollingMiPerPct,
                    lastKnownEvBatteryPercent = parsedLastKnownEvBattPct,
                    lastKnownEvBatteryUpdatedAtMs = parsedLastKnownEvBattAtMs,
                    evEfficiencyUnit = parsedEvEfficiencyUnit,
                    homeGarageParkingOrientation = parsedHomeGarageOrientation,
                    homeGarageOrientationPrompted = parsedHomeGarageOrientationPrompted,
                    aaDisplayShapeOverride = parsedAaDisplayConfig.shapeOverride,
                    aaSessionBarMode = parsedAaDisplayConfig.sessionBarMode,
                    aaRightControlsLayout = parsedAaDisplayConfig.rightControlsLayout,
                    aaTopTrimDp = parsedAaDisplayConfig.topTrimDp,
                    aaLeftTrimDp = parsedAaDisplayConfig.leftTrimDp,
                    aaRightTrimDp = parsedAaDisplayConfig.rightTrimDp,
                    aaBottomTrimDp = parsedAaDisplayConfig.bottomTrimDp,
                    aaDialogOffsetXDp = parsedAaDisplayConfig.dialogOffsetXDp,
                    aaDialogOffsetYDp = parsedAaDisplayConfig.dialogOffsetYDp,
                    aaAutoWingConfirmed = parsedAaDisplayConfig.autoWingConfirmed,
                    aaCarVerticalAnchorPct = parsedAaDisplayConfig.carVerticalAnchorPct
                )
            }
            result
        }.getOrElse { emptyMap() }
    }
}

/**
 * EV range alert severity tier used for both free-drive remaining range and route arrival margin.
 */
enum class EvRangeAlertTier {
    NORMAL,
    AMBER,
    RED
}

/**
 * Snapshot of live EV battery, remaining range, dynamic route arrival predictions, and alert tiers.
 */
data class EvTelemetryState(
    val batteryPercent: Float? = null,
    val currentRangeMiles: Double? = null,
    val estimatedArrivalPercent: Int? = null,
    val estimatedArrivalRangeMiles: Double? = null,
    val freeDriveAlertTier: EvRangeAlertTier = EvRangeAlertTier.NORMAL,
    val arrivalAlertTier: EvRangeAlertTier = EvRangeAlertTier.NORMAL,
    val isElectricSourceActive: Boolean = false,
    val updatedAtMs: Long = 0L,
    val tripStartBatteryPercent: Float? = null,
    val tripBatteryUsedPercent: Int? = null,
    val effectiveMilesPerPercent: Double? = null,
    val lastKnownBatteryPercent: Float? = null,
    val tripAvgMiPerKwh: Double? = null,
    val recentWindowMiPerKwh: Double? = null
)

/**
 * Pure Kotlin dynamic EV arrival % and remaining-range estimator.
 *
 * - Primary rate: `gomPctPerMile = batteryPercent / rangeRemainingMiles` when car supplies
 *   `rangeRemainingMeters > 0`.
 * - Fallback rate: uses `evUsableBatteryKwh` (or built-in known-EV model default when Auto)
 *   multiplied by `evBaselineMiPerKwh` when the car omits `rangeRemainingMeters`.
 * - Live trip blending: once `tripDrivenMiles >= 4.0` and `(startBatteryPercent - batteryPercent) >= 2.0`,
 *   smoothly blends observed trip burn rate into `gomPctPerMile` up to 50% weight.
 * - Anti-jitter smoothing: applies light EMA and hysteresis so `estimatedArrivalPercent` (`0..99`)
 *   avoids single-percent oscillation.
 */
object EvRangeEstimator {

    const val METERS_PER_MILE: Double = 1609.344
    const val KM_PER_MILE: Double = 1.609344
    const val MIN_TRIP_MILES_FOR_BLENDING: Double = 4.0
    const val BLEND_RAMP_MILES: Double = 11.0
    const val MAX_ACTUAL_BLEND_WEIGHT: Double = 0.5
    const val MIN_BATTERY_DROP_PCT_FOR_BLENDING: Double = 2.0
    const val CHARGING_RESET_RISE_PCT: Double = 2.0

    const val DEFAULT_EV_RATED_RANGE_MILES: Double = 250.0
    const val DEFAULT_MILES_PER_PERCENT: Double = DEFAULT_EV_RATED_RANGE_MILES / 100.0
    const val MIN_PLAUSIBLE_MILES_PER_PERCENT: Double = 0.5
    const val MAX_PLAUSIBLE_MILES_PER_PERCENT: Double = 8.0
    const val MIN_COMPLETED_TRIP_MILES_FOR_EFFICIENCY: Double = 2.0
    const val MIN_COMPLETED_TRIP_USED_PCT_FOR_EFFICIENCY: Int = 1

    const val MIN_PLAUSIBLE_MI_PER_KWH: Double = 0.5
    const val MAX_PLAUSIBLE_MI_PER_KWH: Double = 12.0
    const val RECENT_EFFICIENCY_MIN_MI_PER_KWH: Double = 0.5
    const val RECENT_EFFICIENCY_MAX_MI_PER_KWH: Double = 8.0
    const val MIN_TRIP_AVG_MILES_FOR_EFFICIENCY: Double = 1.0
    const val MIN_TRIP_AVG_BATTERY_DROP_PCT: Double = 1.0
    const val RECENT_EFFICIENCY_MIN_MILES: Double = 1.0
    const val RECENT_EFFICIENCY_TARGET_MAX_MILES: Double = 1.5
    const val RECENT_EFFICIENCY_MIN_TIMED_MILES: Double = 0.75
    const val RECENT_EFFICIENCY_MIN_WINDOW_MS: Long = 45_000L
    const val RECENT_EFFICIENCY_MIN_BATTERY_DROP_PCT: Double = 0.5
    const val RECENT_EFFICIENCY_SOC_ANCHOR_MIN_DROP_PCT: Double = 2.0
    const val RECENT_EFFICIENCY_SAMPLE_SOC_EPSILON: Float = 0.05f
    const val RECENT_EFFICIENCY_SAMPLE_RANGE_EPSILON_METERS: Float = 160.9344f
    const val RECENT_EFFICIENCY_SAMPLE_DIST_CADENCE_MILES: Double = 0.25
    const val RECENT_EFFICIENCY_EMA_ALPHA: Double = 0.25
    const val RECENT_EFFICIENCY_MAX_SAMPLES: Int = 48

    private const val ARRIVAL_EMA_ALPHA: Double = 0.35
    private const val ARRIVAL_HYSTERESIS_PCT: Double = 0.35
    private const val ARRIVAL_SNAP_DELTA_PCT: Double = 5.0
    private const val ROLLING_EFFICIENCY_LIVE_ALPHA: Double = 0.25
    private const val ROLLING_EFFICIENCY_TRIP_ALPHA: Double = 0.35
    private const val RECENT_EFFICIENCY_SOC_ANCHOR_WEIGHT: Double = 0.55
    private const val RECENT_EFFICIENCY_MIN_RANGE_DROP_MILES: Double = 0.05
    private const val RECENT_EFFICIENCY_RAW_OUTLIER_MIN_MI_PER_KWH: Double = 0.25
    private const val RECENT_EFFICIENCY_RAW_OUTLIER_MAX_MI_PER_KWH: Double = 16.0

    data class EstimateWithSmoothing(
        val state: EvTelemetryState,
        val smoothedArrivalPercent: Double?
    )

    /**
     * Lightweight real `EnergyLevel` + trip-distance transition sample used to compute
     * rolling recent EV efficiency (`Ins:`) over a tightened ~1.0–1.5 mi window, blending
     * `rangeRemainingMeters` drops with `batteryPercent` + `usableBatteryKwh`.
     */
    data class EvEfficiencySample(
        val tripDistanceMiles: Double,
        val batteryPercent: Float,
        val timestampMs: Long,
        val rangeRemainingMeters: Float? = null
    )

    /**
     * Converts canonical `mi/kWh` into the requested [EvEfficiencyUnit].
     * Returns [Double.NaN] for non-finite or non-positive inputs.
     */
    fun fromMiPerKwh(miPerKwh: Double, unit: EvEfficiencyUnit): Double {
        if (!miPerKwh.isFinite() || miPerKwh <= 0.0) return Double.NaN
        return when (unit) {
            EvEfficiencyUnit.MI_PER_KWH -> miPerKwh
            EvEfficiencyUnit.WH_PER_MI -> 1000.0 / miPerKwh
            EvEfficiencyUnit.KWH_PER_100KM -> 100.0 / (miPerKwh * KM_PER_MILE)
            EvEfficiencyUnit.WH_PER_KM -> 1000.0 / (miPerKwh * KM_PER_MILE)
            EvEfficiencyUnit.KM_PER_KWH -> miPerKwh * KM_PER_MILE
        }
    }

    /**
     * Converts a display value in [unit] back into canonical `mi/kWh`.
     * Exact inverse of [fromMiPerKwh] for all positive finite inputs.
     */
    fun toMiPerKwh(displayValue: Double, unit: EvEfficiencyUnit): Double {
        if (!displayValue.isFinite() || displayValue <= 0.0) return Double.NaN
        return when (unit) {
            EvEfficiencyUnit.MI_PER_KWH -> displayValue
            EvEfficiencyUnit.WH_PER_MI -> 1000.0 / displayValue
            EvEfficiencyUnit.KWH_PER_100KM -> 100.0 / (displayValue * KM_PER_MILE)
            EvEfficiencyUnit.WH_PER_KM -> 1000.0 / (displayValue * KM_PER_MILE)
            EvEfficiencyUnit.KM_PER_KWH -> displayValue / KM_PER_MILE
        }
    }

    /**
     * Formats canonical `mi/kWh` into [unit] with one decimal place (`"%.1f"`, [Locale.US], no unit text).
     */
    fun formatEfficiencyOneDecimal(miPerKwh: Double, unit: EvEfficiencyUnit): String {
        val converted = fromMiPerKwh(miPerKwh, unit)
        if (!converted.isFinite() || converted <= 0.0) return "--"
        return String.format(Locale.US, "%.1f", converted)
    }

    /**
     * Converts canonical `0.5..8.0 mi/kWh` bounds into an ordered `(min, max)` pair (`min <= max`)
     * for [unit], inverting min/max for lower-is-better units (`WH_PER_MI`, `WH_PER_KM`, `KWH_PER_100KM`).
     */
    fun displayEfficiencyBounds(unit: EvEfficiencyUnit): Pair<Double, Double> {
        val atMin = fromMiPerKwh(RECENT_EFFICIENCY_MIN_MI_PER_KWH, unit)
        val atMax = fromMiPerKwh(RECENT_EFFICIENCY_MAX_MI_PER_KWH, unit)
        return if (unit.lowerIsBetter) {
            atMax to atMin
        } else {
            atMin to atMax
        }
    }

    /**
     * Signed EV battery-percent comparison between an alternative route and the primary route
     * for on-map route-overview pills (`+/- X.X%`).
     *
     * Sign convention matches EV arrival SoC impact (`primaryUsedPct - alternativeUsedPct`):
     * - Positive (`+1.4%`): alternative route uses less energy (higher arrival SoC).
     * - Negative (`-1.4%`): alternative route uses more energy (lower arrival SoC).
     * - Zero (`0.0%`): negligible difference (`abs(delta) < 0.05%`).
     */
    data class RouteEvBatteryDelta(
        val signedDeltaPercent: Double,
        val formattedSignedLabel: String,
        val isBatterySaving: Boolean,
        val isNegligible: Boolean
    ) {
        fun formatCompactPillLabel(): String = "⚡ $formattedSignedLabel"
    }

    /**
     * Single-source-of-truth per-route EV battery usage & arrival prediction shared across
     * Android Auto route cards (`⚡ -6% • 74%`) and Phone route suggestions
     * (`⚡ ~6% used • 74% arrival (~180 mi)`).
     */
    data class RouteEvUsageEstimate(
        val estimatedUsedPercent: Int,
        val estimatedArrivalPercent: Int,
        val estimatedArrivalRangeMiles: Double,
        val estimatedArrivalRangeDisplay: String,
        val isEstimateBaseline: Boolean,
        val rawUsedPercent: Double = estimatedUsedPercent.toDouble()
    ) {
        fun formatAutoCompactLabel(): String =
            "⚡ -${estimatedUsedPercent}% • ${estimatedArrivalPercent}%"

        fun formatPhoneDetailLabel(): String =
            "⚡ ~${estimatedUsedPercent}% used • ${estimatedArrivalPercent}% arrival (~$estimatedArrivalRangeDisplay)"
    }

    /**
     * Computes trip start-to-end EV battery percentage used (`round(startPct - endPct).coerceAtLeast(0)`).
     * Returns `null` if either endpoint SoC is unavailable or non-finite.
     */
    fun computeTripBatteryUsedPercent(
        startBatteryPercent: Float?,
        endBatteryPercent: Float?
    ): Int? {
        val start = startBatteryPercent?.takeIf { it.isFinite() && it in 0f..100f } ?: return null
        val end = endBatteryPercent?.takeIf { it.isFinite() && it in 0f..100f } ?: return null
        return kotlin.math.round((start - end).toDouble()).toInt().coerceAtLeast(0)
    }

    /**
     * Resolves the vehicle's baseline miles-per-percent from usable pack kWh * baseline mi/kWh,
     * falling back to `250.0 mi / 100` (`2.5 mi/%`) when rated pack metadata is unavailable.
     */
    fun resolveBaselineMilesPerPercent(
        evConfig: EvVehicleConfig,
        avatarModel: VehicleAvatarModel
    ): Double {
        val norm = evConfig.normalized()
        val usableKwh = norm.resolvedUsableBatteryKwh(avatarModel)
        val ratedRangeMiles = if (usableKwh != null && usableKwh > 0.0) {
            usableKwh * norm.evBaselineMiPerKwh
        } else {
            DEFAULT_EV_RATED_RANGE_MILES
        }
        return (ratedRangeMiles / 100.0)
            .takeIf { it.isFinite() && it > 0.0 }
            ?.coerceIn(MIN_PLAUSIBLE_MILES_PER_PERCENT, MAX_PLAUSIBLE_MILES_PER_PERCENT)
            ?: DEFAULT_MILES_PER_PERCENT
    }

    /**
     * Resolves the active `milesPerPercent` and whether it came from a baseline fallback (`Pair(miPerPct, isBaseline)`).
     * Returns `null` for non-EV (ICE/hybrid) vehicles so EV estimates remain strictly hidden.
     */
    fun resolveEffectiveMilesPerPercent(
        profile: VehicleProfile,
        liveRangeMiles: Double? = null,
        liveBatteryPercent: Float? = null,
        carHardwareIsElectric: Boolean? = null,
        fallbackRollingMilesPerPercent: Double? = null
    ): Pair<Double, Boolean>? {
        if (!profile.isResolvedElectricVehicle(carHardwareIsElectric)) return null
        val liveRange = liveRangeMiles?.takeIf { it.isFinite() && it > 0.0 }
        val liveBatt = liveBatteryPercent?.takeIf { it.isFinite() && it >= 1f }
        if (liveRange != null && liveBatt != null) {
            val liveMiPerPct = (liveRange / liveBatt.toDouble())
                .takeIf { it.isFinite() && it in MIN_PLAUSIBLE_MILES_PER_PERCENT..MAX_PLAUSIBLE_MILES_PER_PERCENT }
            if (liveMiPerPct != null) {
                return liveMiPerPct to false
            }
        }
        val persistedRolling = profile.evRollingMilesPerPercent?.takeIf {
            it.isFinite() && it in MIN_PLAUSIBLE_MILES_PER_PERCENT..MAX_PLAUSIBLE_MILES_PER_PERCENT
        } ?: fallbackRollingMilesPerPercent?.takeIf {
            it.isFinite() && it in MIN_PLAUSIBLE_MILES_PER_PERCENT..MAX_PLAUSIBLE_MILES_PER_PERCENT
        }
        if (persistedRolling != null) {
            return persistedRolling to false
        }
        return resolveBaselineMilesPerPercent(profile.toEvConfig(), profile.avatarModel) to true
    }

    /**
     * Computes session average EV efficiency (`mi/kWh`) from trip distance driven and battery `%`
     * consumed multiplied by usable pack capacity (`usableBatteryKwh`).
     * Falls back cleanly to `null` until valid distance, energy drop, and pack capacity exist.
     */
    fun computeTripAvgMiPerKwh(
        tripDrivenMiles: Double,
        startBatteryPercent: Float?,
        currentBatteryPercent: Float?,
        usableBatteryKwh: Double?
    ): Double? {
        if (!tripDrivenMiles.isFinite() || tripDrivenMiles < MIN_TRIP_AVG_MILES_FOR_EFFICIENCY) {
            return null
        }
        val start = startBatteryPercent?.takeIf { it.isFinite() && it in 0f..100f } ?: return null
        val current = currentBatteryPercent?.takeIf { it.isFinite() && it in 0f..100f } ?: return null
        val packKwh = usableBatteryKwh?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val dropPct = start.toDouble() - current.toDouble()
        if (dropPct < MIN_TRIP_AVG_BATTERY_DROP_PCT) return null
        val usedKwh = (dropPct / 100.0) * packKwh
        if (!usedKwh.isFinite() || usedKwh <= 0.0) return null
        val miPerKwh = tripDrivenMiles / usedKwh
        return miPerKwh.takeIf { it.isFinite() && it in MIN_PLAUSIBLE_MI_PER_KWH..MAX_PLAUSIBLE_MI_PER_KWH }
    }

    /**
     * Appends a real `EnergyLevel` + distance transition sample to the bounded rolling buffer.
     *
     * When [rangeRemainingMeters] is omitted, duplicate readings with no battery `%` change
     * (`< 0.05%`) are ignored. When fresh [rangeRemainingMeters] is available, samples also
     * advance on meaningful range drops (`>= 0.1 mi`) or every `0.25 mi` of travel so the
     * tightened ~1.0–1.5 mi `Ins:` window updates smoothly between 1% battery steps.
     * Charging rises (`>= CHARGING_RESET_RISE_PCT`) or trip distance resets re-anchor the buffer.
     */
    fun appendEfficiencySample(
        samples: List<EvEfficiencySample>,
        tripDistanceMiles: Double,
        batteryPercent: Float?,
        timestampMs: Long,
        maxSamples: Int = RECENT_EFFICIENCY_MAX_SAMPLES,
        rangeRemainingMeters: Float? = null
    ): List<EvEfficiencySample> {
        val cleanDist = tripDistanceMiles.takeIf { it.isFinite() && it >= 0.0 } ?: return samples
        val cleanSoc = batteryPercent?.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: return samples
        val cleanRangeMeters = rangeRemainingMeters?.takeIf { it.isFinite() && it >= 0f }
        val limit = maxSamples.coerceAtLeast(2)
        val candidate = EvEfficiencySample(
            tripDistanceMiles = cleanDist,
            batteryPercent = cleanSoc,
            timestampMs = timestampMs.coerceAtLeast(0L),
            rangeRemainingMeters = cleanRangeMeters
        )
        if (samples.isEmpty()) {
            return listOf(candidate)
        }
        val last = samples.last()
        if (cleanDist < last.tripDistanceMiles || (cleanSoc - last.batteryPercent) >= CHARGING_RESET_RISE_PCT) {
            return listOf(candidate)
        }
        val socChanged = kotlin.math.abs(cleanSoc - last.batteryPercent) >= RECENT_EFFICIENCY_SAMPLE_SOC_EPSILON
        val rangeChanged = cleanRangeMeters != null &&
            last.rangeRemainingMeters != null &&
            kotlin.math.abs(cleanRangeMeters - last.rangeRemainingMeters) >= RECENT_EFFICIENCY_SAMPLE_RANGE_EPSILON_METERS
        val rangeNewlyAvailable = cleanRangeMeters != null && last.rangeRemainingMeters == null
        val distDelta = cleanDist - last.tripDistanceMiles
        val distanceCadenceReachedWithRange = cleanRangeMeters != null &&
            distDelta >= RECENT_EFFICIENCY_SAMPLE_DIST_CADENCE_MILES
        if (!socChanged && !rangeChanged && !rangeNewlyAvailable && !distanceCadenceReachedWithRange) {
            return samples
        }
        // Stationary range jitter updates the tail sample in place without crowding out driving history.
        if (distDelta < 0.01 && !socChanged && (rangeChanged || rangeNewlyAvailable)) {
            val replaced = ArrayList<EvEfficiencySample>(samples.size)
            for (i in 0 until samples.lastIndex) {
                replaced.add(samples[i])
            }
            replaced.add(candidate)
            return replaced
        }
        val combined = ArrayList<EvEfficiencySample>(minOf(samples.size + 1, limit))
        val dropCount = (samples.size + 1 - limit).coerceAtLeast(0)
        for (i in dropCount until samples.size) {
            combined.add(samples[i])
        }
        combined.add(candidate)
        return combined
    }

    /**
     * Computes rolling recent EV efficiency (`Ins:`, canonical `mi/kWh`) over a tightened ~1.0–1.5 mi
     * rolling window:
     * - Primary fast signal: `rangeRemainingMeters` drop scaled by [effectiveBaselineMiPerKwh].
     * - Energy anchor: `batteryPercent` + [usableBatteryKwh] when `deltaBattPct >= 2.0%` (blended with
     *   the range signal when both are valid, or used directly at `>= 0.5%` when range is missing/flat/rising).
     * - Applies EMA smoothing (`alpha = 0.25`) against [previousRecentWindowMiPerKwh] and clamps
     *   the canonical output to `0.5..8.0 mi/kWh`.
     */
    fun computeRecentWindowMiPerKwh(
        samples: List<EvEfficiencySample>,
        usableBatteryKwh: Double?,
        effectiveBaselineMiPerKwh: Double? = null,
        previousRecentWindowMiPerKwh: Double? = null
    ): Double? {
        if (samples.size < 2) return null
        val packKwh = usableBatteryKwh?.takeIf { it.isFinite() && it > 0.0 }
        val cleanBaseline = effectiveBaselineMiPerKwh?.takeIf {
            it.isFinite() && it in RECENT_EFFICIENCY_MIN_MI_PER_KWH..RECENT_EFFICIENCY_MAX_MI_PER_KWH
        }
        val latest = samples.last()

        var preferredWindowCandidate: Double? = null
        var fallbackExtendedCandidate: Double? = null

        for (i in samples.lastIndex - 1 downTo 0) {
            val anchor = samples[i]
            val deltaMiles = latest.tripDistanceMiles - anchor.tripDistanceMiles
            if (!deltaMiles.isFinite() || deltaMiles <= 0.0) continue

            val deltaTimeMs = if (latest.timestampMs > 0L && anchor.timestampMs > 0L) {
                (latest.timestampMs - anchor.timestampMs).coerceAtLeast(0L)
            } else {
                0L
            }
            val meetsDistanceWindow = deltaMiles >= RECENT_EFFICIENCY_MIN_MILES
            val meetsTimedWindow = deltaTimeMs >= RECENT_EFFICIENCY_MIN_WINDOW_MS &&
                deltaMiles >= RECENT_EFFICIENCY_MIN_TIMED_MILES
            if (!meetsDistanceWindow && !meetsTimedWindow) continue

            val evaluated = evaluateRecentWindowPair(
                anchor = anchor,
                latest = latest,
                deltaMiles = deltaMiles,
                packKwh = packKwh,
                effectiveBaselineMiPerKwh = cleanBaseline
            )

            if (deltaMiles <= RECENT_EFFICIENCY_TARGET_MAX_MILES) {
                if (evaluated != null) {
                    preferredWindowCandidate = evaluated
                }
            } else {
                if (preferredWindowCandidate != null) {
                    break
                }
                if (evaluated != null) {
                    fallbackExtendedCandidate = evaluated
                    break
                }
            }
        }

        val rawCandidate = preferredWindowCandidate ?: fallbackExtendedCandidate
        val prevClamped = previousRecentWindowMiPerKwh
            ?.takeIf { it.isFinite() }
            ?.coerceIn(RECENT_EFFICIENCY_MIN_MI_PER_KWH, RECENT_EFFICIENCY_MAX_MI_PER_KWH)

        if (rawCandidate == null) {
            return prevClamped
        }

        val clampedCandidate = rawCandidate.coerceIn(
            RECENT_EFFICIENCY_MIN_MI_PER_KWH,
            RECENT_EFFICIENCY_MAX_MI_PER_KWH
        )
        val smoothed = if (prevClamped != null) {
            prevClamped + RECENT_EFFICIENCY_EMA_ALPHA * (clampedCandidate - prevClamped)
        } else {
            clampedCandidate
        }
        return smoothed.coerceIn(
            RECENT_EFFICIENCY_MIN_MI_PER_KWH,
            RECENT_EFFICIENCY_MAX_MI_PER_KWH
        )
    }

    private fun evaluateRecentWindowPair(
        anchor: EvEfficiencySample,
        latest: EvEfficiencySample,
        deltaMiles: Double,
        packKwh: Double?,
        effectiveBaselineMiPerKwh: Double?
    ): Double? {
        val rangeDerived: Double? = if (
            anchor.rangeRemainingMeters != null &&
            latest.rangeRemainingMeters != null &&
            effectiveBaselineMiPerKwh != null
        ) {
            val deltaRangeMiles = (anchor.rangeRemainingMeters.toDouble() - latest.rangeRemainingMeters.toDouble()) /
                METERS_PER_MILE
            if (deltaRangeMiles.isFinite() && deltaRangeMiles >= RECENT_EFFICIENCY_MIN_RANGE_DROP_MILES) {
                val raw = (deltaMiles / deltaRangeMiles) * effectiveBaselineMiPerKwh
                if (raw.isFinite() && raw in RECENT_EFFICIENCY_RAW_OUTLIER_MIN_MI_PER_KWH..RECENT_EFFICIENCY_RAW_OUTLIER_MAX_MI_PER_KWH) {
                    raw.coerceIn(RECENT_EFFICIENCY_MIN_MI_PER_KWH, RECENT_EFFICIENCY_MAX_MI_PER_KWH)
                } else {
                    null
                }
            } else {
                null
            }
        } else {
            null
        }

        val deltaBattPct = anchor.batteryPercent.toDouble() - latest.batteryPercent.toDouble()
        val socMinDrop = if (rangeDerived != null) {
            RECENT_EFFICIENCY_SOC_ANCHOR_MIN_DROP_PCT
        } else {
            RECENT_EFFICIENCY_MIN_BATTERY_DROP_PCT
        }
        val socDerived: Double? = if (
            packKwh != null &&
            deltaBattPct.isFinite() &&
            deltaBattPct >= socMinDrop
        ) {
            val usedKwh = (deltaBattPct / 100.0) * packKwh
            if (usedKwh.isFinite() && usedKwh > 0.0) {
                val raw = deltaMiles / usedKwh
                if (raw.isFinite() && raw in MIN_PLAUSIBLE_MI_PER_KWH..MAX_PLAUSIBLE_MI_PER_KWH) {
                    raw.coerceIn(RECENT_EFFICIENCY_MIN_MI_PER_KWH, RECENT_EFFICIENCY_MAX_MI_PER_KWH)
                } else {
                    null
                }
            } else {
                null
            }
        } else {
            null
        }

        return when {
            rangeDerived != null && socDerived != null -> {
                RECENT_EFFICIENCY_SOC_ANCHOR_WEIGHT * socDerived +
                    (1.0 - RECENT_EFFICIENCY_SOC_ANCHOR_WEIGHT) * rangeDerived
            }
            rangeDerived != null -> rangeDerived
            socDerived != null -> socDerived
            else -> null
        }
    }

    /**
     * Smoothly blends a newly observed `milesPerPercent` sample into the profile's rolling estimate.
     */
    fun blendRollingMilesPerPercent(
        previousRolling: Double?,
        observedMilesPerPercent: Double,
        alpha: Double = ROLLING_EFFICIENCY_LIVE_ALPHA
    ): Double? {
        if (!observedMilesPerPercent.isFinite()) return previousRolling
        if (observedMilesPerPercent !in MIN_PLAUSIBLE_MILES_PER_PERCENT..MAX_PLAUSIBLE_MILES_PER_PERCENT) {
            return previousRolling
        }
        val clampedAlpha = alpha.coerceIn(0.05, 1.0)
        val prev = previousRolling?.takeIf {
            it.isFinite() && it in MIN_PLAUSIBLE_MILES_PER_PERCENT..MAX_PLAUSIBLE_MILES_PER_PERCENT
        }
        val blended = if (prev != null) {
            (1.0 - clampedAlpha) * prev + clampedAlpha * observedMilesPerPercent
        } else {
            observedMilesPerPercent
        }
        return blended.coerceIn(MIN_PLAUSIBLE_MILES_PER_PERCENT, MAX_PLAUSIBLE_MILES_PER_PERCENT)
    }

    /**
     * Updates a vehicle profile's rolling `milesPerPercent` from a completed EV trip when
     * `distanceMiles >= 2.0 mi` and `evBatteryUsedPercent >= 1%`.
     */
    fun updateRollingEfficiencyFromCompletedTrip(
        previousRolling: Double?,
        distanceMiles: Double,
        evBatteryUsedPercent: Int?
    ): Double? {
        if (!distanceMiles.isFinite() || distanceMiles < MIN_COMPLETED_TRIP_MILES_FOR_EFFICIENCY) {
            return previousRolling
        }
        if (evBatteryUsedPercent == null || evBatteryUsedPercent < MIN_COMPLETED_TRIP_USED_PCT_FOR_EFFICIENCY) {
            return previousRolling
        }
        val tripMiPerPct = distanceMiles / evBatteryUsedPercent.toDouble()
        return blendRollingMilesPerPercent(
            previousRolling = previousRolling,
            observedMilesPerPercent = tripMiPerPct,
            alpha = ROLLING_EFFICIENCY_TRIP_ALPHA
        )
    }

    /**
     * Pure per-route EV battery usage & arrival estimator shared by Android Auto and Phone UIs.
     *
     * Returns `null` when [currentSocPct] is unavailable (e.g., non-EV vehicle or no known SoC).
     */
    fun estimateRouteEvUsage(
        distanceMeters: Int,
        currentSocPct: Float?,
        milesPerPercent: Double?,
        useMetricUnits: Boolean = false,
        isBaselineFallback: Boolean = false
    ): RouteEvUsageEstimate? {
        val cleanSoc = currentSocPct?.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: return null
        val validMiPerPct = milesPerPercent?.takeIf {
            it.isFinite() && it in MIN_PLAUSIBLE_MILES_PER_PERCENT..MAX_PLAUSIBLE_MILES_PER_PERCENT
        }
        val effectiveMiPerPct = validMiPerPct ?: DEFAULT_MILES_PER_PERCENT
        val isBaseline = validMiPerPct == null || isBaselineFallback

        val distanceMiles = distanceMeters.coerceAtLeast(0).toDouble() / METERS_PER_MILE
        val rawUsedPct = if (distanceMiles > 0.0) distanceMiles / effectiveMiPerPct else 0.0
        val estimatedUsedPercent = kotlin.math.round(rawUsedPct).toInt().coerceIn(0, 100)
        val roundedCurrentSoc = kotlin.math.round(cleanSoc.toDouble()).toInt().coerceIn(0, 100)
        val estimatedArrivalPercent = (roundedCurrentSoc - estimatedUsedPercent).coerceIn(0, 100)
        val estimatedArrivalRangeMiles = (estimatedArrivalPercent.toDouble() * effectiveMiPerPct).coerceAtLeast(0.0)
        val estimatedArrivalRangeDisplay = if (useMetricUnits) {
            val km = kotlin.math.round(estimatedArrivalRangeMiles * KM_PER_MILE).toInt().coerceAtLeast(0)
            "$km km"
        } else {
            val mi = kotlin.math.round(estimatedArrivalRangeMiles).toInt().coerceAtLeast(0)
            "$mi mi"
        }

        return RouteEvUsageEstimate(
            estimatedUsedPercent = estimatedUsedPercent,
            estimatedArrivalPercent = estimatedArrivalPercent,
            estimatedArrivalRangeMiles = estimatedArrivalRangeMiles,
            estimatedArrivalRangeDisplay = estimatedArrivalRangeDisplay,
            isEstimateBaseline = isBaseline,
            rawUsedPercent = rawUsedPct.coerceIn(0.0, 100.0)
        )
    }

    /**
     * Computes the signed EV battery-percent delta (`+/- X.X%`) between an alternative route and
     * the primary route for on-map pills, using arrival-SoC sign convention:
     * positive (`+X.X%`) when the alternative saves battery, negative (`-X.X%`) when it uses more.
     */
    fun computeRouteBatteryDelta(
        primaryDistanceMeters: Int,
        alternativeDistanceMeters: Int,
        milesPerPercent: Double?
    ): RouteEvBatteryDelta? {
        val validMiPerPct = milesPerPercent?.takeIf {
            it.isFinite() && it in MIN_PLAUSIBLE_MILES_PER_PERCENT..MAX_PLAUSIBLE_MILES_PER_PERCENT
        } ?: return null
        val primaryMiles = primaryDistanceMeters.coerceAtLeast(0).toDouble() / METERS_PER_MILE
        val altMiles = alternativeDistanceMeters.coerceAtLeast(0).toDouble() / METERS_PER_MILE
        val rawDeltaPct = ((primaryMiles - altMiles) / validMiPerPct).coerceIn(-100.0, 100.0)
        return buildRouteBatteryDelta(rawDeltaPct)
    }

    /**
     * Computes the signed EV battery-percent delta (`+/- X.X%`) from two precomputed
     * [RouteEvUsageEstimate] values (`primaryEstimate.rawUsedPercent - alternativeEstimate.rawUsedPercent`).
     */
    fun computeRouteBatteryDelta(
        primaryEstimate: RouteEvUsageEstimate?,
        alternativeEstimate: RouteEvUsageEstimate?
    ): RouteEvBatteryDelta? {
        if (primaryEstimate == null || alternativeEstimate == null) return null
        val primaryUsed = primaryEstimate.rawUsedPercent.takeIf { it.isFinite() } ?: return null
        val altUsed = alternativeEstimate.rawUsedPercent.takeIf { it.isFinite() } ?: return null
        return buildRouteBatteryDelta((primaryUsed - altUsed).coerceIn(-100.0, 100.0))
    }

    private fun buildRouteBatteryDelta(rawDeltaPercent: Double): RouteEvBatteryDelta {
        val roundedTenths = kotlin.math.round(rawDeltaPercent * 10.0) / 10.0
        val normalized = if (kotlin.math.abs(roundedTenths) < 0.05) 0.0 else roundedTenths
        val label = when {
            normalized > 0.0 -> String.format(java.util.Locale.US, "+%.1f%%", normalized)
            normalized < 0.0 -> String.format(java.util.Locale.US, "-%.1f%%", kotlin.math.abs(normalized))
            else -> "0.0%"
        }
        return RouteEvBatteryDelta(
            signedDeltaPercent = normalized,
            formattedSignedLabel = label,
            isBatterySaving = normalized > 0.0,
            isNegligible = normalized == 0.0
        )
    }

    fun compute(
        batteryPercent: Float?,
        rangeRemainingMeters: Float?,
        isLowEnergy: Boolean? = null,
        evConfig: EvVehicleConfig = EvVehicleConfig(),
        avatarModel: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
        carHardwareIsElectric: Boolean? = null,
        remainingRouteMiles: Double? = null,
        tripDrivenMiles: Double = 0.0,
        tripStartBatteryPercent: Float? = null,
        previousEstimatedArrivalPercent: Int? = null,
        previousSmoothedArrivalPercent: Double? = null,
        updatedAtMs: Long = 0L,
        persistedRollingMilesPerPercent: Double? = null,
        persistedLastKnownBatteryPercent: Float? = null,
        recentEfficiencySamples: List<EvEfficiencySample> = emptyList(),
        previousRecentWindowMiPerKwh: Double? = null
    ): EvTelemetryState = computeWithSmoothing(
        batteryPercent = batteryPercent,
        rangeRemainingMeters = rangeRemainingMeters,
        isLowEnergy = isLowEnergy,
        evConfig = evConfig,
        avatarModel = avatarModel,
        carHardwareIsElectric = carHardwareIsElectric,
        remainingRouteMiles = remainingRouteMiles,
        tripDrivenMiles = tripDrivenMiles,
        tripStartBatteryPercent = tripStartBatteryPercent,
        previousEstimatedArrivalPercent = previousEstimatedArrivalPercent,
        previousSmoothedArrivalPercent = previousSmoothedArrivalPercent,
        updatedAtMs = updatedAtMs,
        persistedRollingMilesPerPercent = persistedRollingMilesPerPercent,
        persistedLastKnownBatteryPercent = persistedLastKnownBatteryPercent,
        recentEfficiencySamples = recentEfficiencySamples,
        previousRecentWindowMiPerKwh = previousRecentWindowMiPerKwh
    ).state

    fun computeWithSmoothing(
        batteryPercent: Float?,
        rangeRemainingMeters: Float?,
        isLowEnergy: Boolean? = null,
        evConfig: EvVehicleConfig = EvVehicleConfig(),
        avatarModel: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
        carHardwareIsElectric: Boolean? = null,
        remainingRouteMiles: Double? = null,
        tripDrivenMiles: Double = 0.0,
        tripStartBatteryPercent: Float? = null,
        previousEstimatedArrivalPercent: Int? = null,
        previousSmoothedArrivalPercent: Double? = null,
        updatedAtMs: Long = 0L,
        persistedRollingMilesPerPercent: Double? = null,
        persistedLastKnownBatteryPercent: Float? = null,
        recentEfficiencySamples: List<EvEfficiencySample> = emptyList(),
        previousRecentWindowMiPerKwh: Double? = null,
        advanceRecentWindowEma: Boolean = true
    ): EstimateWithSmoothing {
        val normConfig = evConfig.normalized()
        val resolvedIsElectric = normConfig.isResolvedElectric(
            avatarModel = avatarModel,
            carHardwareIsElectric = carHardwareIsElectric
        )
        if (!resolvedIsElectric) {
            return EstimateWithSmoothing(
                state = EvTelemetryState(
                    isElectricSourceActive = false,
                    updatedAtMs = updatedAtMs
                ),
                smoothedArrivalPercent = null
            )
        }

        val cleanBatt = batteryPercent?.takeIf { it.isFinite() }?.coerceIn(0f, 100f)
        val cleanRangeMeters = rangeRemainingMeters?.takeIf { it.isFinite() && it >= 0f }
        val cleanPersistedRolling = persistedRollingMilesPerPercent?.takeIf {
            it.isFinite() && it in MIN_PLAUSIBLE_MILES_PER_PERCENT..MAX_PLAUSIBLE_MILES_PER_PERCENT
        }
        val cleanPersistedSoc = persistedLastKnownBatteryPercent?.takeIf { it.isFinite() }?.coerceIn(0f, 100f)
        val baselineMiPerPct = resolveBaselineMilesPerPercent(normConfig, avatarModel)
        val hasEnergyData = cleanBatt != null || cleanRangeMeters != null || isLowEnergy != null
        val isElectricSourceActive = (carHardwareIsElectric == true) || hasEnergyData

        if (!isElectricSourceActive) {
            return EstimateWithSmoothing(
                state = EvTelemetryState(
                    isElectricSourceActive = false,
                    updatedAtMs = updatedAtMs,
                    effectiveMilesPerPercent = cleanPersistedRolling ?: baselineMiPerPct,
                    lastKnownBatteryPercent = cleanPersistedSoc
                ),
                smoothedArrivalPercent = null
            )
        }

        val carRangeMiles = cleanRangeMeters
            ?.takeIf { it > 0f }
            ?.let { it.toDouble() / METERS_PER_MILE }
        val effectiveUsableKwh = normConfig.resolvedUsableBatteryKwh(avatarModel)

        val currentRangeMiles: Double?
        val gomPctPerMile: Double?
        val impliedFullRangeMiles: Double?

        if (carRangeMiles != null && carRangeMiles > 0.0) {
            currentRangeMiles = carRangeMiles
            if (cleanBatt != null && cleanBatt > 0f) {
                gomPctPerMile = cleanBatt.toDouble() / carRangeMiles
                impliedFullRangeMiles = 100.0 / gomPctPerMile
            } else {
                gomPctPerMile = null
                impliedFullRangeMiles = null
            }
        } else if (cleanBatt != null) {
            if (cleanPersistedRolling != null) {
                val fullPackRange = cleanPersistedRolling * 100.0
                val fallbackRangeMiles = cleanBatt.toDouble() * cleanPersistedRolling
                currentRangeMiles = fallbackRangeMiles
                impliedFullRangeMiles = fullPackRange
                gomPctPerMile = 1.0 / cleanPersistedRolling
            } else if (effectiveUsableKwh != null && effectiveUsableKwh > 0.0) {
                val fullPackRange = effectiveUsableKwh * normConfig.evBaselineMiPerKwh
                val fallbackRangeMiles = (cleanBatt.toDouble() / 100.0) * fullPackRange
                currentRangeMiles = fallbackRangeMiles
                impliedFullRangeMiles = fullPackRange
                gomPctPerMile = if (cleanBatt > 0f && fallbackRangeMiles > 0.0) {
                    cleanBatt.toDouble() / fallbackRangeMiles
                } else if (fullPackRange > 0.0) {
                    100.0 / fullPackRange
                } else {
                    null
                }
            } else if (cleanRangeMeters != null && cleanRangeMeters == 0f && cleanBatt == 0f) {
                currentRangeMiles = 0.0
                gomPctPerMile = null
                impliedFullRangeMiles = null
            } else {
                currentRangeMiles = null
                gomPctPerMile = null
                impliedFullRangeMiles = null
            }
        } else if (cleanRangeMeters != null && cleanRangeMeters == 0f) {
            currentRangeMiles = 0.0
            gomPctPerMile = null
            impliedFullRangeMiles = null
        } else {
            currentRangeMiles = null
            gomPctPerMile = null
            impliedFullRangeMiles = null
        }

        // Live trip efficiency blending once >= 4.0 mi driven and >= 2.0% battery drop
        val blendedPctPerMile: Double? = if (gomPctPerMile != null && gomPctPerMile > 0.0) {
            val startBatt = tripStartBatteryPercent?.takeIf { it.isFinite() }?.toDouble()
            val curBatt = cleanBatt?.toDouble()
            val driven = tripDrivenMiles.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            if (startBatt != null && curBatt != null && driven >= MIN_TRIP_MILES_FOR_BLENDING) {
                val dropPct = startBatt - curBatt
                if (dropPct >= MIN_BATTERY_DROP_PCT_FOR_BLENDING) {
                    val actualPctPerMile = dropPct / driven
                    val weight = ((driven - MIN_TRIP_MILES_FOR_BLENDING) / BLEND_RAMP_MILES)
                        .coerceIn(0.0, MAX_ACTUAL_BLEND_WEIGHT)
                    (1.0 - weight) * gomPctPerMile + weight * actualPctPerMile
                } else {
                    gomPctPerMile
                }
            } else {
                gomPctPerMile
            }
        } else {
            null
        }

        val cleanRemainingMiles = remainingRouteMiles?.takeIf { it.isFinite() && it >= 0.0 }
        var estimatedArrivalPercent: Int? = null
        var nextSmoothedArrivalPct: Double? = null
        var estimatedArrivalRangeMiles: Double? = null

        if (cleanRemainingMiles != null) {
            if (cleanBatt != null && blendedPctPerMile != null && blendedPctPerMile > 0.0) {
                val rawArrivalPct = (cleanBatt.toDouble() - cleanRemainingMiles * blendedPctPerMile)
                    .coerceIn(0.0, 99.0)
                val prevSmoothed = previousSmoothedArrivalPercent?.takeIf { it.isFinite() }
                val emaArrivalPct = if (
                    prevSmoothed == null ||
                    kotlin.math.abs(rawArrivalPct - prevSmoothed) >= ARRIVAL_SNAP_DELTA_PCT
                ) {
                    rawArrivalPct
                } else {
                    (prevSmoothed + ARRIVAL_EMA_ALPHA * (rawArrivalPct - prevSmoothed))
                        .coerceIn(0.0, 99.0)
                }
                nextSmoothedArrivalPct = emaArrivalPct

                val roundedCandidate = kotlin.math.round(emaArrivalPct).toInt().coerceIn(0, 99)
                estimatedArrivalPercent = if (
                    previousEstimatedArrivalPercent != null &&
                    kotlin.math.abs(emaArrivalPct - previousEstimatedArrivalPercent.toDouble()) <
                    (0.5 + ARRIVAL_HYSTERESIS_PCT)
                ) {
                    previousEstimatedArrivalPercent.coerceIn(0, 99)
                } else {
                    roundedCandidate
                }

                estimatedArrivalRangeMiles = if (
                    currentRangeMiles != null &&
                    gomPctPerMile != null &&
                    gomPctPerMile > 0.0
                ) {
                    (currentRangeMiles - cleanRemainingMiles * (blendedPctPerMile / gomPctPerMile))
                        .coerceAtLeast(0.0)
                } else if (impliedFullRangeMiles != null && impliedFullRangeMiles > 0.0) {
                    (emaArrivalPct / 100.0) * impliedFullRangeMiles
                } else {
                    null
                }
            } else if (currentRangeMiles != null) {
                estimatedArrivalRangeMiles = (currentRangeMiles - cleanRemainingMiles)
                    .coerceAtLeast(0.0)
            }
        }

        val baseFreeDriveTier = classifyRangeTier(
            rangeMiles = currentRangeMiles,
            amberMiles = normConfig.evAmberRangeMiles,
            redMiles = normConfig.evRedRangeMiles
        )
        val freeDriveAlertTier = if (isLowEnergy == true && baseFreeDriveTier == EvRangeAlertTier.NORMAL) {
            EvRangeAlertTier.AMBER
        } else {
            baseFreeDriveTier
        }
        val arrivalAlertTier = classifyRangeTier(
            rangeMiles = estimatedArrivalRangeMiles,
            amberMiles = normConfig.evAmberRangeMiles,
            redMiles = normConfig.evRedRangeMiles
        )

        val liveEffectiveMiPerPct = if (blendedPctPerMile != null && blendedPctPerMile > 0.0) {
            (1.0 / blendedPctPerMile).coerceIn(MIN_PLAUSIBLE_MILES_PER_PERCENT, MAX_PLAUSIBLE_MILES_PER_PERCENT)
        } else {
            cleanPersistedRolling ?: baselineMiPerPct
        }
        val cleanStartBatt = tripStartBatteryPercent?.takeIf { it.isFinite() }?.coerceIn(0f, 100f)
        val tripUsedPct = computeTripBatteryUsedPercent(cleanStartBatt, cleanBatt)
        val tripAvgMiPerKwh = computeTripAvgMiPerKwh(
            tripDrivenMiles = tripDrivenMiles,
            startBatteryPercent = cleanStartBatt,
            currentBatteryPercent = cleanBatt,
            usableBatteryKwh = effectiveUsableKwh
        )
        val effectiveBaselineMiPerKwh = if (effectiveUsableKwh != null && effectiveUsableKwh > 0.0) {
            ((100.0 * liveEffectiveMiPerPct) / effectiveUsableKwh)
                .takeIf { it.isFinite() && it in RECENT_EFFICIENCY_MIN_MI_PER_KWH..RECENT_EFFICIENCY_MAX_MI_PER_KWH }
                ?: normConfig.evBaselineMiPerKwh
        } else {
            normConfig.evBaselineMiPerKwh
        }
        val prevRecentClamped = previousRecentWindowMiPerKwh
            ?.takeIf { it.isFinite() }
            ?.coerceIn(RECENT_EFFICIENCY_MIN_MI_PER_KWH, RECENT_EFFICIENCY_MAX_MI_PER_KWH)
        val recentWindowMiPerKwh = if (
            !advanceRecentWindowEma &&
            recentEfficiencySamples.size >= 2 &&
            prevRecentClamped != null
        ) {
            prevRecentClamped
        } else {
            computeRecentWindowMiPerKwh(
                samples = recentEfficiencySamples,
                usableBatteryKwh = effectiveUsableKwh,
                effectiveBaselineMiPerKwh = effectiveBaselineMiPerKwh,
                previousRecentWindowMiPerKwh = previousRecentWindowMiPerKwh
            )
        }

        return EstimateWithSmoothing(
            state = EvTelemetryState(
                batteryPercent = cleanBatt,
                currentRangeMiles = currentRangeMiles,
                estimatedArrivalPercent = estimatedArrivalPercent,
                estimatedArrivalRangeMiles = estimatedArrivalRangeMiles,
                freeDriveAlertTier = freeDriveAlertTier,
                arrivalAlertTier = arrivalAlertTier,
                isElectricSourceActive = true,
                updatedAtMs = updatedAtMs,
                tripStartBatteryPercent = cleanStartBatt,
                tripBatteryUsedPercent = tripUsedPct,
                effectiveMilesPerPercent = liveEffectiveMiPerPct,
                lastKnownBatteryPercent = cleanBatt ?: cleanPersistedSoc,
                tripAvgMiPerKwh = tripAvgMiPerKwh,
                recentWindowMiPerKwh = recentWindowMiPerKwh
            ),
            smoothedArrivalPercent = nextSmoothedArrivalPct
        )
    }

    fun classifyRangeTier(
        rangeMiles: Double?,
        amberMiles: Int,
        redMiles: Int
    ): EvRangeAlertTier {
        if (rangeMiles == null || !rangeMiles.isFinite()) return EvRangeAlertTier.NORMAL
        return when {
            rangeMiles <= redMiles.toDouble() -> EvRangeAlertTier.RED
            rangeMiles <= amberMiles.toDouble() -> EvRangeAlertTier.AMBER
            else -> EvRangeAlertTier.NORMAL
        }
    }
}



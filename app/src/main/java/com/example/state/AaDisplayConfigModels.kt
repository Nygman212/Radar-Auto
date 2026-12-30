package com.example.state

import java.util.Locale

/**
 * Pure-JVM pixel rectangle replacement for Android Auto viewport and stable-area bounds
 * (`ZERO` `android.*` and `ZERO` `org.json.*` dependencies).
 */
data class ViewportBoundsPx(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0
) {
    val width: Int
        get() = (right - left).coerceAtLeast(0)

    val height: Int
        get() = (bottom - top).coerceAtLeast(0)

    val isEmpty: Boolean
        get() = left >= right || top >= bottom

    fun formatCompact(): String = "[$left,$top - $right,$bottom] (${width}x${height})"

    companion object {
        val EMPTY: ViewportBoundsPx = ViewportBoundsPx(0, 0, 0, 0)
    }
}

/**
 * Physical / effective Android Auto head-unit screen geometry classification.
 */
enum class AaDisplayShapeClass(
    val wireName: String,
    val displayLabel: String
) {
    STANDARD_RECT(
        wireName = "standard_rect",
        displayLabel = "Standard Rectangle"
    ),
    RIGHT_WING_TEARDROP(
        wireName = "right_wing_teardrop",
        displayLabel = "Right-Wing / Teardrop"
    ),
    SLANTED_TRAPEZOID(
        wireName = "slanted_trapezoid",
        displayLabel = "Slanted / Trapezoid"
    ),
    CIRCULAR_OR_FOUR_CORNER(
        wireName = "circular_or_four_corner",
        displayLabel = "Circular / 4-Corner"
    );

    companion object {
        fun fromStorageName(raw: String?): AaDisplayShapeClass {
            val token = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return STANDARD_RECT
            return entries.firstOrNull {
                it.name.equals(token, ignoreCase = true) ||
                    it.wireName.equals(token, ignoreCase = true)
            } ?: STANDARD_RECT
        }
    }
}

/**
 * Per-vehicle user override for [AaDisplayShapeClass] (`AUTO` defers to live surface geometry).
 */
enum class AaDisplayShapeOverride(
    val displayLabel: String,
    val forcedShape: AaDisplayShapeClass?
) {
    AUTO(
        displayLabel = "Auto-Detect",
        forcedShape = null
    ),
    STANDARD_RECT(
        displayLabel = "Standard Rectangle",
        forcedShape = AaDisplayShapeClass.STANDARD_RECT
    ),
    RIGHT_WING_TEARDROP(
        displayLabel = "Right-Wing / Teardrop",
        forcedShape = AaDisplayShapeClass.RIGHT_WING_TEARDROP
    ),
    SLANTED_TRAPEZOID(
        displayLabel = "Slanted / Trapezoid",
        forcedShape = AaDisplayShapeClass.SLANTED_TRAPEZOID
    ),
    CIRCULAR_OR_FOUR_CORNER(
        displayLabel = "Circular / 4-Corner",
        forcedShape = AaDisplayShapeClass.CIRCULAR_OR_FOUR_CORNER
    );

    fun resolve(
        detectedShape: AaDisplayShapeClass = AaDisplayShapeClass.STANDARD_RECT
    ): AaDisplayShapeClass = forcedShape ?: detectedShape

    companion object {
        fun fromStorageName(raw: String?): AaDisplayShapeOverride {
            val token = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return AUTO
            return entries.firstOrNull {
                it.name.equals(token, ignoreCase = true) ||
                    it.forcedShape?.wireName?.equals(token, ignoreCase = true) == true
            } ?: AUTO
        }
    }
}

/**
 * Per-vehicle placement mode for the Android Auto `DrivingSessionPanelView` (`SESSION`) card.
 */
enum class AaSessionBarMode(
    val displayLabel: String
) {
    AUTO("Auto"),
    STANDARD_TOP_RIGHT("Standard Top-Right"),
    COMPACT_LEFT_TUCK("Compact Left-Tuck");

    fun resolveEffective(
        effectiveShape: AaDisplayShapeClass,
        playCompliantModeEnabled: Boolean = false
    ): AaSessionBarMode {
        if (playCompliantModeEnabled) return STANDARD_TOP_RIGHT
        if (this != AUTO) return this
        return when (effectiveShape) {
            AaDisplayShapeClass.STANDARD_RECT,
            AaDisplayShapeClass.SLANTED_TRAPEZOID -> STANDARD_TOP_RIGHT
            AaDisplayShapeClass.RIGHT_WING_TEARDROP,
            AaDisplayShapeClass.CIRCULAR_OR_FOUR_CORNER -> COMPACT_LEFT_TUCK
        }
    }

    companion object {
        fun fromStorageName(raw: String?): AaSessionBarMode {
            val token = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return AUTO
            return entries.firstOrNull { it.name.equals(token, ignoreCase = true) } ?: AUTO
        }
    }
}

/**
 * Per-vehicle layout orientation for the 3-action Android Auto right map controls
 * (`Search`, context-aware `Detour` / `Radar Bands`, and `Settings`).
 */
enum class AaRightControlsLayout(
    val displayLabel: String
) {
    AUTO("Auto"),
    VERTICAL_RAIL("Vertical Right Rail"),
    HORIZONTAL_ABOVE_POD("Horizontal Above Pod");

    fun resolveEffective(
        effectiveShape: AaDisplayShapeClass,
        playCompliantModeEnabled: Boolean = false
    ): AaRightControlsLayout {
        if (playCompliantModeEnabled) return VERTICAL_RAIL
        if (this != AUTO) return this
        return when (effectiveShape) {
            AaDisplayShapeClass.STANDARD_RECT -> VERTICAL_RAIL
            AaDisplayShapeClass.RIGHT_WING_TEARDROP,
            AaDisplayShapeClass.SLANTED_TRAPEZOID,
            AaDisplayShapeClass.CIRCULAR_OR_FOUR_CORNER -> HORIZONTAL_ABOVE_POD
        }
    }

    companion object {
        fun fromStorageName(raw: String?): AaRightControlsLayout {
            val token = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return AUTO
            return entries.firstOrNull { it.name.equals(token, ignoreCase = true) } ?: AUTO
        }
    }
}

/**
 * Per-vehicle Android Auto display shape, HUD layout mode, edge trim, and modal dialog offset
 * configuration persisted inside each [VehicleProfile].
 */
data class AaVehicleDisplayConfig(
    val shapeOverride: AaDisplayShapeOverride = AaDisplayShapeOverride.AUTO,
    val sessionBarMode: AaSessionBarMode = AaSessionBarMode.AUTO,
    val rightControlsLayout: AaRightControlsLayout = AaRightControlsLayout.AUTO,
    val topTrimDp: Int = 0,
    val leftTrimDp: Int = 0,
    val rightTrimDp: Int = 0,
    val bottomTrimDp: Int = 0,
    val dialogOffsetXDp: Int = 0,
    val dialogOffsetYDp: Int = 0,
    val autoWingConfirmed: Boolean = false,
    val carVerticalAnchorPct: Int = 68
) {
    val isDefault: Boolean
        get() = shapeOverride == AaDisplayShapeOverride.AUTO &&
            sessionBarMode == AaSessionBarMode.AUTO &&
            rightControlsLayout == AaRightControlsLayout.AUTO &&
            topTrimDp == 0 &&
            leftTrimDp == 0 &&
            rightTrimDp == 0 &&
            bottomTrimDp == 0 &&
            dialogOffsetXDp == 0 &&
            dialogOffsetYDp == 0 &&
            !autoWingConfirmed &&
            carVerticalAnchorPct == DEFAULT_CAR_VERTICAL_ANCHOR_PCT

    val hasNonZeroTrimsOrOffsets: Boolean
        get() = topTrimDp != 0 ||
            leftTrimDp != 0 ||
            rightTrimDp != 0 ||
            bottomTrimDp != 0 ||
            dialogOffsetXDp != 0 ||
            dialogOffsetYDp != 0

    fun normalized(): AaVehicleDisplayConfig = copy(
        topTrimDp = topTrimDp.coerceIn(MIN_TOP_TRIM_DP, MAX_TOP_TRIM_DP),
        leftTrimDp = leftTrimDp.coerceIn(MIN_LEFT_TRIM_DP, MAX_LEFT_TRIM_DP),
        rightTrimDp = rightTrimDp.coerceIn(MIN_RIGHT_TRIM_DP, MAX_RIGHT_TRIM_DP),
        bottomTrimDp = bottomTrimDp.coerceIn(MIN_BOTTOM_TRIM_DP, MAX_BOTTOM_TRIM_DP),
        dialogOffsetXDp = dialogOffsetXDp.coerceIn(MIN_DIALOG_OFFSET_X_DP, MAX_DIALOG_OFFSET_X_DP),
        dialogOffsetYDp = dialogOffsetYDp.coerceIn(MIN_DIALOG_OFFSET_Y_DP, MAX_DIALOG_OFFSET_Y_DP),
        carVerticalAnchorPct = carVerticalAnchorPct.coerceIn(
            MIN_CAR_VERTICAL_ANCHOR_PCT,
            MAX_CAR_VERTICAL_ANCHOR_PCT
        )
    )

    internal fun equalsNormalized(other: AaVehicleDisplayConfig): Boolean {
        if (this === other) return true
        return shapeOverride == other.shapeOverride &&
            sessionBarMode == other.sessionBarMode &&
            rightControlsLayout == other.rightControlsLayout &&
            autoWingConfirmed == other.autoWingConfirmed &&
            topTrimDp.coerceIn(MIN_TOP_TRIM_DP, MAX_TOP_TRIM_DP) ==
                other.topTrimDp.coerceIn(MIN_TOP_TRIM_DP, MAX_TOP_TRIM_DP) &&
            leftTrimDp.coerceIn(MIN_LEFT_TRIM_DP, MAX_LEFT_TRIM_DP) ==
                other.leftTrimDp.coerceIn(MIN_LEFT_TRIM_DP, MAX_LEFT_TRIM_DP) &&
            rightTrimDp.coerceIn(MIN_RIGHT_TRIM_DP, MAX_RIGHT_TRIM_DP) ==
                other.rightTrimDp.coerceIn(MIN_RIGHT_TRIM_DP, MAX_RIGHT_TRIM_DP) &&
            bottomTrimDp.coerceIn(MIN_BOTTOM_TRIM_DP, MAX_BOTTOM_TRIM_DP) ==
                other.bottomTrimDp.coerceIn(MIN_BOTTOM_TRIM_DP, MAX_BOTTOM_TRIM_DP) &&
            dialogOffsetXDp.coerceIn(MIN_DIALOG_OFFSET_X_DP, MAX_DIALOG_OFFSET_X_DP) ==
                other.dialogOffsetXDp.coerceIn(MIN_DIALOG_OFFSET_X_DP, MAX_DIALOG_OFFSET_X_DP) &&
            dialogOffsetYDp.coerceIn(MIN_DIALOG_OFFSET_Y_DP, MAX_DIALOG_OFFSET_Y_DP) ==
                other.dialogOffsetYDp.coerceIn(MIN_DIALOG_OFFSET_Y_DP, MAX_DIALOG_OFFSET_Y_DP) &&
            carVerticalAnchorPct.coerceIn(MIN_CAR_VERTICAL_ANCHOR_PCT, MAX_CAR_VERTICAL_ANCHOR_PCT) ==
                other.carVerticalAnchorPct.coerceIn(MIN_CAR_VERTICAL_ANCHOR_PCT, MAX_CAR_VERTICAL_ANCHOR_PCT)
    }

    fun resetTrimsAndOffsetsToZero(keepModeOverrides: Boolean = true): AaVehicleDisplayConfig =
        if (keepModeOverrides) {
            copy(
                topTrimDp = 0,
                leftTrimDp = 0,
                rightTrimDp = 0,
                bottomTrimDp = 0,
                dialogOffsetXDp = 0,
                dialogOffsetYDp = 0
            )
        } else {
            DEFAULT
        }

    fun formatCompactSummary(): String {
        val norm = normalized()
        return buildString(144) {
            append("shape=")
            append(norm.shapeOverride.name)
            append(" | session=")
            append(norm.sessionBarMode.name)
            append(" | rail=")
            append(norm.rightControlsLayout.name)
            append(" | trimDp=[T=")
            append(norm.topTrimDp)
            append(" L=")
            append(norm.leftTrimDp)
            append(" R=")
            append(norm.rightTrimDp)
            append(" B=")
            append(norm.bottomTrimDp)
            append("] | dlgDp=[X=")
            append(norm.dialogOffsetXDp)
            append(" Y=")
            append(norm.dialogOffsetYDp)
            append("] | wingConfirmed=")
            append(norm.autoWingConfirmed)
            append(" | carAnchorPct=")
            append(norm.carVerticalAnchorPct)
        }
    }

    /**
     * Pure-Kotlin (`ZERO` `org.json.*`) clipboard/shareable JSON preset codec for
     * [AaVehicleDisplayConfig]. Never throws on malformed or oversized input.
     */
    object PresetJsonCodec {
        const val SCHEMA_ID: String = "radarhud_aa_trim_preset_v1"
        const val SCHEMA_VERSION: Int = 1
        const val MAX_CLIPBOARD_CHARS: Int = 8_192

        sealed interface DecodeResult {
            data class Success(
                val config: AaVehicleDisplayConfig,
                val modelHint: String?
            ) : DecodeResult

            data class Error(val reason: String) : DecodeResult
        }

        fun encode(
            config: AaVehicleDisplayConfig,
            modelHint: String? = null
        ): String {
            val norm = config.normalized()
            val cleanHint = modelHint?.trim()?.takeIf { it.isNotEmpty() }
            return buildString(320) {
                append("{\n")
                append("  \"schema\": ").append(PureAaJson.quote(SCHEMA_ID)).append(",\n")
                append("  \"schemaVersion\": ").append(SCHEMA_VERSION).append(",\n")
                if (cleanHint != null) {
                    append("  \"modelHint\": ").append(PureAaJson.quote(cleanHint)).append(",\n")
                }
                append("  \"shapeOverride\": ").append(PureAaJson.quote(norm.shapeOverride.name)).append(",\n")
                append("  \"sessionBarMode\": ").append(PureAaJson.quote(norm.sessionBarMode.name)).append(",\n")
                append("  \"rightControlsLayout\": ").append(PureAaJson.quote(norm.rightControlsLayout.name)).append(",\n")
                append("  \"topTrimDp\": ").append(norm.topTrimDp).append(",\n")
                append("  \"leftTrimDp\": ").append(norm.leftTrimDp).append(",\n")
                append("  \"rightTrimDp\": ").append(norm.rightTrimDp).append(",\n")
                append("  \"bottomTrimDp\": ").append(norm.bottomTrimDp).append(",\n")
                append("  \"dialogOffsetXDp\": ").append(norm.dialogOffsetXDp).append(",\n")
                append("  \"dialogOffsetYDp\": ").append(norm.dialogOffsetYDp).append(",\n")
                append("  \"autoWingConfirmed\": ").append(norm.autoWingConfirmed).append(",\n")
                append("  \"carVerticalAnchorPct\": ").append(norm.carVerticalAnchorPct).append('\n')
                append('}')
            }
        }

        fun decode(rawJson: String?): DecodeResult {
            return try {
                if (rawJson == null || rawJson.isBlank()) {
                    return DecodeResult.Error("Preset JSON is empty.")
                }
                if (rawJson.length > MAX_CLIPBOARD_CHARS) {
                    return DecodeResult.Error("Preset JSON exceeds $MAX_CLIPBOARD_CHARS character limit.")
                }
                val trimmed = rawJson.trim()
                if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
                    return DecodeResult.Error("Malformed JSON braces.")
                }
                val root = PureAaJson.parseObject(trimmed)
                    ?: return DecodeResult.Error("Malformed JSON object.")

                val schemaVal = (root.fields["schema"] as? PureAaJson.Val.Str)?.value
                if (schemaVal != SCHEMA_ID) {
                    return DecodeResult.Error("Unsupported or missing preset schema.")
                }

                val versionField = root.fields["schemaVersion"]
                if (versionField != null) {
                    val parsedVersion = (versionField as? PureAaJson.Val.Num)?.toStrictIntOrNull()
                    if (parsedVersion != SCHEMA_VERSION) {
                        return DecodeResult.Error("Unsupported preset schemaVersion.")
                    }
                }

                val modelHintField = root.fields["modelHint"]
                val modelHint: String? = when (modelHintField) {
                    null, PureAaJson.Val.Null -> null
                    is PureAaJson.Val.Str -> modelHintField.value.trim().takeIf { it.isNotEmpty() }
                    else -> return DecodeResult.Error("Field 'modelHint' must be a string.")
                }

                fun readOptionalEnumToken(key: String): Result<String?> {
                    return when (val v = root.fields[key]) {
                        null, PureAaJson.Val.Null -> Result.success(null)
                        is PureAaJson.Val.Str -> Result.success(v.value)
                        else -> Result.failure(IllegalArgumentException("Field '$key' must be a string."))
                    }
                }

                fun readOptionalStrictInt(key: String, default: Int = 0): Result<Int> {
                    val v = root.fields[key] ?: return Result.success(default)
                    if (v === PureAaJson.Val.Null) return Result.success(default)
                    val parsed = (v as? PureAaJson.Val.Num)?.toStrictIntOrNull()
                        ?: return Result.failure(IllegalArgumentException("Field '$key' must be an integer."))
                    return Result.success(parsed)
                }

                val shapeToken = readOptionalEnumToken("shapeOverride")
                    .getOrElse { return DecodeResult.Error(it.message ?: "Invalid shapeOverride.") }
                val sessionToken = readOptionalEnumToken("sessionBarMode")
                    .getOrElse { return DecodeResult.Error(it.message ?: "Invalid sessionBarMode.") }
                val railToken = readOptionalEnumToken("rightControlsLayout")
                    .getOrElse { return DecodeResult.Error(it.message ?: "Invalid rightControlsLayout.") }

                val topTrim = readOptionalStrictInt("topTrimDp")
                    .getOrElse { return DecodeResult.Error(it.message ?: "Invalid topTrimDp.") }
                val leftTrim = readOptionalStrictInt("leftTrimDp")
                    .getOrElse { return DecodeResult.Error(it.message ?: "Invalid leftTrimDp.") }
                val rightTrim = readOptionalStrictInt("rightTrimDp")
                    .getOrElse { return DecodeResult.Error(it.message ?: "Invalid rightTrimDp.") }
                val bottomTrim = readOptionalStrictInt("bottomTrimDp")
                    .getOrElse { return DecodeResult.Error(it.message ?: "Invalid bottomTrimDp.") }
                val dialogX = readOptionalStrictInt("dialogOffsetXDp")
                    .getOrElse { return DecodeResult.Error(it.message ?: "Invalid dialogOffsetXDp.") }
                val dialogY = readOptionalStrictInt("dialogOffsetYDp")
                    .getOrElse { return DecodeResult.Error(it.message ?: "Invalid dialogOffsetYDp.") }
                val carVerticalAnchorPct = readOptionalStrictInt(
                    key = "carVerticalAnchorPct",
                    default = DEFAULT_CAR_VERTICAL_ANCHOR_PCT
                ).getOrElse { return DecodeResult.Error(it.message ?: "Invalid carVerticalAnchorPct.") }

                val autoWingConfirmed: Boolean = when (val wingVal = root.fields["autoWingConfirmed"]) {
                    null, PureAaJson.Val.Null -> false
                    is PureAaJson.Val.Bool -> wingVal.value
                    else -> return DecodeResult.Error("Field 'autoWingConfirmed' must be a boolean.")
                }

                val config = AaVehicleDisplayConfig(
                    shapeOverride = AaDisplayShapeOverride.fromStorageName(shapeToken),
                    sessionBarMode = AaSessionBarMode.fromStorageName(sessionToken),
                    rightControlsLayout = AaRightControlsLayout.fromStorageName(railToken),
                    topTrimDp = topTrim,
                    leftTrimDp = leftTrim,
                    rightTrimDp = rightTrim,
                    bottomTrimDp = bottomTrim,
                    dialogOffsetXDp = dialogX,
                    dialogOffsetYDp = dialogY,
                    autoWingConfirmed = autoWingConfirmed,
                    carVerticalAnchorPct = carVerticalAnchorPct
                ).normalized()

                DecodeResult.Success(
                    config = config,
                    modelHint = modelHint
                )
            } catch (_: Throwable) {
                DecodeResult.Error("Malformed preset JSON.")
            }
        }
    }

    companion object {
        val DEFAULT: AaVehicleDisplayConfig = AaVehicleDisplayConfig()

        const val MIN_TOP_TRIM_DP: Int = -48
        const val MAX_TOP_TRIM_DP: Int = 160
        val TOP_TRIM_DP_RANGE: IntRange = MIN_TOP_TRIM_DP..MAX_TOP_TRIM_DP

        const val MIN_LEFT_TRIM_DP: Int = -120
        const val MAX_LEFT_TRIM_DP: Int = 160
        val LEFT_TRIM_DP_RANGE: IntRange = MIN_LEFT_TRIM_DP..MAX_LEFT_TRIM_DP

        const val MIN_RIGHT_TRIM_DP: Int = -240
        const val MAX_RIGHT_TRIM_DP: Int = 240
        val RIGHT_TRIM_DP_RANGE: IntRange = MIN_RIGHT_TRIM_DP..MAX_RIGHT_TRIM_DP

        const val MIN_BOTTOM_TRIM_DP: Int = -48
        const val MAX_BOTTOM_TRIM_DP: Int = 160
        val BOTTOM_TRIM_DP_RANGE: IntRange = MIN_BOTTOM_TRIM_DP..MAX_BOTTOM_TRIM_DP

        const val MIN_DIALOG_OFFSET_X_DP: Int = -200
        const val MAX_DIALOG_OFFSET_X_DP: Int = 200
        val DIALOG_OFFSET_X_DP_RANGE: IntRange = MIN_DIALOG_OFFSET_X_DP..MAX_DIALOG_OFFSET_X_DP

        const val MIN_DIALOG_OFFSET_Y_DP: Int = -160
        const val MAX_DIALOG_OFFSET_Y_DP: Int = 160
        val DIALOG_OFFSET_Y_DP_RANGE: IntRange = MIN_DIALOG_OFFSET_Y_DP..MAX_DIALOG_OFFSET_Y_DP

        /** Default vertical car-avatar anchor percentage (`68` = lower-third cruise horizon; `50` = midpoint). */
        const val DEFAULT_CAR_VERTICAL_ANCHOR_PCT: Int = 68
        const val MIN_CAR_VERTICAL_ANCHOR_PCT: Int = 50
        const val MAX_CAR_VERTICAL_ANCHOR_PCT: Int = 80
        val CAR_VERTICAL_ANCHOR_PCT_RANGE: IntRange =
            MIN_CAR_VERTICAL_ANCHOR_PCT..MAX_CAR_VERTICAL_ANCHOR_PCT
    }
}

private const val FNV1A_32_OFFSET_BASIS: Int = -0x7ee3623b // 0x811c9dc5
private const val FNV1A_32_PRIME: Int = 0x01000193 // 16777619

/**
 * Deterministic pure-Kotlin 32-bit FNV-1a hash formatted as an 8-character lowercase hex string.
 */
fun fnv1a32Hex(input: String): String {
    var hash = FNV1A_32_OFFSET_BASIS
    for (byte in input.encodeToByteArray()) {
        hash = hash xor (byte.toInt() and 0xff)
        hash *= FNV1A_32_PRIME
    }
    return hash.toUInt().toString(16).padStart(8, '0').lowercase(Locale.US)
}

/**
 * Builds a privacy-safe diagnostic key (`"<AVATAR_MODEL>#<6-hex-fnv1a>"`) containing ZERO `:` hex
 * MAC pairs and ZERO raw user-authored vehicle names or Bluetooth identifiers.
 */
fun buildAaActiveVehicleKey(avatarModelName: String, profileId: String): String =
    "$avatarModelName#${fnv1a32Hex(profileId).take(6)}"

/**
 * Pure-JVM live / last-seen Android Auto surface & viewport geometry snapshot for phone-side
 * Diagnostics, parked calibration, and `CarHardwareSnoopLogger` session headers.
 */
data class AaViewportDiagnosticsSnapshot(
    val isLiveSession: Boolean = false,
    val capturedAtMs: Long = 0L,
    val surfaceWidthPx: Int = 0,
    val surfaceHeightPx: Int = 0,
    val surfaceDpi: Int = 0,
    val surfaceDensity: Float = 1f,
    val visibleBounds: ViewportBoundsPx = ViewportBoundsPx.EMPTY,
    val stableBounds: ViewportBoundsPx = ViewportBoundsPx.EMPTY,
    val leftOverhangRatio: Float = 0f,
    val topOverhangRatio: Float = 0f,
    val rightOverhangRatio: Float = 0f,
    val bottomOverhangRatio: Float = 0f,
    val persistentLeftOverhangDp: Float = 0f,
    val persistentTopOverhangDp: Float = 0f,
    val persistentRightOverhangDp: Float = 0f,
    val persistentBottomOverhangDp: Float = 0f,
    val detectedShape: AaDisplayShapeClass = AaDisplayShapeClass.STANDARD_RECT,
    val effectiveShape: AaDisplayShapeClass = AaDisplayShapeClass.STANDARD_RECT,
    val effectiveSessionBarMode: AaSessionBarMode = AaSessionBarMode.STANDARD_TOP_RIGHT,
    val effectiveRightControlsLayout: AaRightControlsLayout = AaRightControlsLayout.VERTICAL_RAIL,
    val useRightWingOverhang: Boolean = false,
    val isCompactLowDpi: Boolean = false,
    val isCompactHeightViewport: Boolean = false,
    val playCompliantModeActive: Boolean = false,
    val activeVehicleKey: String = "",
    val activeDisplayConfig: AaVehicleDisplayConfig = AaVehicleDisplayConfig.DEFAULT
) {
    val hasValidSurface: Boolean
        get() = surfaceWidthPx > 0 && surfaceHeightPx > 0

    val sourceBadge: String
        get() = if (isLiveSession) "[LIVE]" else "[LAST SEEN]"

    /**
     * Deterministic structural geometry key across surface dimensions, DPI, visible/stable rects,
     * detected/effective shapes, resolved session/rail modes, right-wing overhang state,
     * Play-compliant state, active vehicle key, and normalized [activeDisplayConfig].
     *
     * Strictly excludes [capturedAtMs] and [isLiveSession] so repeated layout callbacks with
     * unchanged geometry do not churn observers or snoop logs.
     */
    val geometryKey: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val cfg = activeDisplayConfig.normalized()
        buildString(192) {
            append(surfaceWidthPx).append('x').append(surfaceHeightPx)
            append('@').append(surfaceDpi)
            append("|vis=").append(visibleBounds.left).append(',')
                .append(visibleBounds.top).append(',')
                .append(visibleBounds.right).append(',')
                .append(visibleBounds.bottom)
            append("|stb=").append(stableBounds.left).append(',')
                .append(stableBounds.top).append(',')
                .append(stableBounds.right).append(',')
                .append(stableBounds.bottom)
            append("|det=").append(detectedShape.name)
            append("|eff=").append(effectiveShape.name)
            append("|ses=").append(effectiveSessionBarMode.name)
            append("|rail=").append(effectiveRightControlsLayout.name)
            append("|wing=").append(useRightWingOverhang)
            append("|play=").append(playCompliantModeActive)
            append("|veh=").append(activeVehicleKey)
            append("|cfg=").append(cfg.shapeOverride.name).append('/')
                .append(cfg.sessionBarMode.name).append('/')
                .append(cfg.rightControlsLayout.name).append('/')
                .append(cfg.topTrimDp).append('/')
                .append(cfg.leftTrimDp).append('/')
                .append(cfg.rightTrimDp).append('/')
                .append(cfg.bottomTrimDp).append('/')
                .append(cfg.dialogOffsetXDp).append('/')
                .append(cfg.dialogOffsetYDp).append('/')
                .append(cfg.autoWingConfirmed).append('/')
                .append(cfg.carVerticalAnchorPct)
        }
    }

    /**
     * Zero-allocation structural geometry equality matching `this.geometryKey == other.geometryKey`
     * across every field serialized into [geometryKey] while ignoring [capturedAtMs] and
     * [isLiveSession].
     */
    fun hasSameGeometryAs(other: AaViewportDiagnosticsSnapshot): Boolean {
        if (this === other) return true
        return surfaceWidthPx == other.surfaceWidthPx &&
            surfaceHeightPx == other.surfaceHeightPx &&
            surfaceDpi == other.surfaceDpi &&
            visibleBounds == other.visibleBounds &&
            stableBounds == other.stableBounds &&
            detectedShape == other.detectedShape &&
            effectiveShape == other.effectiveShape &&
            effectiveSessionBarMode == other.effectiveSessionBarMode &&
            effectiveRightControlsLayout == other.effectiveRightControlsLayout &&
            useRightWingOverhang == other.useRightWingOverhang &&
            playCompliantModeActive == other.playCompliantModeActive &&
            activeVehicleKey == other.activeVehicleKey &&
            activeDisplayConfig.equalsNormalized(other.activeDisplayConfig)
    }

    fun asDisconnectedLastSeen(): AaViewportDiagnosticsSnapshot =
        if (!isLiveSession) this else copy(isLiveSession = false)

    /**
     * Formats L/T/R/B overhang ratios using `|` and `%` delimiters
     * (e.g., `L=0.0% (0.000) | T=0.0% (0.000) | R=31.9% (0.319) | B=0.0% (0.000)`),
     * strictly avoiding comma-separated decimal pairs that would match `BARE_LAT_LON_PAIR_REGEX`
     * during sanitized diagnostic exports.
     */
    fun formatSanitizeSafeSummaryLine(): String = buildString(80) {
        append("L=").append(formatOverhangRatioToken(leftOverhangRatio))
        append(" | T=").append(formatOverhangRatioToken(topOverhangRatio))
        append(" | R=").append(formatOverhangRatioToken(rightOverhangRatio))
        append(" | B=").append(formatOverhangRatioToken(bottomOverhangRatio))
    }

    /**
     * Formats a single-line diagnostic/snoop summary containing [activeVehicleKey], dimensions,
     * visible/stable rects, `|`-delimited overhang ratios, shapes, and trims — with ZERO vehicle
     * names, ZERO raw profile IDs/MACs, and ZERO sanitizer-triggering tokens.
     */
    fun formatSnoopHeaderLine(): String {
        val vehLabel = activeVehicleKey
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
            .ifEmpty { "UNBOUND" }
        val safeDensity = if (surfaceDensity.isFinite() && surfaceDensity > 0f) surfaceDensity else 1f
        return buildString(320) {
            append("AA_VIEWPORT ")
            append(sourceBadge)
            append(" | veh=").append(vehLabel)
            append(" | surface=").append(surfaceWidthPx).append('x').append(surfaceHeightPx)
                .append('@').append(surfaceDpi).append("dpi (")
                .append(String.format(Locale.US, "%.2fx", safeDensity)).append(')')
            append(" | vis=").append(visibleBounds.formatCompact())
            append(" | stable=").append(stableBounds.formatCompact())
            append(" | overhang=[").append(formatSanitizeSafeSummaryLine()).append(']')
            append(" | persistDp=[L=").append(formatOneDecimal(persistentLeftOverhangDp))
                .append(" | T=").append(formatOneDecimal(persistentTopOverhangDp))
                .append(" | R=").append(formatOneDecimal(persistentRightOverhangDp))
                .append(" | B=").append(formatOneDecimal(persistentBottomOverhangDp)).append(']')
            append(" | detected=").append(detectedShape.name)
            append(" | effective=").append(effectiveShape.name)
            append(" | sessionMode=").append(effectiveSessionBarMode.name)
            append(" | railMode=").append(effectiveRightControlsLayout.name)
            append(" | useWing=").append(useRightWingOverhang)
            append(" | compactLowDpi=").append(isCompactLowDpi)
            append(" | compactHeight=").append(isCompactHeightViewport)
            append(" | play=").append(playCompliantModeActive)
            append(" | ").append(activeDisplayConfig.formatCompactSummary())
        }
    }

    private fun formatOverhangRatioToken(ratio: Float): String {
        val clean = if (ratio.isFinite()) ratio else 0f
        return String.format(Locale.US, "%.1f%% (%.3f)", clean * 100f, clean)
    }

    private fun formatOneDecimal(value: Float): String {
        val clean = if (value.isFinite()) value else 0f
        return String.format(Locale.US, "%.1f", clean)
    }

    /**
     * Pure-Kotlin (`ZERO` `org.json.*`) persistence codec for [AaViewportDiagnosticsSnapshot].
     */
    object JsonCodec {
        const val SCHEMA_ID: String = "radarhud_aa_viewport_diag_v1"
        const val SCHEMA_VERSION: Int = 1
        private const val MAX_JSON_CHARS: Int = 32_768

        fun encode(snapshot: AaViewportDiagnosticsSnapshot): String {
            val cfg = snapshot.activeDisplayConfig.normalized()
            return buildString(768) {
                append("{\n")
                append("  \"schema\": ").append(PureAaJson.quote(SCHEMA_ID)).append(",\n")
                append("  \"schemaVersion\": ").append(SCHEMA_VERSION).append(",\n")
                append("  \"isLiveSession\": ").append(snapshot.isLiveSession).append(",\n")
                append("  \"capturedAtMs\": ").append(snapshot.capturedAtMs).append(",\n")
                append("  \"surfaceWidthPx\": ").append(snapshot.surfaceWidthPx).append(",\n")
                append("  \"surfaceHeightPx\": ").append(snapshot.surfaceHeightPx).append(",\n")
                append("  \"surfaceDpi\": ").append(snapshot.surfaceDpi).append(",\n")
                append("  \"surfaceDensity\": ").append(PureAaJson.finiteFloatLiteral(snapshot.surfaceDensity, 1f)).append(",\n")
                append("  \"visibleBounds\": ").append(encodeBounds(snapshot.visibleBounds)).append(",\n")
                append("  \"stableBounds\": ").append(encodeBounds(snapshot.stableBounds)).append(",\n")
                append("  \"leftOverhangRatio\": ").append(PureAaJson.finiteFloatLiteral(snapshot.leftOverhangRatio, 0f)).append(",\n")
                append("  \"topOverhangRatio\": ").append(PureAaJson.finiteFloatLiteral(snapshot.topOverhangRatio, 0f)).append(",\n")
                append("  \"rightOverhangRatio\": ").append(PureAaJson.finiteFloatLiteral(snapshot.rightOverhangRatio, 0f)).append(",\n")
                append("  \"bottomOverhangRatio\": ").append(PureAaJson.finiteFloatLiteral(snapshot.bottomOverhangRatio, 0f)).append(",\n")
                append("  \"persistentLeftOverhangDp\": ").append(PureAaJson.finiteFloatLiteral(snapshot.persistentLeftOverhangDp, 0f)).append(",\n")
                append("  \"persistentTopOverhangDp\": ").append(PureAaJson.finiteFloatLiteral(snapshot.persistentTopOverhangDp, 0f)).append(",\n")
                append("  \"persistentRightOverhangDp\": ").append(PureAaJson.finiteFloatLiteral(snapshot.persistentRightOverhangDp, 0f)).append(",\n")
                append("  \"persistentBottomOverhangDp\": ").append(PureAaJson.finiteFloatLiteral(snapshot.persistentBottomOverhangDp, 0f)).append(",\n")
                append("  \"detectedShape\": ").append(PureAaJson.quote(snapshot.detectedShape.name)).append(",\n")
                append("  \"effectiveShape\": ").append(PureAaJson.quote(snapshot.effectiveShape.name)).append(",\n")
                append("  \"effectiveSessionBarMode\": ").append(PureAaJson.quote(snapshot.effectiveSessionBarMode.name)).append(",\n")
                append("  \"effectiveRightControlsLayout\": ").append(PureAaJson.quote(snapshot.effectiveRightControlsLayout.name)).append(",\n")
                append("  \"useRightWingOverhang\": ").append(snapshot.useRightWingOverhang).append(",\n")
                append("  \"isCompactLowDpi\": ").append(snapshot.isCompactLowDpi).append(",\n")
                append("  \"isCompactHeightViewport\": ").append(snapshot.isCompactHeightViewport).append(",\n")
                append("  \"playCompliantModeActive\": ").append(snapshot.playCompliantModeActive).append(",\n")
                append("  \"activeVehicleKey\": ").append(PureAaJson.quote(snapshot.activeVehicleKey)).append(",\n")
                append("  \"activeDisplayConfig\": {\n")
                append("    \"shapeOverride\": ").append(PureAaJson.quote(cfg.shapeOverride.name)).append(",\n")
                append("    \"sessionBarMode\": ").append(PureAaJson.quote(cfg.sessionBarMode.name)).append(",\n")
                append("    \"rightControlsLayout\": ").append(PureAaJson.quote(cfg.rightControlsLayout.name)).append(",\n")
                append("    \"topTrimDp\": ").append(cfg.topTrimDp).append(",\n")
                append("    \"leftTrimDp\": ").append(cfg.leftTrimDp).append(",\n")
                append("    \"rightTrimDp\": ").append(cfg.rightTrimDp).append(",\n")
                append("    \"bottomTrimDp\": ").append(cfg.bottomTrimDp).append(",\n")
                append("    \"dialogOffsetXDp\": ").append(cfg.dialogOffsetXDp).append(",\n")
                append("    \"dialogOffsetYDp\": ").append(cfg.dialogOffsetYDp).append(",\n")
                append("    \"autoWingConfirmed\": ").append(cfg.autoWingConfirmed).append(",\n")
                append("    \"carVerticalAnchorPct\": ").append(cfg.carVerticalAnchorPct).append('\n')
                append("  }\n")
                append('}')
            }
        }

        fun decode(rawJson: String?): AaViewportDiagnosticsSnapshot? {
            return try {
                if (rawJson == null || rawJson.isBlank() || rawJson.length > MAX_JSON_CHARS) {
                    return null
                }
                val trimmed = rawJson.trim()
                if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
                    return null
                }
                val root = PureAaJson.parseObject(trimmed) ?: return null

                val schemaField = root.fields["schema"]
                if (schemaField != null) {
                    val schemaStr = (schemaField as? PureAaJson.Val.Str)?.value ?: return null
                    if (schemaStr != SCHEMA_ID) return null
                } else if (!root.fields.containsKey("surfaceWidthPx") || !root.fields.containsKey("surfaceHeightPx")) {
                    return null
                }

                val versionField = root.fields["schemaVersion"]
                if (versionField != null) {
                    val ver = (versionField as? PureAaJson.Val.Num)?.toStrictIntOrNull() ?: return null
                    if (ver != SCHEMA_VERSION) return null
                }

                val widthPx = root.optInt("surfaceWidthPx", 0) ?: return null
                val heightPx = root.optInt("surfaceHeightPx", 0) ?: return null
                val dpi = root.optInt("surfaceDpi", 0) ?: return null
                val capturedAtMs = root.optLong("capturedAtMs", 0L) ?: return null
                val isLive = root.optBoolean("isLiveSession", false) ?: return null
                val density = root.optFloat("surfaceDensity", 1f) ?: return null

                val visibleBounds = decodeBounds(root.fields["visibleBounds"]) ?: return null
                val stableBounds = decodeBounds(root.fields["stableBounds"]) ?: return null

                val leftRatio = root.optFloat("leftOverhangRatio", 0f) ?: return null
                val topRatio = root.optFloat("topOverhangRatio", 0f) ?: return null
                val rightRatio = root.optFloat("rightOverhangRatio", 0f) ?: return null
                val bottomRatio = root.optFloat("bottomOverhangRatio", 0f) ?: return null

                val pLeftDp = root.optFloat("persistentLeftOverhangDp", 0f) ?: return null
                val pTopDp = root.optFloat("persistentTopOverhangDp", 0f) ?: return null
                val pRightDp = root.optFloat("persistentRightOverhangDp", 0f) ?: return null
                val pBottomDp = root.optFloat("persistentBottomOverhangDp", 0f) ?: return null

                val detectedShape = AaDisplayShapeClass.fromStorageName(root.optString("detectedShape"))
                val effectiveShape = AaDisplayShapeClass.fromStorageName(
                    root.optString("effectiveShape") ?: detectedShape.name
                )
                val effectiveSession = AaSessionBarMode.fromStorageName(
                    root.optString("effectiveSessionBarMode")
                ).let { parsed ->
                    if (parsed == AaSessionBarMode.AUTO) {
                        AaSessionBarMode.AUTO.resolveEffective(
                            effectiveShape = effectiveShape,
                            playCompliantModeEnabled = root.optBoolean("playCompliantModeActive", false) ?: false
                        )
                    } else {
                        parsed
                    }
                }
                val effectiveRail = AaRightControlsLayout.fromStorageName(
                    root.optString("effectiveRightControlsLayout")
                ).let { parsed ->
                    if (parsed == AaRightControlsLayout.AUTO) {
                        AaRightControlsLayout.AUTO.resolveEffective(
                            effectiveShape = effectiveShape,
                            playCompliantModeEnabled = root.optBoolean("playCompliantModeActive", false) ?: false
                        )
                    } else {
                        parsed
                    }
                }

                val useWing = root.optBoolean("useRightWingOverhang", false) ?: return null
                val compactLowDpi = root.optBoolean("isCompactLowDpi", false) ?: return null
                val compactHeight = root.optBoolean("isCompactHeightViewport", false) ?: return null
                val playCompliant = root.optBoolean("playCompliantModeActive", false) ?: return null
                val activeVehicleKey = root.optString("activeVehicleKey") ?: ""

                val displayConfig = decodeDisplayConfig(root.fields["activeDisplayConfig"]) ?: return null

                AaViewportDiagnosticsSnapshot(
                    isLiveSession = isLive,
                    capturedAtMs = capturedAtMs,
                    surfaceWidthPx = widthPx.coerceAtLeast(0),
                    surfaceHeightPx = heightPx.coerceAtLeast(0),
                    surfaceDpi = dpi.coerceAtLeast(0),
                    surfaceDensity = if (density.isFinite() && density > 0f) density else 1f,
                    visibleBounds = visibleBounds,
                    stableBounds = stableBounds,
                    leftOverhangRatio = leftRatio,
                    topOverhangRatio = topRatio,
                    rightOverhangRatio = rightRatio,
                    bottomOverhangRatio = bottomRatio,
                    persistentLeftOverhangDp = pLeftDp,
                    persistentTopOverhangDp = pTopDp,
                    persistentRightOverhangDp = pRightDp,
                    persistentBottomOverhangDp = pBottomDp,
                    detectedShape = detectedShape,
                    effectiveShape = effectiveShape,
                    effectiveSessionBarMode = effectiveSession,
                    effectiveRightControlsLayout = effectiveRail,
                    useRightWingOverhang = useWing,
                    isCompactLowDpi = compactLowDpi,
                    isCompactHeightViewport = compactHeight,
                    playCompliantModeActive = playCompliant,
                    activeVehicleKey = activeVehicleKey,
                    activeDisplayConfig = displayConfig
                )
            } catch (_: Throwable) {
                null
            }
        }

        private fun encodeBounds(bounds: ViewportBoundsPx): String =
            """{"left": ${bounds.left}, "top": ${bounds.top}, "right": ${bounds.right}, "bottom": ${bounds.bottom}}"""

        private fun decodeBounds(value: PureAaJson.Val?): ViewportBoundsPx? {
            return when (value) {
                null, PureAaJson.Val.Null -> ViewportBoundsPx.EMPTY
                is PureAaJson.Val.Obj -> {
                    val left = value.optInt("left", 0) ?: return null
                    val top = value.optInt("top", 0) ?: return null
                    val right = value.optInt("right", 0) ?: return null
                    val bottom = value.optInt("bottom", 0) ?: return null
                    ViewportBoundsPx(left = left, top = top, right = right, bottom = bottom)
                }
                else -> null
            }
        }

        private fun decodeDisplayConfig(value: PureAaJson.Val?): AaVehicleDisplayConfig? {
            return when (value) {
                null, PureAaJson.Val.Null -> AaVehicleDisplayConfig.DEFAULT
                is PureAaJson.Val.Obj -> {
                    val top = value.optInt("topTrimDp", 0) ?: return null
                    val left = value.optInt("leftTrimDp", 0) ?: return null
                    val right = value.optInt("rightTrimDp", 0) ?: return null
                    val bottom = value.optInt("bottomTrimDp", 0) ?: return null
                    val dx = value.optInt("dialogOffsetXDp", 0) ?: return null
                    val dy = value.optInt("dialogOffsetYDp", 0) ?: return null
                    val wing = value.optBoolean("autoWingConfirmed", false) ?: return null
                    val anchorPct = value.optInt(
                        "carVerticalAnchorPct",
                        AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT
                    ) ?: return null
                    AaVehicleDisplayConfig(
                        shapeOverride = AaDisplayShapeOverride.fromStorageName(value.optString("shapeOverride")),
                        sessionBarMode = AaSessionBarMode.fromStorageName(value.optString("sessionBarMode")),
                        rightControlsLayout = AaRightControlsLayout.fromStorageName(value.optString("rightControlsLayout")),
                        topTrimDp = top,
                        leftTrimDp = left,
                        rightTrimDp = right,
                        bottomTrimDp = bottom,
                        dialogOffsetXDp = dx,
                        dialogOffsetYDp = dy,
                        autoWingConfirmed = wing,
                        carVerticalAnchorPct = anchorPct
                    ).normalized()
                }
                else -> null
            }
        }
    }

    companion object {
        val EMPTY: AaViewportDiagnosticsSnapshot = AaViewportDiagnosticsSnapshot()
    }
}

/**
 * Self-contained pure-Kotlin RFC-8259 JSON parser & emitter with bounded nesting depth,
 * zero regexes, zero `org.json.*`, and zero `android.*` imports.
 */
internal object PureAaJson {
    private const val MAX_NESTING_DEPTH: Int = 16

    sealed interface Val {
        data class Obj(val fields: Map<String, Val>) : Val {
            fun hasKey(key: String): Boolean = fields.containsKey(key)

            fun hasNonNull(key: String): Boolean {
                val v = fields[key]
                return v != null && v !== Null
            }

            fun optString(key: String): String? = when (val v = fields[key]) {
                null, Null -> null
                is Str -> v.value
                else -> null
            }

            fun optInt(key: String, default: Int): Int? = when (val v = fields[key]) {
                null, Null -> default
                is Num -> v.toStrictIntOrNull()
                else -> null
            }

            fun optLong(key: String, default: Long): Long? = when (val v = fields[key]) {
                null, Null -> default
                is Num -> v.toStrictLongOrNull()
                else -> null
            }

            fun optFloat(key: String, default: Float): Float? = when (val v = fields[key]) {
                null, Null -> default
                is Num -> v.raw.toFloatOrNull()?.takeIf { it.isFinite() }
                else -> null
            }

            fun optBoolean(key: String, default: Boolean): Boolean? = when (val v = fields[key]) {
                null, Null -> default
                is Bool -> v.value
                else -> null
            }

            fun lenientString(key: String, default: String = ""): String = when (val v = fields[key]) {
                null, Null -> default
                is Str -> v.value
                is Num -> v.raw
                is Bool -> v.value.toString()
                else -> default
            }

            fun lenientInt(key: String, default: Int): Int = when (val v = fields[key]) {
                null, Null -> default
                is Num -> v.toStrictIntOrNull()
                    ?: v.raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.toInt()
                    ?: default
                is Str -> v.value.trim().let { token ->
                    token.toIntOrNull()
                        ?: token.toDoubleOrNull()?.takeIf { it.isFinite() }?.toInt()
                } ?: default
                else -> default
            }

            fun lenientLong(key: String, default: Long): Long = when (val v = fields[key]) {
                null, Null -> default
                is Num -> v.toStrictLongOrNull()
                    ?: v.raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
                    ?: default
                is Str -> v.value.trim().let { token ->
                    token.toLongOrNull()
                        ?: token.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
                } ?: default
                else -> default
            }

            fun lenientDouble(key: String, default: Double): Double = when (val v = fields[key]) {
                null, Null -> default
                is Num -> v.raw.toDoubleOrNull() ?: default
                is Str -> v.value.trim().toDoubleOrNull() ?: default
                else -> default
            }

            fun lenientBoolean(key: String, default: Boolean): Boolean = when (val v = fields[key]) {
                null, Null -> default
                is Bool -> v.value
                is Str -> when {
                    v.value.equals("true", ignoreCase = true) -> true
                    v.value.equals("false", ignoreCase = true) -> false
                    else -> default
                }
                else -> default
            }
        }

        data class Arr(val items: List<Val>) : Val
        data class Str(val value: String) : Val
        data class Num(val raw: String, val isIntegerToken: Boolean) : Val {
            fun toStrictIntOrNull(): Int? = if (isIntegerToken) raw.toIntOrNull() else null
            fun toStrictLongOrNull(): Long? = if (isIntegerToken) raw.toLongOrNull() else null
        }

        data class Bool(val value: Boolean) : Val
        data object Null : Val
    }

    fun quote(raw: String): String = buildString(raw.length + 2) {
        append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    fun finiteFloatLiteral(value: Float, fallback: Float): String {
        val clean = if (value.isFinite()) value else fallback
        return clean.toString()
    }

    class ObjBuilder {
        private val map = LinkedHashMap<String, Val>()

        fun put(key: String, value: String) {
            map[key] = Val.Str(value)
        }

        fun put(key: String, value: Int) {
            map[key] = Val.Num(value.toString(), isIntegerToken = true)
        }

        fun put(key: String, value: Long) {
            map[key] = Val.Num(value.toString(), isIntegerToken = true)
        }

        fun put(key: String, value: Double) {
            if (!value.isFinite()) return
            val clean = if (value == -0.0) 0.0 else value
            val raw = clean.toString()
            val isInt = !raw.contains('.') && !raw.contains('e') && !raw.contains('E')
            map[key] = Val.Num(raw, isIntegerToken = isInt)
        }

        fun put(key: String, value: Boolean) {
            map[key] = Val.Bool(value)
        }

        fun put(key: String, value: Val) {
            map[key] = value
        }

        fun build(): Val.Obj = Val.Obj(map)
    }

    inline fun buildObj(block: ObjBuilder.() -> Unit): Val.Obj =
        ObjBuilder().apply(block).build()

    fun stringifyCompact(value: Val): String = buildString(256) {
        appendCompact(this, value)
    }

    fun stringifyPretty(value: Val, indentSpaces: Int = 2): String = buildString(512) {
        appendPretty(this, value, indentSpaces.coerceAtLeast(0), currentIndent = 0)
    }

    private fun appendCompact(sb: StringBuilder, value: Val) {
        when (value) {
            is Val.Null -> sb.append("null")
            is Val.Bool -> sb.append(value.value)
            is Val.Num -> sb.append(value.raw)
            is Val.Str -> sb.append(quote(value.value))
            is Val.Arr -> {
                sb.append('[')
                value.items.forEachIndexed { idx, item ->
                    if (idx > 0) sb.append(',')
                    appendCompact(sb, item)
                }
                sb.append(']')
            }
            is Val.Obj -> {
                sb.append('{')
                var first = true
                for ((k, v) in value.fields) {
                    if (!first) sb.append(',')
                    first = false
                    sb.append(quote(k)).append(':')
                    appendCompact(sb, v)
                }
                sb.append('}')
            }
        }
    }

    private fun appendPretty(
        sb: StringBuilder,
        value: Val,
        indentStep: Int,
        currentIndent: Int
    ) {
        when (value) {
            is Val.Null -> sb.append("null")
            is Val.Bool -> sb.append(value.value)
            is Val.Num -> sb.append(value.raw)
            is Val.Str -> sb.append(quote(value.value))
            is Val.Arr -> {
                if (value.items.isEmpty()) {
                    sb.append("[]")
                } else {
                    sb.append("[\n")
                    val childIndent = currentIndent + indentStep
                    value.items.forEachIndexed { idx, item ->
                        if (idx > 0) sb.append(",\n")
                        repeat(childIndent) { sb.append(' ') }
                        appendPretty(sb, item, indentStep, childIndent)
                    }
                    sb.append('\n')
                    repeat(currentIndent) { sb.append(' ') }
                    sb.append(']')
                }
            }
            is Val.Obj -> {
                if (value.fields.isEmpty()) {
                    sb.append("{}")
                } else {
                    sb.append("{\n")
                    val childIndent = currentIndent + indentStep
                    var first = true
                    for ((k, v) in value.fields) {
                        if (!first) sb.append(",\n")
                        first = false
                        repeat(childIndent) { sb.append(' ') }
                        sb.append(quote(k)).append(": ")
                        appendPretty(sb, v, indentStep, childIndent)
                    }
                    sb.append('\n')
                    repeat(currentIndent) { sb.append(' ') }
                    sb.append('}')
                }
            }
        }
    }

    fun parseObject(src: String): Val.Obj? = Parser(src).parseRootObject()

    fun parseArray(src: String): Val.Arr? = Parser(src).parseRootArray()

    private class Parser(private val src: String) {
        private var pos: Int = 0
        private var depth: Int = 0

        fun parseRootObject(): Val.Obj? {
            skipWhitespace()
            if (pos >= src.length || src[pos] != '{') return null
            val obj = parseObj() ?: return null
            skipWhitespace()
            return if (pos == src.length) obj else null
        }

        fun parseRootArray(): Val.Arr? {
            skipWhitespace()
            if (pos >= src.length || src[pos] != '[') return null
            val arr = parseArr() ?: return null
            skipWhitespace()
            return if (pos == src.length) arr else null
        }

        private fun parseValue(): Val? {
            skipWhitespace()
            if (pos >= src.length) return null
            return when (src[pos]) {
                '{' -> parseObj()
                '[' -> parseArr()
                '"' -> parseStr()?.let { Val.Str(it) }
                't' -> if (src.startsWith("true", pos)) {
                    pos += 4
                    Val.Bool(true)
                } else {
                    null
                }
                'f' -> if (src.startsWith("false", pos)) {
                    pos += 5
                    Val.Bool(false)
                } else {
                    null
                }
                'n' -> if (src.startsWith("null", pos)) {
                    pos += 4
                    Val.Null
                } else {
                    null
                }
                '-', in '0'..'9' -> parseNum()
                else -> null
            }
        }

        private fun parseObj(): Val.Obj? {
            if (depth >= MAX_NESTING_DEPTH || pos >= src.length || src[pos] != '{') return null
            depth++
            pos++
            skipWhitespace()
            val map = LinkedHashMap<String, Val>()
            if (pos < src.length && src[pos] == '}') {
                pos++
                depth--
                return Val.Obj(map)
            }
            while (pos < src.length) {
                skipWhitespace()
                if (pos >= src.length || src[pos] != '"') return null
                val key = parseStr() ?: return null
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') return null
                pos++
                val value = parseValue() ?: return null
                map[key] = value
                skipWhitespace()
                if (pos >= src.length) return null
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        depth--
                        return Val.Obj(map)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseArr(): Val.Arr? {
            if (depth >= MAX_NESTING_DEPTH || pos >= src.length || src[pos] != '[') return null
            depth++
            pos++
            skipWhitespace()
            val items = ArrayList<Val>()
            if (pos < src.length && src[pos] == ']') {
                pos++
                depth--
                return Val.Arr(items)
            }
            while (pos < src.length) {
                val item = parseValue() ?: return null
                items.add(item)
                skipWhitespace()
                if (pos >= src.length) return null
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        depth--
                        return Val.Arr(items)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseStr(): String? {
            if (pos >= src.length || src[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch.code < 0x20 -> return null
                    ch == '\\' -> {
                        if (pos >= src.length) return null
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) return null
                                var code = 0
                                for (i in 0 until 4) {
                                    val hexChar = src[pos + i]
                                    val digit = when (hexChar) {
                                        in '0'..'9' -> hexChar - '0'
                                        in 'a'..'f' -> hexChar - 'a' + 10
                                        in 'A'..'F' -> hexChar - 'A' + 10
                                        else -> return null
                                    }
                                    code = (code shl 4) or digit
                                }
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            return null
        }

        private fun parseNum(): Val.Num? {
            val start = pos
            if (src[pos] == '-') pos++
            if (pos >= src.length || src[pos] !in '0'..'9') return null
            if (src[pos] == '0') {
                pos++
                if (pos < src.length && src[pos] in '0'..'9') return null
            } else {
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            var hasFractionOrExp = false
            if (pos < src.length && src[pos] == '.') {
                hasFractionOrExp = true
                pos++
                if (pos >= src.length || src[pos] !in '0'..'9') return null
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                hasFractionOrExp = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                if (pos >= src.length || src[pos] !in '0'..'9') return null
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            return Val.Num(
                raw = src.substring(start, pos),
                isIntegerToken = !hasFractionOrExp
            )
        }

        private fun skipWhitespace() {
            while (pos < src.length) {
                when (src[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }
    }
}

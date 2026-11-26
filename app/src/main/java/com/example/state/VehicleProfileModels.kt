package com.example.state

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Per-vehicle instrument cluster telemetry projection preference stored inside each [VehicleProfile]
 * and configurable from Phone Settings -> Appearance.
 *
 * Kept separate from legacy Android Auto [ClusterTbtMode] so existing Android Auto settings
 * screens remain completely untouched.
 */
enum class ClusterTelemetryMode(
    val label: String,
    val shortLabel: String,
    val description: String
) {
    AUTO(
        label = "Auto (Per-Vehicle)",
        shortLabel = "Auto",
        description = "Auto-detects SYNC 4A / Mach-E (Gated) vs SYNC 3 / Flex & others (Full-Trip)"
    ),
    GATED(
        label = "Gated",
        shortLabel = "Gated",
        description = "Smart Hybrid Gated TBT (1.5 mi highway / 750 ft or 25s surface)"
    ),
    CONTINUOUS_FULL_TRIP(
        label = "Continuous Full-Trip",
        shortLabel = "Full-Trip",
        description = "Streams street, miles to go, ETA & next turn continuously at 1 Hz (SYNC 3)"
    );

    companion object {
        fun fromStorageName(raw: String?): ClusterTelemetryMode {
            return entries.firstOrNull { it.name == raw } ?: AUTO
        }
    }
}

/**
 * Resolved runtime cluster projection mode actually executed by [com.example.auto.ClusterNavigationController].
 */
enum class EffectiveClusterEmissionMode(val label: String) {
    GATED("Smart Hybrid Gated"),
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
    val exitNumber: String? = null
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
 * Per-vehicle configuration profile storing ONLY vehicle-specific preferences
 * (avatar appearance and instrument cluster telemetry preference).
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
    val clusterTelemetryMode: ClusterTelemetryMode = ClusterTelemetryMode.AUTO,
    val bluetoothAddress: String? = null,
    val bluetoothName: String? = null,
    val carMake: String? = null,
    val carModel: String? = null,
    val carYear: Int? = null,
    val isBuiltInPreset: Boolean = false
) {
    val effectiveStripeStyle: VehicleStripeStyle
        get() = VehicleStripeStyle.normalizeForModel(avatarModel, stripeStyle)

    val isStandaloneDefault: Boolean
        get() = id == DEFAULT_STANDALONE_ID

    companion object {
        const val DEFAULT_STANDALONE_ID = "default_standalone"
        const val DEFAULT_STANDALONE_LABEL = "Default / Standalone"
        const val PRESET_MACH_E_ID = "preset_mustang_mach_e"
        const val PRESET_FORD_FLEX_ID = "preset_2018_ford_flex"

        fun defaultStandalone(
            avatarModel: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
            paintColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
            stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE,
            clusterTelemetryMode: ClusterTelemetryMode = ClusterTelemetryMode.AUTO
        ): VehicleProfile = VehicleProfile(
            id = DEFAULT_STANDALONE_ID,
            displayName = DEFAULT_STANDALONE_LABEL,
            avatarModel = avatarModel,
            paintColor = paintColor,
            stripeStyle = VehicleStripeStyle.normalizeForModel(avatarModel, stripeStyle),
            clusterTelemetryMode = clusterTelemetryMode,
            isBuiltInPreset = true
        )

        fun presetMachE(
            paintColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
            stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE
        ): VehicleProfile = VehicleProfile(
            id = PRESET_MACH_E_ID,
            displayName = "Mustang Mach-E",
            avatarModel = VehicleAvatarModel.MACH_E,
            paintColor = paintColor,
            stripeStyle = VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.MACH_E, stripeStyle),
            clusterTelemetryMode = ClusterTelemetryMode.AUTO,
            carMake = "Ford",
            carModel = "Mustang Mach-E",
            isBuiltInPreset = true
        )

        fun presetFordFlex(
            paintColor: VehiclePaintColor = VehiclePaintColor.CARBONIZED_GRAY
        ): VehicleProfile = VehicleProfile(
            id = PRESET_FORD_FLEX_ID,
            displayName = "2018 Ford Flex",
            avatarModel = VehicleAvatarModel.FLEX,
            paintColor = paintColor,
            stripeStyle = VehicleStripeStyle.NONE,
            clusterTelemetryMode = ClusterTelemetryMode.AUTO,
            carMake = "Ford",
            carModel = "Flex",
            carYear = 2018,
            isBuiltInPreset = true
        )
    }
}

/**
 * Pure deterministic classifier for vehicle auto-detection and cluster emission mode resolution.
 *
 * Auto-detect rules:
 * - Mustang Mach-E / SYNC 4 / SYNC 4A -> [EffectiveClusterEmissionMode.GATED]
 * - Ford Flex / SYNC 3 -> [EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP]
 * - Unrecognized vehicles / Standalone default -> [EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP]
 */
object VehicleProfileClassifier {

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
        telemetryMode: ClusterTelemetryMode,
        profile: VehicleProfile? = null,
        identity: VehicleIdentity? = null
    ): EffectiveClusterEmissionMode {
        return when (telemetryMode) {
            ClusterTelemetryMode.GATED -> EffectiveClusterEmissionMode.GATED
            ClusterTelemetryMode.CONTINUOUS_FULL_TRIP -> EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP
            ClusterTelemetryMode.AUTO -> when {
                isMustangMachEOrSync4(profile, identity) -> EffectiveClusterEmissionMode.GATED
                isFordFlexOrSync3(profile, identity) -> EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP
                // Confirmed default: unrecognized vehicles use Continuous Full-Trip
                else -> EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP
            }
        }
    }

    fun describeResolution(
        telemetryMode: ClusterTelemetryMode,
        profile: VehicleProfile? = null,
        identity: VehicleIdentity? = null
    ): String {
        val effective = resolveEffectiveClusterMode(telemetryMode, profile, identity)
        return when (telemetryMode) {
            ClusterTelemetryMode.GATED ->
                "Override: Smart Hybrid Gated (1.5 mi hwy • 750 ft / 25s surface)"
            ClusterTelemetryMode.CONTINUOUS_FULL_TRIP ->
                "Override: Continuous Full-Trip (1 Hz street, miles, ETA & turn)"
            ClusterTelemetryMode.AUTO -> when {
                isMustangMachEOrSync4(profile, identity) ->
                    "Auto -> ${effective.label} (SYNC 4A / Mustang Mach-E)"
                isFordFlexOrSync3(profile, identity) ->
                    "Auto -> ${effective.label} (SYNC 3 / Ford Flex)"
                else ->
                    "Auto -> ${effective.label} (Default for SYNC 3 & other vehicles)"
            }
        }
    }

    fun suggestAvatarModel(identity: VehicleIdentity): VehicleAvatarModel {
        val text = combinedTokens(profile = null, identity = identity)
        return when {
            text.contains("flex") -> VehicleAvatarModel.FLEX
            text.contains("mach-e") || text.contains("mach e") || text.contains("mache") -> VehicleAvatarModel.MACH_E
            text.contains("bronco") -> VehicleAvatarModel.BRONCO
            text.contains("explorer") -> VehicleAvatarModel.EXPLORER
            text.contains("mustang") -> VehicleAvatarModel.MUSTANG
            else -> VehicleAvatarModel.MACH_E
        }
    }

    /**
     * Resolves a connected [VehicleIdentity] against the saved [profiles] map:
     * 1. Exact key match (BT HFP MAC -> BT name -> CarInfo slug)
     * 2. Matching Bluetooth MAC on any saved profile (including bound built-in presets)
     * 3. Matching pre-configured Flex or Mach-E preset so offline edits automatically apply
     *    on the very first connection to that vehicle (binding its BT MAC / CarInfo metadata)
     * 4. Otherwise creates a new profile keyed by [VehicleIdentity.toProfileKey].
     */
    fun matchOrCreateProfile(
        identity: VehicleIdentity,
        profiles: Map<String, VehicleProfile>
    ): Pair<VehicleProfile, Boolean> {
        if (!identity.hasVehicleSignal) {
            val standalone = profiles[VehicleProfile.DEFAULT_STANDALONE_ID]
                ?: VehicleProfile.defaultStandalone()
            return standalone to false
        }

        val key = identity.toProfileKey()
        val exact = profiles[key]
        if (exact != null) {
            val enriched = enrichMetadata(exact, identity)
            return enriched to (enriched != exact)
        }

        val cleanMac = identity.bluetoothAddress?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
        if (cleanMac != null) {
            val byMac = profiles.values.firstOrNull {
                it.bluetoothAddress?.equals(cleanMac, ignoreCase = true) == true
            }
            if (byMac != null) {
                val enriched = enrichMetadata(byMac, identity)
                return enriched to (enriched != byMac)
            }
        }

        val cleanBtName = identity.bluetoothName?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanBtName != null) {
            val byName = profiles.values.firstOrNull {
                !it.isStandaloneDefault && it.bluetoothName?.equals(cleanBtName, ignoreCase = true) == true
            }
            if (byName != null) {
                val enriched = enrichMetadata(byName, identity)
                return enriched to (enriched != byName)
            }
        }

        // Bind to pre-configured Flex / Mach-E preset when model matches and preset isn't bound to another MAC
        if (isFordFlexOrSync3(identity = identity)) {
            val preset = profiles[VehicleProfile.PRESET_FORD_FLEX_ID]
            if (preset != null && (preset.bluetoothAddress.isNullOrBlank() || preset.bluetoothAddress.equals(cleanMac, ignoreCase = true))) {
                val bound = enrichMetadata(preset, identity)
                return bound to true
            }
        }
        if (isMustangMachEOrSync4(identity = identity)) {
            val preset = profiles[VehicleProfile.PRESET_MACH_E_ID]
            if (preset != null && (preset.bluetoothAddress.isNullOrBlank() || preset.bluetoothAddress.equals(cleanMac, ignoreCase = true))) {
                val bound = enrichMetadata(preset, identity)
                return bound to true
            }
        }

        val suggestedModel = suggestAvatarModel(identity)
        val created = VehicleProfile(
            id = key,
            displayName = identity.displayLabel(),
            avatarModel = suggestedModel,
            paintColor = if (suggestedModel == VehicleAvatarModel.FLEX) {
                VehiclePaintColor.CARBONIZED_GRAY
            } else {
                VehiclePaintColor.VELOCITY_BLUE
            },
            stripeStyle = VehicleStripeStyle.NONE,
            clusterTelemetryMode = ClusterTelemetryMode.AUTO,
            bluetoothAddress = cleanMac,
            bluetoothName = cleanBtName,
            carMake = identity.carMake?.trim()?.takeIf { it.isNotEmpty() },
            carModel = identity.carModel?.trim()?.takeIf { it.isNotEmpty() },
            carYear = identity.carYear?.takeIf { it > 1990 },
            isBuiltInPreset = false
        )
        return created to true
    }

    private fun enrichMetadata(profile: VehicleProfile, identity: VehicleIdentity): VehicleProfile {
        val nextMac = identity.bluetoothAddress?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
            ?: profile.bluetoothAddress
        val nextBtName = identity.bluetoothName?.trim()?.takeIf { it.isNotEmpty() }
            ?: profile.bluetoothName
        val nextMake = identity.carMake?.trim()?.takeIf { it.isNotEmpty() } ?: profile.carMake
        val nextModel = identity.carModel?.trim()?.takeIf { it.isNotEmpty() } ?: profile.carModel
        val nextYear = identity.carYear?.takeIf { it > 1990 } ?: profile.carYear
        return profile.copy(
            bluetoothAddress = nextMac,
            bluetoothName = nextBtName,
            carMake = nextMake,
            carModel = nextModel,
            carYear = nextYear
        )
    }

    fun ensureBaseProfiles(
        stored: Map<String, VehicleProfile>,
        legacyModel: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
        legacyColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
        legacyStripe: VehicleStripeStyle = VehicleStripeStyle.NONE
    ): Map<String, VehicleProfile> {
        val out = LinkedHashMap<String, VehicleProfile>()
        out[VehicleProfile.DEFAULT_STANDALONE_ID] = stored[VehicleProfile.DEFAULT_STANDALONE_ID]
            ?: VehicleProfile.defaultStandalone(
                avatarModel = legacyModel,
                paintColor = legacyColor,
                stripeStyle = legacyStripe
            )
        out[VehicleProfile.PRESET_MACH_E_ID] = stored[VehicleProfile.PRESET_MACH_E_ID]
            ?: VehicleProfile.presetMachE(
                paintColor = if (legacyModel == VehicleAvatarModel.MACH_E) legacyColor else VehiclePaintColor.VELOCITY_BLUE,
                stripeStyle = if (legacyModel == VehicleAvatarModel.MACH_E) legacyStripe else VehicleStripeStyle.NONE
            )
        out[VehicleProfile.PRESET_FORD_FLEX_ID] = stored[VehicleProfile.PRESET_FORD_FLEX_ID]
            ?: VehicleProfile.presetFordFlex()
        stored.forEach { (id, profile) ->
            if (!out.containsKey(id)) {
                out[id] = profile
            }
        }
        return out
    }
}

/**
 * Pure JSON codec for persisting the per-vehicle profile map in DataStore.
 * Strictly serializes vehicle appearance & cluster telemetry preference only
 * (never radar detector MAC addresses or R8 state).
 */
object VehicleProfileJsonCodec {

    fun encode(profiles: Map<String, VehicleProfile>): String {
        val arr = JSONArray()
        profiles.values.forEach { p ->
            val obj = JSONObject()
            obj.put("id", p.id)
            obj.put("displayName", p.displayName)
            obj.put("avatarModel", p.avatarModel.name)
            obj.put("paintColor", p.paintColor.name)
            obj.put("stripeStyle", p.effectiveStripeStyle.name)
            obj.put("clusterTelemetryMode", p.clusterTelemetryMode.name)
            p.bluetoothAddress?.let { obj.put("bluetoothAddress", it) }
            p.bluetoothName?.let { obj.put("bluetoothName", it) }
            p.carMake?.let { obj.put("carMake", it) }
            p.carModel?.let { obj.put("carModel", it) }
            p.carYear?.let { obj.put("carYear", it) }
            obj.put("isBuiltInPreset", p.isBuiltInPreset)
            arr.put(obj)
        }
        return arr.toString()
    }

    fun decode(rawJson: String?): Map<String, VehicleProfile> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        return runCatching {
            val arr = JSONArray(rawJson)
            val result = LinkedHashMap<String, VehicleProfile>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                if (id.isEmpty()) continue
                val model = VehicleAvatarModel.fromStorageName(obj.optString("avatarModel"))
                val color = VehiclePaintColor.fromStorageName(obj.optString("paintColor"))
                val stripe = VehicleStripeStyle.normalizeForModel(
                    model = model,
                    stripe = VehicleStripeStyle.fromStorageName(obj.optString("stripeStyle"))
                )
                val clusterMode = ClusterTelemetryMode.fromStorageName(obj.optString("clusterTelemetryMode"))
                val displayName = obj.optString("displayName").trim().ifEmpty { id }
                val year = if (obj.has("carYear") && !obj.isNull("carYear")) {
                    obj.optInt("carYear", 0).takeIf { it > 1990 }
                } else {
                    null
                }
                result[id] = VehicleProfile(
                    id = id,
                    displayName = displayName,
                    avatarModel = model,
                    paintColor = color,
                    stripeStyle = stripe,
                    clusterTelemetryMode = clusterMode,
                    bluetoothAddress = obj.optString("bluetoothAddress").trim().ifEmpty { null },
                    bluetoothName = obj.optString("bluetoothName").trim().ifEmpty { null },
                    carMake = obj.optString("carMake").trim().ifEmpty { null },
                    carModel = obj.optString("carModel").trim().ifEmpty { null },
                    carYear = year,
                    isBuiltInPreset = obj.optBoolean("isBuiltInPreset", false)
                )
            }
            result
        }.getOrElse { emptyMap() }
    }
}

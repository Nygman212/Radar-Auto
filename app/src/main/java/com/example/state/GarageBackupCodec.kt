package com.example.state

/**
 * Versioned JSON backup & restore codec (`"schemaVersion": 1`) for Garage & Guest vehicle profiles.
 *
 * Exports and imports all saved Garage & Guest vehicle profiles including every Step 9.6.1–9.6.5 field:
 * - Archetype (`avatarModel`, `mustangBodyStyle`, `mysteryVehicleVariant`, `pickupCabStyle`, `pickupBedLength`)
 * - Paint & Custom Hex (`paintColor`, `customBodyColorHex`)
 * - Stripes & Custom Hex (`stripeStyle`, `customStripeColorHex`)
 * - Paint Finish (`paintFinish`: `GLOSS` | `MATTE` | `METALLIC`)
 * - Roof / Sunroof / Cargo Box / Special Mod (`genericRoofStyle`, `sunroofPanelType`, `roofCargoBoxStyle`,
 *   `convertibleSoftTopColor`, `convertibleInteriorColor`, `convertibleRoofMode`, `convertibleMinTempF`,
 *   `flexRoofFinish`, `flexRoofRails`, `lucidRoofStyle`, `lucidRoofArchTrim`, `specialModEnabled`, `riderHelmetColor`)
 * - Headlights (`headlightTemp`)
 * - Scales (`mapIconScale` `1.0x–2.5x`, `hazardIconScale` `1.0x–4.0x`)
 * - Reactive Effects (`reactiveBrakeLightsEnabled`, `reactiveAlertHaloMode`, `reactiveSlipstreamEnabled`,
 *   `reactiveSlipstreamMinMph`)
 * - Pinning & Ordering (`isRentalGuest`, `sortOrder`, `hasCustomName`, `isBuiltInPreset`)
 * - Bluetooth Binding Metadata (`bluetoothAddress`, `bluetoothName`, `carMake`, `carModel`, `carYear`,
 *   `lastConnectedAtMs`, `lastDetectorUsed`, `associatedDetectorAddress`)
 * - Per-Vehicle EV Config (`isElectricVehicle`, `evAmberRangeMiles`, `evRedRangeMiles`,
 *   `evUsableBatteryKwh`, `evBaselineMiPerKwh` — backward-compatible defaults when absent)
 * - Per-Vehicle AA Display Config (`aaDisplayShapeOverride`, `aaSessionBarMode`,
 *   `aaRightControlsLayout`, `aaTopTrimDp`, `aaLeftTrimDp`, `aaRightTrimDp`, `aaBottomTrimDp`,
 *   `aaDialogOffsetXDp`, `aaDialogOffsetYDp`, `aaAutoWingConfirmed`, `aaCarVerticalAnchorPct` —
 *   backward-compatible defaults when absent, with `aaCarVerticalAnchorPct` defaulting to `68`)
 *
 * Never mutates active trip/performance records or ephemeral Bandit/theme state.
 */
object GarageBackupCodec {

    const val SCHEMA_VERSION: Int = 1
    const val DEFAULT_BACKUP_FILENAME: String = "radarhud_garage_backup.json"

    sealed interface ImportResult {
        data class Success(
            val mergedProfiles: Map<String, VehicleProfile>,
            val importedCount: Int,
            val activeVehicleIdHint: String?
        ) : ImportResult

        data class Error(val reason: String) : ImportResult
    }

    /**
     * Serializes all saved [profiles] into a formatted `"schemaVersion": 1` JSON payload.
     */
    fun exportToJson(
        profiles: Map<String, VehicleProfile>,
        activeVehicleId: String? = null,
        exportedAtMs: Long = System.currentTimeMillis()
    ): Pair<String, Int> {
        val garageList = VehicleProfileClassifier.orderedSectionProfiles(
            profiles = profiles.values,
            isGuestSection = false
        )
        val guestList = VehicleProfileClassifier.orderedSectionProfiles(
            profiles = profiles.values,
            isGuestSection = true
        )
        val ordered = LinkedHashMap<String, VehicleProfile>(garageList.size + guestList.size)
        garageList.forEachIndexed { idx, profile ->
            ordered[profile.id] = profile
                .withAaDisplayConfig(profile.toAaDisplayConfig())
                .copy(sortOrder = idx)
        }
        guestList.forEachIndexed { idx, profile ->
            ordered[profile.id] = profile
                .withAaDisplayConfig(profile.toAaDisplayConfig())
                .copy(sortOrder = idx)
        }

        val vehiclesArray = VehicleProfileJsonCodec.encodeToValArray(ordered)
        val root = PureAaJson.buildObj {
            put("schemaVersion", SCHEMA_VERSION)
            put("appId", com.example.BuildConfig.APPLICATION_ID)
            put("exportedAtMs", exportedAtMs)
            activeVehicleId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                put("activeVehicleId", it)
            }
            put("vehicleCount", vehiclesArray.items.size)
            put("vehicles", vehiclesArray)
        }
        return PureAaJson.stringifyPretty(root, indentSpaces = 2) to vehiclesArray.items.size
    }

    /**
     * Validates an imported JSON string and merges/upserts all valid vehicle profiles into
     * [existingProfiles] with backward-compatible defaults.
     */
    fun importAndMergeFromJson(
        rawJson: String?,
        existingProfiles: Map<String, VehicleProfile>
    ): ImportResult {
        val trimmed = rawJson?.trimStart('\uFEFF')?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return ImportResult.Error("Selected file is empty.")
        }

        return runCatching {
            val vehiclesArray: PureAaJson.Val.Arr
            var activeIdHint: String? = null

            if (trimmed.startsWith("{")) {
                val root = PureAaJson.parseObject(trimmed)
                    ?: return ImportResult.Error("Invalid Garage JSON backup file.")
                if (!root.hasKey("schemaVersion")) {
                    return ImportResult.Error("Invalid backup file: missing schemaVersion.")
                }
                val version = if (root.hasNonNull("schemaVersion")) {
                    root.lenientInt("schemaVersion", -1)
                } else {
                    -1
                }
                if (version != SCHEMA_VERSION) {
                    return ImportResult.Error("Unsupported backup schemaVersion ($version).")
                }
                val arr = root.fields["vehicles"] as? PureAaJson.Val.Arr
                    ?: return ImportResult.Error("Invalid backup file: missing vehicles array.")
                vehiclesArray = arr
                activeIdHint = root.lenientString("activeVehicleId").trim().ifEmpty { null }
            } else if (trimmed.startsWith("[")) {
                // Backward-compatible support for raw VehicleProfileJsonCodec arrays
                vehiclesArray = PureAaJson.parseArray(trimmed)
                    ?: return ImportResult.Error("Invalid Garage JSON backup file.")
            } else {
                return ImportResult.Error("Invalid JSON format.")
            }

            val parsedProfiles = VehicleProfileJsonCodec.decodeArray(vehiclesArray)
            if (parsedProfiles.isEmpty()) {
                return ImportResult.Error("No valid vehicle profiles found in backup.")
            }

            // Upsert imported profiles onto existing profiles without wiping unreferenced vehicles
            val merged = LinkedHashMap<String, VehicleProfile>(existingProfiles)
            var importedCount = 0
            parsedProfiles.forEach { (id, importedProfile) ->
                if (!VehicleProfileClassifier.isWatchVehicleProfile(importedProfile)) {
                    val normalized = importedProfile
                        .withAvatarAppearance(importedProfile.toAvatarAppearance())
                        .withEvConfig(importedProfile.toEvConfig())
                        .withAaDisplayConfig(importedProfile.toAaDisplayConfig())
                        .copy(
                            mapIconScale = importedProfile.effectiveMapIconScale(),
                            hazardIconScale = importedProfile.effectiveHazardIconScale()
                        )
                    merged[id] = normalized
                    importedCount++
                }
            }

            if (importedCount == 0) {
                return ImportResult.Error("No eligible vehicle profiles found in backup.")
            }

            val garage = VehicleProfileClassifier.orderedSectionProfiles(merged.values, isGuestSection = false)
            val guests = VehicleProfileClassifier.orderedSectionProfiles(merged.values, isGuestSection = true)
            val normalizedOrder = LinkedHashMap<String, VehicleProfile>(garage.size + guests.size)
            garage.forEachIndexed { idx, profile ->
                normalizedOrder[profile.id] = profile.copy(sortOrder = idx)
            }
            guests.forEachIndexed { idx, profile ->
                normalizedOrder[profile.id] = profile.copy(sortOrder = idx)
            }

            ImportResult.Success(
                mergedProfiles = normalizedOrder,
                importedCount = importedCount,
                activeVehicleIdHint = activeIdHint
            )
        }.getOrElse {
            ImportResult.Error("Invalid Garage JSON backup file.")
        }
    }
}

package com.example.theme

/**
 * Curated race-team / sponsor livery for a [PitWallRaceClass].
 */
data class PitWallLivery(
    val id: String,
    val displayName: String,
    val primaryHex: String,
    val secondaryHex: String,
    val accentHex: String,
    val defaultNumber: String
) {
    val primaryArgb: Int = parseHexColor(primaryHex, 0xFFDC143C.toInt())
    val secondaryArgb: Int = parseHexColor(secondaryHex, 0xFF111318.toInt())
    val accentArgb: Int = parseHexColor(accentHex, 0xFFFACC15.toInt())

    companion object {
        fun parseHexColor(hex: String, fallback: Int): Int {
            val cleaned = hex.trim().removePrefix("#")
            return when (cleaned.length) {
                6 -> cleaned.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() } ?: fallback
                8 -> cleaned.toLongOrNull(16)?.toInt() ?: fallback
                else -> fallback
            }
        }
    }
}

/**
 * Ephemeral top-down race vehicle classes exclusively rendered when the built-in
 * Pit Wall cockpit theme is active in Enthusiast mode (unless Bandit Mode overrides).
 * Never mutates persisted Garage [com.example.state.VehicleProfile] records.
 */
enum class PitWallRaceClass(
    val storageKey: String,
    val displayName: String,
    val shortLabel: String,
    val liveries: List<PitWallLivery>
) {
    OPEN_WHEEL(
        storageKey = "open_wheel",
        displayName = "Open-Wheel Formula",
        shortLabel = "Open-Wheel",
        liveries = listOf(
            PitWallLivery(
                id = "scuderia_red",
                displayName = "Scuderia Red",
                primaryHex = "#DC143C",
                secondaryHex = "#111318",
                accentHex = "#FACC15",
                defaultNumber = "16"
            ),
            PitWallLivery(
                id = "papaya_orange",
                displayName = "Papaya Orange",
                primaryHex = "#FF8000",
                secondaryHex = "#141821",
                accentHex = "#38BDF8",
                defaultNumber = "4"
            ),
            PitWallLivery(
                id = "silver_arrow",
                displayName = "Silver Arrow",
                primaryHex = "#C0C8D2",
                secondaryHex = "#1A202C",
                accentHex = "#00D2BE",
                defaultNumber = "44"
            ),
            PitWallLivery(
                id = "racing_bull_navy",
                displayName = "Racing Bull Navy",
                primaryHex = "#162247",
                secondaryHex = "#DC2626",
                accentHex = "#FACC15",
                defaultNumber = "1"
            ),
            PitWallLivery(
                id = "british_racing_green",
                displayName = "British Racing Green",
                primaryHex = "#00594F",
                secondaryHex = "#0F172A",
                accentHex = "#CEDC00",
                defaultNumber = "14"
            ),
            PitWallLivery(
                id = "alpine_blue",
                displayName = "Alpine Blue",
                primaryHex = "#0072CE",
                secondaryHex = "#111827",
                accentHex = "#FF66B2",
                defaultNumber = "10"
            ),
            PitWallLivery(
                id = "stealth_carbon",
                displayName = "Stealth Carbon",
                primaryHex = "#1E2229",
                secondaryHex = "#0B0D11",
                accentHex = "#E11D48",
                defaultNumber = "88"
            )
        )
    ),
    STOCK_CAR(
        storageKey = "stock_car",
        displayName = "Stock Car",
        shortLabel = "Stock Car",
        liveries = listOf(
            PitWallLivery(
                id = "the_intimidator",
                displayName = "The Intimidator",
                primaryHex = "#111318",
                secondaryHex = "#94A3B8",
                accentHex = "#E11D48",
                defaultNumber = "3"
            ),
            PitWallLivery(
                id = "the_king",
                displayName = "The King",
                primaryHex = "#00A3E0",
                secondaryHex = "#EF4444",
                accentHex = "#FFFFFF",
                defaultNumber = "43"
            ),
            PitWallLivery(
                id = "rainbow_warrior",
                displayName = "Rainbow Warrior",
                primaryHex = "#1D4ED8",
                secondaryHex = "#EF4444",
                accentHex = "#FACC15",
                defaultNumber = "24"
            ),
            PitWallLivery(
                id = "yellow_red_classic",
                displayName = "Yellow/Red Classic",
                primaryHex = "#FACC15",
                secondaryHex = "#DC2626",
                accentHex = "#111827",
                defaultNumber = "22"
            ),
            PitWallLivery(
                id = "midnight_racer",
                displayName = "Midnight Racer",
                primaryHex = "#0F172A",
                secondaryHex = "#38BDF8",
                accentHex = "#F59E0B",
                defaultNumber = "9"
            ),
            PitWallLivery(
                id = "trackhouse_teal",
                displayName = "Trackhouse Teal",
                primaryHex = "#0D9488",
                secondaryHex = "#111827",
                accentHex = "#F43F5E",
                defaultNumber = "1"
            )
        )
    ),
    ENDURANCE(
        storageKey = "endurance",
        displayName = "Endurance Prototype",
        shortLabel = "Endurance",
        liveries = listOf(
            PitWallLivery(
                id = "heritage_gulf",
                displayName = "Heritage Gulf",
                primaryHex = "#7BC8F6",
                secondaryHex = "#FF6B00",
                accentHex = "#111827",
                defaultNumber = "2"
            ),
            PitWallLivery(
                id = "truffle_pink",
                displayName = "Truffle Pink",
                primaryHex = "#F472B6",
                secondaryHex = "#1F2937",
                accentHex = "#F8FAFC",
                defaultNumber = "92"
            ),
            PitWallLivery(
                id = "rotary_charge",
                displayName = "Rotary Charge",
                primaryHex = "#F97316",
                secondaryHex = "#16A34A",
                accentHex = "#F8FAFC",
                defaultNumber = "55"
            ),
            PitWallLivery(
                id = "martini_white",
                displayName = "Martini White",
                primaryHex = "#F8FAFC",
                secondaryHex = "#1D4ED8",
                accentHex = "#DC2626",
                defaultNumber = "17"
            ),
            PitWallLivery(
                id = "le_mans_tricolor",
                displayName = "Le Mans Tricolor",
                primaryHex = "#DC2626",
                secondaryHex = "#F8FAFC",
                accentHex = "#1D4ED8",
                defaultNumber = "51"
            ),
            PitWallLivery(
                id = "british_prototype",
                displayName = "British Prototype",
                primaryHex = "#064E3B",
                secondaryHex = "#FACC15",
                accentHex = "#F8FAFC",
                defaultNumber = "7"
            )
        )
    ),
    RALLY(
        storageKey = "rally",
        displayName = "World Rally Stage",
        shortLabel = "Rally",
        liveries = listOf(
            PitWallLivery(
                id = "subie_blue_gold",
                displayName = "Subie Blue & Gold",
                primaryHex = "#0046AD",
                secondaryHex = "#D4AF37",
                accentHex = "#FACC15",
                defaultNumber = "55"
            ),
            PitWallLivery(
                id = "alpine_white_red",
                displayName = "Alpine White/Red",
                primaryHex = "#F8FAFC",
                secondaryHex = "#DC2626",
                accentHex = "#16A34A",
                defaultNumber = "4"
            ),
            PitWallLivery(
                id = "night_stage_dark",
                displayName = "Night Stage Dark",
                primaryHex = "#1E293B",
                secondaryHex = "#F59E0B",
                accentHex = "#38BDF8",
                defaultNumber = "11"
            ),
            PitWallLivery(
                id = "gravel_yellow",
                displayName = "Gravel Yellow",
                primaryHex = "#EAB308",
                secondaryHex = "#111827",
                accentHex = "#EF4444",
                defaultNumber = "33"
            )
        )
    ),
    GP_BIKE(
        storageKey = "gp_bike",
        displayName = "Grand Prix Bike",
        shortLabel = "GP Bike",
        liveries = listOf(
            PitWallLivery(
                id = "factory_red",
                displayName = "Factory Red",
                primaryHex = "#DC2626",
                secondaryHex = "#111318",
                accentHex = "#F8FAFC",
                defaultNumber = "63"
            ),
            PitWallLivery(
                id = "racing_blue",
                displayName = "Racing Blue",
                primaryHex = "#1D4ED8",
                secondaryHex = "#0F172A",
                accentHex = "#38BDF8",
                defaultNumber = "20"
            ),
            PitWallLivery(
                id = "neon_green",
                displayName = "Neon Green",
                primaryHex = "#22C55E",
                secondaryHex = "#111318",
                accentHex = "#F8FAFC",
                defaultNumber = "10"
            ),
            PitWallLivery(
                id = "orange_repsol",
                displayName = "Orange Repsol",
                primaryHex = "#F97316",
                secondaryHex = "#DC2626",
                accentHex = "#F8FAFC",
                defaultNumber = "93"
            )
        )
    );

    fun clampLiveryIndex(index: Int): Int {
        if (liveries.isEmpty()) return 0
        return index.coerceIn(0, liveries.lastIndex)
    }

    fun liveryAt(index: Int): PitWallLivery {
        return liveries[clampLiveryIndex(index)]
    }

    companion object {
        val DEFAULT: PitWallRaceClass = OPEN_WHEEL

        fun fromStorageKey(raw: String?): PitWallRaceClass {
            if (raw.isNullOrBlank()) return DEFAULT
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull {
                it.storageKey.equals(normalized, ignoreCase = true) ||
                    it.name.equals(normalized, ignoreCase = true)
            } ?: DEFAULT
        }
    }
}

/**
 * Global Pit Wall race-car avatar preferences persisted outside [com.example.state.DriverModeSilo]
 * so switching between Standard and Enthusiast driver modes never wipes user customizations.
 */
data class PitWallPreferences(
    val pitWallCarAvatarEnabled: Boolean = true,
    val pitWallRaceClass: PitWallRaceClass = PitWallRaceClass.DEFAULT,
    val pitWallLiveryIndex: Int = 0,
    val pitWallCarNumber: String = ""
) {
    val clampedLiveryIndex: Int
        get() = pitWallRaceClass.clampLiveryIndex(pitWallLiveryIndex)

    val activeLivery: PitWallLivery
        get() = pitWallRaceClass.liveryAt(clampedLiveryIndex)

    val sanitizedCustomCarNumber: String
        get() = sanitizeCarNumber(pitWallCarNumber)

    val effectiveCarNumber: String
        get() = sanitizedCustomCarNumber.ifEmpty { activeLivery.defaultNumber }

    fun normalized(): PitWallPreferences = copy(
        pitWallLiveryIndex = clampedLiveryIndex,
        pitWallCarNumber = sanitizedCustomCarNumber
    )

    val renderSignature: String
        get() = buildString {
            append(pitWallCarAvatarEnabled)
            append(':')
            append(pitWallRaceClass.storageKey)
            append(':')
            append(clampedLiveryIndex)
            append(':')
            append(activeLivery.id)
            append(':')
            append(effectiveCarNumber)
        }

    companion object {
        const val DEFAULT_PIT_WALL_CAR_AVATAR_ENABLED: Boolean = true
        val DEFAULT_PIT_WALL_RACE_CLASS: PitWallRaceClass = PitWallRaceClass.DEFAULT
        const val DEFAULT_PIT_WALL_LIVERY_INDEX: Int = 0
        const val DEFAULT_PIT_WALL_CAR_NUMBER: String = ""

        /**
         * Sanitizes an input string to at most 1–2 ASCII digits (`0–99`).
         * Returns `""` when blank so the active livery's [PitWallLivery.defaultNumber] is used.
         */
        fun sanitizeCarNumber(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val digitsOnly = buildString(2) {
                for (ch in raw) {
                    if (ch in '0'..'9') {
                        append(ch)
                        if (length == 2) break
                    }
                }
            }
            return digitsOnly
        }
    }
}

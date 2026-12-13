package com.example.service

import org.json.JSONObject

/**
 * Shared address formatter ensuring street addresses display `[House Number] [Street Name]`
 * (e.g., `"18 Vermont Avenue"`) across reverse-geocoded location HUD banners, search results,
 * and POI details whenever house-number metadata is available, while preserving highway/route
 * designations (e.g., `"I-90"`, `"US-20"`, `"Route 18"`, `"NY-104"`).
 */
object AddressDisplayFormatter {

    private val LEADING_HOUSE_NUMBER_REGEX =
        Regex("""^(\d+[A-Za-z]?(?:-\d+[A-Za-z]?)?)\s+(.+)$""")

    private val TRAILING_HOUSE_NUMBER_REGEX =
        Regex("""^(.+?)\s+(\d+[A-Za-z]?(?:-\d+[A-Za-z]?)?)$""")

    private val ROUTE_OR_HIGHWAY_PREFIX_REGEX = Regex(
        """^(?:I|I-|US|US-|U\.S\.|SR|SR-|CR|CR-|FM|RM|PR|RT|RTE|ROUTE|HWY|HIGHWAY|INTERSTATE|STATE\s+ROUTE|STATE\s+HWY|COUNTY\s+ROAD|COUNTY\s+RD|COUNTY\s+ROUTE|COUNTY\s+HWY|LOOP|EXIT|MILE|PARKWAY|PKWY|TURNPIKE|TPKE|BLVD\s+RTE|NY|NY-|NJ|NJ-|PA|PA-|CA|CA-|TX|TX-|FL|FL-|OH|OH-|MI|MI-|MA|MA-|CT|CT-|VT|VT-|NH|NH-|ME|ME-|VA|VA-|NC|NC-|SC|SC-|GA|GA-|IL|IL-|IN|IN-|WI|WI-|MN|MN-|MO|MO-|CO|CO-|AZ|AZ-|WA|WA-|OR|OR-|MD|MD-|DE|DE-)$""",
        RegexOption.IGNORE_CASE
    )

    private val ROUTE_OR_HIGHWAY_TRAILING_KEYWORD_REGEX = Regex(
        """(?:^|\s)(?:route|rte|hwy|highway|interstate|state\s+route|county\s+road|county\s+rd|county\s+route|exit|milepost|mile|loop|spur|bypass|bus|business|alt|alternate)$""",
        RegexOption.IGNORE_CASE
    )

    internal fun isHighwayOrRoutePrefix(prefix: String): Boolean {
        val cleaned = normalizeWhitespace(prefix)
        if (cleaned.isEmpty()) return false
        return ROUTE_OR_HIGHWAY_PREFIX_REGEX.matches(cleaned) ||
            ROUTE_OR_HIGHWAY_TRAILING_KEYWORD_REGEX.containsMatchIn(cleaned)
    }

    private fun normalizeWhitespace(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim().replace(Regex("""\s+"""), " ")
    }

    /**
     * Combines TomTom address fields into `[House Number] [Street Name]` when a house number
     * is present, or normalizes a trailing house number (e.g. `"Vermont Avenue 18"` ->
     * `"18 Vermont Avenue"`) while never mutating numbered routes/highways.
     */
    fun formatStreetAddressHouseNumberFirst(
        streetNumber: String?,
        streetName: String?,
        streetNameAndNumber: String? = null
    ): String? {
        val num = normalizeWhitespace(streetNumber)
        val street = normalizeWhitespace(streetName)
        val combined = normalizeWhitespace(streetNameAndNumber)

        if (num.isNotEmpty() && street.isNotEmpty()) {
            val lowerNumPrefix = "$num ".lowercase()
            if (street.lowercase().startsWith(lowerNumPrefix)) {
                return street
            }
            val trailingSuffix = " $num"
            if (street.lowercase().endsWith(trailingSuffix.lowercase())) {
                val stripped = street.dropLast(trailingSuffix.length).trim()
                if (stripped.isNotEmpty() && !isHighwayOrRoutePrefix(stripped)) {
                    return "$num $stripped"
                }
            }
            return "$num $street"
        }

        if (combined.isNotEmpty()) {
            if (LEADING_HOUSE_NUMBER_REGEX.matches(combined)) {
                return combined
            }
            val trailingMatch = TRAILING_HOUSE_NUMBER_REGEX.matchEntire(combined)
            if (trailingMatch != null) {
                val prefix = trailingMatch.groupValues[1].trim()
                val trailingNum = trailingMatch.groupValues[2].trim()
                if (prefix.isNotEmpty() && !isHighwayOrRoutePrefix(prefix)) {
                    return "$trailingNum $prefix"
                }
            }
            if (num.isNotEmpty() && !combined.lowercase().startsWith("${num.lowercase()} ")) {
                return "$num $combined"
            }
            return combined
        }

        return street.ifEmpty { null }
    }

    /**
     * Formats a full TomTom `address` JSON object so the leading street line always puts the
     * house number before the street name (e.g. `"18 Vermont Avenue, Rochester, NY 14612"`).
     */
    fun formatFreeformAddressHouseNumberFirst(addr: JSONObject?): String {
        if (addr == null) return ""
        val streetNumber = normalizeWhitespace(addr.optString("streetNumber", ""))
        val streetName = normalizeWhitespace(
            addr.optString("streetName", "").ifBlank { addr.optString("street", "") }
        )
        val streetNameAndNumber = normalizeWhitespace(addr.optString("streetNameAndNumber", ""))
        val freeform = normalizeWhitespace(addr.optString("freeformAddress", ""))

        val formattedStreet = formatStreetAddressHouseNumberFirst(
            streetNumber = streetNumber,
            streetName = streetName,
            streetNameAndNumber = streetNameAndNumber
        )

        if (formattedStreet != null) {
            if (freeform.isEmpty()) {
                val locality = buildLocalityTail(addr)
                return if (locality.isNotEmpty()) "$formattedStreet, $locality" else formattedStreet
            }
            if (freeform.contains(",")) {
                val firstPart = freeform.substringBefore(",").trim()
                val rest = freeform.substringAfter(",").trim()
                if (firstPart.equals(formattedStreet, ignoreCase = true)) {
                    return freeform
                }
                val firstHasStreet = streetName.isNotEmpty() &&
                    firstPart.contains(streetName, ignoreCase = true)
                val firstHasCombined = streetNameAndNumber.isNotEmpty() &&
                    firstPart.equals(streetNameAndNumber, ignoreCase = true)
                val firstIsNormalizedToStreet = formatStreetAddressHouseNumberFirst(
                    streetNumber = null,
                    streetName = null,
                    streetNameAndNumber = firstPart
                ).equals(formattedStreet, ignoreCase = true)

                if (firstHasStreet || firstHasCombined || firstIsNormalizedToStreet) {
                    return if (rest.isNotEmpty()) "$formattedStreet, $rest" else formattedStreet
                }
                // Freeform started with city/locality only while street metadata exists
                return "$formattedStreet, $freeform"
            }
            if (freeform.equals(formattedStreet, ignoreCase = true)) {
                return freeform
            }
            val matchesStreetOnly = streetName.isNotEmpty() && freeform.equals(streetName, ignoreCase = true)
            val matchesCombined = streetNameAndNumber.isNotEmpty() && freeform.equals(streetNameAndNumber, ignoreCase = true)
            if (matchesStreetOnly || matchesCombined) {
                return formattedStreet
            }
            return freeform
        }

        if (freeform.isEmpty()) return ""
        return normalizeFreeformString(freeform)
    }

    /**
     * Normalizes a raw freeform address string when JSON component fields are absent.
     */
    fun normalizeFreeformString(freeform: String): String {
        val cleaned = normalizeWhitespace(freeform)
        if (cleaned.isEmpty()) return ""
        if (cleaned.contains(",")) {
            val firstPart = cleaned.substringBefore(",").trim()
            val rest = cleaned.substringAfter(",").trim()
            val normalizedFirst = formatStreetAddressHouseNumberFirst(
                streetNumber = null,
                streetName = null,
                streetNameAndNumber = firstPart
            ) ?: firstPart
            return if (rest.isNotEmpty()) "$normalizedFirst, $rest" else normalizedFirst
        }
        return formatStreetAddressHouseNumberFirst(
            streetNumber = null,
            streetName = null,
            streetNameAndNumber = cleaned
        ) ?: cleaned
    }

    private val NEW_YORK_ROUTE_REGEX = Regex(
        """\bNew\s+York\s+(\d{1,3})(?:\s*([A-Za-z]))?\b""",
        RegexOption.IGNORE_CASE
    )
    private val NEW_JERSEY_ROUTE_REGEX = Regex(
        """\bNew\s+Jersey\s+(\d{1,3})(?:\s*([A-Za-z]))?\b""",
        RegexOption.IGNORE_CASE
    )
    private val CONNECTICUT_ROUTE_REGEX = Regex(
        """\bConnecticut\s+(\d{1,3})(?:\s*([A-Za-z]))?\b""",
        RegexOption.IGNORE_CASE
    )
    private val INTERSTATE_ROUTE_REGEX = Regex(
        """\bInterstate\s+(\d{1,3})(?:\s*([A-Za-z]))?\b""",
        RegexOption.IGNORE_CASE
    )
    private val SPACED_ROUTE_LETTER_REGEX = Regex(
        """\b(NY|NJ|CT|I|US)-(\d{1,3})\s+([A-Za-z])\b(?:\s+(North|South|East|West|N|S|E|W)\b)?""",
        RegexOption.IGNORE_CASE
    )
    private val ROUTE_TRAILING_CARDINAL_REGEX = Regex(
        """\b((?:NY|NJ|CT|I|US)-\d{1,3}[A-Za-z]?)\s+(North|South|East|West)\b""",
        RegexOption.IGNORE_CASE
    )
    private val COUNTY_HIGHWAY_REGEX = Regex("""\bCounty\s+Highway\b""", RegexOption.IGNORE_CASE)
    private val PARKWAY_REGEX = Regex("""\bParkway\b""", RegexOption.IGNORE_CASE)
    private val EXPRESSWAY_REGEX = Regex("""\bExpressway\b""", RegexOption.IGNORE_CASE)
    private val TRANSVERSE_REGEX = Regex("""\bTransverse\b""", RegexOption.IGNORE_CASE)
    private val BOULEVARD_REGEX = Regex("""\bBoulevard\b""", RegexOption.IGNORE_CASE)
    private val AVENUE_REGEX = Regex("""\bAvenue\b""", RegexOption.IGNORE_CASE)
    private val TRAILING_DESTINATION_CLAUSE_REGEX = Regex(
        """(?:\s*[.;,•|]+\s*|\s+)Your\s+destination\b.*$""",
        RegexOption.IGNORE_CASE
    )
    private val STANDALONE_DESTINATION_CLAUSE_REGEX = Regex(
        """^\s*Your\s+destination\b.*$""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_CARDINAL_REGEX = Regex(
        """(?<=[\w\d)])\s+(North|South|East|West)$""",
        RegexOption.IGNORE_CASE
    )
    private val SEGMENT_CARDINAL_REGEX = Regex(
        """(?<=[\w\d)])\s+(North|South|East|West)(?=\s*(?:/|,|•|\(|$))""",
        RegexOption.IGNORE_CASE
    )

    private fun abbreviateCardinal(word: String): String = when (word.lowercase()) {
        "north" -> "N"
        "south" -> "S"
        "east" -> "E"
        "west" -> "W"
        else -> word.uppercase()
    }

    /**
     * Normalizes verbose TomTom / OSM road strings for Tri-State HUD cards and cluster cues:
     * - `New York <num>` -> `NY-<num>` (e.g., `New York 9 A North` -> `NY-9A N`)
     * - `New Jersey <num>` -> `NJ-<num>`
     * - `Connecticut <num>` -> `CT-<num>`
     * - `Interstate <num>` -> `I-<num>`
     * - `Parkway` -> `Pkwy`, `Expressway` -> `Expy`, `Transverse` -> `Transv`,
     *   `Boulevard` -> `Blvd`, `Avenue` -> `Ave`
     * - Trailing `North/South/East/West` -> `N/S/E/W`
     */
    fun normalizeTriStateRoadName(raw: String?): String {
        var result = normalizeWhitespace(raw)
        if (result.isEmpty()) return ""

        result = NEW_YORK_ROUTE_REGEX.replace(result) { m ->
            val num = m.groupValues[1]
            val suffix = m.groupValues[2].uppercase()
            "NY-$num$suffix"
        }
        result = NEW_JERSEY_ROUTE_REGEX.replace(result) { m ->
            val num = m.groupValues[1]
            val suffix = m.groupValues[2].uppercase()
            "NJ-$num$suffix"
        }
        result = CONNECTICUT_ROUTE_REGEX.replace(result) { m ->
            val num = m.groupValues[1]
            val suffix = m.groupValues[2].uppercase()
            "CT-$num$suffix"
        }
        result = INTERSTATE_ROUTE_REGEX.replace(result) { m ->
            val num = m.groupValues[1]
            val suffix = m.groupValues[2].uppercase()
            "I-$num$suffix"
        }

        // Collapse spaced route letters like "NY-9 A North" -> "NY-9A N" while keeping "NY-100 N" -> "NY-100 N"
        result = SPACED_ROUTE_LETTER_REGEX.replace(result) { m ->
            val prefix = m.groupValues[1].uppercase()
            val num = m.groupValues[2]
            val letter = m.groupValues[3].uppercase()
            val dir = m.groupValues[4]
            val isStandaloneCardinalWithoutTrailingDir =
                dir.isEmpty() && (letter == "N" || letter == "S" || letter == "E" || letter == "W")
            if (isStandaloneCardinalWithoutTrailingDir) {
                "$prefix-$num $letter"
            } else if (dir.isNotEmpty()) {
                "$prefix-$num$letter ${abbreviateCardinal(dir)}"
            } else {
                "$prefix-$num$letter"
            }
        }

        result = ROUTE_TRAILING_CARDINAL_REGEX.replace(result) { m ->
            "${m.groupValues[1]} ${abbreviateCardinal(m.groupValues[2])}"
        }

        result = TRAILING_DESTINATION_CLAUSE_REGEX.replace(result, "").trim()
        result = COUNTY_HIGHWAY_REGEX.replace(result, "County Hwy")
        result = PARKWAY_REGEX.replace(result, "Pkwy")
        result = EXPRESSWAY_REGEX.replace(result, "Expy")
        result = TRANSVERSE_REGEX.replace(result, "Transv")
        result = BOULEVARD_REGEX.replace(result, "Blvd")
        result = AVENUE_REGEX.replace(result, "Ave")

        result = SEGMENT_CARDINAL_REGEX.replace(result) { m ->
            " ${abbreviateCardinal(m.groupValues[1])}"
        }
        result = TRAILING_CARDINAL_REGEX.replace(result) { m ->
            " ${abbreviateCardinal(m.groupValues[1])}"
        }

        return normalizeWhitespace(result)
    }

    /**
     * Strips redundant trailing `. Your destination...` arrival clauses from step instructions
     * or `THEN` / final-arrival pill labels (since the destination pin icon already communicates arrival).
     */
    fun stripTrailingDestinationClause(raw: String?): String {
        val cleaned = normalizeWhitespace(raw)
        if (cleaned.isEmpty()) return ""
        val withoutTrailing = TRAILING_DESTINATION_CLAUSE_REGEX.replace(cleaned, "").trim()
        return normalizeWhitespace(STANDALONE_DESTINATION_CLAUSE_REGEX.replace(withoutTrailing, ""))
    }

    private val DANGLING_MANEUVER_PREPOSITION_REGEX = Regex(
        """^((?:keep|continue|go|proceed|head|stay|turn|bear|merge|take|exit|follow|drive|enter|make|slight|sharp)\b.*?)\s+(?:on|onto|toward|towards|to|into|via|at|for)[.,:;•\-]*$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Strips dangling trailing prepositions from maneuver instructions when no road name follows
     * (e.g., `"Keep straight on"` -> `"Keep straight"`, `"Continue on"` -> `"Continue"`,
     * `"Turn left onto"` -> `"Turn left"`).
     */
    fun stripDanglingManeuverPreposition(raw: String?): String {
        var current = normalizeWhitespace(raw).trimEnd('.', ',', ';', ':')
        if (current.isEmpty()) return ""
        repeat(2) {
            val match = DANGLING_MANEUVER_PREPOSITION_REGEX.matchEntire(current) ?: return current
            val stripped = match.groupValues[1].trim().trimEnd('.', ',', ';', ':')
            if (stripped.isEmpty() || stripped.equals(current, ignoreCase = true)) return current
            current = stripped
        }
        return current
    }

    /**
     * Normalizes turn-by-turn maneuver instructions and exit/shield labels using Tri-State rules
     * and removes dangling trailing prepositions when a maneuver lacks a road name.
     */
    fun normalizeNavigationInstruction(raw: String?): String =
        stripDanglingManeuverPreposition(normalizeTriStateRoadName(raw))

    /**
     * Maximum remaining route distance (`~0.3 mi` / `1,584 ft`) for preserving live passing
     * house numbers when on the final leg of active navigation.
     */
    const val FINAL_APPROACH_MAX_DISTANCE_METERS: Int = 483

    /**
     * Strips individual street/house numbers from a single street/route segment
     * (e.g., `"18 Bryant Ave"` -> `"Bryant Ave"`, `"306 Bryant Ave, White Plains"` -> `"Bryant Ave"`)
     * while preserving highway and numbered route designations (e.g., `"I-95"`, `"NY-100"`,
     * `"US-1"`, `"Route 18"`, `"County Hwy 153"`).
     */
    private fun stripHouseNumberSingleSegment(segmentRaw: String): String {
        val cleaned = normalizeWhitespace(segmentRaw)
        if (cleaned.isEmpty()) return ""
        val streetSegment = cleaned.substringBefore(",").trim()
        if (streetSegment.isEmpty()) return ""
        val withoutLeading = LEADING_HOUSE_NUMBER_REGEX.matchEntire(streetSegment)?.let { m ->
            val rest = m.groupValues[2].trim()
            if (rest.isNotEmpty()) rest else streetSegment
        } ?: streetSegment
        val withoutTrailing = TRAILING_HOUSE_NUMBER_REGEX.matchEntire(withoutLeading)?.let { m ->
            val prefix = m.groupValues[1].trim()
            if (prefix.isNotEmpty() && !isHighwayOrRoutePrefix(prefix)) {
                prefix
            } else {
                withoutLeading
            }
        } ?: withoutLeading
        return normalizeTriStateRoadName(withoutTrailing)
    }

    /**
     * Strips individual street/house numbers from every `•`-separated segment
     * (e.g., `"County Hwy 153 • 306 Bryant Ave"` -> `"County Hwy 153 • Bryant Ave"`,
     * `"245-A Bryant Avenue, White Plains"` -> `"Bryant Ave"`) while preserving highway and
     * numbered route designations (e.g., `"I-95"`, `"NY-100"`, `"US-1"`, `"Route 18"`, `"County Hwy 153"`).
     */
    fun stripHouseNumber(raw: String?): String {
        val cleaned = normalizeWhitespace(raw)
        if (cleaned.isEmpty()) return ""
        val segments = cleaned.split('•')
        if (segments.size == 1) {
            return stripHouseNumberSingleSegment(segments[0])
        }
        val seenKeys = LinkedHashSet<String>(segments.size)
        val result = ArrayList<String>(segments.size)
        for (seg in segments) {
            val stripped = stripHouseNumberSingleSegment(seg)
            if (stripped.isEmpty()) continue
            val dedupeKey = stripped.lowercase()
            if (seenKeys.add(dedupeKey)) {
                result.add(stripped)
            }
        }
        return result.joinToString(" • ")
    }

    /**
     * Formats a single street segment while preserving any house number in `[Number] [Street]`
     * form (e.g., `"14 Vermont Avenue, Rochester"` -> `"14 Vermont Ave"`).
     */
    private fun formatStreetSegmentPreservingHouseNumber(segmentRaw: String): String {
        val cleaned = normalizeWhitespace(segmentRaw)
        if (cleaned.isEmpty()) return ""
        val streetSegment = cleaned.substringBefore(",").trim()
        if (streetSegment.isEmpty()) return ""
        val houseFirst = formatStreetAddressHouseNumberFirst(
            streetNumber = null,
            streetName = null,
            streetNameAndNumber = streetSegment
        ) ?: streetSegment
        return normalizeTriStateRoadName(houseFirst)
    }

    private fun extractDestinationStreetCandidates(
        activeNavState: com.example.state.ActiveNavigationState
    ): List<String> {
        val candidates = ArrayList<String>(3)
        activeNavState.destination?.address?.let { addr ->
            val stripped = stripHouseNumber(addr)
            if (stripped.isNotEmpty()) candidates.add(stripped)
        }
        activeNavState.destination?.name?.let { name ->
            val stripped = stripHouseNumber(name)
            if (stripped.isNotEmpty()) candidates.add(stripped)
        }
        activeNavState.activeStep?.roadName?.let { road ->
            val stripped = stripHouseNumber(road)
            if (stripped.isNotEmpty() && !stripped.equals("Destination", ignoreCase = true)) {
                candidates.add(stripped)
            }
        }
        return candidates
    }

    private fun matchesAnyDestinationStreet(
        segmentStripped: String,
        destinationCandidates: List<String>
    ): Boolean {
        if (segmentStripped.isEmpty() || destinationCandidates.isEmpty()) return false
        return destinationCandidates.any { dest ->
            com.example.state.ActiveNavigationState.isSameRoadName(segmentStripped, dest)
        }
    }

    /**
     * Returns `true` ONLY during active navigation when on the **last leg**
     * (`remainingSteps <= 1` or final arrival step) AND either within `<= 0.3 mi` (`~1,500 ft`)
     * of the destination OR any stripped segment of [currentRoadRaw] matches the destination
     * street name.
     */
    fun isOnFinalApproachDestinationStreet(
        currentRoadRaw: String?,
        activeNavState: com.example.state.ActiveNavigationState
    ): Boolean {
        if (!activeNavState.isActive || activeNavState.destination == null) return false
        val isLastLeg = activeNavState.remainingSteps <= 1 ||
            activeNavState.activeStep?.maneuverDirection == com.example.state.ManeuverDirection.ARRIVE ||
            activeNavState.nextStep == null
        if (!isLastLeg) return false

        val remainingMeters = activeNavState.destinationRemainingMeters
        if (remainingMeters in 1..FINAL_APPROACH_MAX_DISTANCE_METERS) {
            return true
        }

        val cleanedRoad = normalizeWhitespace(currentRoadRaw)
        if (cleanedRoad.isEmpty()) return false
        val destinationCandidates = extractDestinationStreetCandidates(activeNavState)
        if (destinationCandidates.isEmpty()) return false

        return cleanedRoad.split('•').any { seg ->
            val stripped = stripHouseNumberSingleSegment(seg)
            matchesAnyDestinationStreet(stripped, destinationCandidates)
        }
    }

    /**
     * Formats [currentRoadRaw] for live HUD display:
     * - During final approach onto the destination street ([isOnFinalApproachDestinationStreet] == `true`),
     *   preserves live passing house numbers (e.g., `"14 Vermont Ave"`, `"16 Vermont Ave"`, `"18 Vermont Ave"`).
     * - Everywhere else during en-route navigation and Free-Drive, strips house numbers from every
     *   `•`-separated segment via [stripHouseNumber].
     */
    fun formatCurrentRoadForDisplay(
        currentRoadRaw: String?,
        activeNavState: com.example.state.ActiveNavigationState
    ): String {
        val cleaned = normalizeWhitespace(currentRoadRaw)
        if (cleaned.isEmpty()) return ""
        if (!isOnFinalApproachDestinationStreet(cleaned, activeNavState)) {
            return stripHouseNumber(cleaned)
        }

        val segments = cleaned.split('•').map { normalizeWhitespace(it) }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ""
        val destinationCandidates = extractDestinationStreetCandidates(activeNavState)

        // If a multi-segment label contains the destination street with a live house number,
        // surface that clean house-numbered street (e.g., "16 Vermont Ave").
        if (segments.size > 1 && destinationCandidates.isNotEmpty()) {
            val matchedWithNumber = segments.firstOrNull { seg ->
                val formatted = formatStreetSegmentPreservingHouseNumber(seg)
                val stripped = stripHouseNumberSingleSegment(seg)
                LEADING_HOUSE_NUMBER_REGEX.matches(formatted) &&
                    matchesAnyDestinationStreet(stripped, destinationCandidates)
            }
            if (matchedWithNumber != null) {
                return formatStreetSegmentPreservingHouseNumber(matchedWithNumber)
            }
        }

        val seenKeys = LinkedHashSet<String>(segments.size)
        val formattedSegments = ArrayList<String>(segments.size)
        for (seg in segments) {
            val formatted = formatStreetSegmentPreservingHouseNumber(seg)
            if (formatted.isEmpty()) continue
            val key = formatted.lowercase()
            if (seenKeys.add(key)) {
                formattedSegments.add(formatted)
            }
        }
        return formattedSegments.joinToString(" • ")
    }

    private val FREE_DRIVE_CONTROLLED_HIGHWAY_REGEX = Regex(
        """(^|\b)(I-\d+|INTERSTATE|FREEWAY|FWY|EXPRESSWAY|EXPY|TURNPIKE|TPKE|BELTWAY|PARKWAY|PKWY|BRP|THRUWAY|MOTORWAY|TOLLWAY)(\b|$)""",
        RegexOption.IGNORE_CASE
    )

    private val TRAILING_SHORT_CARDINAL_REGEX = Regex("""^(.+?)\s+([NSEW])$""")

    private fun alignTrailingCardinalWithBearing(label: String, bearingDeg: Double?): String {
        if (bearingDeg == null || !bearingDeg.isFinite()) return label
        if (LEADING_HOUSE_NUMBER_REGEX.matches(label)) return label
        val match = TRAILING_SHORT_CARDINAL_REGEX.matchEntire(label) ?: return label
        val base = match.groupValues[1].trim()
        val dir = match.groupValues[2].uppercase()
        val labelDeg = when (dir) {
            "N" -> 0.0
            "E" -> 90.0
            "S" -> 180.0
            "W" -> 270.0
            else -> return label
        }
        val normBearing = ((bearingDeg % 360.0) + 360.0) % 360.0
        val rawDiff = kotlin.math.abs(normBearing - labelDeg)
        val angularDiff = if (rawDiff > 180.0) 360.0 - rawDiff else rawDiff
        if (angularDiff < 135.0) return label
        val flipped = when (dir) {
            "N" -> "S"
            "S" -> "N"
            "E" -> "W"
            "W" -> "E"
            else -> dir
        }
        return "$base $flipped"
    }

    /**
     * Formats [streetRaw] for Free-Drive display with direction-aware `Number + Street Name`
     * preservation:
     * - Preserves leading `[Number] [Street Name]` (and normalizes trailing house numbers like
     *   `"Vermont Avenue 18"` -> `"18 Vermont Ave"`) while keeping Tri-State abbreviations intact.
     * - For compound `•`-separated labels on surface roads (e.g., `"County Hwy 153 • 306 Bryant Ave"`),
     *   surfaces the clean `Number + Street Name` segment (`"306 Bryant Ave"`) so the single-line
     *   Free-Drive HUD card never clips or grows.
     * - For controlled-access highways/parkways (e.g., `"I-95 S • 1240 Mamaroneck Ave"` or
     *   `"Bronx River Pkwy S"`), keeps the highway designation and corrects opposite-carriageway
     *   directional suffixes (`N`/`S`/`E`/`W`) against live [bearingDeg].
     */
    fun formatFreeDriveStreetDisplay(
        streetRaw: String?,
        bearingDeg: Double? = null
    ): String {
        val cleaned = normalizeWhitespace(streetRaw)
        if (cleaned.isEmpty()) return ""
        val segments = cleaned.split('•').map { normalizeWhitespace(it) }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ""

        val seenKeys = LinkedHashSet<String>(segments.size)
        val formattedSegments = ArrayList<String>(segments.size)
        for (seg in segments) {
            val formatted = formatStreetSegmentPreservingHouseNumber(seg)
            if (formatted.isEmpty()) continue
            val aligned = alignTrailingCardinalWithBearing(formatted, bearingDeg)
            val key = aligned.lowercase()
            if (seenKeys.add(key)) {
                formattedSegments.add(aligned)
            }
        }
        if (formattedSegments.isEmpty()) return ""
        if (formattedSegments.size == 1) return formattedSegments[0]

        val highwaySegment = formattedSegments.firstOrNull { seg ->
            !LEADING_HOUSE_NUMBER_REGEX.matches(seg) &&
                FREE_DRIVE_CONTROLLED_HIGHWAY_REGEX.containsMatchIn(seg)
        }
        if (highwaySegment != null) {
            return highwaySegment
        }

        val numberedStreetSegment = formattedSegments.firstOrNull { seg ->
            LEADING_HOUSE_NUMBER_REGEX.matches(seg)
        }
        if (numberedStreetSegment != null) {
            return numberedStreetSegment
        }

        return formattedSegments.joinToString(" • ")
    }

    private fun buildLocalityTail(addr: JSONObject): String {
        val city = normalizeWhitespace(
            addr.optString("municipality", "")
                .ifBlank { addr.optString("municipalitySubdivision", "") }
                .ifBlank { addr.optString("localName", "") }
        )
        val state = normalizeWhitespace(
            addr.optString("countrySubdivisionCode", "")
                .ifBlank { addr.optString("countrySubdivision", "") }
        )
        val postal = normalizeWhitespace(addr.optString("postalCode", ""))
        val statePostal = listOf(state, postal).filter { it.isNotEmpty() }.joinToString(" ")
        return listOf(city, statePostal).filter { it.isNotEmpty() }.joinToString(", ")
    }
}

package com.example.service

import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared address formatter ensuring street addresses display `[House Number] [Street Name]`
 * (e.g., `"18 Vermont Avenue"`) across reverse-geocoded location HUD banners, search results,
 * and POI details whenever house-number metadata is available, while preserving highway/route
 * designations (e.g., `"I-90"`, `"US-20"`, `"Route 18"`, `"NY-104"`).
 */
object AddressDisplayFormatter {

    /** Below this speed, cross-street name switches are debounced to prevent driveway/intersection snap noise. */
    const val LOW_SPEED_STREET_DEBOUNCE_MAX_MPH: Double = 10.0

    /** Minimum continuous stable-heading duration required to commit a low-speed cross-street switch. */
    const val LOW_SPEED_HEADING_STABLE_MS: Long = 2_500L

    /** Maximum heading drift (degrees) allowed while evaluating low-speed heading stability. */
    const val LOW_SPEED_HEADING_STABLE_TOLERANCE_DEG: Double = 22.0

    /** Minimum displacement along the new bearing required to commit a low-speed cross-street switch. */
    const val LOW_SPEED_SWITCH_DISPLACEMENT_METERS: Double = 25.0

    /** Maximum angle between actual displacement vector and reported bearing to count as travel along the new bearing. */
    const val LOW_SPEED_TRAVEL_ALIGNMENT_MAX_DEG: Double = 45.0

    /** Distance radius from active route start within which the route's current leg street name is preferred. */
    const val ROUTE_START_PREFERENCE_RADIUS_METERS: Double = 20.0

    /** Maximum heading delta (degrees) treated as driving straight through an intersection. */
    const val CROSS_STREET_STRAIGHT_HOLD_MAX_DEG: Double = 35.0

    /** Minimum heading delta (degrees) indicating an intentional turn for immediate tick-1 street commit. */
    const val CROSS_STREET_TURN_BYPASS_MIN_DEG: Double = 45.0

    /** Minimum vehicle speed (mph) for Free-Drive straight-through cross-street flash guarding. */
    const val CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH: Double = 5.0

    /** Minimum consecutive agreeing ticks required before a straight-through cross-street candidate can commit. */
    const val CROSS_STREET_CONFIRM_MIN_TICKS: Int = 2

    /** Minimum dwell duration (ms) required before a straight-through cross-street candidate can commit. */
    const val CROSS_STREET_CONFIRM_MIN_MS: Long = 2_500L

    /** Active Nav distance ceiling (meters) to a non-straight turn maneuver allowing tick-1 commit onto nextStep.roadName. */
    const val CROSS_STREET_TURN_MANEUVER_BYPASS_METERS: Int = 35

    /** Maximum speed (mph) treated as stationary for cross-street freeze and low-speed heading confirmation gating. */
    const val STATIONARY_STREET_FREEZE_MAX_MPH: Double = 2.0

    /** Minimum displacement (meters) required alongside stable heading to confirm a low-speed cross-street switch when coordinates are available. */
    const val LOW_SPEED_HEADING_MIN_MOVE_METERS: Double = 5.0

    /** Expiry duration (ms) for an armed Active Nav step-advance bypass latch before it auto-clears. */
    const val STEP_ADVANCE_BYPASS_EXPIRY_MS: Long = 15_000L

    /** Maximum Haversine displacement (meters) from origin before a Free-Drive reverse geocode is invalidated. */
    const val FREE_DRIVE_GEOCODE_MAX_ORIGIN_DISTANCE_METERS: Double = 75.0

    /** Uncommitted placeholder road label displayed inside no-GPS garages/driveways prior to first real road commit. */
    const val UNKNOWN_ROAD_PLACEHOLDER: String = "Unknown"

    private const val EARTH_RADIUS_METERS: Double = 6_371_000.0

    private val LEADING_HOUSE_NUMBER_REGEX =
        Regex("""^(\d+[A-Za-z]?(?:-\d+[A-Za-z]?)?)\s+(.+)$""")

    private val TRAILING_HOUSE_NUMBER_REGEX =
        Regex("""^(.+?)\s+(\d+[A-Za-z]?(?:-\d+[A-Za-z]?)?)$""")

    private val CARDINAL_ONLY_TOKEN_REGEX = Regex(
        """^(?:N|S|E|W|NE|NW|SE|SW|North|South|East|West|Northeast|Northwest|Southeast|Southwest)$""",
        RegexOption.IGNORE_CASE
    )

    private val ROUTE_OR_HIGHWAY_PREFIX_REGEX = Regex(
        """^(?:I|I-|US|US-|U\.S\.|SR|SR-|CR|CR-|CH|CH-|CC|CC-|TCH|TCH-|FM|RM|PR|RT|RTE|ROUTE|HWY|HIGHWAY|INTERSTATE|STATE\s+ROUTE|STATE\s+HWY|STATE\s+HIGHWAY|STATE\s+RD|STATE\s+ROAD|COUNTY\s+ROAD|COUNTY\s+RD|COUNTY\s+ROUTE|COUNTY\s+RTE|COUNTY\s+HWY|COUNTY\s+HIGHWAY|LOOP|EXIT|MILE|PARKWAY|PKWY|TURNPIKE|TPKE|BLVD\s+RTE|AUTOROUTE|(?:AL|AK|AZ|AR|CA|CO|CT|DE|DC|FL|GA|HI|ID|IL|IN|IA|KS|KY|LA|ME|MD|MA|MI|MN|MS|MO|MT|NE|NV|NH|NJ|NM|NY|NC|ND|OH|OK|OR|PA|RI|SC|SD|TN|TX|UT|VT|VA|WA|WV|WI|WY|ON|QC|BC|AB|MB|SK|NS|NB|NL|PE)-?)$""",
        RegexOption.IGNORE_CASE
    )

    private val ROUTE_OR_HIGHWAY_TRAILING_KEYWORD_REGEX = Regex(
        """(?:^|\s)(?:route|rte|hwy|highway|interstate|state\s+route|state\s+hwy|county\s+road|county\s+rd|county\s+route|county\s+hwy|county\s+highway|exit|milepost|mile|loop|spur|bypass|bus|business|alt|alternate)$""",
        RegexOption.IGNORE_CASE
    )

    internal fun isHighwayOrRoutePrefix(prefix: String): Boolean {
        val cleaned = normalizeWhitespace(prefix)
        if (cleaned.isEmpty()) return false
        if (ROUTE_OR_HIGHWAY_PREFIX_REGEX.matches(cleaned) ||
            ROUTE_OR_HIGHWAY_TRAILING_KEYWORD_REGEX.containsMatchIn(cleaned)
        ) {
            return true
        }
        return US_STATE_AND_DC_NAMES.any { it.equals(cleaned, ignoreCase = true) }
    }

    /**
     * Returns true when [street] is null/blank or matches [UNKNOWN_ROAD_PLACEHOLDER] (`"Unknown"`,
     * case-insensitive), signaling an uncommitted indoor/driveway placeholder rather than a real road.
     */
    fun isUncommittedPlaceholderStreet(street: String?): Boolean =
        street.isNullOrBlank() || street.trim().equals(UNKNOWN_ROAD_PLACEHOLDER, ignoreCase = true)

    private val US_STATE_AND_DC_NAMES: List<String> = listOf(
        "Alabama",
        "Alaska",
        "Arizona",
        "Arkansas",
        "California",
        "Colorado",
        "Connecticut",
        "Delaware",
        "District of Columbia",
        "Florida",
        "Georgia",
        "Hawaii",
        "Idaho",
        "Illinois",
        "Indiana",
        "Iowa",
        "Kansas",
        "Kentucky",
        "Louisiana",
        "Maine",
        "Maryland",
        "Massachusetts",
        "Michigan",
        "Minnesota",
        "Mississippi",
        "Missouri",
        "Montana",
        "Nebraska",
        "Nevada",
        "New Hampshire",
        "New Jersey",
        "New Mexico",
        "New York",
        "North Carolina",
        "North Dakota",
        "Ohio",
        "Oklahoma",
        "Oregon",
        "Pennsylvania",
        "Rhode Island",
        "South Carolina",
        "South Dakota",
        "Tennessee",
        "Texas",
        "Utah",
        "Vermont",
        "Virginia",
        "Washington",
        "West Virginia",
        "Wisconsin",
        "Wyoming"
    )

    private val LEADING_BARE_STATE_PREFIX_REGEX = Regex(
        """^(?:${
            US_STATE_AND_DC_NAMES
                .sortedByDescending { it.length }
                .joinToString("|") { stateName -> stateName.split(' ').joinToString("""\s+""") }
        })\s*([•·—–\-,])\s*(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val STATE_ABBREV_AND_OPTIONAL_ZIP_REGEX = Regex(
        """^[A-Z]{2}(?:\s+\d{5}(?:-\d{4})?)?$""",
        RegexOption.IGNORE_CASE
    )

    private val DELIMITER_ONLY_CHARS = charArrayOf('•', '·', '—', '–', '-', ',')

    /**
     * Single-pass ASCII whitespace normalizer returning a trimmed string with internal
     * whitespace runs collapsed to a single ASCII `' '` without allocating a regex `Matcher`
     * (and with zero allocations when [raw] is already clean).
     */
    internal fun normalizeWhitespace(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val len = raw.length
        var start = 0
        while (start < len && raw[start].isWhitespace()) {
            start++
        }
        if (start == len) return ""
        var end = len - 1
        while (end > start && raw[end].isWhitespace()) {
            end--
        }
        var hasDirtyInteriorWhitespace = false
        var prevWasWhitespace = false
        for (i in start..end) {
            val ch = raw[i]
            if (ch.isWhitespace()) {
                if (ch != ' ' || prevWasWhitespace) {
                    hasDirtyInteriorWhitespace = true
                    break
                }
                prevWasWhitespace = true
            } else {
                prevWasWhitespace = false
            }
        }
        if (!hasDirtyInteriorWhitespace) {
            return if (start == 0 && end == len - 1) raw else raw.substring(start, end + 1)
        }
        val sb = StringBuilder(end - start + 1)
        prevWasWhitespace = false
        for (i in start..end) {
            val ch = raw[i]
            if (ch.isWhitespace()) {
                if (!prevWasWhitespace) {
                    sb.append(' ')
                    prevWasWhitespace = true
                }
            } else {
                sb.append(ch)
                prevWasWhitespace = false
            }
        }
        return sb.toString()
    }

    /**
     * Strips a leading bare U.S. state name (all 50 states + `District of Columbia`,
     * case-insensitive) when immediately followed by a delimiter (`•`, `·`, `—`, `-`, or `,`)
     * before an actual street/road/city segment:
     * - `"New York • I-95 S"` -> `"I-95 S"`
     * - `"Connecticut • 377 North State St"` -> `"377 North State St"`
     *
     * Guards against over-stripping:
     * - Never strips state names that are part of an actual street/highway/route name
     *   (`"New York Ave"`, `"Connecticut Ave"`, `"New York State Thruway"`, `"NY-120"`, `"CT-15"`).
     * - Never strips city-state locality strings like `"New York, NY 10001"` or `"Washington, DC"`.
     * - Never strips when the state name is the only non-empty text available.
     */
    fun stripLeadingBareStatePrefix(raw: String?): String {
        var current = normalizeWhitespace(raw)
        if (current.isEmpty()) return ""
        repeat(2) {
            val match = LEADING_BARE_STATE_PREFIX_REGEX.matchEntire(current) ?: return current
            val delimiter = match.groupValues[1]
            val remainder = normalizeWhitespace(match.groupValues[2])
            if (remainder.isEmpty()) return current
            val meaningfulRemainder = remainder.trim { ch -> ch.isWhitespace() || ch in DELIMITER_ONLY_CHARS }
            if (meaningfulRemainder.isEmpty()) return current
            if (delimiter == "," && STATE_ABBREV_AND_OPTIONAL_ZIP_REGEX.matches(remainder)) {
                return current
            }
            current = remainder
        }
        return current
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
        val street = stripLeadingBareStatePrefix(streetName)
        val combined = stripLeadingBareStatePrefix(streetNameAndNumber)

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
        val streetName = stripLeadingBareStatePrefix(
            addr.optString("streetName", "").ifBlank { addr.optString("street", "") }
        )
        val streetNameAndNumber = stripLeadingBareStatePrefix(addr.optString("streetNameAndNumber", ""))
        val freeform = stripLeadingBareStatePrefix(addr.optString("freeformAddress", ""))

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
        val cleaned = stripLeadingBareStatePrefix(freeform)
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
        """\bNew\s+York\s+(\d{1,3})([A-Za-z])?\b""",
        RegexOption.IGNORE_CASE
    )
    private val NEW_JERSEY_ROUTE_REGEX = Regex(
        """\bNew\s+Jersey\s+(\d{1,3})([A-Za-z])?\b""",
        RegexOption.IGNORE_CASE
    )
    private val CONNECTICUT_ROUTE_REGEX = Regex(
        """\bConnecticut\s+(\d{1,3})([A-Za-z])?\b""",
        RegexOption.IGNORE_CASE
    )
    private val INTERSTATE_ROUTE_REGEX = Regex(
        """\bInterstate(?:\s+(?:Highway|Hwy|Route|Rte))?\s+(\d{1,3})([A-Za-z])?\b""",
        RegexOption.IGNORE_CASE
    )
    private val US_HIGHWAY_ROUTE_REGEX = Regex(
        """\b(?:U\.?S\.?|United\s+States)\s+(?:Highway|Hwy|Route|Rte)\s+(\d{1,3})([A-Za-z])?\b""",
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
        var result = stripLeadingBareStatePrefix(raw)
        if (result.isEmpty()) return ""
        result = UniversalRoadFormatter.rewriteTappanZeeAliases(result)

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
        result = US_HIGHWAY_ROUTE_REGEX.replace(result) { m ->
            val num = m.groupValues[1]
            val suffix = m.groupValues[2].uppercase()
            "US-$num$suffix"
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

        return deduplicateHighwayShieldSegments(normalizeWhitespace(result))
    }

    private data class RouteShieldSignature(
        val routeClass: String, // "I", "US", "STATE", "COUNTY"
        val stateCode: String?, // e.g., "NY", "NJ", "CT", or null for generic "State Route"
        val number: String,     // e.g., "95", "287", "1", "119", "9A"
        val direction: String?, // "N", "S", "E", "W", or null
        val isCompactShield: Boolean
    )

    private val PURE_INTERSTATE_SHIELD_REGEX = Regex(
        """^(?:I[\s-]+|Interstate(?:\s+(?:Highway|Hwy|Route|Rte))?\s+)(\d{1,3}[A-Za-z]?)(?:\s+(North|South|East|West|N|S|E|W))?$""",
        RegexOption.IGNORE_CASE
    )
    private val PURE_US_SHIELD_REGEX = Regex(
        """^(?:(?:U\.?S\.?|United\s+States)(?:[\s-]+|\s+(?:Highway|Hwy|Route|Rte)\s+))(\d{1,3}[A-Za-z]?)(?:\s+(North|South|East|West|N|S|E|W))?$""",
        RegexOption.IGNORE_CASE
    )
    private val PURE_STATE_SHIELD_REGEX = Regex(
        """^(?:(AL|AK|AZ|AR|CA|CO|CT|DE|FL|GA|HI|ID|IL|IN|IA|KS|KY|LA|ME|MD|MA|MI|MN|MS|MO|MT|NE|NV|NH|NJ|NM|NY|NC|ND|OH|OK|OR|PA|RI|SC|SD|TN|TX|UT|VT|VA|WA|WV|WI|WY)(?:[\s-]+|\s+(?:State\s+)?(?:Route|Rte|Highway|Hwy)\s+)|(SR|State\s+Route|State\s+Highway|State\s+Hwy|Route|Rte)(?:[\s-]+|\s+))(\d{1,4}[A-Za-z]?)(?:\s+(North|South|East|West|N|S|E|W))?$""",
        RegexOption.IGNORE_CASE
    )
    private val PURE_COUNTY_SHIELD_REGEX = Regex(
        """^(?:C[RH][\s-]+|County\s+(?:Route|Rte|Road|Rd|Highway|Hwy)\s+)(\d{1,4}[A-Za-z]?)(?:\s+(North|South|East|West|N|S|E|W))?$""",
        RegexOption.IGNORE_CASE
    )
    private val EMBEDDED_SHIELD_TOKEN_REGEX = Regex(
        """\b(I|US|CR|CH|SR|NY|NJ|CT|PA|MA|VT|NH|ME|MD|DE|DC|VA|CA|TX|FL|OH|IL|MI|GA|NC|SC|WA|OR|CO|AZ)-(\d{1,4}[A-Za-z]?)(?:\s+(N|S|E|W|North|South|East|West)\b)?""",
        RegexOption.IGNORE_CASE
    )

    private fun parsePureRouteShieldSignature(segmentRaw: String): RouteShieldSignature? {
        val cleaned = normalizeWhitespace(segmentRaw)
        if (cleaned.isEmpty()) return null

        PURE_INTERSTATE_SHIELD_REGEX.matchEntire(cleaned)?.let { m ->
            val num = m.groupValues[1].uppercase()
            val dir = m.groupValues[2].takeIf { it.isNotBlank() }?.let(::abbreviateCardinal)
            val compact = cleaned.startsWith("I-", ignoreCase = true)
            return RouteShieldSignature("I", null, num, dir, compact)
        }
        PURE_US_SHIELD_REGEX.matchEntire(cleaned)?.let { m ->
            val num = m.groupValues[1].uppercase()
            val dir = m.groupValues[2].takeIf { it.isNotBlank() }?.let(::abbreviateCardinal)
            val compact = cleaned.startsWith("US-", ignoreCase = true)
            return RouteShieldSignature("US", null, num, dir, compact)
        }
        PURE_STATE_SHIELD_REGEX.matchEntire(cleaned)?.let { m ->
            val explicitState = m.groupValues[1].takeIf { it.isNotBlank() }?.uppercase()
            val num = m.groupValues[3].uppercase()
            val dir = m.groupValues[4].takeIf { it.isNotBlank() }?.let(::abbreviateCardinal)
            val compact = explicitState != null && cleaned.startsWith("$explicitState-", ignoreCase = true)
            return RouteShieldSignature("STATE", explicitState, num, dir, compact)
        }
        PURE_COUNTY_SHIELD_REGEX.matchEntire(cleaned)?.let { m ->
            val num = m.groupValues[1].uppercase()
            val dir = m.groupValues[2].takeIf { it.isNotBlank() }?.let(::abbreviateCardinal)
            val compact = cleaned.startsWith("CR-", ignoreCase = true) || cleaned.startsWith("CH-", ignoreCase = true)
            return RouteShieldSignature("COUNTY", null, num, dir, compact)
        }
        return null
    }

    private fun areEquivalentRouteShields(a: RouteShieldSignature, b: RouteShieldSignature): Boolean {
        if (a.routeClass != b.routeClass || !a.number.equals(b.number, ignoreCase = true)) return false
        if (a.routeClass == "STATE" &&
            a.stateCode != null &&
            b.stateCode != null &&
            !a.stateCode.equals(b.stateCode, ignoreCase = true)
        ) {
            return false
        }
        if (a.direction != null && b.direction != null && !a.direction.equals(b.direction, ignoreCase = true)) {
            return false
        }
        return true
    }

    private fun segmentContainsMatchingShield(segment: String, target: RouteShieldSignature): Boolean {
        return EMBEDDED_SHIELD_TOKEN_REGEX.findAll(segment).any { m ->
            val prefix = m.groupValues[1].uppercase()
            val num = m.groupValues[2].uppercase()
            val dir = m.groupValues[3].takeIf { it.isNotBlank() }?.let(::abbreviateCardinal)
            val embeddedSig = when (prefix) {
                "I" -> RouteShieldSignature("I", null, num, dir, true)
                "US" -> RouteShieldSignature("US", null, num, dir, true)
                "CR", "CH" -> RouteShieldSignature("COUNTY", null, num, dir, true)
                "SR" -> RouteShieldSignature("STATE", null, num, dir, true)
                else -> RouteShieldSignature("STATE", prefix, num, dir, true)
            }
            areEquivalentRouteShields(embeddedSig, target)
        }
    }

    private fun scoreRouteShieldSegment(sig: RouteShieldSignature): Int {
        var score = 0
        if (sig.isCompactShield) score += 4
        if (sig.stateCode != null) score += 2
        if (sig.direction != null) score += 1
        return score
    }

    /**
     * Collapses redundant `•`-separated route-shield expansions such as:
     * - `"I-95 S • Interstate Highway 95 S"` -> `"I-95 S"`
     * - `"I-287 W • Interstate Highway 287 W"` -> `"I-287 W"`
     * - `"US-1 • US Highway 1"` -> `"US-1"`
     * - `"NY-119 • State Route 119"` -> `"NY-119"`
     * while preserving distinct named highways (e.g., `"I-287 W • Cross Westchester Expy"`).
     */
    fun deduplicateHighwayShieldSegments(raw: String?): String {
        val cleaned = stripLeadingBareStatePrefix(raw)
        if (cleaned.isEmpty() || !cleaned.contains('•')) return cleaned

        val rawSegments = cleaned.split('•').map { normalizeWhitespace(it) }.filter { it.isNotEmpty() }
        if (rawSegments.size <= 1) return rawSegments.firstOrNull().orEmpty()

        val keptSegments = ArrayList<String>(rawSegments.size)
        val keptSignatures = ArrayList<RouteShieldSignature?>(rawSegments.size)

        for (seg in rawSegments) {
            val sig = parsePureRouteShieldSignature(seg)
            var handled = false

            if (sig != null) {
                val matchIdx = keptSignatures.indexOfFirst { existingSig ->
                    existingSig != null && areEquivalentRouteShields(existingSig, sig)
                }
                if (matchIdx >= 0) {
                    val existingSig = keptSignatures[matchIdx]!!
                    val existingText = keptSegments[matchIdx]
                    val mergedDirection = existingSig.direction ?: sig.direction
                    if (scoreRouteShieldSegment(sig) > scoreRouteShieldSegment(existingSig)) {
                        val preferredText = if (sig.direction == null && mergedDirection != null) {
                            "$seg $mergedDirection"
                        } else {
                            seg
                        }
                        keptSegments[matchIdx] = preferredText
                        keptSignatures[matchIdx] = sig.copy(direction = mergedDirection)
                    } else if (existingSig.direction == null && mergedDirection != null) {
                        keptSegments[matchIdx] = "$existingText $mergedDirection"
                        keptSignatures[matchIdx] = existingSig.copy(direction = mergedDirection)
                    }
                    handled = true
                } else if (keptSegments.any { existingText -> segmentContainsMatchingShield(existingText, sig) }) {
                    handled = true
                }
            }

            if (!handled) {
                val exactDup = keptSegments.any { it.equals(seg, ignoreCase = true) }
                if (!exactDup) {
                    keptSegments.add(seg)
                    keptSignatures.add(sig)
                }
            }
        }

        return keptSegments.joinToString(" • ")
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
     * Normalizes turn-by-turn maneuver instructions and exit/shield labels using Tri-State rules,
     * permanent Cuomo/MCB -> Tappan Zee Bridge rewriting, and dangling trailing preposition removal.
     */
    fun normalizeNavigationInstruction(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return stripDanglingManeuverPreposition(
            normalizeTriStateRoadName(UniversalRoadFormatter.rewriteTappanZeeAliases(raw))
        )
    }

    /**
     * Non-breaking HUD display bridge delegating to [UniversalRoadFormatter.formatRoad] for
     * structured route-shield tokenization, 13 crossing aliases, permanent TZB rewrites, and
     * Two-Tier ordering (`BUG-05`).
     */
    fun formatRoadForHudDisplay(
        raw: String?,
        supportsRouteShields: Boolean,
        preserveHouseNumber: Boolean = false,
        maxBadges: Int = UniversalRoadFormatter.MAX_CONCURRENT_SHIELDS
    ): FormattedRoadDisplay = UniversalRoadFormatter.formatRoad(
        raw = raw,
        supportsRouteShields = supportsRouteShields,
        preserveHouseNumber = preserveHouseNumber,
        maxBadges = maxBadges
    )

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
        if (isUncommittedPlaceholderStreet(cleaned)) return cleaned
        val rawStreetSegment = cleaned.substringBefore(",").trim()
        if (rawStreetSegment.isEmpty()) return ""
        val streetSegment = normalizeTriStateRoadName(rawStreetSegment).ifBlank { rawStreetSegment }
        val withoutLeading = LEADING_HOUSE_NUMBER_REGEX.matchEntire(streetSegment)?.let { m ->
            val rest = m.groupValues[2].trim()
            if (rest.isNotEmpty() && !CARDINAL_ONLY_TOKEN_REGEX.matches(rest)) {
                rest
            } else {
                streetSegment
            }
        } ?: streetSegment
        val withoutTrailing = TRAILING_HOUSE_NUMBER_REGEX.matchEntire(withoutLeading)?.let { m ->
            val prefix = m.groupValues[1].trim()
            if (prefix.isNotEmpty() && !isHighwayOrRoutePrefix(prefix)) {
                prefix
            } else {
                withoutLeading
            }
        } ?: withoutLeading
        return normalizeTriStateRoadName(withoutTrailing).ifBlank { withoutTrailing }
    }

    /**
     * Strips individual street/house numbers from every `•`-separated segment
     * (e.g., `"County Hwy 153 • 306 Bryant Ave"` -> `"County Hwy 153 • Bryant Ave"`,
     * `"245-A Bryant Avenue, White Plains"` -> `"Bryant Ave"`) while preserving highway and
     * numbered route designations (e.g., `"I-95"`, `"NY-100"`, `"US-1"`, `"Route 18"`, `"County Hwy 153"`).
     */
    fun stripHouseNumber(raw: String?): String {
        val cleaned = stripLeadingBareStatePrefix(raw)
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
        return deduplicateHighwayShieldSegments(result.joinToString(" • "))
    }

    /**
     * Formats a single street segment while preserving any house number in `[Number] [Street]`
     * form (e.g., `"14 Vermont Avenue, Rochester"` -> `"14 Vermont Ave"`).
     */
    internal fun formatStreetSegmentPreservingHouseNumber(segmentRaw: String): String {
        val cleaned = stripLeadingBareStatePrefix(segmentRaw)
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
     * - Preserves leading house numbers (e.g., `"14 Vermont Ave"`, `"18 Vermont Ave"`) whenever
     *   [isWithinLockedFavoriteOrArrivalZone] is `true`, [isOnFinalApproachDestinationStreet] is
     *   `true`, OR active navigation is within `1..75 m` on a matching destination street
     *   regardless of a trailing driveway stub step (`[BUG-04]`).
     * - Everywhere else during en-route navigation and Free-Drive, strips house numbers from every
     *   `•`-separated segment via [stripHouseNumber].
     * - When [bearingDeg] is non-null and finite, aligns trailing opposite-hemisphere cardinals
     *   (`>= 135.0°` via [alignTrailingCardinalWithBearing]) and reconciles highway-shield
     *   cardinals against `activeNavState.activeStep?.roadName` when matching the travel bearing
     *   (`[BUG-05d]`), while leaving `bearingDeg = null` calls untouched.
     */
    fun formatCurrentRoadForDisplay(
        currentRoadRaw: String?,
        activeNavState: com.example.state.ActiveNavigationState,
        bearingDeg: Double? = null,
        isWithinLockedFavoriteOrArrivalZone: Boolean = false
    ): String {
        val cleaned = stripLeadingBareStatePrefix(currentRoadRaw)
        if (cleaned.isEmpty()) return ""
        val destinationCandidates = extractDestinationStreetCandidates(activeNavState)
        val matchesDestinationStreet = destinationCandidates.isNotEmpty() &&
            cleaned.split('•').any { seg ->
                val stripped = stripHouseNumberSingleSegment(seg)
                matchesAnyDestinationStreet(stripped, destinationCandidates)
            }
        val withinArrivalStubWindowOnDestStreet = activeNavState.isActive &&
            activeNavState.destinationRemainingMeters in 1..75 &&
            matchesDestinationStreet
        val preserveHouseNumber = isWithinLockedFavoriteOrArrivalZone ||
            isOnFinalApproachDestinationStreet(cleaned, activeNavState) ||
            withinArrivalStubWindowOnDestStreet

        val hasFiniteBearing = bearingDeg != null && bearingDeg.isFinite()
        val activeStepShields = if (hasFiniteBearing) {
            extractActiveStepRouteShields(activeNavState)
        } else {
            emptyList()
        }

        if (!preserveHouseNumber) {
            val stripped = stripHouseNumber(cleaned)
            if (!hasFiniteBearing || stripped.isEmpty() || isUncommittedPlaceholderStreet(stripped)) {
                return stripped
            }
            val strippedSegments = stripped.split('•').map { normalizeWhitespace(it) }.filter { it.isNotEmpty() }
            if (strippedSegments.isEmpty()) return stripped
            val seenKeys = LinkedHashSet<String>(strippedSegments.size)
            val alignedSegments = ArrayList<String>(strippedSegments.size)
            for (seg in strippedSegments) {
                val aligned = reconcileSegmentCardinalWithBearingAndActiveStep(seg, bearingDeg, activeStepShields)
                if (aligned.isEmpty()) continue
                val key = aligned.lowercase()
                if (seenKeys.add(key)) {
                    alignedSegments.add(aligned)
                }
            }
            return deduplicateHighwayShieldSegments(alignedSegments.joinToString(" • "))
        }

        val segments = cleaned.split('•').map { normalizeWhitespace(it) }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ""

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
            val aligned = if (hasFiniteBearing) {
                reconcileSegmentCardinalWithBearingAndActiveStep(formatted, bearingDeg, activeStepShields)
            } else {
                formatted
            }
            val key = aligned.lowercase()
            if (seenKeys.add(key)) {
                formattedSegments.add(aligned)
            }
        }
        return deduplicateHighwayShieldSegments(formattedSegments.joinToString(" • "))
    }

    /**
     * Pure-JVM continuation-step cardinal reconciler (`[BUG-05d]`):
     * For non-reversing continuation maneuvers ONLY (`STRAIGHT`, `SLIGHT_LEFT`, `SLIGHT_RIGHT`,
     * `FORK_LEFT` ["Keep Left"], `FORK_RIGHT` ["Keep Right"]), aligns trailing opposite-hemisphere
     * cardinals (`>= 135.0°` delta via [alignTrailingCardinalWithBearing]) across `•`-separated
     * route segments against [outgoingBearingDeg] so opposite-carriageway TomTom continuation
     * labels like `"US-9W S"` while continuing northbound (`~5°`) reconcile to `"US-9W N"`,
     * leaving turns, ramps, merges, roundabouts, and U-turns untouched.
     */
    fun reconcileContinuationStepRoadCardinal(
        stepRoadRaw: String?,
        maneuverDirection: com.example.state.ManeuverDirection,
        outgoingBearingDeg: Double?
    ): String {
        val cleaned = normalizeWhitespace(stepRoadRaw)
        if (cleaned.isEmpty() || isUncommittedPlaceholderStreet(cleaned)) return cleaned
        val isContinuationManeuver = when (maneuverDirection) {
            com.example.state.ManeuverDirection.STRAIGHT,
            com.example.state.ManeuverDirection.SLIGHT_LEFT,
            com.example.state.ManeuverDirection.SLIGHT_RIGHT,
            com.example.state.ManeuverDirection.FORK_LEFT,
            com.example.state.ManeuverDirection.FORK_RIGHT -> true
            else -> false
        }
        if (!isContinuationManeuver || outgoingBearingDeg == null || !outgoingBearingDeg.isFinite()) {
            return cleaned
        }
        val strippedState = stripLeadingBareStatePrefix(cleaned)
        if (strippedState.isEmpty()) return cleaned
        val segments = strippedState.split('•').map { normalizeWhitespace(it) }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return cleaned
        val seenKeys = LinkedHashSet<String>(segments.size)
        val alignedSegments = ArrayList<String>(segments.size)
        for (seg in segments) {
            val normalized = normalizeTriStateRoadName(seg).ifBlank { seg }
            val aligned = alignTrailingCardinalWithBearing(normalized, outgoingBearingDeg)
            if (aligned.isEmpty()) continue
            val key = aligned.lowercase()
            if (seenKeys.add(key)) {
                alignedSegments.add(aligned)
            }
        }
        return deduplicateHighwayShieldSegments(alignedSegments.joinToString(" • "))
    }

    private fun cardinalDirectionDegrees(dir: String): Double? = when (dir.uppercase()) {
        "N" -> 0.0
        "E" -> 90.0
        "S" -> 180.0
        "W" -> 270.0
        else -> null
    }

    private fun shortestBearingDeltaDeg(aDeg: Double, bDeg: Double): Double {
        val normA = ((aDeg % 360.0) + 360.0) % 360.0
        val normB = ((bDeg % 360.0) + 360.0) % 360.0
        val raw = kotlin.math.abs(normA - normB)
        return if (raw > 180.0) 360.0 - raw else raw
    }

    private fun extractActiveStepRouteShields(
        activeNavState: com.example.state.ActiveNavigationState
    ): List<RouteShieldSignature> {
        if (!activeNavState.isActive) return emptyList()
        val rawStepRoad = stripLeadingBareStatePrefix(activeNavState.activeStep?.roadName)
        if (rawStepRoad.isEmpty()) return emptyList()
        val result = ArrayList<RouteShieldSignature>(2)
        for (seg in rawStepRoad.split('•')) {
            val normalized = normalizeTriStateRoadName(seg)
            if (normalized.isEmpty()) continue
            parsePureRouteShieldSignature(normalized)?.let { result.add(it) }
        }
        return result
    }

    private fun reconcileSegmentCardinalWithBearingAndActiveStep(
        segment: String,
        bearingDeg: Double?,
        activeStepShields: List<RouteShieldSignature>
    ): String {
        if (bearingDeg == null || !bearingDeg.isFinite()) return segment
        if (LEADING_HOUSE_NUMBER_REGEX.matches(segment)) return segment
        val aligned = alignTrailingCardinalWithBearing(segment, bearingDeg)
        if (activeStepShields.isEmpty()) return aligned
        val segSig = parsePureRouteShieldSignature(aligned) ?: return aligned
        val matchingStepSig = activeStepShields.firstOrNull { stepSig ->
            stepSig.direction != null &&
                stepSig.routeClass == segSig.routeClass &&
                stepSig.number.equals(segSig.number, ignoreCase = true) &&
                (stepSig.routeClass != "STATE" ||
                    stepSig.stateCode == null ||
                    segSig.stateCode == null ||
                    stepSig.stateCode.equals(segSig.stateCode, ignoreCase = true))
        } ?: return aligned
        val stepDir = matchingStepSig.direction ?: return aligned
        val stepDirDeg = cardinalDirectionDegrees(stepDir) ?: return aligned
        val stepDelta = shortestBearingDeltaDeg(bearingDeg, stepDirDeg)
        if (stepDelta >= 90.0) return aligned
        val segDir = segSig.direction
        if (segDir != null && segDir.equals(stepDir, ignoreCase = true)) {
            return aligned
        }
        val shouldAdoptStepDir = if (segDir == null) {
            stepDelta <= 75.0
        } else {
            val segDirDeg = cardinalDirectionDegrees(segDir)
            segDirDeg != null &&
                shortestBearingDeltaDeg(bearingDeg, segDirDeg) >= 90.0 &&
                stepDelta + 15.0 < shortestBearingDeltaDeg(bearingDeg, segDirDeg)
        }
        if (!shouldAdoptStepDir) return aligned
        val trailingMatch = TRAILING_SHORT_CARDINAL_REGEX.matchEntire(aligned)
        return if (trailingMatch != null) {
            "${trailingMatch.groupValues[1].trim()} $stepDir"
        } else {
            "$aligned $stepDir"
        }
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

    private val FREE_DRIVE_LEADING_PARCEL_NUMBER_REGEX = Regex(
        """^(\d+[A-Za-z]?(?:-(?:\d+[A-Za-z]?|[A-Za-z]))?(?:\s+\d+/\d+)?)\s+(.+)$"""
    )

    private val FREE_DRIVE_PRESERVED_NUMBER_REST_REGEX = Regex(
        """^(?:(?:N|S|E|W|NE|NW|SE|SW|North|South|East|West|Northeast|Northwest|Southeast|Southwest)|(?:St|Street|Ave|Avenue|Rd|Road|Blvd|Boulevard|Ct|Court|Dr|Drive|Ln|Lane|Pl|Place|Way|Ter|Terrace|Cir|Circle|Pkwy|Parkway|Expy|Expressway|Fwy|Freeway|Tpke|Turnpike|Hwy|Highway|Rte|Route|Loop|Spur|Bypass|Express(?:\s+Lanes?)?|Toll(?:\s+Lanes?)?|HOV(?:\s+Lanes?)?)(?:\s+(?:N|S|E|W|NE|NW|SE|SW|North|South|East|West|Northeast|Northwest|Southeast|Southwest))?)$""",
        RegexOption.IGNORE_CASE
    )

    private fun stripParcelHouseNumberPreservingRoadTokens(segmentRaw: String): String {
        val cleaned = normalizeWhitespace(segmentRaw)
        if (cleaned.isEmpty() || isUncommittedPlaceholderStreet(cleaned)) return cleaned
        val match = FREE_DRIVE_LEADING_PARCEL_NUMBER_REGEX.matchEntire(cleaned) ?: return cleaned
        val rest = normalizeWhitespace(match.groupValues[2])
        if (rest.isEmpty() || FREE_DRIVE_PRESERVED_NUMBER_REST_REGEX.matches(rest)) {
            return cleaned
        }
        return rest
    }

    private fun stripFreeDriveParcelHouseNumbers(stateStripped: String): String {
        if (stateStripped.isEmpty() || isUncommittedPlaceholderStreet(stateStripped)) {
            return stateStripped
        }
        if (!stateStripped.contains('•')) {
            return stripParcelHouseNumberPreservingRoadTokens(stateStripped)
        }
        val segments = stateStripped.split('•')
        val seenKeys = LinkedHashSet<String>(segments.size)
        val sanitizedSegments = ArrayList<String>(segments.size)
        for (seg in segments) {
            val sanitized = stripParcelHouseNumberPreservingRoadTokens(seg)
            if (sanitized.isEmpty()) continue
            if (seenKeys.add(sanitized.lowercase())) {
                sanitizedSegments.add(sanitized)
            }
        }
        return sanitizedSegments.joinToString(" • ")
    }

    /**
     * Returns `true` when the vehicle has moved strictly `> [maxOriginDistanceMeters]` (`75.0 m`)
     * by Haversine distance from the Free-Drive reverse-geocode `([originLat], [originLon])`
     * anchor, invalidating the anchored address/house-number so a fresh lookup is forced upon
     * stopping.
     */
    fun isFreeDriveReverseGeocodeInvalidated(
        originLat: Double?,
        originLon: Double?,
        currentLat: Double?,
        currentLon: Double?,
        maxOriginDistanceMeters: Double = FREE_DRIVE_GEOCODE_MAX_ORIGIN_DISTANCE_METERS
    ): Boolean {
        if (originLat == null || originLon == null || currentLat == null || currentLon == null) {
            return false
        }
        if (!originLat.isFinite() || !originLon.isFinite() ||
            !currentLat.isFinite() || !currentLon.isFinite()
        ) {
            return false
        }
        val threshold = if (maxOriginDistanceMeters.isFinite()) {
            maxOriginDistanceMeters.coerceAtLeast(0.0)
        } else {
            FREE_DRIVE_GEOCODE_MAX_ORIGIN_DISTANCE_METERS
        }
        return haversineMeters(originLat, originLon, currentLat, currentLon) > threshold
    }

    /**
     * Evaluates a Free-Drive reverse-geocoded [rawAddress] anchored to `([originLat], [originLon])`
     * against live `([currentLat], [currentLon])`:
     * - Within `<= [maxOriginDistanceMeters]` (`75.0 m`) (or when coordinates are absent), preserves
     *   the state-prefix-stripped address.
     * - Beyond `> [maxOriginDistanceMeters]` (`75.0 m`), invalidates the anchored address /
     *   house-number: returns `null` when [returnNullOnInvalidation] is `true` (forcing a fresh
     *   lookup upon stopping), or returns only the parcel-number-stripped street token when
     *   [returnNullOnInvalidation] is `false`.
     */
    fun resolveOriginAnchoredFreeDriveAddress(
        rawAddress: String?,
        originLat: Double?,
        originLon: Double?,
        currentLat: Double?,
        currentLon: Double?,
        maxOriginDistanceMeters: Double = FREE_DRIVE_GEOCODE_MAX_ORIGIN_DISTANCE_METERS,
        returnNullOnInvalidation: Boolean = true
    ): String? {
        if (rawAddress.isNullOrBlank()) return null
        val trimmed = normalizeWhitespace(rawAddress)
        if (trimmed.isEmpty()) return null
        if (isUncommittedPlaceholderStreet(trimmed)) return trimmed
        val stateStripped = stripLeadingBareStatePrefix(trimmed)
        if (stateStripped.isEmpty()) return null
        if (isUncommittedPlaceholderStreet(stateStripped)) return stateStripped

        val invalidated = isFreeDriveReverseGeocodeInvalidated(
            originLat = originLat,
            originLon = originLon,
            currentLat = currentLat,
            currentLon = currentLon,
            maxOriginDistanceMeters = maxOriginDistanceMeters
        )
        if (!invalidated) {
            return stateStripped
        }
        if (returnNullOnInvalidation) {
            return null
        }
        return stripFreeDriveParcelHouseNumbers(stateStripped).takeIf { it.isNotEmpty() }
    }

    /**
     * Immutable Free-Drive reverse-geocode snapshot anchored to its `([originLat], [originLon])`
     * lookup origin.
     */
    data class AnchoredFreeDriveReverseGeocode(
        val address: String,
        val originLat: Double,
        val originLon: Double,
        val recordedAtMs: Long = 0L
    ) {
        val streetWithoutHouseNumber: String
            get() = stripFreeDriveParcelHouseNumbers(address)

        val hasHouseNumber: Boolean
            get() = hasLeadingHouseNumber(address)

        fun distanceFromOriginMeters(currentLat: Double, currentLon: Double): Double {
            if (!originLat.isFinite() || !originLon.isFinite() ||
                !currentLat.isFinite() || !currentLon.isFinite()
            ) {
                return Double.NaN
            }
            return haversineMeters(originLat, originLon, currentLat, currentLon)
        }

        fun isInvalidatedAt(
            currentLat: Double,
            currentLon: Double,
            maxOriginDistanceMeters: Double = FREE_DRIVE_GEOCODE_MAX_ORIGIN_DISTANCE_METERS
        ): Boolean = isFreeDriveReverseGeocodeInvalidated(
            originLat = originLat,
            originLon = originLon,
            currentLat = currentLat,
            currentLon = currentLon,
            maxOriginDistanceMeters = maxOriginDistanceMeters
        )
    }

    /**
     * Pure-JVM evaluation snapshot for [FreeDriveReverseGeocodeAnchorTracker].
     */
    data class FreeDriveGeocodeEvaluation(
        val validAnchoredAddress: String?,
        val fallbackStreetWithoutHouseNumber: String?,
        val distanceFromOriginMeters: Double?,
        val isInvalidated: Boolean,
        val shouldForceFreshLookupOnStop: Boolean
    )

    /**
     * Thread-safe pure-JVM origin-anchor tracker for Free-Drive reverse geocodes:
     * - Anchors each resolved Free-Drive address/house-number to its `([originLat], [originLon])`
     *   coordinate.
     * - Computes Haversine displacement on live movement and invalidates the anchored
     *   address/house-number once displacement exceeds `> [maxOriginDistanceMeters]` (`75.0 m`),
     *   arming [FreeDriveGeocodeEvaluation.shouldForceFreshLookupOnStop] so stopping (`<= [stopSpeedMaxMph]`)
     *   forces an immediate fresh lookup at the new stopped coordinate.
     */
    class FreeDriveReverseGeocodeAnchorTracker(
        private val maxOriginDistanceMeters: Double = FREE_DRIVE_GEOCODE_MAX_ORIGIN_DISTANCE_METERS,
        private val stopSpeedMaxMph: Double = CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH
    ) {
        private var currentAnchor: AnchoredFreeDriveReverseGeocode? = null
        private var invalidatedStreetWithoutHouseNumber: String? = null
        private var invalidatedPendingStopLookup: Boolean = false

        @Synchronized
        fun reset() {
            currentAnchor = null
            invalidatedStreetWithoutHouseNumber = null
            invalidatedPendingStopLookup = false
        }

        @Synchronized
        fun currentAnchor(): AnchoredFreeDriveReverseGeocode? = currentAnchor

        @Synchronized
        fun isCurrentAnchorInvalidatedAt(currentLat: Double?, currentLon: Double?): Boolean =
            currentAnchor != null &&
                currentLat != null &&
                currentLon != null &&
                currentAnchor!!.isInvalidatedAt(currentLat, currentLon, maxOriginDistanceMeters)

        @Synchronized
        fun isPendingFreshLookupOnStop(): Boolean = invalidatedPendingStopLookup

        @Synchronized
        fun consumePendingStopLookup(): Boolean {
            val wasPending = invalidatedPendingStopLookup
            invalidatedPendingStopLookup = false
            return wasPending
        }

        @Synchronized
        fun recordAnchor(
            address: String?,
            originLat: Double,
            originLon: Double,
            nowMs: Long = 0L
        ): AnchoredFreeDriveReverseGeocode? {
            if (!originLat.isFinite() || !originLon.isFinite()) {
                return currentAnchor
            }
            val cleaned = stripLeadingBareStatePrefix(address)
            if (cleaned.isEmpty() || isUncommittedPlaceholderStreet(cleaned)) {
                reset()
                return null
            }
            val anchored = AnchoredFreeDriveReverseGeocode(
                address = cleaned,
                originLat = originLat,
                originLon = originLon,
                recordedAtMs = nowMs
            )
            currentAnchor = anchored
            invalidatedStreetWithoutHouseNumber = null
            invalidatedPendingStopLookup = false
            return anchored
        }

        @Synchronized
        fun evaluate(
            currentLat: Double?,
            currentLon: Double?,
            speedMph: Double = 0.0,
            isActiveNavigation: Boolean = false,
            isLockedFavoriteOrGarage: Boolean = false
        ): FreeDriveGeocodeEvaluation {
            val anchor = currentAnchor
            if (isActiveNavigation || isLockedFavoriteOrGarage) {
                return FreeDriveGeocodeEvaluation(
                    validAnchoredAddress = anchor?.address,
                    fallbackStreetWithoutHouseNumber = anchor?.streetWithoutHouseNumber
                        ?.takeIf { it.isNotEmpty() },
                    distanceFromOriginMeters = null,
                    isInvalidated = false,
                    shouldForceFreshLookupOnStop = false
                )
            }
            val isStoppedOrStopping = !speedMph.isFinite() || speedMph <= stopSpeedMaxMph
            if (anchor != null) {
                val hasValidCurrent = currentLat != null && currentLon != null &&
                    currentLat.isFinite() && currentLon.isFinite()
                val distMeters = if (hasValidCurrent) {
                    haversineMeters(anchor.originLat, anchor.originLon, currentLat!!, currentLon!!)
                } else {
                    null
                }
                val threshold = if (maxOriginDistanceMeters.isFinite()) {
                    maxOriginDistanceMeters.coerceAtLeast(0.0)
                } else {
                    FREE_DRIVE_GEOCODE_MAX_ORIGIN_DISTANCE_METERS
                }
                if (distMeters != null && distMeters > threshold) {
                    val strippedFallback = anchor.streetWithoutHouseNumber.takeIf { it.isNotEmpty() }
                    currentAnchor = null
                    invalidatedStreetWithoutHouseNumber = strippedFallback
                    invalidatedPendingStopLookup = true
                    return FreeDriveGeocodeEvaluation(
                        validAnchoredAddress = null,
                        fallbackStreetWithoutHouseNumber = strippedFallback,
                        distanceFromOriginMeters = distMeters,
                        isInvalidated = true,
                        shouldForceFreshLookupOnStop = isStoppedOrStopping
                    )
                }
                return FreeDriveGeocodeEvaluation(
                    validAnchoredAddress = anchor.address,
                    fallbackStreetWithoutHouseNumber = anchor.streetWithoutHouseNumber
                        .takeIf { it.isNotEmpty() },
                    distanceFromOriginMeters = distMeters,
                    isInvalidated = false,
                    shouldForceFreshLookupOnStop = false
                )
            }
            return FreeDriveGeocodeEvaluation(
                validAnchoredAddress = null,
                fallbackStreetWithoutHouseNumber = invalidatedStreetWithoutHouseNumber,
                distanceFromOriginMeters = null,
                isInvalidated = invalidatedPendingStopLookup,
                shouldForceFreshLookupOnStop = invalidatedPendingStopLookup && isStoppedOrStopping
            )
        }
    }

    /**
     * Pure-JVM mode-agnostic origin-distance- and Free-Drive speed-gated parcel house-number sanitizer:
     * - Returns `""` when [rawRoad] is null/blank and preserves `"Unknown"`
     *   ([isUncommittedPlaceholderStreet]) unchanged.
     * - Preserves house numbers (after [stripLeadingBareStatePrefix]) for locked Home/Work/Garage
     *   favorites ([isLockedFavoriteOrGarage]), `<= 75.0 m` destination arrival holds
     *   ([isNearDestinationArrivalHold]), Active Navigation within `<= [maxOriginDistanceMeters]`
     *   (`75.0 m`) of `([originLat], [originLon])` (or when origin coordinates are absent), and
     *   parked/crawl Free Drive (`<= [minMovingStripSpeedMph]`) within `<= [maxOriginDistanceMeters]`
     *   of `([originLat], [originLon])`.
     * - Strips leading/parcel house numbers across single and `•`-joined co-signed road strings
     *   when moving `> [minMovingStripSpeedMph]` in Free Drive OR when Haversine displacement from
     *   `([originLat], [originLon])` exceeds `> [maxOriginDistanceMeters]` (`75.0 m`) in either
     *   Free Drive or mid-route Active Navigation, while preserving route numbers + cardinals
     *   (`"95 S"`, `"I-95 S"`, `"US-1 N"`, `"SR-808"`, `"A1A"`) and numbered/ordinal street names
     *   (`"NW 2nd St"`, `"5th Ave"`, `"NW 31st Ct"`).
     */
    fun sanitizeFreeDriveRoadForSpeed(
        rawRoad: String?,
        speedMph: Double,
        isActiveNavigation: Boolean = false,
        isLockedFavoriteOrGarage: Boolean = false,
        minMovingStripSpeedMph: Double = CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH,
        originLat: Double? = null,
        originLon: Double? = null,
        currentLat: Double? = null,
        currentLon: Double? = null,
        maxOriginDistanceMeters: Double = FREE_DRIVE_GEOCODE_MAX_ORIGIN_DISTANCE_METERS,
        isNearDestinationArrivalHold: Boolean = false
    ): String {
        if (rawRoad.isNullOrBlank()) return ""
        val trimmed = normalizeWhitespace(rawRoad)
        if (trimmed.isEmpty()) return ""
        if (isUncommittedPlaceholderStreet(trimmed)) return trimmed

        val stateStripped = stripLeadingBareStatePrefix(trimmed)
        if (stateStripped.isEmpty() || isUncommittedPlaceholderStreet(stateStripped)) {
            return stateStripped
        }
        if (isLockedFavoriteOrGarage || isNearDestinationArrivalHold) {
            return stateStripped
        }
        val originInvalidated = isFreeDriveReverseGeocodeInvalidated(
            originLat = originLat,
            originLon = originLon,
            currentLat = currentLat,
            currentLon = currentLon,
            maxOriginDistanceMeters = maxOriginDistanceMeters
        )
        if (isActiveNavigation) {
            return if (!originInvalidated) {
                stateStripped
            } else {
                stripFreeDriveParcelHouseNumbers(stateStripped)
            }
        }
        if ((!speedMph.isFinite() || speedMph <= minMovingStripSpeedMph) && !originInvalidated) {
            return stateStripped
        }

        return stripFreeDriveParcelHouseNumbers(stateStripped)
    }

    /**
     * Formats [streetRaw] for Free-Drive display with direction-aware `Number + Street Name`
     * preservation, permanent Cuomo/MCB -> Tappan Zee Bridge rewriting, and `BUG-05` Two-Tier
     * route ordering:
     * - Preserves uncommitted placeholder `"Unknown"` untouched.
     * - Preserves leading `[Number] [Street Name]` (and normalizes trailing house numbers like
     *   `"Vermont Avenue 18"` -> `"18 Vermont Ave"`) while keeping route tokens intact.
     * - For compound surface-road labels (e.g., `"County Hwy 153 • 306 Bryant Ave"` or
     *   `"County Hwy 153 • Bryant Ave"`), keeps BOTH street and route in Two-Tier order
     *   (`"306 Bryant Ave • CH 153"` / `"Bryant Ave • CH 153"`) instead of dropping route tokens.
     * - For Interstate + local expressway labels (e.g., `"Cross Westchester Expy E • I-287 E"`),
     *   places the Interstate FIRST (`"I-287 E • Cross Westchester Expy"`) and corrects
     *   opposite-carriageway directional suffixes (`N`/`S`/`E`/`W`) against live [bearingDeg].
     */
    fun formatFreeDriveStreetDisplay(
        streetRaw: String?,
        bearingDeg: Double? = null
    ): String {
        val trimmedRaw = normalizeWhitespace(streetRaw)
        if (trimmedRaw.isEmpty()) return ""
        if (isUncommittedPlaceholderStreet(trimmedRaw)) return trimmedRaw

        val cleaned = UniversalRoadFormatter.rewriteTappanZeeAliases(
            stripLeadingBareStatePrefix(trimmedRaw)
        )
        if (cleaned.isEmpty()) return ""
        if (isUncommittedPlaceholderStreet(cleaned)) return cleaned

        val segments = cleaned.split('•').map { normalizeWhitespace(it) }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ""

        val seenKeys = LinkedHashSet<String>(segments.size)
        val alignedSegments = ArrayList<String>(segments.size)
        for (seg in segments) {
            val formatted = formatStreetSegmentPreservingHouseNumber(seg)
            if (formatted.isEmpty()) continue
            val aligned = alignTrailingCardinalWithBearing(formatted, bearingDeg)
            val key = aligned.lowercase()
            if (seenKeys.add(key)) {
                alignedSegments.add(aligned)
            }
        }
        val alignedJoined = deduplicateHighwayShieldSegments(alignedSegments.joinToString(" • "))
        if (alignedJoined.isEmpty()) return ""

        return UniversalRoadFormatter.formatRoad(
            raw = alignedJoined,
            supportsRouteShields = false,
            preserveHouseNumber = true
        ).plainText
    }

    /**
     * Normalizes a single street or road label for cross-checking by stripping house numbers
     * and collapsing Tri-State abbreviations, cardinals, and street suffixes.
     */
    fun normalizeStreetNameForComparison(raw: String?): String {
        val stripped = stripHouseNumber(raw)
        if (stripped.isEmpty()) return ""
        return com.example.state.ActiveNavigationState.roadNameComparisonKey(stripped)
    }

    /**
     * Extracts a stable normalized road key for speed-limit spatial caching and same-road
     * jump debouncing (preferring any controlled-highway segment in compound `•` labels so
     * `"I-95 S • Mamaroneck Ave"` and `"I-95 S"` map to the same continuous road).
     */
    fun primaryRoadKeyForSpeedLimit(raw: String?): String {
        val cleaned = stripLeadingBareStatePrefix(raw)
        if (cleaned.isEmpty()) return ""
        val segments = cleaned.split('•')
            .map { stripHouseNumberSingleSegment(it) }
            .filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ""
        val preferred = segments.firstOrNull { seg ->
            FREE_DRIVE_CONTROLLED_HIGHWAY_REGEX.containsMatchIn(seg)
        } ?: segments.first()
        return com.example.state.ActiveNavigationState.roadNameComparisonKey(preferred)
    }

    /**
     * Returns true when any `•`-separated segment of [first] matches any segment of [second]
     * after stripping house numbers and normalizing Tri-State street abbreviations.
     */
    fun doStreetNamesMatch(first: String?, second: String?): Boolean {
        val keysA = extractNormalizedStreetKeys(first)
        if (keysA.isEmpty()) return false
        val keysB = extractNormalizedStreetKeys(second)
        if (keysB.isEmpty()) return false
        return keysA.any { it in keysB }
    }

    /**
     * Returns true when [raw] contains a leading house number on any `•`-separated segment.
     */
    fun hasLeadingHouseNumber(raw: String?): Boolean {
        val cleaned = stripLeadingBareStatePrefix(raw)
        if (cleaned.isEmpty()) return false
        return cleaned.split('•').any { seg ->
            val trimmed = normalizeWhitespace(seg).substringBefore(",").trim()
            LEADING_HOUSE_NUMBER_REGEX.matches(trimmed)
        }
    }

    /**
     * Cross-checks a reverse-geocoded street candidate against the active/snapped street name.
     * Returns null when [activeSnappedStreet] is present and [candidateAddress] belongs to a
     * different street so a stale previous-street pin (e.g., `110 Prospect St` after turning
     * onto `Vermont Ave`) cannot overwrite or remain pinned.
     */
    fun crossCheckReverseGeocodedStreet(
        candidateAddress: String?,
        activeSnappedStreet: String?
    ): String? {
        val cleanedCandidate = normalizeWhitespace(candidateAddress)
        if (cleanedCandidate.isEmpty()) return null
        val cleanedActive = normalizeWhitespace(activeSnappedStreet)
        if (cleanedActive.isEmpty()) return cleanedCandidate
        return if (doStreetNamesMatch(cleanedCandidate, cleanedActive)) {
            cleanedCandidate
        } else {
            null
        }
    }

    private fun extractNormalizedStreetKeys(raw: String?): Set<String> {
        val cleaned = stripLeadingBareStatePrefix(raw)
        if (cleaned.isEmpty()) return emptySet()
        val keys = LinkedHashSet<String>()
        for (seg in cleaned.split('•')) {
            val stripped = stripHouseNumberSingleSegment(seg)
            if (stripped.isEmpty()) continue
            val key = com.example.state.ActiveNavigationState.roadNameComparisonKey(stripped)
            if (key.isNotEmpty()) {
                keys.add(key)
            }
        }
        return keys
    }

    /**
     * When active navigation has just started (vehicle within [maxDistanceFromStartMeters] of
     * the route start coordinate), returns the active route's current leg street name so noisy
     * reverse-geocode cross-streets near a driveway exit cannot override the starting leg.
     */
    fun resolveRouteStartPreferredStreet(
        currentLat: Double?,
        currentLng: Double?,
        routeStartLat: Double?,
        routeStartLng: Double?,
        activeNavCurrentRoad: String?,
        activeStepRoadName: String?,
        firstStepRoadName: String?,
        maxDistanceFromStartMeters: Double = ROUTE_START_PREFERENCE_RADIUS_METERS
    ): String? {
        if (currentLat == null || currentLng == null || routeStartLat == null || routeStartLng == null) {
            return null
        }
        if (!currentLat.isFinite() || !currentLng.isFinite() || !routeStartLat.isFinite() || !routeStartLng.isFinite()) {
            return null
        }
        val distMeters = haversineMeters(currentLat, currentLng, routeStartLat, routeStartLng)
        if (distMeters > maxDistanceFromStartMeters) {
            return null
        }
        return listOf(activeNavCurrentRoad, activeStepRoadName, firstStepRoadName)
            .map { normalizeWhitespace(it) }
            .firstOrNull { it.isNotEmpty() }
    }

    /**
     * Stateful driveway-exit and cross-street intersection flash street-switch debouncer.
     *
     * 1. **Zero-lag bypass (`0 ms`, tick 1):** Commits immediately whenever:
     *    - `currentStreet` is blank or matches the same normalized street (e.g., house-number
     *      enrichment `"Bryant Ave"` -> `"120 Bryant Ave"`), preserving raw route/shield tokens
     *      (`"I-95 S"`, `"NY-153"`) untouched on the returned display string;
     *    - heading delta exceeds `> [turnBypassMinDeg]` (`45.0°`) from the active route-leg
     *      bearing or committed street bearing; OR
     *    - Active Nav advances `activeStepIndex` or enters `<= [turnManeuverBypassMeters]`
     *      (`35 m`) of a non-straight turn maneuver onto a matching `nextStepRoadName`.
     * 2. **Straight-through intersection flash guard (`<= [straightHoldMaxDeg]` / `35.0°`):**
     *    When `currentStreet` is non-blank and vehicle heading stays within `±35.0°` of the active
     *    route-leg bearing (during Active Nav away from a scheduled turn) or
     *    `committedStreetBearingDeg` (during Free Drive at `>= 5.0 mph`), holds `currentStreet`
     *    unless the cross-street candidate repeats for `>= [crossStreetConfirmMinTicks]` (`2`)
     *    consecutive ticks AND `>= [crossStreetConfirmMinMs]` (`2,500 ms`).
     * 3. **Low-speed driveway-exit debounce (`< [lowSpeedMaxMph]` / `10.0 mph`):**
     *    Holds the current street name until EITHER heading remains stable (within
     *    `±[headingToleranceDeg]`°) for `>= [headingStableMs]` (`2.5 s`), OR displacement reaches
     *    `>= [switchDisplacementMeters]` (`25 m`) along the new bearing.
     */
    class LowSpeedStreetSwitchDebouncer(
        private val lowSpeedMaxMph: Double = LOW_SPEED_STREET_DEBOUNCE_MAX_MPH,
        private val headingStableMs: Long = LOW_SPEED_HEADING_STABLE_MS,
        private val headingToleranceDeg: Double = LOW_SPEED_HEADING_STABLE_TOLERANCE_DEG,
        private val switchDisplacementMeters: Double = LOW_SPEED_SWITCH_DISPLACEMENT_METERS,
        private val travelAlignmentMaxDeg: Double = LOW_SPEED_TRAVEL_ALIGNMENT_MAX_DEG,
        private val straightHoldMaxDeg: Double = CROSS_STREET_STRAIGHT_HOLD_MAX_DEG,
        private val turnBypassMinDeg: Double = CROSS_STREET_TURN_BYPASS_MIN_DEG,
        private val freeDriveGuardMinSpeedMph: Double = CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH,
        private val crossStreetConfirmMinTicks: Int = CROSS_STREET_CONFIRM_MIN_TICKS,
        private val crossStreetConfirmMinMs: Long = CROSS_STREET_CONFIRM_MIN_MS,
        private val turnManeuverBypassMeters: Int = CROSS_STREET_TURN_MANEUVER_BYPASS_METERS,
        private val stationaryFreezeMaxMph: Double = STATIONARY_STREET_FREEZE_MAX_MPH,
        private val lowSpeedHeadingMinMoveMeters: Double = LOW_SPEED_HEADING_MIN_MOVE_METERS,
        private val stepAdvanceBypassExpiryMs: Long = STEP_ADVANCE_BYPASS_EXPIRY_MS
    ) {
        private var pendingStreetKey: String = ""
        private var anchorLat: Double? = null
        private var anchorLng: Double? = null
        private var anchorBearingDeg: Double? = null
        private var headingStableSinceMs: Long = 0L

        private var crossPendingStreetKey: String = ""
        private var crossPendingFirstSeenMs: Long = 0L
        private var crossPendingConsecutiveTicks: Int = 0
        private var lastEvaluatedStepIndex: Int? = null
        private var pendingStepAdvanceBypass: Boolean = false
        private var pendingStepAdvanceAtMs: Long = 0L
        private var internalCommittedBearingDeg: Double? = null
        private var internalCommittedStreetKey: String = ""

        fun reset() {
            clearLowSpeedPending()
            clearCrossStreetPending()
            clearStepAdvanceBypass()
            lastEvaluatedStepIndex = null
            internalCommittedBearingDeg = null
            internalCommittedStreetKey = ""
        }

        private fun clearLowSpeedPending() {
            pendingStreetKey = ""
            anchorLat = null
            anchorLng = null
            anchorBearingDeg = null
            headingStableSinceMs = 0L
        }

        private fun clearCrossStreetPending() {
            crossPendingStreetKey = ""
            crossPendingFirstSeenMs = 0L
            crossPendingConsecutiveTicks = 0
        }

        private fun clearStepAdvanceBypass() {
            pendingStepAdvanceBypass = false
            pendingStepAdvanceAtMs = 0L
        }

        fun evaluate(
            currentStreet: String,
            candidateStreet: String,
            speedMph: Double,
            lat: Double?,
            lng: Double?,
            bearingDeg: Double?,
            nowMs: Long,
            activeRouteLegBearingDeg: Double? = null,
            committedStreetBearingDeg: Double? = null,
            isActiveNav: Boolean = false,
            activeStepIndex: Int? = null,
            activeStepIndexAdvanced: Boolean = false,
            remainingManeuverDistanceMeters: Int? = null,
            isNonStraightTurnManeuver: Boolean = false,
            nextStepRoadName: String? = null,
            previousLimitMph: Int? = null,
            candidateLimitMph: Int? = null,
            forceRegimeUnstick: Boolean = false
        ): String {
            val cleanedCurrent = normalizeWhitespace(currentStreet)
            val cleanedCandidate = normalizeWhitespace(candidateStreet)
            val validBearing = normalizeBearingDeg(bearingDeg)

            val prevStepIndex = lastEvaluatedStepIndex
            if (isActiveNav && activeStepIndex != null) {
                lastEvaluatedStepIndex = activeStepIndex
            } else if (!isActiveNav) {
                lastEvaluatedStepIndex = null
                clearStepAdvanceBypass()
            }

            if (pendingStepAdvanceBypass &&
                (nowMs < pendingStepAdvanceAtMs || (nowMs - pendingStepAdvanceAtMs) > stepAdvanceBypassExpiryMs)
            ) {
                clearStepAdvanceBypass()
            }

            val detectedStepAdvance = isActiveNav &&
                prevStepIndex != null &&
                activeStepIndex != null &&
                activeStepIndex != prevStepIndex
            if (isActiveNav && (activeStepIndexAdvanced || detectedStepAdvance)) {
                pendingStepAdvanceBypass = true
                pendingStepAdvanceAtMs = nowMs
            }

            if (cleanedCandidate.isEmpty()) return cleanedCurrent

            val currentIsPlaceholder = isUncommittedPlaceholderStreet(cleanedCurrent)
            val candidateIsPlaceholder = isUncommittedPlaceholderStreet(cleanedCandidate)

            // Reject uncommitted placeholders ("Unknown") across all branches whenever a real street
            // is already committed so indoor/fallback noise can never overwrite a committed road.
            if (candidateIsPlaceholder && !currentIsPlaceholder) {
                clearLowSpeedPending()
                clearCrossStreetPending()
                return cleanedCurrent
            }

            val candidateKey = if (candidateIsPlaceholder) "" else normalizeStreetNameForComparison(cleanedCandidate)
            val currentKey = if (currentIsPlaceholder) "" else normalizeStreetNameForComparison(cleanedCurrent)
            if (currentKey.isNotEmpty() && currentKey != internalCommittedStreetKey) {
                internalCommittedStreetKey = currentKey
                internalCommittedBearingDeg = normalizeBearingDeg(committedStreetBearingDeg)
            }

            // Bypass (c): uncommitted placeholder ("", "Unknown") or same normalized street
            // (e.g., house-number enrichment). Keep above stationary freeze and do NOT clear
            // pendingStepAdvanceBypass here.
            if (currentIsPlaceholder || doStreetNamesMatch(cleanedCurrent, cleanedCandidate)) {
                clearLowSpeedPending()
                clearCrossStreetPending()
                if (!candidateIsPlaceholder && candidateKey.isNotEmpty()) {
                    internalCommittedStreetKey = candidateKey
                }
                if (!candidateIsPlaceholder && validBearing != null) {
                    internalCommittedBearingDeg = validBearing
                }
                return cleanedCandidate
            }

            if (candidateKey.isEmpty()) return cleanedCurrent

            val cleanActiveLegBearing = normalizeBearingDeg(activeRouteLegBearingDeg)
            val cleanCommittedBearing = normalizeBearingDeg(committedStreetBearingDeg)
                ?: internalCommittedBearingDeg
            val referenceBearingDeg = if (isActiveNav) {
                cleanActiveLegBearing ?: cleanCommittedBearing
            } else {
                cleanCommittedBearing
            }
            val headingDeltaDeg = if (validBearing != null && referenceBearingDeg != null) {
                angularDeltaDegrees(validBearing, referenceBearingDeg)
            } else {
                null
            }
            val committedHeadingDeltaDeg = if (validBearing != null && cleanCommittedBearing != null) {
                angularDeltaDegrees(validBearing, cleanCommittedBearing)
            } else {
                null
            }

            // Bypass (a): intentional turn (>= 45.0 deg heading delta from prior committed or leg bearing)
            // or regime unstick (>= 15 mph limit jump, >= 45 deg turn, or <= 45 mph highway-to-surface exit)
            // active across BOTH Free Drive and Active Navigation.
            val turnHeadingBypass = (headingDeltaDeg != null && headingDeltaDeg >= turnBypassMinDeg) ||
                (committedHeadingDeltaDeg != null && committedHeadingDeltaDeg >= turnBypassMinDeg)
            val regimeUnstickBypass = forceRegimeUnstick ||
                SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick(
                    isActiveNavigation = isActiveNav,
                    hasLockedStreet = false,
                    previousLimitMph = previousLimitMph,
                    candidateLimitMph = candidateLimitMph,
                    vehicleHeadingDeg = validBearing,
                    committedRoadHeadingDeg = cleanCommittedBearing ?: referenceBearingDeg,
                    previousRoadName = cleanedCurrent,
                    candidateRoadName = cleanedCandidate,
                    currentSpeedMph = speedMph,
                    minTurnDeltaDeg = turnBypassMinDeg
                )

            // Bypass (b): Active Nav step advance (live or latched) OR <= 35 m to a non-straight turn maneuver onto matching nextStep.roadName
            val stepAdvanceBypass = isActiveNav && pendingStepAdvanceBypass
            val turnManeuverBypass = isActiveNav &&
                isNonStraightTurnManeuver &&
                remainingManeuverDistanceMeters != null &&
                remainingManeuverDistanceMeters in 0..turnManeuverBypassMeters &&
                !nextStepRoadName.isNullOrBlank() &&
                doStreetNamesMatch(cleanedCandidate, nextStepRoadName)

            // HF-04: Stationary cross-street freeze (< 2.0 mph) unless Active Nav stepAdvanceBypass or turnManeuverBypass fired
            if (cleanedCurrent.isNotEmpty() &&
                speedMph.isFinite() &&
                speedMph < stationaryFreezeMaxMph &&
                !stepAdvanceBypass &&
                !turnManeuverBypass
            ) {
                return cleanedCurrent
            }

            if (turnHeadingBypass || regimeUnstickBypass || stepAdvanceBypass || turnManeuverBypass) {
                clearLowSpeedPending()
                clearCrossStreetPending()
                if (candidateKey != currentKey) {
                    clearStepAdvanceBypass()
                }
                internalCommittedStreetKey = candidateKey
                if (validBearing != null) {
                    internalCommittedBearingDeg = validBearing
                }
                return cleanedCandidate
            }

            // Straight-through intersection flash guard (<= 35.0 deg):
            // Active during Active Nav (away from scheduled turn) or Free Drive at >= 5.0 mph.
            val straightThroughGuardEligible = headingDeltaDeg != null &&
                headingDeltaDeg <= straightHoldMaxDeg &&
                (isActiveNav || (speedMph.isFinite() && speedMph >= freeDriveGuardMinSpeedMph))

            if (straightThroughGuardEligible) {
                if (candidateKey != crossPendingStreetKey || nowMs < crossPendingFirstSeenMs) {
                    crossPendingStreetKey = candidateKey
                    crossPendingFirstSeenMs = nowMs
                    crossPendingConsecutiveTicks = 1
                    return cleanedCurrent
                }
                crossPendingConsecutiveTicks++
                val elapsedMs = (nowMs - crossPendingFirstSeenMs).coerceAtLeast(0L)
                if (crossPendingConsecutiveTicks >= crossStreetConfirmMinTicks.coerceAtLeast(1) &&
                    elapsedMs >= crossStreetConfirmMinMs.coerceAtLeast(0L)
                ) {
                    clearLowSpeedPending()
                    clearCrossStreetPending()
                    if (candidateKey != currentKey) {
                        clearStepAdvanceBypass()
                    }
                    internalCommittedStreetKey = candidateKey
                    if (validBearing != null) {
                        internalCommittedBearingDeg = validBearing
                    }
                    return cleanedCandidate
                }
                return cleanedCurrent
            }

            clearCrossStreetPending()

            if (!speedMph.isFinite() || speedMph >= lowSpeedMaxMph) {
                clearLowSpeedPending()
                if (candidateKey != currentKey) {
                    clearStepAdvanceBypass()
                }
                internalCommittedStreetKey = candidateKey
                if (validBearing != null) {
                    internalCommittedBearingDeg = validBearing
                }
                return cleanedCandidate
            }

            val validLat = lat?.takeIf { it.isFinite() }
            val validLng = lng?.takeIf { it.isFinite() }

            if (candidateKey != pendingStreetKey) {
                pendingStreetKey = candidateKey
                anchorLat = validLat
                anchorLng = validLng
                anchorBearingDeg = validBearing
                headingStableSinceMs = if (validBearing != null) nowMs else 0L
                return cleanedCurrent
            }

            if (anchorLat == null && validLat != null && validLng != null) {
                anchorLat = validLat
                anchorLng = validLng
            }

            val startLat = anchorLat
            val startLng = anchorLng
            val movedMeters: Double? = if (startLat != null && startLng != null && validLat != null && validLng != null) {
                haversineMeters(startLat, startLng, validLat, validLng)
            } else {
                null
            }

            var headingConfirmed = false
            if (validBearing != null) {
                val prevAnchorBearing = anchorBearingDeg
                if (prevAnchorBearing == null || headingStableSinceMs <= 0L) {
                    anchorBearingDeg = validBearing
                    headingStableSinceMs = nowMs
                } else if (angularDeltaDegrees(validBearing, prevAnchorBearing) <= headingToleranceDeg) {
                    val stableDurationMs = (nowMs - headingStableSinceMs).coerceAtLeast(0L)
                    val movedEnoughForHeading = movedMeters == null || movedMeters >= lowSpeedHeadingMinMoveMeters
                    if (stableDurationMs >= headingStableMs &&
                        speedMph >= stationaryFreezeMaxMph &&
                        movedEnoughForHeading
                    ) {
                        headingConfirmed = true
                    }
                } else {
                    anchorBearingDeg = validBearing
                    headingStableSinceMs = nowMs
                }
            } else {
                anchorBearingDeg = null
                headingStableSinceMs = 0L
            }

            var displacementConfirmed = false
            if (movedMeters != null && movedMeters >= switchDisplacementMeters) {
                val travelBearing = bearingBetweenDegrees(startLat!!, startLng!!, validLat!!, validLng!!)
                val alignedWithBearing = validBearing == null ||
                    angularDeltaDegrees(travelBearing, validBearing) <= travelAlignmentMaxDeg ||
                    (anchorBearingDeg != null &&
                        angularDeltaDegrees(travelBearing, anchorBearingDeg!!) <= travelAlignmentMaxDeg)
                if (alignedWithBearing) {
                    displacementConfirmed = true
                }
            }

            if (headingConfirmed || displacementConfirmed) {
                clearLowSpeedPending()
                if (candidateKey != currentKey) {
                    clearStepAdvanceBypass()
                }
                internalCommittedStreetKey = candidateKey
                if (validBearing != null) {
                    internalCommittedBearingDeg = validBearing
                }
                return cleanedCandidate
            }
            return cleanedCurrent
        }
    }

    internal fun bearingBetweenCoordinatesDeg(
        lat1: Double,
        lng1: Double,
        lat2: Double,
        lng2: Double
    ): Double = bearingBetweenDegrees(lat1, lng1, lat2, lng2)

    private fun normalizeBearingDeg(bearingDeg: Double?): Double? {
        if (bearingDeg == null || !bearingDeg.isFinite()) return null
        return ((bearingDeg % 360.0) + 360.0) % 360.0
    }

    private fun angularDeltaDegrees(aDeg: Double, bDeg: Double): Double {
        val raw = abs(((aDeg - bDeg) % 360.0 + 540.0) % 360.0 - 180.0)
        return raw.coerceIn(0.0, 180.0)
    }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val sinLat = sin(dLat / 2.0)
        val sinLng = sin(dLng / 2.0)
        val a = (sinLat * sinLat) + cos(rLat1) * cos(rLat2) * (sinLng * sinLng)
        val c = 2.0 * atan2(sqrt(a.coerceIn(0.0, 1.0)), sqrt((1.0 - a).coerceIn(0.0, 1.0)))
        return EARTH_RADIUS_METERS * c
    }

    private fun bearingBetweenDegrees(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLambda = Math.toRadians(lng2 - lng1)
        val y = sin(dLambda) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
        val deg = atan2(y, x) * (180.0 / PI)
        return ((deg % 360.0) + 360.0) % 360.0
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

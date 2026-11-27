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

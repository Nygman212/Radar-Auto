package com.example.voice

import com.example.state.AlertRecapEvent
import com.example.state.AlertRecapKind
import com.example.state.DriverMode
import com.example.state.RadarBand
import com.example.state.TrafficCameraType
import java.util.Locale
import kotlin.math.abs

/**
 * Pure-JVM formatter building concise (< 8.0 s TTS) 5-minute alert recaps and
 * driver-mode-aware hands-free voice command help prompts.
 */
object AlertRecapFormatter {

    const val RECAP_WINDOW_MS: Long = 300_000L
    const val MAX_RECAP_ITEMS: Int = 3
    const val SAME_BAND_DEDUP_MHZ: Int = 15
    const val MAX_RECAP_WORDS: Int = 22
    const val MAX_RECAP_CHARS: Int = 140

    private const val FUTURE_CLOCK_SKEW_MS: Long = 5_000L
    private const val EMPTY_RECAP_MESSAGE: String = "No alerts in the last 5 minutes."
    private const val RECAP_PREFIX: String = "Recent alerts: "

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val KA_TOKEN_REGEX = Regex("\\bK[\\s\\-]?A\\b", RegexOption.IGNORE_CASE)
    private val NON_ALNUM_ROAD_REGEX = Regex("[^a-z0-9\\s-]")
    private val ROUTE_HYPHEN_NUMBER_REGEX = Regex("\\b([a-z]{1,4})\\s*-\\s*(\\d+[a-z]?)\\b")

    private val ROAD_ABBREVIATION_MAP: Map<String, String> = mapOf(
        "st" to "street",
        "ave" to "avenue",
        "av" to "avenue",
        "rd" to "road",
        "blvd" to "boulevard",
        "dr" to "drive",
        "ln" to "lane",
        "pkwy" to "parkway",
        "pky" to "parkway",
        "hwy" to "highway",
        "tpke" to "turnpike",
        "expy" to "expressway",
        "expwy" to "expressway",
        "fwy" to "freeway",
        "ct" to "court",
        "pl" to "place",
        "cir" to "circle",
        "ter" to "terrace",
        "trl" to "trail",
        "n" to "north",
        "s" to "south",
        "e" to "east",
        "w" to "west",
        "nb" to "north",
        "sb" to "south",
        "eb" to "east",
        "wb" to "west"
    )

    private data class FormattedRecapParts(
        val coreLabel: String,
        val roadWords: List<String>
    ) {
        fun render(maxRoadWords: Int): String {
            if (maxRoadWords <= 0 || roadWords.isEmpty()) return coreLabel
            val suffix = roadWords.take(maxRoadWords).joinToString(" ")
            return if (suffix.isEmpty()) coreLabel else "$coreLabel on $suffix"
        }
    }

    /**
     * Builds a concise, newest-first spoken recap of up to [maxItems] enforcement alerts
     * recorded within `(nowMs - windowMs)..(nowMs + 5_000L)`, strictly bounded to
     * [MAX_RECAP_WORDS] words and [MAX_RECAP_CHARS] characters.
     */
    fun buildRecap(
        events: List<AlertRecapEvent>,
        nowMs: Long,
        windowMs: Long = RECAP_WINDOW_MS,
        maxItems: Int = MAX_RECAP_ITEMS
    ): String {
        if (maxItems <= 0 || events.isEmpty()) {
            return EMPTY_RECAP_MESSAGE
        }
        val effectiveWindowMs = windowMs.coerceAtLeast(0L)
        val minTimestampMs = nowMs - effectiveWindowMs
        val maxTimestampMs = nowMs + FUTURE_CLOCK_SKEW_MS

        val inWindow = events
            .filter { it.timestampMs in minTimestampMs..maxTimestampMs }
            .sortedByDescending { it.timestampMs }

        if (inWindow.isEmpty()) {
            return EMPTY_RECAP_MESSAGE
        }

        val mergedStream = mergeCorroboratedMrcdWithRlc(inWindow)
        val deduplicated = deduplicateNewestFirst(mergedStream)
        val selected = deduplicated.take(maxItems)
        if (selected.isEmpty()) {
            return EMPTY_RECAP_MESSAGE
        }

        val parts = selected.map(::toFormattedParts)
        return assembleWithinBudget(parts)
    }

    /**
     * Builds a concise (<= 22 words), spoiler-free spoken overview of available hands-free
     * voice commands tailored to [driverMode].
     */
    fun buildVoiceHelpPrompt(driverMode: DriverMode): String = when (driverMode) {
        DriverMode.ENTHUSIAST ->
            "Try: mute radar, lockout signal, alert recap, threat summary, navigate to a place, or switch theme to Pit Wall."
        DriverMode.STANDARD ->
            "Try: mute radar, alert recap, report police, navigate to a place, save trip, or switch theme to Default."
    }

    private fun isAlreadyCorroboratedRlc(event: AlertRecapEvent): Boolean =
        event.kind == AlertRecapKind.MRCD_CORROBORATED_RLC || event.isCorroboratedRlc

    private fun isRawMrcdBogey(event: AlertRecapEvent): Boolean =
        !isAlreadyCorroboratedRlc(event) && event.band == RadarBand.MRCD

    private fun isRedLightCameraEvent(event: AlertRecapEvent): Boolean =
        !isAlreadyCorroboratedRlc(event) &&
            event.kind == AlertRecapKind.TRAFFIC_CAMERA &&
            event.cameraType == TrafficCameraType.RED_LIGHT_CAMERA

    private fun mergeCorroboratedMrcdWithRlc(
        newestFirst: List<AlertRecapEvent>
    ): List<AlertRecapEvent> {
        val hasAlreadyCorroborated = newestFirst.any(::isAlreadyCorroboratedRlc)
        val hasRawMrcd = newestFirst.any(::isRawMrcdBogey)
        val rlcCameras = newestFirst.filter(::isRedLightCameraEvent)

        val shouldMergeMrcdRlc = hasAlreadyCorroborated || (hasRawMrcd && rlcCameras.isNotEmpty())
        if (!shouldMergeMrcdRlc) {
            return newestFirst
        }

        val mrcdAndCorroborated = newestFirst.filter {
            isAlreadyCorroboratedRlc(it) || isRawMrcdBogey(it)
        }
        val mrcdKnownRoads = mrcdAndCorroborated
            .map { normalizeRoadForDedup(it.roadName) }
            .filter { it.isNotEmpty() }
            .toSet()

        val roadMatchedRlcs = if (mrcdKnownRoads.isNotEmpty()) {
            rlcCameras.filter { normalizeRoadForDedup(it.roadName) in mrcdKnownRoads }
        } else {
            emptyList()
        }
        val absorbedRlcs = when {
            roadMatchedRlcs.isNotEmpty() -> roadMatchedRlcs
            rlcCameras.isNotEmpty() -> listOf(rlcCameras.first())
            else -> emptyList()
        }

        val consumedIndices = HashSet<Int>()
        newestFirst.forEachIndexed { idx, event ->
            if (isAlreadyCorroboratedRlc(event) || isRawMrcdBogey(event) || event in absorbedRlcs) {
                consumedIndices.add(idx)
            }
        }

        val mergedGroup = newestFirst.filterIndexed { idx, _ -> idx in consumedIndices }
        val newestTimestamp = mergedGroup.maxOf { it.timestampMs }
        val preferredRoad = absorbedRlcs.firstOrNull { it.roadName.isNotBlank() }?.roadName
            ?: mrcdAndCorroborated.firstOrNull { isAlreadyCorroboratedRlc(it) && it.roadName.isNotBlank() }?.roadName
            ?: mergedGroup.firstOrNull { it.roadName.isNotBlank() }?.roadName
            ?: ""
        val mergedId = mrcdAndCorroborated.firstOrNull()?.id?.takeIf { it.isNotBlank() }
            ?: "mrcd_corroborated_rlc"

        val mergedEvent = AlertRecapEvent(
            id = mergedId,
            kind = AlertRecapKind.MRCD_CORROBORATED_RLC,
            band = RadarBand.MRCD,
            frequencyMhz = mrcdAndCorroborated.firstOrNull { it.frequencyMhz != null }?.frequencyMhz,
            cameraType = TrafficCameraType.RED_LIGHT_CAMERA,
            roadName = preferredRoad.trim(),
            timestampMs = newestTimestamp,
            isCorroboratedRlc = true
        )

        val remaining = ArrayList<AlertRecapEvent>(newestFirst.size - consumedIndices.size + 1)
        var insertedMerged = false
        newestFirst.forEachIndexed { idx, event ->
            if (!insertedMerged && newestTimestamp >= event.timestampMs) {
                remaining.add(mergedEvent)
                insertedMerged = true
            }
            if (idx !in consumedIndices) {
                remaining.add(event)
            }
        }
        if (!insertedMerged) {
            remaining.add(mergedEvent)
        }
        return remaining
    }

    private fun deduplicateNewestFirst(
        newestFirst: List<AlertRecapEvent>
    ): List<AlertRecapEvent> {
        val accepted = ArrayList<AlertRecapEvent>(newestFirst.size)
        for (candidate in newestFirst) {
            val isDuplicate = accepted.any { kept -> areDuplicates(kept, candidate) }
            if (!isDuplicate) {
                accepted.add(candidate)
            }
        }
        return accepted
    }

    private fun areDuplicates(
        kept: AlertRecapEvent,
        candidate: AlertRecapEvent
    ): Boolean {
        val keptId = kept.id.trim()
        val candidateId = candidate.id.trim()
        if (keptId.isNotEmpty() && keptId == candidateId) {
            return true
        }

        if (kept.kind == AlertRecapKind.MRCD_CORROBORATED_RLC &&
            candidate.kind == AlertRecapKind.MRCD_CORROBORATED_RLC
        ) {
            return true
        }

        if (kept.kind == AlertRecapKind.RADAR_BOGEY &&
            candidate.kind == AlertRecapKind.RADAR_BOGEY
        ) {
            val keptBand = kept.band ?: RadarBand.UNKNOWN
            val candidateBand = candidate.band ?: RadarBand.UNKNOWN
            if (keptBand != candidateBand) return false
            val keptMhz = kept.frequencyMhz
            val candidateMhz = candidate.frequencyMhz
            return when {
                keptMhz == null && candidateMhz == null -> true
                keptMhz != null && candidateMhz != null ->
                    abs(keptMhz - candidateMhz) <= SAME_BAND_DEDUP_MHZ
                else -> false
            }
        }

        if (kept.kind == AlertRecapKind.TRAFFIC_CAMERA &&
            candidate.kind == AlertRecapKind.TRAFFIC_CAMERA
        ) {
            val keptCam = kept.cameraType ?: TrafficCameraType.SPEED_CAMERA
            val candidateCam = candidate.cameraType ?: TrafficCameraType.SPEED_CAMERA
            return keptCam == candidateCam &&
                normalizeRoadForDedup(kept.roadName) == normalizeRoadForDedup(candidate.roadName)
        }

        if (kept.kind == AlertRecapKind.WAZE_POLICE &&
            candidate.kind == AlertRecapKind.WAZE_POLICE
        ) {
            return normalizeRoadForDedup(kept.roadName) == normalizeRoadForDedup(candidate.roadName)
        }

        if (kept.kind == AlertRecapKind.AERIAL_PATROL &&
            candidate.kind == AlertRecapKind.AERIAL_PATROL
        ) {
            return true
        }

        return false
    }

    internal fun normalizeRoadForDedup(rawRoad: String): String {
        val preCleaned = rawRoad
            .substringBefore('•')
            .substringBefore('(')
            .lowercase(Locale.US)
            .replace(NON_ALNUM_ROAD_REGEX, " ")
            .let { ROUTE_HYPHEN_NUMBER_REGEX.replace(it, "$1$2") }
            .replace('-', ' ')
            .trim()
        if (preCleaned.isEmpty()) return ""
        return preCleaned
            .split(WHITESPACE_REGEX)
            .filter { it.isNotEmpty() }
            .joinToString(" ") { token -> ROAD_ABBREVIATION_MAP[token] ?: token }
    }

    private fun toFormattedParts(event: AlertRecapEvent): FormattedRecapParts {
        val core = when (event.kind) {
            AlertRecapKind.MRCD_CORROBORATED_RLC -> "MRCD red light camera"
            AlertRecapKind.RADAR_BOGEY -> formatRadarCoreLabel(event.band, event.frequencyMhz)
            AlertRecapKind.TRAFFIC_CAMERA -> formatCameraCoreLabel(event.cameraType)
            AlertRecapKind.WAZE_POLICE -> "Waze police"
            AlertRecapKind.AERIAL_PATROL -> "Aerial patrol"
        }
        val cleanRoadWords = sanitizeRoadWordsForSpeech(event.roadName)
        return FormattedRecapParts(
            coreLabel = core,
            roadWords = cleanRoadWords
        )
    }

    private fun formatRadarCoreLabel(
        band: RadarBand?,
        frequencyMhz: Int?
    ): String {
        if (band == RadarBand.LASER) return "Laser"
        val ghzPart = frequencyMhz?.takeIf { it > 0 }?.let { mhz ->
            String.format(Locale.US, "%.1f", mhz / 1_000.0)
        }
        return when (band) {
            RadarBand.KA -> if (ghzPart != null) "K A $ghzPart" else "K A band"
            RadarBand.K -> if (ghzPart != null) "K $ghzPart" else "K band"
            RadarBand.X -> if (ghzPart != null) "X $ghzPart" else "X band"
            RadarBand.MRCD -> if (ghzPart != null) "MRCD $ghzPart" else "MRCD"
            RadarBand.GATSO -> if (ghzPart != null) "Gatso $ghzPart" else "Gatso"
            RadarBand.POP -> if (ghzPart != null) "POP $ghzPart" else "POP radar"
            RadarBand.LASER -> "Laser"
            RadarBand.UNKNOWN, null -> if (ghzPart != null) "Radar $ghzPart" else "Radar"
        }
    }

    private fun formatCameraCoreLabel(cameraType: TrafficCameraType?): String = when (cameraType) {
        TrafficCameraType.RED_LIGHT_CAMERA -> "Red light camera"
        TrafficCameraType.SPEED_CAMERA -> "Speed camera"
        TrafficCameraType.COMBINED -> "Speed and red light camera"
        null -> "Traffic camera"
    }

    private fun sanitizeRoadWordsForSpeech(rawRoad: String): List<String> {
        val cleaned = rawRoad
            .substringBefore('•')
            .substringBefore('(')
            .replace(KA_TOKEN_REGEX, "K A")
            .replace(Regex("[\\r\\n\\t,;]+"), " ")
            .trim()
            .trimEnd('.', '!', '?', ':', '-', ';', ',')
            .trim()
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
    }

    private fun assembleWithinBudget(parts: List<FormattedRecapParts>): String {
        val roadCaps = IntArray(parts.size) { idx -> parts[idx].roadWords.size }

        fun renderCandidate(includePrefix: Boolean, count: Int = parts.size): String {
            val body = (0 until count).joinToString(", ") { idx ->
                parts[idx].render(roadCaps[idx])
            }
            val prefix = if (includePrefix) RECAP_PREFIX else ""
            return "$prefix$body."
        }

        val initial = renderCandidate(includePrefix = true)
        if (fitsBudget(initial)) return initial

        // Step 1: Trim long road suffixes down to 2 words from oldest item to newest item.
        for (idx in parts.indices.reversed()) {
            if (roadCaps[idx] > 2) {
                roadCaps[idx] = 2
                val candidate = renderCandidate(includePrefix = true)
                if (fitsBudget(candidate)) return candidate
            }
        }

        // Step 2: Trim road suffixes down to 1 word from oldest item to newest item.
        for (idx in parts.indices.reversed()) {
            if (roadCaps[idx] > 1) {
                roadCaps[idx] = 1
                val candidate = renderCandidate(includePrefix = true)
                if (fitsBudget(candidate)) return candidate
            }
        }

        // Step 3: Omit road suffixes completely from oldest item to newest item.
        for (idx in parts.indices.reversed()) {
            if (roadCaps[idx] > 0) {
                roadCaps[idx] = 0
                val candidate = renderCandidate(includePrefix = true)
                if (fitsBudget(candidate)) return candidate
            }
        }

        // Step 4: Drop prefix if caller requested a custom larger maxItems > MAX_RECAP_ITEMS.
        val withoutPrefix = renderCandidate(includePrefix = false)
        if (fitsBudget(withoutPrefix)) return withoutPrefix

        for (count in (parts.size - 1) downTo 1) {
            val shortened = renderCandidate(includePrefix = false, count = count)
            if (fitsBudget(shortened)) return shortened
        }

        val fallbackWords = parts.first().coreLabel
            .split(WHITESPACE_REGEX)
            .filter { it.isNotEmpty() }
            .take(MAX_RECAP_WORDS)
            .joinToString(" ")
            .take(MAX_RECAP_CHARS - 1)
            .trimEnd('.', ',', ' ')
        return "$fallbackWords."
    }

    internal fun countWords(text: String): Int {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0
        return trimmed.split(WHITESPACE_REGEX).count { it.isNotEmpty() }
    }

    private fun fitsBudget(candidate: String): Boolean =
        candidate.length <= MAX_RECAP_CHARS && countWords(candidate) <= MAX_RECAP_WORDS
}

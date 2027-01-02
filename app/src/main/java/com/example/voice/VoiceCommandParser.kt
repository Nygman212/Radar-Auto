package com.example.voice

import java.util.Locale

sealed interface VoiceIntent {
    data object MuteRadar : VoiceIntent
    data object UnmuteRadar : VoiceIntent
    data object UserMark : VoiceIntent
    data object LockoutAlert : VoiceIntent
    data object ConfirmAlert : VoiceIntent
    data object DismissAlert : VoiceIntent
    data object ReportPoliceTrap : VoiceIntent
    data object StopNavigation : VoiceIntent
    data object AiDriveBrief : VoiceIntent
    data object SummarizeR8Threat : VoiceIntent
    data object SaveTrip : VoiceIntent
    data object AlertRecap : VoiceIntent
    data class SwitchCockpitTheme(val themeQuery: String) : VoiceIntent
    data object VoiceCommandsHelp : VoiceIntent
    data class NavigateToDestination(val destination: String) : VoiceIntent
    data class FindNearest(val query: String) : VoiceIntent
    data class AskCopilot(val question: String) : VoiceIntent
}

/**
 * Pure parser converting SpeechRecognizer driving transcripts into actionable VoiceIntent commands.
 */
object VoiceCommandParser {

    val NAVIGATION_PREFIXES: List<String> = listOf(
        "navigate to",
        "go to",
        "take me to",
        "directions to",
        "route to",
        "destination",
        "set course for",
        "teleport me to",
        "plot a course to",
        "beam me to",
        "launch control to",
        "engage warp drive to",
        "let's cruise to",
        "punch it to"
    )

    fun parse(rawTranscript: String): VoiceIntent {
        val text = rawTranscript.trim()
        val lower = text.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (lower.isBlank()) {
            return VoiceIntent.AskCopilot(rawTranscript)
        }

        if (lower.contains("stop navigation") || lower.contains("cancel navigation") ||
            lower.contains("stop route") || lower.contains("cancel route") ||
            lower.contains("end route")
        ) {
            return VoiceIntent.StopNavigation
        }

        extractNavigationDestination(text)?.let { destination ->
            return VoiceIntent.NavigateToDestination(destination)
        }

        extractCockpitThemeQuery(text)?.let { themeQuery ->
            return VoiceIntent.SwitchCockpitTheme(themeQuery)
        }

        return when {
            matchesAnyPhrase(lower, UNMUTE_PHRASES) -> VoiceIntent.UnmuteRadar

            matchesAnyPhrase(lower, MUTE_PHRASES) -> VoiceIntent.MuteRadar

            matchesAnyPhrase(lower, LOCKOUT_PHRASES) -> VoiceIntent.LockoutAlert

            lower.contains("still there") || lower.contains("confirm police") ||
                lower.contains("confirm alert") || lower.contains("thumbs up") -> VoiceIntent.ConfirmAlert

            lower.contains("not there") || lower.contains("all clear") ||
                lower.contains("alert gone") || lower.contains("cop gone") -> VoiceIntent.DismissAlert

            lower.contains("report police") || lower.contains("report speed trap") ||
                lower.contains("report trap") || lower.contains("mark police") -> VoiceIntent.ReportPoliceTrap

            lower.contains("user mark") || lower.contains("drop mark") ||
                lower == "mark" || lower.contains("mark location") -> VoiceIntent.UserMark

            lower.contains("threat summary") || lower.contains("summarize radar") ||
                lower.contains("radar summary") || lower.contains("threat level") ||
                lower.contains("r8 summary") || lower.contains("analyze radar") -> VoiceIntent.SummarizeR8Threat

            lower.contains("brief me") || lower.contains("drive brief") ||
                lower.contains("threat brief") -> VoiceIntent.AiDriveBrief

            lower.contains("save trip") || lower.contains("end trip") ||
                lower.contains("finish trip") -> VoiceIntent.SaveTrip

            matchesAnyPhrase(lower, ALERT_RECAP_PHRASES) -> VoiceIntent.AlertRecap

            matchesAnyPhrase(lower, VOICE_COMMANDS_HELP_PHRASES) -> VoiceIntent.VoiceCommandsHelp

            else -> {
                val destinationQuery = extractDestinationQuery(text)
                if (destinationQuery != null) {
                    VoiceIntent.FindNearest(destinationQuery)
                } else {
                    VoiceIntent.AskCopilot(text)
                }
            }
        }
    }

    private fun matchesAnyPhrase(normalizedLower: String, phrases: List<Regex>): Boolean {
        return phrases.any { it.containsMatchIn(normalizedLower) }
    }

    private fun phraseRegex(phrase: String): Regex =
        Regex("(?:^|\\s)" + Regex.escape(phrase) + "(?:\$|\\s)")

    private val UNMUTE_PHRASES = listOf(
        "unmute radar",
        "unmute r8",
        "unmute detector",
        "resume alerts",
        "resume radar",
        "unmute"
    ).map(::phraseRegex)

    private val MUTE_PHRASES = listOf(
        "mute bogey",
        "mute radar",
        "mute r8",
        "mute alert",
        "silence radar",
        "silence alert",
        "mute",
        "quiet",
        "silence"
    ).map(::phraseRegex)

    private val LOCKOUT_PHRASES = listOf(
        "lockout signal",
        "lock out signal",
        "lockout bogey",
        "lock out bogey",
        "lockout alert",
        "lock out alert",
        "mark false",
        "false alert",
        "ignore alert",
        "lockout",
        "lock out"
    ).map(::phraseRegex)

    private val ALERT_RECAP_PHRASES = listOf(
        "alert recap",
        "recent alerts",
        "recap alerts",
        "what did i miss",
        "missed alerts",
        "last alerts",
        "repeat alerts"
    ).map(::phraseRegex)

    private val VOICE_COMMANDS_HELP_PHRASES = listOf(
        "what can i say",
        "voice commands",
        "voice help",
        "list commands",
        "command help"
    ).map(::phraseRegex)

    internal fun normalizeTypographicApostrophes(raw: String): String =
        raw.replace('’', '\'').replace('‘', '\'')

    fun extractCockpitThemeQuery(rawTranscript: String): String? {
        val normalized = normalizeTypographicApostrophes(rawTranscript)
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('!', '?', '.', ',', ';', ':')
            .trim()
        if (normalized.isEmpty()) return null

        val rawCandidate = SWITCH_THEME_TO_PREFIX_REGEX.matchEntire(normalized)?.groupValues?.getOrNull(1)
            ?: SWITCH_TO_NAMED_THEME_REGEX.matchEntire(normalized)?.groupValues?.getOrNull(1)
            ?: return null

        var cleaned = rawCandidate
            .trim()
            .trimStart(':', '-', ',', ';')
            .trim()
            .trimEnd('!', '?', '.', ',', ';', ':')
            .trim()
            .trim('"')
            .replace(Regex("\\s+"), " ")
            .trim()

        while (TRAILING_THEME_WORD_REGEX.containsMatchIn(cleaned)) {
            cleaned = cleaned.replace(TRAILING_THEME_WORD_REGEX, "")
                .trimEnd('!', '?', '.', ',', ';', ':', '-')
                .trim('"')
                .trim()
        }

        return cleaned.takeIf { it.isNotBlank() }
    }

    fun extractNavigationDestination(rawTranscript: String): String? {
        val normalized = normalizeTypographicApostrophes(rawTranscript)
            .replace(Regex("\\s+"), " ")
            .trim()
        if (normalized.isEmpty()) return null
        if (EXPLICIT_NEAREST_OVERRIDE_REGEX.matches(normalized)) {
            return null
        }
        val match = NAVIGATE_DESTINATION_PREFIX_REGEX.matchEntire(normalized) ?: return null
        val remainder = match.groupValues.getOrNull(1)
            ?.trim()
            ?.trimStart(':', '-', ',', ';')
            ?.trim()
            ?.trimEnd('!', '?', '.')
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            .orEmpty()
        return remainder.takeIf { it.isNotBlank() }
    }

    internal fun extractDestinationQuery(original: String): String? {
        val cleaned = normalizeTypographicApostrophes(original)
            .replace(Regex("[^\\p{L}\\p{N}\\s'-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val match = DESTINATION_PREFIX_REGEX.matchEntire(cleaned) ?: return null
        val remainder = match.groupValues.getOrNull(1)?.trim().orEmpty()
        return remainder.takeIf { it.isNotBlank() }
    }

    internal const val DIRECT_NAV_PREFIX_PATTERN: String =
        "(?:engage\\s+warp\\s+drive\\s+to|launch\\s+control\\s+to|plot\\s+a\\s+course\\s+to|" +
            "teleport\\s+me\\s+to|set\\s+course\\s+for|let'?s\\s+cruise\\s+to|directions\\s+to|" +
            "navigate\\s+to|punch\\s+it\\s+to|take\\s+me\\s+to|beam\\s+me\\s+to|destination|" +
            "route\\s+to|go\\s+to)"

    private const val DIRECT_NAV_SEPARATOR_PATTERN: String =
        "(?:\\s+|(?:\\s*[:,;-]\\s*)+)"

    private val EXPLICIT_NEAREST_OVERRIDE_REGEX = Regex(
        pattern = "^${DIRECT_NAV_PREFIX_PATTERN}${DIRECT_NAV_SEPARATOR_PATTERN}(?:the\\s+)?(?:nearest|closest)\\s+.+$",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private val NAVIGATE_DESTINATION_PREFIX_REGEX = Regex(
        pattern = "^${DIRECT_NAV_PREFIX_PATTERN}${DIRECT_NAV_SEPARATOR_PATTERN}(.+)$",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private val DESTINATION_PREFIX_REGEX = Regex(
        pattern = "^(?:(?:find\\s+the\\s+nearest|find\\s+nearest|find\\s+the\\s+closest|" +
            "find\\s+closest|find\\s+a|find|search\\s+for|drive\\s+to|" +
            "where\\s+is\\s+the\\s+nearest|nearest|closest)\\s+|" +
            "${DIRECT_NAV_PREFIX_PATTERN}${DIRECT_NAV_SEPARATOR_PATTERN}(?:the\\s+)?(?:nearest|closest)\\s+)(.+)$",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private val SWITCH_THEME_TO_PREFIX_REGEX = Regex(
        pattern = "^(?:please\\s+)?(?:switch|change|set)\\s+theme\\s+to${DIRECT_NAV_SEPARATOR_PATTERN}(.+)$",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private val SWITCH_TO_NAMED_THEME_REGEX = Regex(
        pattern = "^(?:please\\s+)?(?:use|activate|switch\\s+to)${DIRECT_NAV_SEPARATOR_PATTERN}(.+?)\\s+theme$",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private val TRAILING_THEME_WORD_REGEX = Regex(
        pattern = "(?:^|\\s+)theme$",
        options = setOf(RegexOption.IGNORE_CASE)
    )
}

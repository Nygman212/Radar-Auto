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
    data class FindNearest(val query: String) : VoiceIntent
    data class AskCopilot(val question: String) : VoiceIntent
}

/**
 * Pure parser converting SpeechRecognizer driving transcripts into actionable VoiceIntent commands.
 */
object VoiceCommandParser {

    fun parse(rawTranscript: String): VoiceIntent {
        val text = rawTranscript.trim()
        val lower = text.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (lower.isBlank()) {
            return VoiceIntent.AskCopilot(rawTranscript)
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

            lower.contains("stop navigation") || lower.contains("cancel navigation") ||
                lower.contains("stop route") || lower.contains("cancel route") ||
                lower.contains("end route") -> VoiceIntent.StopNavigation

            lower.contains("threat summary") || lower.contains("summarize radar") ||
                lower.contains("radar summary") || lower.contains("threat level") ||
                lower.contains("r8 summary") || lower.contains("analyze radar") -> VoiceIntent.SummarizeR8Threat

            lower.contains("brief me") || lower.contains("drive brief") ||
                lower.contains("threat brief") -> VoiceIntent.AiDriveBrief

            lower.contains("save trip") || lower.contains("end trip") ||
                lower.contains("finish trip") -> VoiceIntent.SaveTrip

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

    private fun extractDestinationQuery(original: String): String? {
        val cleaned = original.replace(Regex("[^\\p{L}\\p{N}\\s'-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val match = DESTINATION_PREFIX_REGEX.matchEntire(cleaned) ?: return null
        val remainder = match.groupValues.getOrNull(1)?.trim().orEmpty()
        return remainder.takeIf { it.isNotBlank() }
    }

    private val DESTINATION_PREFIX_REGEX = Regex(
        pattern = "^(?:find\\s+the\\s+nearest|find\\s+nearest|find\\s+the\\s+closest|find\\s+closest|find\\s+a|find|search\\s+for|navigate\\s+to\\s+the\\s+nearest|navigate\\s+to\\s+nearest|navigate\\s+to|take\\s+me\\s+to\\s+the\\s+nearest|take\\s+me\\s+to|drive\\s+to|route\\s+to|where\\s+is\\s+the\\s+nearest|nearest|closest)\\s+(.+)$",
        options = setOf(RegexOption.IGNORE_CASE)
    )
}

package com.example.state

import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Shared clock and compact ETA formatter for Android Auto Views (`SpannableString`),
 * Jetpack Compose phone UI (`AnnotatedString`), and pure-JVM plain-text callers.
 *
 * Formatting rules:
 * - **12-hour (`use24HourTime == false`)**: no leading zero on hour, lowercase `a`/`p`,
 *   no space before `a`/`p` (e.g. `8:39a`, `23m • 10:49a`, `2h 59m • 12:59p`). In `Spannable`
 *   and `Annotated` variants, the trailing `a`/`p` is rendered at `0.85f` / `0.85.em` so it
 *   remains clearly legible on SYNC 4A while staying strictly smaller than the `m` in minutes.
 * - **24-hour (`use24HourTime == true`)**: zero-padded 2-digit hour `HH:mm` with no
 *   meridiem suffix (e.g. `08:39`, `13m • 08:39`).
 */
object TimeDisplayFormatter {

    const val MERIDIEM_RELATIVE_SIZE: Float = 0.85f
    const val ETA_SEPARATOR: String = " • "

    private data class ClockParts(
        val base: String,
        val meridiem: String
    ) {
        val plainText: String
            get() = if (meridiem.isEmpty()) base else "$base$meridiem"
    }

    private fun resolveClockParts(
        epochMillis: Long,
        use24HourTime: Boolean,
        zoneId: ZoneId
    ): ClockParts {
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
        val hour24 = zoned.hour
        val minute = zoned.minute
        return if (use24HourTime) {
            ClockParts(
                base = String.format(Locale.US, "%02d:%02d", hour24, minute),
                meridiem = ""
            )
        } else {
            val hour12 = when (val mod = hour24 % 12) {
                0 -> 12
                else -> mod
            }
            val meridiem = if (hour24 < 12) "a" else "p"
            ClockParts(
                base = String.format(Locale.US, "%d:%02d", hour12, minute),
                meridiem = meridiem
            )
        }
    }

    /**
     * Computes an arrival epoch timestamp from [nowEpochMillis] and remaining [durationSeconds].
     */
    fun resolveArrivalEpochMillis(
        durationSeconds: Long,
        nowEpochMillis: Long = System.currentTimeMillis()
    ): Long = nowEpochMillis + durationSeconds.coerceAtLeast(0L) * 1_000L

    /**
     * Pure-JVM clock time formatter returning plain text (`8:39a` in 12-hour or `08:39` in 24-hour).
     */
    fun formatClockTimePlain(
        epochMillis: Long,
        use24HourTime: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String = resolveClockParts(epochMillis, use24HourTime, zoneId).plainText

    /**
     * Android Auto View clock time formatter applying [RelativeSizeSpan]`(0.85f)` to the
     * trailing lowercase `a`/`p` in 12-hour mode.
     */
    fun formatClockTimeSpannable(
        epochMillis: Long,
        use24HourTime: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): SpannableString {
        val parts = resolveClockParts(epochMillis, use24HourTime, zoneId)
        val full = parts.plainText
        val spannable = SpannableString(full)
        if (parts.meridiem.isNotEmpty()) {
            spannable.setSpan(
                RelativeSizeSpan(MERIDIEM_RELATIVE_SIZE),
                full.length - parts.meridiem.length,
                full.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return spannable
    }

    /**
     * Compose phone UI clock time formatter applying `SpanStyle(fontSize = 0.85.em)` to the
     * trailing lowercase `a`/`p` in 12-hour mode. Pure-JVM safe (no Android framework calls).
     */
    fun formatClockTimeAnnotated(
        epochMillis: Long,
        use24HourTime: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): AnnotatedString {
        val parts = resolveClockParts(epochMillis, use24HourTime, zoneId)
        return buildAnnotatedString {
            append(parts.base)
            if (parts.meridiem.isNotEmpty()) {
                withStyle(SpanStyle(fontSize = MERIDIEM_RELATIVE_SIZE.em)) {
                    append(parts.meridiem)
                }
            }
        }
    }

    /**
     * Formats a compact navigation duration from seconds:
     * - `<= 0s` -> `"0m"`
     * - `1..59s` -> `"<1m"`
     * - `>= 60s` -> rounded to nearest minute: `"15m"`, `"1h"`, `"1h 5m"`, `"2h 15m"`.
     */
    fun formatCompactDuration(durationSeconds: Long): String {
        if (durationSeconds <= 0L) return "0m"
        if (durationSeconds < 60L) return "<1m"
        val totalMinutes = (durationSeconds + 30L) / 60L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
            hours > 0L -> "${hours}h"
            else -> "${totalMinutes}m"
        }
    }

    /**
     * Millisecond overload for [formatCompactDuration].
     */
    fun formatCompactDurationMillis(durationMillis: Long): String {
        if (durationMillis <= 0L) return "0m"
        if (durationMillis < 60_000L) return "<1m"
        return formatCompactDuration((durationMillis + 500L) / 1_000L)
    }

    /**
     * Pure-JVM combined ETA duration and arrival clock formatter
     * (e.g. `23m • 10:49a` / `2h 59m • 12:59p` in 12-hour or `13m • 08:39` in 24-hour).
     */
    fun formatEtaDurationAndClockPlain(
        durationSeconds: Long,
        arrivalEpochMillis: Long = resolveArrivalEpochMillis(durationSeconds),
        use24HourTime: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault(),
        separator: String = ETA_SEPARATOR
    ): String {
        val duration = formatCompactDuration(durationSeconds)
        val clock = formatClockTimePlain(arrivalEpochMillis, use24HourTime, zoneId)
        return "$duration$separator$clock"
    }

    /**
     * Android Auto View combined ETA duration and arrival clock formatter applying
     * [RelativeSizeSpan]`(0.85f)` to the trailing `a`/`p` in 12-hour mode.
     */
    fun formatEtaDurationAndClockSpannable(
        durationSeconds: Long,
        arrivalEpochMillis: Long = resolveArrivalEpochMillis(durationSeconds),
        use24HourTime: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault(),
        separator: String = ETA_SEPARATOR
    ): SpannableString {
        val duration = formatCompactDuration(durationSeconds)
        val parts = resolveClockParts(arrivalEpochMillis, use24HourTime, zoneId)
        val full = "$duration$separator${parts.plainText}"
        val spannable = SpannableString(full)
        if (parts.meridiem.isNotEmpty()) {
            spannable.setSpan(
                RelativeSizeSpan(MERIDIEM_RELATIVE_SIZE),
                full.length - parts.meridiem.length,
                full.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return spannable
    }

    /**
     * Compose phone UI combined ETA duration and arrival clock formatter applying
     * `SpanStyle(fontSize = 0.85.em)` to the trailing `a`/`p` in 12-hour mode.
     * Pure-JVM safe (no Android framework calls).
     */
    fun formatEtaDurationAndClockAnnotated(
        durationSeconds: Long,
        arrivalEpochMillis: Long = resolveArrivalEpochMillis(durationSeconds),
        use24HourTime: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault(),
        separator: String = ETA_SEPARATOR
    ): AnnotatedString {
        val duration = formatCompactDuration(durationSeconds)
        val parts = resolveClockParts(arrivalEpochMillis, use24HourTime, zoneId)
        return buildAnnotatedString {
            append(duration)
            append(separator)
            append(parts.base)
            if (parts.meridiem.isNotEmpty()) {
                withStyle(SpanStyle(fontSize = MERIDIEM_RELATIVE_SIZE.em)) {
                    append(parts.meridiem)
                }
            }
        }
    }
}

package de.xclipsen.ircbridge

import java.util.Locale

/** Human duration text for inputs and labels: "2d 4h", "1h 41m", "35m", "45s". */
object DurationText {
	private const val SECOND_MS = 1_000L
	private const val MINUTE_MS = 60_000L
	private const val HOUR_MS = 60L * MINUTE_MS
	private const val DAY_MS = 24L * HOUR_MS
	private const val MAX_INPUT_LENGTH = 32

	private val unitPattern = Regex("""(\d{1,5}(?:[.,]\d{1,2})?)\s*(d|h|m|s)""")
	private val clockPattern = Regex("""(\d{1,3}):(\d{1,2})(?::(\d{1,2}))?""")
	private val plainMinutesPattern = Regex("""\d{1,6}""")

	/**
	 * Parses "1h 41m", "1h41m", "101m", "101" (minutes), "1:41" (h:mm), "1:41:30" (h:mm:ss), "2d 4h", "1.5h" or "90s".
	 * Returns null for empty, unknown or non-positive input.
	 */
	fun parse(raw: String?): Long? {
		val text = raw.orEmpty().trim().lowercase(Locale.ROOT).take(MAX_INPUT_LENGTH)
		if (text.isEmpty()) return null
		if (plainMinutesPattern.matches(text)) return text.toLong().times(MINUTE_MS).takeIf { it > 0L }
		clockPattern.matchEntire(text)?.let { match ->
			val hours = match.groupValues[1].toLong()
			val minutes = match.groupValues[2].toLong()
			val seconds = match.groupValues[3].toLongOrNull() ?: 0L
			if (minutes >= 60L || seconds >= 60L) return null
			return (hours * HOUR_MS + minutes * MINUTE_MS + seconds * SECOND_MS).takeIf { it > 0L }
		}
		val compact = text.replace(" ", "")
		var total = 0.0
		var consumed = 0
		for (match in unitPattern.findAll(compact)) {
			if (match.range.first != consumed) return null
			consumed = match.range.last + 1
			val amount = match.groupValues[1].replace(',', '.').toDouble()
			total += amount * when (match.groupValues[2]) {
				"d" -> DAY_MS
				"h" -> HOUR_MS
				"m" -> MINUTE_MS
				else -> SECOND_MS
			}
		}
		if (consumed != compact.length || total <= 0.0) return null
		return total.toLong()
	}

	/** Two largest units, e.g. "2d 4h", "1h 41m", "12m 5s"; seconds only appear below one hour. */
	fun format(ms: Long): String {
		val value = ms.coerceAtLeast(0L)
		val days = value / DAY_MS
		val hours = value % DAY_MS / HOUR_MS
		val minutes = value % HOUR_MS / MINUTE_MS
		val seconds = value % MINUTE_MS / SECOND_MS
		return when {
			days > 0L -> if (hours > 0L) "${days}d ${hours}h" else "${days}d"
			hours > 0L -> if (minutes > 0L) "${hours}h ${minutes}m" else "${hours}h"
			minutes > 0L -> if (seconds > 0L && minutes < 10L) "${minutes}m ${seconds}s" else "${minutes}m"
			else -> "${seconds}s"
		}
	}

	/** Like [format] but without seconds, for settings such as cooldown lengths. */
	fun formatMinutes(ms: Long): String {
		val rounded = (ms.coerceAtLeast(0L) + MINUTE_MS / 2) / MINUTE_MS * MINUTE_MS
		val days = rounded / DAY_MS
		val hours = rounded % DAY_MS / HOUR_MS
		val minutes = rounded % HOUR_MS / MINUTE_MS
		return listOfNotNull(
			days.takeIf { it > 0L }?.let { "${it}d" },
			hours.takeIf { it > 0L }?.let { "${it}h" },
			minutes.takeIf { it > 0L || rounded == 0L }?.let { "${it}m" },
		).joinToString(" ")
	}
}

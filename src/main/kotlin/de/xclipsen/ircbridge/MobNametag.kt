package de.xclipsen.ircbridge

import java.util.Locale

/**
 * A Hypixel mob nametag such as `[Lv30] ☠ Crypt Ghoul 2,000/2,000❤`, split into the bare [name] (no formatting codes,
 * level prefix, mob-type symbols or health suffix), the [level] and the current/maximum health (`45k/45k❤` and
 * `1.2M/1.5M❤` included; the heart may also be `♥` or the resource pack's own glyph U+E010). Pure, so it is unit tested; any part that is missing is null.
 */
data class MobNametag(val name: String, val level: Int?, val health: Double?, val maxHealth: Double?) {
	/** Health share 0..1, or null when the tag shows no maximum. */
	val healthFraction: Double?
		get() = if (health != null && maxHealth != null && maxHealth > 0.0) (health / maxHealth).coerceIn(0.0, 1.0) else null

	companion object {
		private const val MAX_TEXT_LENGTH = 128
		private val LEVEL_PREFIX = Regex("""^\[\s*Lv\s*(\d{1,4})\s*]\s*""", RegexOption.IGNORE_CASE)
		private val HEALTH_SUFFIX = Regex("""\s*(\d[\d,]*(?:\.\d+)?)([kKmMbB]?)(?:\s*/\s*(\d[\d,]*(?:\.\d+)?)([kKmMbB]?))?\s*[❤♥\uE010]\s*$""")
		private val WHITESPACE = Regex("""\s+""")

		/** Parses [raw] (formatting codes allowed); null when nothing but symbols, a level or health is left. */
		fun parse(raw: String?): MobNametag? {
			var text = EspRule.cleanText(raw, MAX_TEXT_LENGTH)
			if (text.isEmpty()) return null
			val level = LEVEL_PREFIX.find(text)?.let { match ->
				text = text.substring(match.range.last + 1)
				match.groupValues[1].toIntOrNull()
			}
			var health: Double? = null
			var maxHealth: Double? = null
			HEALTH_SUFFIX.find(text)?.let { match ->
				health = compactNumber(match.groupValues[1], match.groupValues[2])
				maxHealth = match.groupValues[3].takeIf(String::isNotEmpty)?.let { compactNumber(it, match.groupValues[4]) }
				text = text.substring(0, match.range.first)
			}
			val name = cleanName(text)
			if (name.isEmpty()) return null
			return MobNametag(name, level, health, maxHealth)
		}

		/**
		 * Drops the words of [text] that hold no ASCII letter or digit: the mob-type symbols Hypixel puts before a name
		 * (☠, ♆, Ж, ⚙, ...) and stray decoration. Collapses whitespace.
		 */
		fun cleanName(text: String): String = text.split(WHITESPACE)
			.filter { word -> word.any { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }
			.joinToString(" ")
			.trim()

		/**
		 * A number as Hypixel shortens it: `2,000`, `45k`, `1.2M`, `3B` (case-insensitive suffix). Null when [number] is not
		 * a number. Also used for slayer boss health.
		 */
		fun compactNumber(number: String, suffix: String): Double? {
			val value = number.replace(",", "").toDoubleOrNull() ?: return null
			val multiplier = when (suffix.lowercase(Locale.ROOT)) {
				"k" -> 1_000.0
				"m" -> 1_000_000.0
				"b" -> 1_000_000_000.0
				else -> 1.0
			}
			return value * multiplier
		}
	}
}

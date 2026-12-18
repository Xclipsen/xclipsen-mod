package de.xclipsen.ircbridge.loot

import java.util.Locale

/** Text helpers shared by the loot parsers: Hypixel chat, hover and sidebar text to plain, bounded values. */
internal object LootText {
	/** A formatting code, including Hypixel's odd split markers such as "§j" inside sidebar lines. */
	private val FORMATTING = Regex("§.")
	private val WHITESPACE = Regex("\\s+")
	private val LEVEL_PREFIX = Regex("^\\[Lvl \\d{1,3}] ")
	private val NUMBER = Regex("^\\d{1,3}(?:,\\d{3})*(?:\\.\\d+)?$|^\\d+(?:\\.\\d+)?$")
	private val ID_GUESS_INVALID = Regex("[^A-Z0-9]+")

	/** Formatting codes and control characters removed, whitespace collapsed and trimmed, at most [limit] characters. */
	fun clean(raw: String, limit: Int = 256): String {
		val text = FORMATTING.replace(raw, "").filterNot { it.isISOControl() && !it.isWhitespace() }
		return WHITESPACE.replace(text, " ").trim().let { if (it.length > limit) it.substring(0, limit) else it }
	}

	/** "1,234,567.8" or "1234" → the number; null for anything else (no signs, no exponents). */
	fun number(raw: String): Double? {
		val text = raw.trim()
		if (text.isEmpty() || text.length > 24 || !NUMBER.matches(text)) return null
		return text.replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() }
	}

	/** A positive whole amount ("2", "1,250") up to [max], else null. */
	fun amount(raw: String, max: Int = MAX_AMOUNT): Int? =
		number(raw)?.takeIf { it >= 1.0 && it <= max && it == kotlin.math.floor(it) }?.toInt()

	/** The key two sources use for the same item: "[Lvl 1] Baby Yeti" and "Baby Yeti" both become "baby yeti". */
	fun nameKey(name: String): String = LEVEL_PREFIX.replace(clean(name, MAX_NAME_LENGTH), "").lowercase(Locale.ROOT)

	/** A display name as shown and stored: plain, no level prefix, bounded. */
	fun displayName(name: String): String = LEVEL_PREFIX.replace(clean(name, MAX_NAME_LENGTH), "")

	/**
	 * A plausible SkyBlock id for a display name that never reached the inventory ("Enchanted Rotten Flesh" →
	 * "ENCHANTED_ROTTEN_FLESH"). Right for most plain items; a wrong guess only leaves the item unpriced.
	 */
	fun guessId(name: String): String? {
		val upper = displayName(name).uppercase(Locale.ROOT)
		val id = ID_GUESS_INVALID.replace(upper, "_").trim('_')
		return id.takeIf { it.isNotEmpty() && it.length <= MAX_ID_LENGTH }
	}

	/** A label from a caller (mob name, counter, spot name): plain, bounded, never blank. */
	fun label(raw: String, fallback: String, limit: Int = MAX_LABEL_LENGTH): String =
		clean(raw, limit).ifBlank { fallback }

	const val MAX_NAME_LENGTH = 64
	const val MAX_LABEL_LENGTH = 48
	const val MAX_ID_LENGTH = 96
	const val MAX_AMOUNT = 100_000
}

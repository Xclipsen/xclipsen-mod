package de.xclipsen.ircbridge.loot

/**
 * The "… DROP!" chat lines Hypixel sends for a mob drop, after formatting codes are stripped:
 *
 * - `RARE DROP! Enchanted Book (+208% ✯ Magic Find)`, also `(+208 ✯ Magic Find)` or no bonus at all
 * - `VERY RARE DROP! (◆ Pestilence Rune I) (+204% ✯ Magic Find)`, `RARE DROP! (2x Revenant Viscera) …` (slayer style)
 * - `CRAZY RARE DROP!`, `INSANE DROP!`, `PRAY TO RNGESUS DROP!`, `PET DROP! Baby Yeti (+168% ✯ Magic Find)`
 * - `RARE DROP! Mutant Nether Wart x9 (+134)` (an amount, then a fortune bonus)
 * - `UNCOMMON DROP! You dropped 24x Enchanted Melon Slice!`, `RARE DROP! You dug out a Griffin Feather!`
 *
 * Only lines that start with the drop word count, so a player quoting one in chat never does.
 */
internal object DropMessages {
	data class Drop(val kind: String, val name: String, val amount: Int, val magicFind: Int?)

	private val PREFIX = Regex("^((?:VERY |CRAZY )?RARE|UNCOMMON|INSANE|PET|PRAY TO RNGESUS) DROP! ?(.+)$")
	/** A trailing bonus in brackets: "(+208% ✯ Magic Find)", "(+134)", "(+1,810☘)", "(+15% Magic Find!)". */
	private val TRAILING_BONUS = Regex("\\s*\\(\\+(\\d[\\d,]*(?:\\.\\d+)?)(%?)\\s*([^()]*)\\)$")
	private val YOU_DROPPED = Regex("^You dropped (\\d[\\d,]*)x (.+?)!?$")
	private val DUG_OUT = Regex("^You dug out (?:an? )?(.+?)!?$")
	private val AMOUNT_PREFIX = Regex("^(\\d[\\d,]*)x (.+)$")
	private val AMOUNT_SUFFIX = Regex("^(.+?) x(\\d[\\d,]*)$")
	private val AMOUNT_BRACKET = Regex("^(.+?) \\((\\d[\\d,]*)x\\)$")

	fun parse(raw: String): Drop? {
		val line = LootText.clean(raw)
		val match = PREFIX.matchEntire(line) ?: return null
		val kind = match.groupValues[1]
		var body = match.groupValues[2].trim()
		var magicFind: Int? = null
		TRAILING_BONUS.find(body)?.let { bonus ->
			if (bonus.groupValues[3].contains("Magic Find", ignoreCase = true)) {
				magicFind = LootText.number(bonus.groupValues[1])?.toInt()
			}
			body = body.substring(0, bonus.range.first).trim()
		}
		var amount = 1
		var name: String
		val dropped = YOU_DROPPED.matchEntire(body)
		val dug = DUG_OUT.matchEntire(body)
		when {
			dropped != null -> {
				amount = LootText.amount(dropped.groupValues[1]) ?: return null
				name = dropped.groupValues[2]
			}
			dug != null -> name = dug.groupValues[1]
			body.startsWith("(") && body.endsWith(")") -> {
				name = body.substring(1, body.length - 1).trim()
				AMOUNT_PREFIX.matchEntire(name)?.let {
					amount = LootText.amount(it.groupValues[1]) ?: return null
					name = it.groupValues[2]
				}
			}
			else -> {
				name = body
				val suffix = AMOUNT_SUFFIX.matchEntire(body) ?: AMOUNT_BRACKET.matchEntire(body)
				if (suffix != null) {
					amount = LootText.amount(suffix.groupValues[2]) ?: return null
					name = suffix.groupValues[1]
				}
			}
		}
		name = LootText.displayName(name)
		if (!isPlausibleName(name)) return null
		return Drop(kind, name, amount, magicFind)
	}

	/** An item name, not a sentence or a quoted chat line. */
	private fun isPlausibleName(name: String): Boolean =
		name.length in 2..LootText.MAX_NAME_LENGTH && name.any(Char::isLetter) && ':' !in name && !name.startsWith("You ")
}

/**
 * The "[Sacks] +12 items, -4 items. (Last 10s.)" summary. The changes are in the hover texts of the "+12 items" and
 * "-4 items" parts, one item per line: "Added items:\n  +8 Enchanted Rotten Flesh (Combat Sack)\n  +4 Bone (Combat Sack)".
 */
internal object SackMessages {
	data class Change(val name: String, val delta: Int)

	private val CHANGE = Regex("^([+-])(\\d[\\d,]*) (.+?) \\(([^()]{1,80})\\)$")
	private const val MAX_CHANGES = 64

	fun isSummary(plain: String): Boolean = LootText.clean(plain, 32).startsWith("[Sacks] ")

	/** The item lines of one hover text; headers, "other items" and the settings hint are skipped. */
	fun parseHover(hover: String): List<Change> {
		val changes = ArrayList<Change>()
		for (rawLine in hover.lineSequence()) {
			if (changes.size >= MAX_CHANGES) break
			val match = CHANGE.matchEntire(LootText.clean(rawLine)) ?: continue
			val name = LootText.displayName(match.groupValues[3])
			if (name.equals("other items", ignoreCase = true) || name.endsWith(" other items", ignoreCase = true)) continue
			if (name.length < 2 || !name.any(Char::isLetter)) continue
			val amount = LootText.amount(match.groupValues[2], MAX_SACK_DELTA) ?: continue
			changes += Change(name, if (match.groupValues[1] == "-") -amount else amount)
		}
		return changes
	}

	private const val MAX_SACK_DELTA = 1_000_000
}

/**
 * What the player holds according to the SkyBlock sidebar: the purse ("Purse: 1,234,567.8", "Piggy: 301,788,444 (+5)"),
 * in the Rift the Motes instead ("Motes: 137,242"). A shortened amount ("Motes: 1.2M") is not read: it would jump.
 */
internal object BalanceLines {
	private val AMOUNT = "(\\d[\\d,]*(?:\\.\\d+)?)(?: .*)?$"
	private val PURSE = Regex("^(?:Purse|Piggy): $AMOUNT")
	private val MOTES = Regex("^Motes: $AMOUNT")

	fun purse(lines: List<String>): Double? = lines.firstNotNullOfOrNull { amount(PURSE, it) }

	fun motes(lines: List<String>): Double? = lines.firstNotNullOfOrNull { amount(MOTES, it) }

	private fun amount(pattern: Regex, line: String): Double? =
		pattern.matchEntire(LootText.clean(line, 64))?.let { LootText.number(it.groupValues[1]) }?.takeIf { it <= MAX_BALANCE }

	/** More than any SkyBlock purse can hold; anything above is a misread. */
	private const val MAX_BALANCE = 1e13
}

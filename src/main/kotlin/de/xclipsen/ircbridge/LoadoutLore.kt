package de.xclipsen.ircbridge

/** What a Loadouts menu slot offers, read from its lore lines (formatting already stripped); pure, so it is testable. */
internal enum class LoadoutLore {
	/** "Left-click to equip!": a set-up loadout that is not worn. */
	EQUIPPABLE,

	/** No equip line, but a whole line marking it as worn ("Currently equipped!", "EQUIPPED", "Already selected!"). */
	WORN,

	/** Neither: not set up, locked, or not loaded yet. */
	OTHER;

	companion object {
		const val EQUIP_LINE = "Left-click to equip!"

		/** A whole line only: "equipped" inside a longer sentence (e.g. about saving your equipped items) does not count. */
		private val wornLine = Regex("^(this loadout is )?(currently |already )?(equipped|selected|active|in use)[.!]?$", RegexOption.IGNORE_CASE)

		/**
		 * The name of a "You equipped <name>!" line against the clicked slot's name: equal, or one ending in the other after a
		 * prefix that ends in punctuation, as the slot may carry a prefix the line leaves out ("Loadout 2: Mining" / "Mining").
		 * "Mining" does not match "Mining 2" or "Deep Mining", nor "Loadout 1" "Loadout 12". A blank slot name accepts any line.
		 */
		fun namesMatch(equipped: String, clicked: String): Boolean {
			if (clicked.isEmpty()) return true
			if (equipped.isEmpty()) return false
			val (short, long) = if (equipped.length <= clicked.length) equipped to clicked else clicked to equipped
			if (long.equals(short, ignoreCase = true)) return true
			if (!long.endsWith(short, ignoreCase = true)) return false
			val separator = long.substring(0, long.length - short.length).trimEnd().lastOrNull() ?: return false
			return !separator.isLetterOrDigit()
		}

		fun of(lines: List<String>): LoadoutLore = when {
			lines.any { it == EQUIP_LINE } -> EQUIPPABLE
			lines.any { wornLine.matches(it.trim()) } -> WORN
			else -> OTHER
		}
	}
}

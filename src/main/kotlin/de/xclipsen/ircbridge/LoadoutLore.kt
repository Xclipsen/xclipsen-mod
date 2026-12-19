package de.xclipsen.ircbridge

/** What a Loadouts menu slot offers, read from its lore lines (formatting already stripped); pure, so it is testable. */
internal enum class LoadoutLore {
	/** "Left-click to equip!": a set-up loadout that is not worn. */
	EQUIPPABLE,

	/** No equip line, but a whole line marking it as worn ("Currently equipped!", "EQUIPPED"). */
	WORN,

	/** Neither: not set up, locked, or not loaded yet. */
	OTHER;

	companion object {
		const val EQUIP_LINE = "Left-click to equip!"

		/** A whole line only: "equipped" inside a longer sentence (e.g. about saving your equipped items) does not count. */
		private val wornLine = Regex("^(this loadout is )?(currently )?equipped[.!]?$", RegexOption.IGNORE_CASE)

		/**
		 * The name of a "You equipped <name>!" line against the clicked slot's name: equal, or one inside the other as whole
		 * words, as the slot may carry a prefix the line leaves out ("Loadout 2: Mining" / "Mining"); "Loadout 1" is not
		 * inside "Loadout 12". A blank slot name accepts any line.
		 */
		fun namesMatch(equipped: String, clicked: String): Boolean {
			if (clicked.isEmpty()) return true
			if (equipped.isEmpty()) return false
			val (short, long) = if (equipped.length <= clicked.length) equipped to clicked else clicked to equipped
			return Regex("(^|\\W)" + Regex.escape(short) + "($|\\W)", RegexOption.IGNORE_CASE).containsMatchIn(long)
		}

		fun of(lines: List<String>): LoadoutLore = when {
			lines.any { it == EQUIP_LINE } -> EQUIPPABLE
			lines.any { wornLine.matches(it.trim()) } -> WORN
			else -> OTHER
		}
	}
}

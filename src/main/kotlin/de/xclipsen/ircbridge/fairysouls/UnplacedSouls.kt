package de.xclipsen.ircbridge.fairysouls

/** The 18 souls without a fixed place, which the bot leaves out: where the player gets them, for the end of a run over all islands. Pure. */
internal object UnplacedSouls {
	/**
	 * Lines for the chat; [counts] are the guide's ([FairySoulMenu.others]). What is found of them in all leaves its hints out, but
	 * which ones of "Miscellaneous" are missing the guide does not say.
	 */
	fun hints(counts: Map<String, ShownCount>): List<String> {
		val open = GROUPS.filterKeys { name -> counts[name]?.let { it.found == it.total } != true }
		if (open.isEmpty()) return emptyList()
		val shown = open.keys.joinToString(" and ") { name -> counts[name]?.let { "$name ${it.found}/${it.total}" } ?: name }
		return listOf("the souls without a fixed place are yours to find ($shown in the Fairy Souls Guide):") + open.values.flatten()
	}

	/** By the guide's entry, from the wiki in December 2026. */
	private val GROUPS = mapOf(
		FairySoulMenu.MISCELLANEOUS to listOf(
			"8 in Dungeons: the rooms Diagonal, Tomioka, Raccoon, Stairs, Leaves, Mossy, Super-Tall and Admin.",
			"5 by fishing: your 2nd, 9th and 24th treasure catch, and two rare ones in a Fairy Grotto of the Crystal Hollows.",
			"2 in the Garden: the first offer you accept from each of the visitors Tia and Bruuh.",
			"1 as a Placeable Fairy Soul on a Private Island.",
			"1 in a Fairy shaft of the Glacite Mineshafts, near the Vanguard corpse.",
		),
		FairySoulMenu.RIFT to listOf("1 in the Rift at 253 123 90: talk to all Fairylosophers and choose [YEET FAIRY]."),
	)
}

package de.xclipsen.ircbridge

object VisitorLogbookParser {
	fun isLogbookTitle(raw: String): Boolean = TITLE.matches(cleanLine(raw).replace('’', '\''))

	fun hasUnmetTalkRequirement(rawLore: List<String>): Boolean {
		val lore = rawLore.take(64).map(::cleanLine)
		val requirements = lore.indexOfFirst { it.equals("Requirement:", true) || it.equals("Requirements:", true) }
		if (requirements < 0) return false
		return lore.drop(requirements + 1).takeWhile { it.isNotBlank() }.any { UNMET_TALK.matches(it) }
	}

	/** Hypixel shows unmet requirements for locked entries and counters for unlocked entries, including zero visits. */
	fun unlockedFromLore(rawLore: List<String>): Boolean? {
		val lore = rawLore.take(64).map(::cleanLine)
		if (lore.any { LOCKED.matches(it) }) return false
		val requirements = lore.indexOfFirst { it.equals("Requirement:", true) || it.equals("Requirements:", true) }
		if (requirements >= 0) {
			val lines = lore.drop(requirements + 1).takeWhile { it.isNotBlank() }
			if (lines.any { it.startsWith("✖ ") || it.startsWith("✘ ") }) return false
			if (lines.isNotEmpty() && lines.all { it.startsWith("✔ ") || it.startsWith("✓ ") }) return true
			return null
		}
		if (lore.any { UNLOCKED.matches(it) }) return true
		if (lore.any { VISITED.matches(it) } && lore.any { ACCEPTED.matches(it) }) return true
		return null
	}

	private fun cleanLine(raw: String): String = FORMATTING.replace(raw.take(512), "").filterNot(Char::isISOControl).trim()
	private val FORMATTING = Regex("§.")
	private val TITLE = Regex("(?:\\(\\d{1,3}/\\d{1,3}\\) )?Visitor's Logbook", RegexOption.IGNORE_CASE)
	private val LOCKED = Regex("(?:Status: ?)?(?:Not Unlocked|Locked|Not Yet Unlocked)[!.]?", RegexOption.IGNORE_CASE)
	private val UNLOCKED = Regex("(?:Status: ?)?Unlocked[!.]?", RegexOption.IGNORE_CASE)
	private val VISITED = Regex("Times Visited: [0-9,.]{1,20}", RegexOption.IGNORE_CASE)
	private val ACCEPTED = Regex("Offers Accepted: [0-9,.]{1,20}", RegexOption.IGNORE_CASE)
	private val UNMET_TALK = Regex("[✖✘] Talk to .+", RegexOption.IGNORE_CASE)
}

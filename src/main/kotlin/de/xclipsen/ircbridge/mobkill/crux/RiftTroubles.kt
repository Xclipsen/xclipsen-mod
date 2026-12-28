package de.xclipsen.ircbridge.mobkill.crux

import java.util.TreeMap

/** "<Mob> removed <N>s ф from you using <Ability>!" (official wiki). Pure. */
internal class RiftLoss(val mob: String, val seconds: Int, val ability: String) {
	companion object {
		private val PATTERN = Regex("""^([A-Za-z][A-Za-z' ]{1,31}?) removed (?:(\d{1,2})m\s*)?(\d{1,4})s\b.{0,8}?\bfrom you using (.{1,48}?)!*$""")
		private val FORMATTING = Regex("§.")

		fun parse(text: String): RiftLoss? {
			val match = PATTERN.find(text.replace(FORMATTING, "").trim()) ?: return null
			val (mob, minutes, seconds, ability) = match.destructured
			return RiftLoss(mob, (minutes.toIntOrNull() ?: 0) * 60 + seconds.toInt(), ability)
		}
	}
}

/** The Rift Time the mobs of a run took, by their ability. Pure. */
internal class RiftLosses {
	private class Count(var times: Int = 0, var seconds: Int = 0)

	private val counts = TreeMap<String, Count>()

	fun add(loss: RiftLoss) {
		val count = counts.getOrPut(loss.ability, ::Count)
		count.times++
		count.seconds += loss.seconds
	}

	fun of(ability: String): Int = counts[ability]?.times ?: 0

	fun clear() = counts.clear()

	/** For the status line: "Beam 3x 60s, Shadow Bump 1x 60s". */
	fun describe(): String = counts.entries.joinToString { (ability, count) -> "$ability ${count.times}x ${count.seconds}s" }.ifEmpty { "-" }
}

/** Whether the armor holds the cold of the Living Stillness off: all four parts full of Living Metal. Pure. */
internal object LivingMetal {
	/** One worn part: its SkyBlock id, the lines of its lore, and its `lm_evo` (what SkyHanni reads the progress from), or null. */
	class Part(val id: String, val lore: List<String>, val progress: Int?)

	private const val PARTS = 4
	private const val FULL = 100
	private val PERCENT = Regex("""(\d{1,3})(?:\.\d+)?\s*%""")

	/** The Living Metal in [part] in percent, or null when it tells none. The wording of the lore is not known: any line about metal or a progress with a percentage. */
	fun percent(part: Part): Int? {
		if (!part.id.contains("LIVING_METAL", ignoreCase = true) && part.lore.none { it.contains("Living Metal", ignoreCase = true) }) return null
		part.progress?.let { return it }
		return part.lore.filter { it.contains("metal", ignoreCase = true) || it.contains("progress", ignoreCase = true) }
			.firstNotNullOfOrNull { PERCENT.find(it)?.groupValues?.get(1)?.toIntOrNull() }
	}

	fun isComplete(parts: List<Part>): Boolean = parts.size == PARTS && parts.all { (percent(it) ?: 0) >= FULL }
}

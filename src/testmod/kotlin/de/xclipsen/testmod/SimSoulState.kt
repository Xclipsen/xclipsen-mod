package de.xclipsen.testmod

import kotlin.random.Random

/**
 * What the server knows of the player's Fairy Souls on one island with the souls [ids]: which are [found], and what a click on one
 * does. A soul not found yet takes [clicksNeeded] clicks. Pure.
 */
internal class SimSoulState(val ids: List<String>, found: Collection<String>, private val clicksNeeded: Int) {
	/** Hypixel's answers, whole lines. */
	enum class Answer(val line: String) {
		FOUND("§d§lSOUL! §r§fYou found a §r§dFairy Soul§r§f!"),
		ALREADY_FOUND("§r§dYou have already found that Fairy Soul!"),
	}

	private val foundIds = found.filterTo(LinkedHashSet()) { it in ids }
	private val clicks = HashMap<String, Int>()

	val found: Set<String> get() = foundIds
	val missing: List<String> get() = ids.filter { it !in foundIds }

	fun isFound(id: String): Boolean = id in foundIds

	/** The answer to a click on [id]; null when it needs one more. */
	fun click(id: String): Answer? {
		if (isFound(id)) return Answer.ALREADY_FOUND
		if (clicks.merge(id, 1, Int::plus)!! < clicksNeeded) return null
		foundIds += id
		return Answer.FOUND
	}

	/** The souls found before the start; [known] are those the mod has in its list, the others it has to find out. */
	class Before(val found: Set<String>, val known: Set<String>) {
		val unknown: Set<String> get() = found - known
	}

	companion object {
		/**
		 * The souls of [ids] found before the start: [wanted] when it names some (`id+id`, with a `?` at the end for one the mod
		 * does not know), else [number] of them drawn with [seed], the last [unknown] of which the mod does not know.
		 */
		fun before(ids: List<String>, wanted: String, number: Int, unknown: Int, seed: Long): Before {
			if (wanted.isNotBlank()) {
				val names = wanted.split('+').map(String::trim).filter(String::isNotEmpty)
				val strange = names.map { it.removeSuffix("?") }.filter { it !in ids }
				require(strange.isEmpty()) { "no souls of this island: ${strange.joinToString()}" }
				return Before(names.mapTo(LinkedHashSet()) { it.removeSuffix("?") }, names.filterTo(LinkedHashSet()) { !it.endsWith('?') })
			}
			val found = ids.shuffled(Random(seed)).take(number)
			return Before(found.toSet(), found.dropLast(unknown).toSet())
		}
	}
}

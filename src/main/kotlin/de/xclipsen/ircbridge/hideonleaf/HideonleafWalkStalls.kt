package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.EtherwarpRays
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList

/**
 * Walks that stall: the replan from where the walk stalled used to offer the very same walk again (live 18:39 at
 * -737,118,3: swimming out under a lily pad, plans #37 to #40 and on, until la stepped in). Each stall counts for the
 * walk edge into the cell it stalled towards, from the cell before it in the walk and from the feet's cell now; an edge
 * that stalls [BAN_AFTER] times is returned for a ban, so the planner takes another way (a teleport out, another walk).
 * Pure bookkeeping; the bot owns the bans and their expiry.
 */
internal class HideonleafWalkStalls {
	private val stalls = Long2IntOpenHashMap()

	/**
	 * Counts a stall towards walk cell [walkIndex] of [walkCells] (the walk set off from [walkStart]); [feet] is the
	 * feet's cell now. Returns the planner edge keys ([HideonleafPathPlanner.edgeKey]) to ban now, each once.
	 */
	fun stalled(walkStart: Long, walkCells: List<Long>, walkIndex: Int, feet: Long): LongArrayList {
		val towards = walkCells[walkIndex]
		val before = if (walkIndex == 0) walkStart else walkCells[walkIndex - 1]
		val result = LongArrayList()
		for (from in longArrayOf(before, feet).distinct()) {
			if (from == EtherwarpRays.NONE || from == towards) continue
			val key = HideonleafPathPlanner.edgeKey(from, towards)
			if (stalls.addTo(key, 1) + 1 >= BAN_AFTER) {
				stalls.remove(key)
				result.add(key)
			}
		}
		return result
	}

	/** Stalls counted for [from] -> [to] so far (tests and debug). */
	fun count(from: Long, to: Long): Int = stalls.get(HideonleafPathPlanner.edgeKey(from, to))

	fun clear() {
		stalls.clear()
	}

	companion object {
		/** The first stall may be bad luck (a bump, a wave): its walk is offered once more. The second one bans it. */
		const val BAN_AFTER = 2
	}
}

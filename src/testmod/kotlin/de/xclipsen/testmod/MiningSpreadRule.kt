package de.xclipsen.testmod

import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

/**
 * Mining Spread as the fake server applies it: the rule the mod learned from Hypixel recordings
 * (`MiningSpreadFeature`): a break also takes blocks of the same ore that touch air (bedrock does not count, the hole of a
 * mined Glacite or gemstone block does), never more than one block above or below the mined block and never below the feet
 * when the mined block is at or above them; it picks evenly at random within the nearest ring (Chebyshev distance) and only
 * moves one ring further out when that ring runs out. Pure: the caller says which offsets are eligible.
 */
object MiningSpreadRule {
	/** Extra blocks one break takes at Mining Spread [spread]: 100 is one on average (the hundreds, plus the rest as a chance). */
	fun extraBlocks(spread: Double, random: Random): Int {
		if (spread <= 0.0) return 0
		return (spread / 100).toInt() + if (random.nextDouble(100.0) < spread % 100) 1 else 0
	}

	/**
	 * Up to [count] offsets (dx, dy, dz) around the mined block, ring by ring up to [maxRing]; [eligible] decides whether
	 * the block at an offset may go (same ore, a face touching air, the height rule).
	 */
	fun pick(count: Int, maxRing: Int, random: Random, eligible: (dx: Int, dy: Int, dz: Int) -> Boolean): List<IntArray> {
		if (count <= 0) return emptyList()
		val picked = ArrayList<IntArray>(count)
		for (ring in 1..maxRing) {
			val members = ArrayList<IntArray>()
			for (dx in -ring..ring) for (dy in -ring..ring) for (dz in -ring..ring) {
				if (max(max(abs(dx), abs(dy)), abs(dz)) != ring) continue
				if (eligible(dx, dy, dz)) members += intArrayOf(dx, dy, dz)
			}
			members.shuffle(random)
			for (member in members) {
				picked += member
				if (picked.size == count) return picked
			}
		}
		return picked
	}
}

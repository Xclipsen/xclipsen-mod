package de.xclipsen.ircbridge.minigame.games.battleship.logic

import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.CELLS
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.SIZE
import kotlin.random.Random

/** Firing strategies of the computer opponent; each returns a cell index or null when it has no opinion. */
internal object BattleshipTargeting {
	/** Each extra open hit inside a placement multiplies its weight by 2^this: lines of hits dominate. */
	private const val HIT_WEIGHT_SHIFT = 4

	private val AXES = listOf(1 to 0, 0 to 1)

	/** Unknown cells extending a line of two or more open hits, else unknown neighbours of open hits. */
	fun followUp(intel: BattleshipIntel, random: Random): Int? {
		val hits = intel.openHits
		val lineEnds = LinkedHashSet<Int>()
		for (hit in hits) {
			for ((dx, dy) in AXES) {
				if (!isHit(intel, hit, dx, dy) && !isHit(intel, hit, -dx, -dy)) continue
				walkOverHits(intel, hit, dx, dy)?.let(lineEnds::add)
				walkOverHits(intel, hit, -dx, -dy)?.let(lineEnds::add)
			}
		}
		if (lineEnds.isNotEmpty()) return lineEnds.random(random)
		return neighbourOfHit(intel, random)
	}

	/** A random unknown cell next to an open hit, ignoring any line the hits form. */
	fun neighbourOfHit(intel: BattleshipIntel, random: Random): Int? =
		intel.openHits.flatMap(::neighbours).filter(intel::isUnknown).distinct().randomOrNull(random)

	/** NORMAL: finish open hits first, else hunt on one checkerboard colour (every ship covers both colours). */
	fun huntAndTarget(intel: BattleshipIntel, random: Random): Int? {
		followUp(intel, random)?.let { return it }
		val candidates = intel.unknownCells.filterNot(intel::isDeadCell)
		// The first shot fixes the colour, so the hunt keeps one consistent pattern without remembering anything.
		val colour = if (intel.firstShot >= 0) colour(intel.firstShot) else random.nextInt(2)
		return candidates.filter { colour(it) == colour }.ifEmpty { candidates }.randomOrNull(random)
	}

	/** HARD: the unknown cell covered by the most possible placements of the remaining ships. */
	fun mostLikely(intel: BattleshipIntel, random: Random): Int? {
		val density = density(intel)
		val best = density.max()
		if (best <= 0L) return null
		return (0 until CELLS).filter { density[it] == best }.random(random)
	}

	/**
	 * Counts, per unknown cell, the placements of every remaining ship that avoid misses and sunk ships.
	 * While open hits exist only placements through them count, so the AI finishes damaged ships first.
	 */
	fun density(intel: BattleshipIntel): LongArray {
		val scores = LongArray(CELLS)
		val targeting = intel.openHits.isNotEmpty()
		for ((length, count) in intel.remaining.groupingBy { it }.eachCount()) {
			for (cells in BattleshipBoard.placementCells(length)) {
				var hits = 0
				var blocked = false
				for (cell in cells) {
					val mark = intel.mark(cell)
					if (mark == BattleshipIntel.MISS || mark == BattleshipIntel.SUNK) blocked = true
					if (mark == BattleshipIntel.HIT) hits++
				}
				if (blocked || (targeting && hits == 0)) continue
				val weight = count.toLong() shl (HIT_WEIGHT_SHIFT * hits)
				for (cell in cells) if (intel.isUnknown(cell)) scores[cell] += weight
			}
		}
		return scores
	}

	private fun colour(cell: Int): Int = (cell % SIZE + cell / SIZE) % 2

	private fun step(cell: Int, dx: Int, dy: Int): Int? {
		val x = cell % SIZE + dx
		val y = cell / SIZE + dy
		return if (x in 0 until SIZE && y in 0 until SIZE) BattleshipBoard.cell(x, y) else null
	}

	private fun isHit(intel: BattleshipIntel, cell: Int, dx: Int, dy: Int): Boolean =
		step(cell, dx, dy)?.let { intel.mark(it) == BattleshipIntel.HIT } == true

	/** The first cell after a run of hits in direction (dx, dy), if it is still unknown. */
	private fun walkOverHits(intel: BattleshipIntel, from: Int, dx: Int, dy: Int): Int? {
		var cell = from
		while (true) {
			val next = step(cell, dx, dy) ?: return null
			when (intel.mark(next)) {
				BattleshipIntel.HIT -> cell = next
				BattleshipIntel.UNKNOWN -> return next
				else -> return null
			}
		}
	}

	private fun neighbours(cell: Int): List<Int> = listOfNotNull(step(cell, 1, 0), step(cell, -1, 0), step(cell, 0, 1), step(cell, 0, -1))
}

package de.xclipsen.ircbridge.minigame.games.battleship.logic

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.CELLS

/**
 * What one seat knows about the enemy board. It is parsed from that seat's own view JSON, so the AI
 * cannot see unsunk enemy ships even by accident.
 */
class BattleshipIntel private constructor(
	private val marks: IntArray,
	/** Lengths of enemy ships that are still afloat, longest first. */
	val remaining: List<Int>,
	/** Cell of the first shot of the match, or -1 before any shot. */
	val firstShot: Int,
) {
	fun mark(cell: Int): Int = marks[cell]

	fun isUnknown(cell: Int): Boolean = marks[cell] == UNKNOWN

	/** Hits that do not belong to a sunk ship yet: the AI should finish these ships first. */
	val openHits: List<Int> = (0 until CELLS).filter { marks[it] == HIT }

	val unknownCells: List<Int> = (0 until CELLS).filter { marks[it] == UNKNOWN }

	/** True when no remaining ship could ever cover [cell] (it sits in a gap too small for the smallest ship). */
	fun isDeadCell(cell: Int): Boolean {
		val shortest = remaining.minOrNull() ?: return true
		return BattleshipBoard.placementsThrough(cell, shortest).none { ship -> ship.cells().all { marks[it] == UNKNOWN || marks[it] == HIT } }
	}

	companion object {
		const val UNKNOWN = 0
		const val MISS = 1
		const val HIT = 2
		const val SUNK = 3

		fun fromView(view: JsonObject): BattleshipIntel {
			val enemy = view.getAsJsonObject("enemy")
			val marks = IntArray(CELLS)
			var firstShot = -1
			for (element in enemy.getAsJsonArray("shots")) {
				val shot = element.asJsonArray
				val cell = BattleshipBoard.cell(shot[0].asInt, shot[1].asInt)
				if (firstShot < 0) firstShot = cell
				marks[cell] = if (shot[2].asBoolean) HIT else MISS
			}
			val remaining = view.getAsJsonArray("fleet").map { it.asInt }.toMutableList()
			for (element in enemy.getAsJsonArray("sunk")) {
				val json = element.asJsonObject
				val ship = Ship(json.get("x").asInt, json.get("y").asInt, json.get("length").asInt, json.get("horizontal").asBoolean)
				ship.cells().forEach { marks[it] = SUNK }
				remaining.remove(ship.length)
			}
			return BattleshipIntel(marks, remaining.sortedDescending(), firstShot)
		}
	}
}

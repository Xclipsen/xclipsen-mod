package de.xclipsen.ircbridge.minigame.games.battleship.logic

/** Board geometry shared by rules and AI. Cells are `y * SIZE + x`, row 0 at the top. */
object BattleshipBoard {
	const val SIZE = 10
	const val CELLS = SIZE * SIZE

	/** Ship lengths every seat places; the order is the canonical fleet order (longest first). */
	val FLEET: List<Int> = listOf(5, 4, 3, 3, 2)
	val FLEET_CELLS: Int = FLEET.sum()

	fun cell(x: Int, y: Int): Int = y * SIZE + x

	/** Every on-board placement of a ship of [length], horizontal ones first, each row-major (same order as the JS engine). */
	fun placements(length: Int): List<Ship> = layout(length).ships

	/** Cell indices of each entry of [placements], precomputed for the AI's hot loops. */
	fun placementCells(length: Int): Array<IntArray> = layout(length).cells

	/** The placements of a ship of [length] that cover [cell]. */
	fun placementsThrough(cell: Int, length: Int): List<Ship> = layout(length).through[cell]

	private class Layout(length: Int) {
		val ships: List<Ship> = listOf(true, false).flatMap { horizontal ->
			(0 until CELLS).map { Ship(it % SIZE, it / SIZE, length, horizontal) }.filter(Ship::fitsOnBoard)
		}
		val cells: Array<IntArray> = Array(ships.size) { ships[it].cells() }
		val through: Array<List<Ship>> = Array(CELLS) { cell -> ships.filter { it.covers(cell % SIZE, cell / SIZE) } }
	}

	private val layouts: Map<Int, Layout> = FLEET.distinct().associateWith(::Layout)

	private fun layout(length: Int): Layout = layouts[length] ?: Layout(length)
}

data class Ship(val x: Int, val y: Int, val length: Int, val horizontal: Boolean) {
	fun fitsOnBoard(): Boolean = (if (horizontal) x else y) + length <= BattleshipBoard.SIZE

	/** Covered cell indices; only meaningful when [fitsOnBoard]. */
	fun cells(): IntArray = IntArray(length) { if (horizontal) BattleshipBoard.cell(x + it, y) else BattleshipBoard.cell(x, y + it) }

	fun covers(x: Int, y: Int): Boolean =
		if (horizontal) y == this.y && x >= this.x && x < this.x + length else x == this.x && y >= this.y && y < this.y + length

	companion object {
		/** Canonical fleet order: longest first, then top-to-bottom, left-to-right. */
		val ORDER: Comparator<Ship> = compareByDescending<Ship> { it.length }.thenBy { it.y }.thenBy { it.x }
	}
}

data class Shot(val x: Int, val y: Int, val hit: Boolean) {
	val cell: Int get() = BattleshipBoard.cell(x, y)
}

/** The most recent shot of the match; [sunk] when it sank a ship. */
data class LastShot(val seat: Int, val x: Int, val y: Int, val hit: Boolean, val sunk: Boolean)

enum class BattleshipPhase(val wire: String) {
	SETUP("setup"),
	BATTLE("battle"),
}

data class BattleshipState(
	val startingSeat: Int,
	val phase: BattleshipPhase,
	/** Seat to fire in the battle phase; equals [startingSeat] during setup. */
	val turn: Int,
	/** Fleet per seat in [Ship.ORDER], null until that seat has placed it. */
	val fleets: List<List<Ship>?>,
	/** Shots fired by each seat, oldest first. */
	val shots: List<List<Shot>>,
	val lastShot: LastShot?,
) {
	// Derived lookups, built once per immutable state (not part of equality).
	private val firedAt: List<BooleanArray> by lazy(LazyThreadSafetyMode.PUBLICATION) {
		shots.map { list -> BooleanArray(BattleshipBoard.CELLS).also { fired -> list.forEach { fired[it.cell] = true } } }
	}
	private val hitCounts: IntArray by lazy(LazyThreadSafetyMode.PUBLICATION) { IntArray(2) { seat -> shots[seat].count(Shot::hit) } }

	fun hasFiredAt(seat: Int, cell: Int): Boolean = firedAt[seat][cell]

	fun hitCount(seat: Int): Int = hitCounts[seat]
}

sealed interface BattleshipAction {
	/** Ships in the order the player sent them; the rules store them in [Ship.ORDER]. */
	data class Place(val ships: List<Ship>) : BattleshipAction

	data class Fire(val x: Int, val y: Int) : BattleshipAction
}

package de.xclipsen.ircbridge.minigame.games.battleship.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.CELLS
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.FLEET
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.SIZE
import kotlin.random.Random

/**
 * Easy fires at random and only sometimes probes next to a hit, Normal hunts on a checkerboard and finishes
 * hit ships along their line, Hard fires where the remaining ships most likely are. Firing only reads the
 * seat's own view.
 */
object BattleshipAi : GameAi<BattleshipState, BattleshipAction> {
	private const val EASY_FOLLOW_UP_CHANCE = 0.35
	private const val HARD_PLACEMENT_ATTEMPTS = 200
	private const val HARD_MAX_BORDER_SHIPS = 2

	override fun chooseAction(state: BattleshipState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): BattleshipAction {
		require(seat in BattleshipRules.actors(state)) { "Seat $seat cannot act in this Battleship state" }
		if (state.phase == BattleshipPhase.SETUP) {
			return BattleshipAction.Place(if (difficulty == Difficulty.HARD) spreadFleet(random) else BattleshipRules.randomFleet(random))
		}
		val intel = BattleshipIntel.fromView(BattleshipRules.view(state, seat))
		val cell = when (difficulty) {
			Difficulty.EASY -> if (random.nextDouble() < EASY_FOLLOW_UP_CHANCE) BattleshipTargeting.neighbourOfHit(intel, random) else null
			Difficulty.NORMAL -> BattleshipTargeting.huntAndTarget(intel, random)
			Difficulty.HARD -> BattleshipTargeting.mostLikely(intel, random)
		} ?: intel.unknownCells.random(random)
		return BattleshipAction.Fire(cell % SIZE, cell / SIZE)
	}

	/**
	 * Hard placement: ships never touch (not even diagonally) and at most [HARD_MAX_BORDER_SHIPS] lie on the
	 * border, so neither "search around a sunk ship" nor "check the edges" pays off.
	 */
	fun spreadFleet(random: Random): List<Ship> {
		repeat(HARD_PLACEMENT_ATTEMPTS) {
			val blocked = BooleanArray(CELLS)
			val ships = ArrayList<Ship>(FLEET.size)
			for (length in FLEET) {
				val options = BattleshipBoard.placements(length).filter { ship -> ship.cells().none { blocked[it] } }
				if (options.isEmpty()) break
				val ship = options.random(random)
				ship.cells().forEach { blockWithNeighbours(blocked, it) }
				ships += ship
			}
			if (ships.size == FLEET.size && ships.count(::onBorder) <= HARD_MAX_BORDER_SHIPS) return ships
		}
		return BattleshipRules.randomFleet(random)
	}

	private fun blockWithNeighbours(blocked: BooleanArray, cell: Int) {
		val x = cell % SIZE
		val y = cell / SIZE
		for (ny in (y - 1).coerceAtLeast(0)..(y + 1).coerceAtMost(SIZE - 1)) {
			for (nx in (x - 1).coerceAtLeast(0)..(x + 1).coerceAtMost(SIZE - 1)) blocked[BattleshipBoard.cell(nx, ny)] = true
		}
	}

	private fun onBorder(ship: Ship): Boolean = ship.cells().any { val x = it % SIZE; val y = it / SIZE; x == 0 || y == 0 || x == SIZE - 1 || y == SIZE - 1 }
}

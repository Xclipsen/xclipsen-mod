package de.xclipsen.ircbridge.minigame.games.battleship

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.CELLS
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.FLEET
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.SIZE
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.cell
import de.xclipsen.ircbridge.minigame.games.battleship.logic.LastShot
import de.xclipsen.ircbridge.minigame.games.battleship.logic.Ship
import de.xclipsen.ircbridge.minigame.ui.ViewCache
import de.xclipsen.ircbridge.minigame.ui.ViewJson

/** A ship as a view shows it; [sunk] is always false for ships the view does not report as sunk. */
internal class ShipMark(val ship: Ship, val sunk: Boolean)

/**
 * The parsed Battleship view of one snapshot (docs/minigames.md, section 5), seen from the local seat. Shot grids
 * hold [NONE], [MISS] or [HIT] per cell (`y * 10 + x`): [incoming] are the opponent's shots on [ownShips],
 * [outgoing] the local player's shots on the enemy grid. [revealed] lists the enemy ships that were still afloat
 * when the game ended (from the result highlight); hidden ships never appear before that.
 */
internal class BattleshipView private constructor(
	val battle: Boolean,
	private val ready: BooleanArray,
	val ownShips: List<ShipMark>,
	val incoming: IntArray,
	val outgoing: IntArray,
	val enemySunk: List<Ship>,
	val revealed: List<Ship>,
	val lastShot: LastShot?,
	/** The last shot landed on the enemy grid (fired by the local player). */
	val lastShotMine: Boolean,
	val turn: Int?,
	/** Target of an unconfirmed online `fire`, or -1. */
	val pendingFire: Int,
	/** Ships of an unconfirmed online `place`, or null. */
	val pendingFleet: List<Ship>?,
) {
	val myShots: Int = outgoing.count { it != NONE }
	val myHits: Int = outgoing.count { it == HIT }
	val shotCount: Int = myShots + incoming.count { it != NONE }
	val ownAfloat: Int = if (ownShips.isEmpty()) FLEET.size else ownShips.count { !it.sunk }
	val enemyAfloat: Int = (FLEET.size - enemySunk.size).coerceAtLeast(0)

	/** Cells covered by sunk ships, so hits on wrecks draw as embers instead of fires. */
	val ownWreckCells: BooleanArray = cellsOf(ownShips.filter { it.sunk }.map { it.ship })
	val enemyWreckCells: BooleanArray = cellsOf(enemySunk)

	/** Which fleet slots of the enemy are sunk; equal lengths fill their slots in order. */
	val enemySunkSlots: BooleanArray = BooleanArray(FLEET.size).also { slots ->
		positionalSlots(enemySunk.map(Ship::length)).forEach { slot -> if (slot >= 0) slots[slot] = true }
	}

	fun isReady(seat: Int): Boolean = ready.getOrElse(seat) { false }

	fun ownShipAt(cell: Int): ShipMark? = ownShips.firstOrNull { it.ship.covers(cell % SIZE, cell / SIZE) }

	fun enemySunkAt(cell: Int): Ship? = enemySunk.firstOrNull { it.covers(cell % SIZE, cell / SIZE) }

	/** The player bar label: "placing" / "ready" during setup, "4 afloat" in battle. */
	fun seatStatus(seat: Int, mySeat: Int): String = when {
		!battle -> if (isReady(seat)) LABEL_READY else LABEL_PLACING
		seat == mySeat -> AFLOAT_LABELS[ownAfloat.coerceIn(0, FLEET.size)]
		else -> AFLOAT_LABELS[enemyAfloat.coerceIn(0, FLEET.size)]
	}

	companion object {
		const val NONE = 0
		const val MISS = 1
		const val HIT = 2

		private const val LABEL_READY = "ready"
		private const val LABEL_PLACING = "placing"
		private val AFLOAT_LABELS = Array(FLEET.size + 1) { "$it afloat" }

		private val cache = ViewCache(::parse)

		fun of(snapshot: MatchSnapshot): BattleshipView = cache.get(snapshot)

		fun parse(snapshot: MatchSnapshot): BattleshipView {
			val view = snapshot.view
			val own = ViewJson.obj(view, "own")
			val enemy = ViewJson.obj(view, "enemy")
			val incoming = IntArray(CELLS)
			val outgoing = IntArray(CELLS)
			own?.let { readShots(ViewJson.array(it, "shots"), incoming) }
			enemy?.let { readShots(ViewJson.array(it, "shots"), outgoing) }
			val enemySunk = enemy?.let { ViewJson.array(it, "sunk") }?.mapNotNull(::ship).orEmpty()
			val lastShot = ViewJson.obj(view, "lastShot")?.let(::lastShot)
			return BattleshipView(
				battle = ViewJson.string(view, "phase") == PHASE_BATTLE,
				ready = ViewJson.booleans(view, "ready") ?: BooleanArray(2),
				ownShips = own?.let { ViewJson.array(it, "ships") }?.mapNotNull(::shipMark).orEmpty(),
				incoming = incoming,
				outgoing = outgoing,
				enemySunk = enemySunk,
				revealed = revealedEnemies(snapshot, enemySunk),
				lastShot = lastShot,
				lastShotMine = lastShot?.seat == snapshot.mySeat,
				turn = ViewJson.int(view, "turn"),
				pendingFire = snapshot.pendingAction?.let(::pendingFire) ?: -1,
				pendingFleet = snapshot.pendingAction?.let(::pendingFleet),
			)
		}

		/**
		 * The fleet slot (index into `FLEET`) of each ship length in [lengths], in order: equal lengths take the
		 * slots of that length one after another, so two 3-long ships become Cruiser, then Submarine. -1 when the
		 * fleet has no free slot of that length.
		 */
		fun positionalSlots(lengths: List<Int>): IntArray {
			val taken = BooleanArray(FLEET.size)
			return IntArray(lengths.size) { index ->
				val slot = FLEET.indices.firstOrNull { FLEET[it] == lengths[index] && !taken[it] } ?: -1
				if (slot >= 0) taken[slot] = true
				slot
			}
		}

		private const val PHASE_BATTLE = "battle"

		private fun readShots(shots: JsonArray?, into: IntArray) {
			for (element in shots ?: return) {
				val shot = element.takeIf { it.isJsonArray }?.asJsonArray ?: continue
				if (shot.size() != 3) continue
				val x = ViewJson.intOf(shot.get(0)) ?: continue
				val y = ViewJson.intOf(shot.get(1)) ?: continue
				val hit = shot.get(2).let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean }
				if (x in 0 until SIZE && y in 0 until SIZE) into[cell(x, y)] = if (hit) HIT else MISS
			}
		}

		private fun ship(element: JsonElement): Ship? {
			val json = element.takeIf { it.isJsonObject }?.asJsonObject ?: return null
			val x = ViewJson.int(json, "x") ?: return null
			val y = ViewJson.int(json, "y") ?: return null
			val length = ViewJson.int(json, "length") ?: return null
			val horizontal = ViewJson.bool(json, "horizontal") ?: return null
			if (x !in 0 until SIZE || y !in 0 until SIZE || length !in 1..SIZE) return null
			return Ship(x, y, length, horizontal).takeIf(Ship::fitsOnBoard)
		}

		private fun shipMark(element: JsonElement): ShipMark? {
			val ship = ship(element) ?: return null
			return ShipMark(ship, ViewJson.bool(element.asJsonObject, "sunk") == true)
		}

		private fun lastShot(json: JsonObject): LastShot? {
			val x = ViewJson.int(json, "x")?.takeIf { it in 0 until SIZE } ?: return null
			val y = ViewJson.int(json, "y")?.takeIf { it in 0 until SIZE } ?: return null
			val seat = ViewJson.int(json, "seat") ?: return null
			return LastShot(seat, x, y, ViewJson.bool(json, "hit") == true, ViewJson.bool(json, "sunk") == true)
		}

		/** Enemy ships still afloat at the end, from the outcome highlight `{"fleets":[[ship+sunk…],[…]]}`. */
		private fun revealedEnemies(snapshot: MatchSnapshot, enemySunk: List<Ship>): List<Ship> {
			val highlight = snapshot.result?.highlight?.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyList()
			val fleet = ViewJson.array(highlight, "fleets")?.let { fleets ->
				fleets.takeIf { it.size() == 2 }?.get(snapshot.opponentSeat.coerceIn(0, 1))
			}?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
			return fleet.mapNotNull(::ship).filter { it !in enemySunk }
		}

		private fun pendingFire(action: JsonObject): Int? {
			if (ViewJson.string(action, "type") != "fire") return null
			val x = ViewJson.int(action, "x")?.takeIf { it in 0 until SIZE } ?: return null
			val y = ViewJson.int(action, "y")?.takeIf { it in 0 until SIZE } ?: return null
			return cell(x, y)
		}

		private fun pendingFleet(action: JsonObject): List<Ship>? {
			if (ViewJson.string(action, "type") != "place") return null
			return ViewJson.array(action, "ships")?.mapNotNull(::ship)
		}

		private fun cellsOf(ships: List<Ship>): BooleanArray = BooleanArray(CELLS).also { cells ->
			for (ship in ships) for (covered in ship.cells()) cells[covered] = true
		}
	}
}

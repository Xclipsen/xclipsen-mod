package de.xclipsen.ircbridge.minigame.games.battleship.logic

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.GameOutcome
import de.xclipsen.ircbridge.minigame.core.GameRules
import de.xclipsen.ircbridge.minigame.core.booleanOrNull
import de.xclipsen.ircbridge.minigame.core.hasExactKeys
import de.xclipsen.ircbridge.minigame.core.intOrNull
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.core.stringOrNull
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.CELLS
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.FLEET
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.SIZE
import kotlin.random.Random

/**
 * Battleship with hidden fleets, mirrored by the backend engine `games/battleship.js`. Both seats place
 * their fleet at the same time (setup), then fire in turns (battle); a hit lets the shooter fire again.
 */
object BattleshipRules : GameRules<BattleshipState, BattleshipAction> {
	override val id: String = "battleship"

	private const val MAX_SHIPS_IN_ACTION = 10

	private data class ShipStatus(val ship: Ship, val sunk: Boolean)

	override fun normalizeOptions(raw: JsonObject?): JsonObject? = if (raw == null || raw.size() == 0) JsonObject() else null

	override fun initialState(options: JsonObject, startingSeat: Int, random: Random): BattleshipState =
		BattleshipState(startingSeat, BattleshipPhase.SETUP, startingSeat, listOf(null, null), listOf(emptyList(), emptyList()), null)

	override fun actors(state: BattleshipState): List<Int> = when {
		state.phase == BattleshipPhase.SETUP -> (0..1).filter { state.fleets[it] == null }
		loser(state) != null -> emptyList()
		else -> listOf(state.turn)
	}

	override fun legalActions(state: BattleshipState, seat: Int): List<BattleshipAction>? {
		if (seat !in actors(state)) return emptyList()
		if (state.phase == BattleshipPhase.SETUP) return null
		return (0 until CELLS).filterNot { state.hasFiredAt(seat, it) }.map { BattleshipAction.Fire(it % SIZE, it / SIZE) }
	}

	override fun randomAction(state: BattleshipState, seat: Int, random: Random): BattleshipAction? {
		if (seat !in actors(state)) return null
		if (state.phase == BattleshipPhase.SETUP) return BattleshipAction.Place(randomFleet(random))
		return legalActions(state, seat)?.randomOrNull(random)
	}

	/** A uniformly placed fleet per ship; touching ships are allowed. */
	fun randomFleet(random: Random): List<Ship> {
		// A dead end is practically impossible with 17 of 100 cells used; restarting keeps every step uniform.
		while (true) {
			val occupied = BooleanArray(CELLS)
			val ships = ArrayList<Ship>(FLEET.size)
			for (length in FLEET) {
				val options = BattleshipBoard.placements(length).filter { ship -> ship.cells().none { occupied[it] } }
				if (options.isEmpty()) break
				val ship = options[random.nextInt(options.size)]
				ship.cells().forEach { occupied[it] = true }
				ships += ship
			}
			if (ships.size == FLEET.size) return ships
		}
	}

	override fun validate(state: BattleshipState, seat: Int, action: BattleshipAction): String? {
		if (loser(state) != null) return GameErrors.GAME_OVER
		if (seat !in actors(state)) return GameErrors.NOT_YOUR_TURN
		return when (action) {
			is BattleshipAction.Place -> when {
				action.ships.size > MAX_SHIPS_IN_ACTION || !action.ships.all(::isWellFormed) -> GameErrors.INVALID_ACTION
				state.phase != BattleshipPhase.SETUP || !isValidFleet(action.ships) -> GameErrors.ILLEGAL_MOVE
				else -> null
			}
			is BattleshipAction.Fire -> when {
				action.x !in 0 until SIZE || action.y !in 0 until SIZE -> GameErrors.INVALID_ACTION
				state.phase != BattleshipPhase.BATTLE || state.hasFiredAt(seat, BattleshipBoard.cell(action.x, action.y)) -> GameErrors.ILLEGAL_MOVE
				else -> null
			}
		}
	}

	private fun isWellFormed(ship: Ship): Boolean = ship.x in 0 until SIZE && ship.y in 0 until SIZE && ship.length in 1..SIZE

	/** Exactly the fleet (order irrelevant), inside the board, no overlap; touching is allowed. */
	fun isValidFleet(ships: List<Ship>): Boolean {
		// The UI calls this directly, so off-board origins must not reach the cell lookups below.
		if (!ships.all(::isWellFormed) || ships.map(Ship::length).sortedDescending() != FLEET) return false
		val occupied = BooleanArray(CELLS)
		for (ship in ships) {
			if (!ship.fitsOnBoard()) return false
			for (cell in ship.cells()) {
				if (occupied[cell]) return false
				occupied[cell] = true
			}
		}
		return true
	}

	override fun apply(state: BattleshipState, seat: Int, action: BattleshipAction): BattleshipState = when (action) {
		is BattleshipAction.Place -> {
			val fleets = state.fleets.toMutableList().also { it[seat] = action.ships.sortedWith(Ship.ORDER) }
			val ready = fleets.all { it != null }
			state.copy(
				fleets = fleets,
				phase = if (ready) BattleshipPhase.BATTLE else BattleshipPhase.SETUP,
				turn = if (ready) state.startingSeat else state.turn,
			)
		}
		is BattleshipAction.Fire -> {
			val ship = state.fleets[1 - seat]!!.firstOrNull { it.covers(action.x, action.y) }
			val cell = BattleshipBoard.cell(action.x, action.y)
			val sunk = ship != null && ship.cells().all { it == cell || state.hasFiredAt(seat, it) }
			val shots = state.shots.toMutableList().also { it[seat] = it[seat] + Shot(action.x, action.y, ship != null) }
			state.copy(
				shots = shots,
				turn = if (ship != null) seat else 1 - seat,
				lastShot = LastShot(seat, action.x, action.y, ship != null, sunk),
			)
		}
	}

	/** The seat whose whole fleet is sunk, or null while both fleets float. */
	private fun loser(state: BattleshipState): Int? {
		if (state.phase != BattleshipPhase.BATTLE) return null
		// A cell can only be shot once, so a fleet is gone when the opponent has as many hits as it has cells.
		return (0..1).firstOrNull { state.hitCount(1 - it) == BattleshipBoard.FLEET_CELLS }
	}

	override fun outcome(state: BattleshipState): GameOutcome? {
		val loser = loser(state) ?: return null
		// The game is over, so both fleets are revealed for the result screen.
		val fleets = (0..1).map { seat -> fleetStatus(state, seat).map { shipJson(it.ship, it.sunk) } }
		return GameOutcome(1 - loser, false, "win", jsonObjectOf("fleets" to fleets))
	}

	private fun fleetStatus(state: BattleshipState, seat: Int): List<ShipStatus> =
		state.fleets[seat].orEmpty().map { ship -> ShipStatus(ship, ship.cells().all { state.hasFiredAt(1 - seat, it) }) }

	/** Seat 0/1 sees its own fleet and only the sunk enemy ships; a spectator sees seat 0's side without unsunk ships. */
	override fun view(state: BattleshipState, seat: Int?): JsonObject {
		val spectator = seat != 0 && seat != 1
		val side = if (spectator) 0 else seat
		val running = state.phase == BattleshipPhase.BATTLE && loser(state) == null
		return jsonObjectOf(
			"turn" to if (running) state.turn else null,
			"phase" to state.phase.wire,
			"ready" to state.fleets.map { it != null },
			"fleet" to FLEET,
			"own" to jsonObjectOf(
				"ships" to fleetStatus(state, side).filter { !spectator || it.sunk }.map { shipJson(it.ship, it.sunk) },
				"shots" to state.shots[1 - side].map(::shotJson),
			),
			"enemy" to jsonObjectOf(
				"shots" to state.shots[side].map(::shotJson),
				"sunk" to fleetStatus(state, 1 - side).filter { it.sunk }.map { shipJson(it.ship, null) },
			),
			"lastShot" to state.lastShot?.let { jsonObjectOf("seat" to it.seat, "x" to it.x, "y" to it.y, "hit" to it.hit, "sunk" to it.sunk) },
		)
	}

	private fun shipJson(ship: Ship, sunk: Boolean?): JsonObject = jsonObjectOf(
		"x" to ship.x,
		"y" to ship.y,
		"length" to ship.length,
		"horizontal" to ship.horizontal,
	).also { json -> sunk?.let { json.addProperty("sunk", it) } }

	private fun shotJson(shot: Shot): List<Any> = listOf(shot.x, shot.y, shot.hit)

	override fun encode(state: BattleshipState): String = listOf(
		"battleship",
		"start=${state.startingSeat}",
		"phase=${state.phase.wire}",
		"turn=${state.turn}",
		"fleet0=${encodeFleet(state.fleets[0])}",
		"fleet1=${encodeFleet(state.fleets[1])}",
		"shots0=${encodeShots(state.shots[0])}",
		"shots1=${encodeShots(state.shots[1])}",
		"last=${encodeLastShot(state.lastShot)}",
	).joinToString(";")

	private fun encodeFleet(fleet: List<Ship>?): String =
		fleet?.joinToString(",") { "${it.x}${it.y}${if (it.horizontal) 'h' else 'v'}${it.length}" } ?: "-"

	private fun encodeShots(shots: List<Shot>): String =
		if (shots.isEmpty()) "-" else shots.joinToString(",") { "${it.x}${it.y}${if (it.hit) 'h' else 'm'}" }

	private fun encodeLastShot(shot: LastShot?): String =
		shot?.let { "${it.seat}:${it.x}${it.y}${if (it.hit) 'h' else 'm'}:${if (it.sunk) 's' else '-'}" } ?: "-"

	override fun decode(encoded: String): BattleshipState {
		require(encoded.startsWith("battleship;")) { "Not a Battleship state: $encoded" }
		val fields = encoded.split(';').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
		val phase = BattleshipPhase.entries.first { it.wire == fields.getValue("phase") }
		return BattleshipState(
			startingSeat = fields.getValue("start").toInt(),
			phase = phase,
			turn = fields.getValue("turn").toInt(),
			fleets = listOf(decodeFleet(fields.getValue("fleet0")), decodeFleet(fields.getValue("fleet1"))),
			shots = listOf(decodeShots(fields.getValue("shots0")), decodeShots(fields.getValue("shots1"))),
			lastShot = decodeLastShot(fields.getValue("last")),
		)
	}

	private fun decodeFleet(text: String): List<Ship>? = if (text == "-") null else text.split(',').map {
		Ship(it[0].digitToInt(), it[1].digitToInt(), it.substring(3).toInt(), it[2] == 'h')
	}

	private fun decodeShots(text: String): List<Shot> = if (text == "-") emptyList() else text.split(',').map {
		Shot(it[0].digitToInt(), it[1].digitToInt(), it[2] == 'h')
	}

	private fun decodeLastShot(text: String): LastShot? {
		if (text == "-") return null
		val (seat, shot, sunk) = text.split(':')
		return LastShot(seat.toInt(), shot[0].digitToInt(), shot[1].digitToInt(), shot[2] == 'h', sunk == "s")
	}

	override fun actionToJson(action: BattleshipAction): JsonObject = when (action) {
		is BattleshipAction.Place -> jsonObjectOf("type" to "place", "ships" to action.ships.map { shipJson(it, null) })
		is BattleshipAction.Fire -> jsonObjectOf("type" to "fire", "x" to action.x, "y" to action.y)
	}

	override fun actionFromJson(json: JsonObject): BattleshipAction? = when (json.stringOrNull("type")) {
		"fire" -> {
			val x = json.intOrNull("x")
			val y = json.intOrNull("y")
			if (json.hasExactKeys("type", "x", "y") && x != null && y != null && x in 0 until SIZE && y in 0 until SIZE) BattleshipAction.Fire(x, y) else null
		}
		"place" -> json.get("ships")
			?.takeIf { json.hasExactKeys("type", "ships") && it.isJsonArray && it.asJsonArray.size() <= MAX_SHIPS_IN_ACTION }
			?.asJsonArray
			?.map { element -> (if (element.isJsonObject) shipFromJson(element.asJsonObject) else null) ?: return null }
			?.let(BattleshipAction::Place)
		else -> null
	}

	private fun shipFromJson(json: JsonObject): Ship? {
		if (!json.hasExactKeys("x", "y", "length", "horizontal")) return null
		val ship = Ship(
			json.intOrNull("x") ?: return null,
			json.intOrNull("y") ?: return null,
			json.intOrNull("length") ?: return null,
			json.booleanOrNull("horizontal") ?: return null,
		)
		return ship.takeIf(::isWellFormed)
	}
}

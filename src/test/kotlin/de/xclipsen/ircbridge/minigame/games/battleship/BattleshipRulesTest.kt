package de.xclipsen.ircbridge.minigame.games.battleship

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.check
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipAction
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipPhase
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipRules
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipState
import de.xclipsen.ircbridge.minigame.games.battleship.logic.Ship
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BattleshipRulesTest {
	private val fleetA = listOf(Ship(0, 0, 5, true), Ship(0, 2, 4, true), Ship(0, 4, 3, true), Ship(0, 6, 3, true), Ship(0, 8, 2, true))
	private val fleetB = listOf(Ship(9, 0, 5, false), Ship(7, 0, 4, false), Ship(5, 5, 3, false), Ship(3, 7, 3, false), Ship(1, 8, 2, false))

	private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

	private fun play(state: BattleshipState, seat: Int, action: BattleshipAction): BattleshipState {
		assertNull(BattleshipRules.validate(state, seat, action), "rejected $action")
		return BattleshipRules.apply(state, seat, action)
	}

	private fun battle(startingSeat: Int = 0, fleet0: List<Ship> = fleetA): BattleshipState {
		val setup = BattleshipRules.initialState(JsonObject(), startingSeat, Random(1))
		return play(play(setup, 0, BattleshipAction.Place(fleet0)), 1, BattleshipAction.Place(fleetB))
	}

	@Test
	fun parsesOnlyWellFormedActions() {
		val setup = BattleshipRules.initialState(JsonObject(), 0, Random(1))
		val ship = """{"x":0,"y":0,"length":5,"horizontal":true}"""
		assertEquals(BattleshipAction.Fire(3, 9), BattleshipRules.actionFromJson(json("""{"type":"fire","x":3,"y":9}""")))
		assertNull(BattleshipRules.actionFromJson(json("""{"type":"fire","x":3,"y":10}""")))
		assertNull(BattleshipRules.actionFromJson(json("""{"type":"fire","x":3,"y":1,"z":0}""")))
		assertNull(BattleshipRules.actionFromJson(json("""{"type":"fire","x":"3","y":1}""")))
		assertNull(BattleshipRules.actionFromJson(json("""{"type":"place","ships":[${List(11) { ship }.joinToString(",")}]}""")))
		assertNull(BattleshipRules.actionFromJson(json("""{"type":"place","ships":[{"x":0,"y":0,"length":5,"horizontal":1}]}""")))
		assertNull(BattleshipRules.actionFromJson(json("""{"type":"place","ships":[{"x":0,"y":0,"length":0,"horizontal":true}]}""")))
		assertNull(BattleshipRules.actionFromJson(json("""{"type":"place","ships":[5]}""")))
		assertNull(BattleshipRules.actionFromJson(json("""{"type":"place","ships":{}}""")))
		assertNull(BattleshipRules.actionFromJson(json("""{"type":"sink","x":1,"y":1}""")))
		assertEquals(GameErrors.ILLEGAL_MOVE, BattleshipRules.check(setup, 0, json("""{"type":"place","ships":[$ship]}""")))
		assertEquals(GameErrors.ILLEGAL_MOVE, BattleshipRules.check(setup, 0, json("""{"type":"fire","x":0,"y":0}""")))
		assertEquals(GameErrors.INVALID_ACTION, BattleshipRules.check(setup, 0, json("""{"bogus":1}""")))
	}

	@Test
	fun rejectsInvalidFleets() {
		val setup = BattleshipRules.initialState(JsonObject(), 0, Random(1))
		fun replaced(index: Int, ship: Ship) = BattleshipAction.Place(fleetA.mapIndexed { position, original -> if (position == index) ship else original })
		assertEquals(GameErrors.ILLEGAL_MOVE, BattleshipRules.validate(setup, 0, BattleshipAction.Place(fleetA.drop(1))))
		assertEquals(GameErrors.ILLEGAL_MOVE, BattleshipRules.validate(setup, 0, replaced(0, Ship(6, 0, 5, true))))
		assertEquals(GameErrors.ILLEGAL_MOVE, BattleshipRules.validate(setup, 0, replaced(1, Ship(4, 0, 4, false))))
		assertEquals(GameErrors.ILLEGAL_MOVE, BattleshipRules.validate(setup, 0, replaced(4, Ship(0, 8, 3, true))))
		assertEquals(GameErrors.INVALID_ACTION, BattleshipRules.validate(setup, 0, replaced(0, Ship(10, 0, 5, true))))
		assertNull(BattleshipRules.validate(setup, 0, BattleshipAction.Place(fleetA.reversed())))
		assertNull(BattleshipRules.validate(setup, 0, replaced(0, Ship(9, 5, 5, false))))
		// The UI's direct check must reject off-board origins instead of indexing outside the board.
		assertTrue(BattleshipRules.isValidFleet(fleetA))
		assertFalse(BattleshipRules.isValidFleet(fleetA.mapIndexed { index, ship -> if (index == 0) Ship(-1, 9, 5, true) else ship }))
		assertFalse(BattleshipRules.isValidFleet(fleetA.mapIndexed { index, ship -> if (index == 4) Ship(3, -1, 2, false) else ship }))
	}

	@Test
	fun hitsKeepTheTurnAndMissesPassIt() {
		var state = battle(startingSeat = 1)
		assertEquals(listOf(1), BattleshipRules.actors(state))
		state = play(state, 1, BattleshipAction.Fire(0, 8))
		state = play(state, 1, BattleshipAction.Fire(1, 8))
		assertEquals(true, state.lastShot?.sunk)
		state = play(state, 1, BattleshipAction.Fire(5, 5))
		assertEquals(listOf(0), BattleshipRules.actors(state))
		assertEquals(GameErrors.NOT_YOUR_TURN, BattleshipRules.validate(state, 1, BattleshipAction.Fire(6, 6)))
		assertEquals(
			"battleship;start=1;phase=battle;turn=0;fleet0=00h5,02h4,04h3,06h3,08h2;fleet1=90v5,70v4,55v3,37v3,18v2;shots0=-;shots1=08h,18h,55m;last=1:55m:-",
			BattleshipRules.encode(state),
		)
		assertEquals(state, BattleshipRules.decode(BattleshipRules.encode(state)))
	}

	@Test
	fun sinkingEveryShipWinsAndRevealsBothFleets() {
		var state = battle(startingSeat = 0)
		for (ship in fleetB) for (cell in ship.cells()) state = play(state, 0, BattleshipAction.Fire(cell % 10, cell / 10))
		val outcome = assertNotNull(BattleshipRules.outcome(state))
		assertEquals(0, outcome.winnerSeat)
		assertEquals(emptyList(), BattleshipRules.actors(state))
		assertEquals(GameErrors.GAME_OVER, BattleshipRules.validate(state, 1, BattleshipAction.Fire(0, 0)))
		val fleets = outcome.highlight!!.asJsonObject.getAsJsonArray("fleets")
		assertEquals("""{"horizontal":true,"length":5,"sunk":false,"x":0,"y":0}""", CanonicalJson.stringify(fleets[0].asJsonArray[0]))
		assertTrue(fleets[1].asJsonArray.all { it.asJsonObject.get("sunk").asBoolean })
	}

	@Test
	fun viewsDependOnlyOnVisibleInformation() {
		// Same public history, different unhit ships of seat 0: seat 1 and spectators must not tell them apart.
		val fleetC = listOf(Ship(0, 0, 5, true), Ship(5, 2, 4, false), Ship(2, 4, 3, false), Ship(8, 6, 3, false), Ship(0, 8, 2, true))
		val shots = listOf(1 to BattleshipAction.Fire(0, 0), 1 to BattleshipAction.Fire(0, 8), 1 to BattleshipAction.Fire(1, 8), 1 to BattleshipAction.Fire(6, 9))
		fun run(fleet: List<Ship>): Pair<BattleshipState, List<String>> {
			var state = battle(startingSeat = 1, fleet0 = fleet)
			val views = mutableListOf<String>()
			for ((seat, action) in shots) {
				state = play(state, seat, action)
				views += CanonicalJson.stringify(BattleshipRules.view(state, 1))
				views += CanonicalJson.stringify(BattleshipRules.view(state, null))
			}
			return state to views
		}
		val (stateA, viewsA) = run(fleetA)
		val (stateC, viewsC) = run(fleetC)
		assertNotEquals(BattleshipRules.encode(stateA), BattleshipRules.encode(stateC))
		assertEquals(viewsA, viewsC)
		val spectator = BattleshipRules.view(stateA, null)
		assertEquals("""[{"horizontal":true,"length":2,"sunk":true,"x":0,"y":8}]""", CanonicalJson.stringify(spectator.getAsJsonObject("own").get("ships")))
		assertEquals(5, BattleshipRules.view(stateA, 0).getAsJsonObject("own").getAsJsonArray("ships").size())
	}

	@Test
	fun setupIsSimultaneousAndRandomFleetsAreValid() {
		val setup = BattleshipRules.initialState(JsonObject(), 1, Random(3))
		assertEquals(listOf(0, 1), BattleshipRules.actors(setup))
		assertNull(BattleshipRules.legalActions(setup, 0))
		val random = Random(5)
		repeat(200) { assertTrue(BattleshipRules.isValidFleet(BattleshipRules.randomFleet(random))) }
		val placed = play(setup, 1, BattleshipAction.Place(fleetB))
		assertEquals(listOf(0), BattleshipRules.actors(placed))
		assertEquals(BattleshipPhase.SETUP, placed.phase)
		assertNull(BattleshipRules.randomAction(placed, 1, random))
		assertEquals(emptyList(), BattleshipRules.legalActions(placed, 1))
	}
}

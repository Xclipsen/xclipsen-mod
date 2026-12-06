package de.xclipsen.ircbridge.minigame.games.reversi

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.GameOutcome
import de.xclipsen.ircbridge.minigame.core.check
import de.xclipsen.ircbridge.minigame.games.reversi.ReversiPositions.LAST_MOVE_DRAW
import de.xclipsen.ircbridge.minigame.games.reversi.ReversiPositions.PASS_THEN_WIPEOUT
import de.xclipsen.ircbridge.minigame.games.reversi.ReversiPositions.initial
import de.xclipsen.ircbridge.minigame.games.reversi.ReversiPositions.of
import de.xclipsen.ircbridge.minigame.games.reversi.ReversiPositions.play
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiAction
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiRules
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Same scenarios as the backend's reversi.test.js. */
class ReversiRulesTest {
	private val rules = ReversiRules

	private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

	private fun legalCells(state: ReversiState, seat: Int): List<Int> = rules.legalActions(state, seat).map { it.cell }

	private fun view(state: ReversiState, seat: Int? = null): String = CanonicalJson.stringify(rules.view(state, seat))

	private fun flippedCells(state: ReversiState): List<Int> = (0 until 64).filter { state.flipped and (1L shl it) != 0L }

	@Test
	fun startsWithTheCentreDiscsAndTheStartingSeatToMove() {
		for (startingSeat in 0..1) {
			val state = initial(startingSeat)
			assertEquals(listOf(startingSeat), rules.actors(state))
			assertEquals(listOf(1, 0, 0, 1), listOf(27, 28, 35, 36).map(state::cell))
			assertEquals(4, (0 until 64).count { state.cell(it) != -1 })
		}
		assertEquals(listOf(19, 26, 37, 44), legalCells(initial(0), 0))
		assertEquals(listOf(20, 29, 34, 43), legalCells(initial(1), 1))
	}

	@Test
	fun flipsEveryBracketedLineAndHandsTheTurnOver() {
		val first = play(initial(0), 19)
		assertEquals(listOf(27), flippedCells(first))
		assertEquals(19, first.lastMove)
		assertEquals(listOf(1), rules.actors(first))

		val crowded = of("........", "........", "....0...", "...011..", "..01.111", "...11...", "..0.1...", "....0...", turn = 0)
		val after = play(crowded, 36)
		// N, W, SW and S lines are bracketed; E runs into the edge, NE into an empty cell, NW starts with an own disc.
		assertEquals(listOf(28, 35, 43, 44, 52), flippedCells(after))
		for (cell in listOf(28, 35, 36, 43, 44, 52)) assertEquals(0, after.cell(cell))
		for (cell in listOf(29, 37, 38, 39)) assertEquals(1, after.cell(cell))
		assertEquals(1, after.turn)
	}

	@Test
	fun passesAutomaticallyAndEndsWhenNobodyCanMove() {
		assertEquals(listOf(2, 61), legalCells(PASS_THEN_WIPEOUT, 0))
		val passed = play(PASS_THEN_WIPEOUT, 2)
		assertNull(rules.outcome(passed))
		assertEquals(listOf(0), rules.actors(passed))
		assertEquals(1, rules.passedSeat(passed))
		assertEquals(
			"""{"board":${boardJson(passed)},"counts":[4,1],"flipped":[1],"lastMove":2,"legal":[61],"passed":1,"turn":0}""",
			view(passed),
		)
		assertEquals(GameErrors.NOT_YOUR_TURN, rules.check(passed, 1, json("""{"cell":61}""")))

		val finished = play(passed, 61)
		assertEquals(GameOutcome(0, false, "win", null), rules.outcome(finished))
		assertEquals(emptyList(), rules.actors(finished))
		assertEquals(emptyList(), rules.legalActions(finished, 0))
		assertEquals(emptyList(), rules.legalActions(finished, 1))
		assertEquals(
			"""{"board":${boardJson(finished)},"counts":[6,0],"flipped":[62],"lastMove":61,"legal":[],"passed":null,"turn":null}""",
			view(finished),
		)
	}

	@Test
	fun aFullBoardWithEqualDiscsIsADraw() {
		assertEquals(listOf(63), legalCells(LAST_MOVE_DRAW, 0))
		val drawn = play(LAST_MOVE_DRAW, 63)
		assertEquals(listOf(62), flippedCells(drawn))
		assertEquals(GameOutcome(null, true, "draw", null), rules.outcome(drawn))
		assertEquals(emptyList(), rules.actors(drawn))
	}

	@Test
	fun validatesActionsInTheDocumentedOrder() {
		val state = initial(0)
		assertEquals(GameErrors.NOT_YOUR_TURN, rules.check(state, 1, json("""{"cell":20}""")))
		assertEquals(GameErrors.NOT_YOUR_TURN, rules.check(state, 1, json("""{"bogus":1}""")))
		for (text in listOf("""{"cell":64}""", """{"cell":-1}""", """{"cell":1.5}""", """{"cell":"19"}""", """{"cell":19,"extra":true}""", "{}", """{"column":19}""")) {
			assertEquals(GameErrors.INVALID_ACTION, rules.check(state, 0, json(text)), text)
		}
		assertEquals(GameErrors.INVALID_ACTION, rules.validate(state, 0, ReversiAction(64)))
		assertEquals(GameErrors.ILLEGAL_MOVE, rules.check(state, 0, json("""{"cell":27}""")), "occupied cell")
		assertEquals(GameErrors.ILLEGAL_MOVE, rules.check(state, 0, json("""{"cell":0}""")), "empty cell without flips")
		assertEquals(GameErrors.ILLEGAL_MOVE, rules.check(state, 0, json("""{"cell":20}""")), "move of the other seat")
		assertNull(rules.check(state, 0, json("""{"cell":19}""")))
		val finished = play(PASS_THEN_WIPEOUT, 2, 61)
		assertEquals(GameErrors.GAME_OVER, rules.check(finished, 1, json("""{"cell":3}""")))
		assertEquals(GameErrors.GAME_OVER, rules.check(finished, 0, json("""{"bogus":1}""")))
	}

	@Test
	fun hasNoOptions() {
		assertEquals(JsonObject(), rules.normalizeOptions(null))
		assertEquals(JsonObject(), rules.normalizeOptions(JsonObject()))
		assertNull(rules.normalizeOptions(json("""{"size":6}""")))
	}

	@Test
	fun viewsAreIdenticalForEverySeat() {
		val state = play(initial(1), 20, 19)
		val view = rules.view(state, 0)
		assertEquals(setOf("board", "counts", "flipped", "lastMove", "legal", "passed", "turn"), view.keySet())
		assertEquals(view(state, 0), view(state, 1))
		assertEquals(view(state, 0), view(state, null))
		assertEquals(1, view.get("turn").asInt)
		assertEquals(19, view.get("lastMove").asInt)
		assertEquals("[27]", CanonicalJson.stringify(view.get("flipped")))
		assertEquals("[3,3]", CanonicalJson.stringify(view.get("counts")))
		assertEquals(CanonicalJson.stringify(JsonArray().apply { legalCells(state, 1).forEach(::add) }), CanonicalJson.stringify(view.get("legal")))
	}

	@Test
	fun encodesLikeTheBackendAndDecodesLosslessly() {
		val board = ".".repeat(27) + "10" + ".".repeat(6) + "01" + ".".repeat(27)
		assertEquals("reversi;start=1;turn=1;last=-;flipped=-;board=$board", rules.encode(initial(1)))
		val after = play(initial(0), 19)
		assertEquals("reversi;start=0;turn=1;last=19;flipped=27;board=" + ".".repeat(19) + "0" + ".".repeat(7) + "00" + ".".repeat(6) + "01" + ".".repeat(27), rules.encode(after))
		for (state in listOf(initial(0), after, play(LAST_MOVE_DRAW, 63), play(of("........", "........", "....0...", "...011..", "..01.111", "...11...", "..0.1...", "....0...", turn = 0), 36))) {
			assertEquals(state, rules.decode(rules.encode(state)))
		}
	}

	@Test
	fun legalActionsValidateAndAreOnlyOfferedToTheSeatToMove() {
		for (state in ReversiPositions.random(100, seed = 9)) {
			val seat = state.turn
			assertEquals(emptyList(), rules.legalActions(state, 1 - seat))
			val legal = legalCells(state, seat).toSet()
			assertTrue(legal.isNotEmpty())
			for (cell in 0 until 64) {
				val error = rules.validate(state, seat, ReversiAction(cell))
				if (cell in legal) assertNull(error) else assertEquals(GameErrors.ILLEGAL_MOVE, error)
			}
		}
	}

	private fun boardJson(state: ReversiState): String = (0 until 64).joinToString(",", "[", "]") { state.cell(it).toString() }
}

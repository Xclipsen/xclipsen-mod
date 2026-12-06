package de.xclipsen.ircbridge.minigame.games.checkers

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.GameOutcome
import de.xclipsen.ircbridge.minigame.core.check
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.KING0
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.KING1
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.MAN0
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.MAN1
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.custom
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.sq
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersAction
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersRules
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersSearch
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersState
import de.xclipsen.ircbridge.minigame.games.checkers.logic.SearchMove
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Positions and expectations mirror `checkers.test.js` in the backend: the random fixture rarely reaches them. */
class CheckersRulesTest {
	private fun paths(state: CheckersState): List<List<Int>> = CheckersRules.legalActions(state, state.turn).map { it.path }

	private fun move(state: CheckersState, vararg path: Int): CheckersState {
		val action = CheckersAction(path.toList())
		assertNull(CheckersRules.validate(state, state.turn, action), "path ${action.path} rejected")
		return CheckersRules.apply(state, state.turn, action)
	}

	@Test
	fun startsWithTwelveMenPerSeatAndTheStartingSeatMoves() {
		val second = CheckersRules.initialState(JsonObject(), 1, Random(1))
		assertEquals(listOf(1, 3, 5, 7, 8, 10, 12, 14, 17, 19, 21, 23), second.board.indices.filter { second.board[it] == MAN1 })
		assertEquals(listOf(40, 42, 44, 46, 49, 51, 53, 55, 56, 58, 60, 62), second.board.indices.filter { second.board[it] == MAN0 })
		assertEquals(listOf(1), CheckersRules.actors(second))
		assertEquals(listOf(listOf(17, 24), listOf(17, 26), listOf(19, 26), listOf(19, 28), listOf(21, 28), listOf(21, 30), listOf(23, 30)), paths(second))
		assertEquals(emptyList(), CheckersRules.legalActions(second, 0))
		val first = CheckersRules.initialState(JsonObject(), 0, Random(1))
		assertEquals(listOf(listOf(40, 33), listOf(42, 33), listOf(42, 35), listOf(44, 35), listOf(44, 37), listOf(46, 37), listOf(46, 39)), paths(first))
	}

	@Test
	fun capturesAreMandatoryAndMultiJumpsMustBeFinished() {
		val single = custom(mapOf(sq(5, 2) to MAN0, sq(4, 3) to MAN1, sq(6, 7) to MAN0, sq(0, 1) to MAN1))
		assertEquals(listOf(listOf(sq(5, 2), sq(3, 4))), paths(single))
		assertEquals(GameErrors.ILLEGAL_MOVE, CheckersRules.validate(single, 0, CheckersAction(listOf(sq(6, 7), sq(5, 6)))))
		val taken = move(single, sq(5, 2), sq(3, 4))
		assertEquals(CheckersRules.EMPTY, taken.board[sq(4, 3)])
		assertEquals(listOf(sq(5, 2), sq(3, 4)), taken.lastPath)

		val double = custom(mapOf(sq(6, 1) to MAN0, sq(5, 2) to MAN1, sq(3, 4) to MAN1, sq(0, 7) to MAN1), quietPlies = 7)
		assertEquals(listOf(listOf(sq(6, 1), sq(4, 3), sq(2, 5))), paths(double))
		assertEquals(GameErrors.ILLEGAL_MOVE, CheckersRules.validate(double, 0, CheckersAction(listOf(sq(6, 1), sq(4, 3)))))
		val after = move(double, sq(6, 1), sq(4, 3), sq(2, 5))
		assertEquals(listOf(sq(2, 5)), after.board.indices.filter { after.board[it] == MAN0 })
		assertEquals(0, after.quietPlies)
		assertEquals(listOf(1), CheckersRules.actors(after))

		// Any complete sequence may be chosen, not only the longest.
		val branching = custom(mapOf(sq(6, 3) to MAN0, sq(5, 2) to MAN1, sq(5, 4) to MAN1, sq(3, 6) to MAN1))
		assertEquals(listOf(listOf(sq(6, 3), sq(4, 1)), listOf(sq(6, 3), sq(4, 5), sq(2, 7))), paths(branching))
	}

	@Test
	fun menMoveForwardsAndKingsInAllDirections() {
		val pieces = mapOf(sq(3, 2) to MAN0, sq(4, 3) to MAN1, sq(0, 7) to MAN1)
		assertEquals(listOf(listOf(sq(3, 2), sq(2, 1)), listOf(sq(3, 2), sq(2, 3))), paths(custom(pieces)))
		assertEquals(listOf(listOf(sq(3, 2), sq(5, 4))), paths(custom(pieces + (sq(3, 2) to KING0))))
		assertEquals(
			listOf(listOf(sq(3, 2), sq(2, 1)), listOf(sq(3, 2), sq(2, 3)), listOf(sq(3, 2), sq(4, 1)), listOf(sq(3, 2), sq(4, 3))),
			paths(custom(mapOf(sq(3, 2) to KING0, sq(0, 7) to MAN1))),
		)
	}

	@Test
	fun fortyQuietPliesAreADraw() {
		var state = custom(mapOf(sq(3, 2) to KING0, sq(0, 7) to KING1), quietPlies = 38)
		state = move(state, sq(3, 2), sq(4, 3))
		assertNull(CheckersRules.outcome(state))
		state = move(state, sq(0, 7), sq(1, 6))
		assertEquals(40, state.quietPlies)
		assertEquals(GameOutcome(null, true, "draw", null), CheckersRules.outcome(state))
		val view = CheckersRules.view(state, null)
		assertTrue(view.get("turn").isJsonNull)
		assertEquals(0, view.getAsJsonArray("legal").size())
	}

	@Test
	fun everySeatSeesTheSameCompleteView() {
		var state = CheckersRules.initialState(JsonObject(), 0, Random(1))
		state = move(state, 42, 35)
		state = move(state, 21, 28)
		val view = CheckersRules.view(state, 0)
		assertEquals(setOf("board", "lastPath", "legal", "quietPlies", "turn"), view.keySet())
		assertEquals("[[35,21]]", view.get("legal").toString())
		assertEquals("[21,28]", view.get("lastPath").toString())
		assertEquals(2, view.get("quietPlies").asInt)
		assertEquals(view, CheckersRules.view(state, 1))
		assertEquals(view, CheckersRules.view(state, null))
	}

	@Test
	fun kingCaptureLoopMayEndOnItsOrigin() {
		val state = custom(mapOf(42 to KING0, sq(4, 3) to MAN1, sq(2, 3) to MAN1, sq(2, 1) to MAN1, sq(4, 1) to MAN1))
		assertEquals(listOf(listOf(42, 24, 10, 28, 42), listOf(42, 28, 10, 24, 42)), state.paths)
		val after = CheckersRules.apply(state, 0, CheckersAction(listOf(42, 28, 10, 24, 42)))
		assertEquals(listOf(35, 19, 17, 33), CheckersRules.jumpedSquares(listOf(42, 28, 10, 24, 42)))
		assertEquals(KING0, after.board[42])
		assertEquals(1, after.board.count { it != CheckersRules.EMPTY })
		assertEquals(GameOutcome(0, false, "win", null), CheckersRules.outcome(after))
	}

	@Test
	fun crowningEndsTheMove() {
		val state = custom(mapOf(sq(2, 3) to MAN0, sq(1, 4) to MAN1, sq(1, 6) to MAN1), quietPlies = 9)
		assertEquals(listOf(listOf(sq(2, 3), sq(0, 5))), state.paths)
		val after = CheckersRules.apply(state, 0, CheckersAction(state.paths.single()))
		assertEquals(KING0, after.board[sq(0, 5)])
		assertEquals(MAN1, after.board[sq(1, 6)])
		assertEquals(0, after.quietPlies)
	}

	@Test
	fun blockedSideLosesBeforeTheQuietDraw() {
		val state = custom(mapOf(sq(1, 0) to MAN1, sq(2, 1) to MAN0, sq(3, 2) to MAN0), turn = 1, quietPlies = 40)
		assertEquals(GameOutcome(0, false, "win", null), CheckersRules.outcome(state))
		assertEquals(emptyList(), CheckersRules.actors(state))
		val drawn = custom(mapOf(sq(3, 2) to KING0, sq(0, 7) to MAN1), quietPlies = 40)
		assertEquals(GameOutcome(null, true, "draw", null), CheckersRules.outcome(drawn))
	}

	@Test
	fun parsesOnlyWellFormedActions() {
		val state = CheckersRules.initialState(JsonObject(), 0, Random(1))
		for (raw in listOf(
			"""{"path":[40,33],"x":1}""", """{"cell":40}""", """{"path":"40,33"}""", """{"path":[40]}""",
			"""{"path":[40,"33"]}""", """{"path":[40,33.5]}""", """{"path":[40,64]}""", """{"path":[-1,33]}""",
			"""{"path":[40,40,40,40,40,40,40,40,40,40,40,40,40,40]}""",
		)) {
			assertEquals(GameErrors.INVALID_ACTION, CheckersRules.check(state, 0, JsonParser.parseString(raw).asJsonObject), raw)
		}
		assertEquals(GameErrors.ILLEGAL_MOVE, CheckersRules.check(state, 0, JsonParser.parseString("""{"path":[40,32]}""").asJsonObject))
		assertEquals(GameErrors.NOT_YOUR_TURN, CheckersRules.check(state, 1, JsonParser.parseString("""{"path":[17,24]}""").asJsonObject))
		assertNull(CheckersRules.check(state, 0, JsonParser.parseString("""{"path":[40,33.0]}""").asJsonObject))
	}

	@Test
	fun encodeDecodeRoundTripsRandomPositions() {
		val random = Random(7)
		repeat(300) {
			val state = CheckersPositions.randomReachable(random)
			assertEquals(state, CheckersRules.decode(CheckersRules.encode(state)))
		}
	}

	@Test
	fun searchMoveGeneratorAgreesWithTheRules() {
		val random = Random(11)
		val search = CheckersSearch(AiBudget.unlimited(), tableBits = 1)
		repeat(3_000) { index ->
			val state = if (index % 2 == 0) CheckersPositions.randomReachable(random) else CheckersPositions.randomScattered(random)
			val fromRules = state.paths.map { SearchMove.of(state, it) }.toSet()
			val generated = search.generatedMoves(state)
			assertEquals(generated.size, generated.toSet().size, "duplicate search moves in ${CheckersRules.encode(state)}")
			assertEquals(fromRules, generated.toSet(), CheckersRules.encode(state))
		}
	}
}

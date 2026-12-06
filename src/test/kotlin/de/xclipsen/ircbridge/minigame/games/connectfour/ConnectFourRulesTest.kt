package de.xclipsen.ircbridge.minigame.games.connectfour

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.check
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourAction
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourRules
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Same scenarios as the backend's connectfour.test.js. */
class ConnectFourRulesTest {
	private fun play(vararg columns: Int, startingSeat: Int = 0): ConnectFourState {
		var state = ConnectFourRules.initialState(JsonObject(), startingSeat, Random(0))
		for (column in columns) {
			val action = ConnectFourAction(column)
			assertNull(ConnectFourRules.validate(state, state.turn, action), "column $column rejected")
			state = ConnectFourRules.apply(state, state.turn, action)
		}
		return state
	}

	private fun highlight(state: ConnectFourState): String = CanonicalJson.stringify(assertNotNull(ConnectFourRules.outcome(state)).highlight)

	private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

	@Test
	fun discsFallToTheLowestFreeRow() {
		val first = play(3, startingSeat = 1)
		assertEquals(1, first.board[38])
		assertEquals(38, first.lastMove)
		val second = ConnectFourRules.apply(first, 0, ConnectFourAction(3))
		assertEquals(0, second.board[31])
		assertEquals(31, second.lastMove)
		assertEquals(listOf(1), ConnectFourRules.actors(second))
	}

	@Test
	fun detectsWinsInEveryDirection() {
		val cases = mapOf(
			intArrayOf(0, 1, 0, 1, 0, 1, 0) to "[14,21,28,35]",
			intArrayOf(0, 0, 1, 1, 2, 2, 3) to "[35,36,37,38]",
			intArrayOf(0, 1, 1, 2, 2, 3, 2, 3, 3, 6, 3) to "[17,23,29,35]",
			intArrayOf(6, 5, 5, 4, 4, 3, 4, 3, 3, 0, 3) to "[17,25,33,41]",
		)
		for ((columns, cells) in cases) {
			val state = play(*columns)
			val outcome = assertNotNull(ConnectFourRules.outcome(state))
			assertEquals(0, outcome.winnerSeat)
			assertEquals("win", outcome.reason)
			assertEquals(cells, highlight(state))
			assertEquals(emptyList<Int>(), ConnectFourRules.actors(state))
			assertTrue(ConnectFourRules.view(state, 1).get("turn").isJsonNull)
		}
	}

	@Test
	fun highlightCoversEveryWinningLine() {
		assertEquals("[35,36,37,38,39]", highlight(play(0, 0, 1, 1, 3, 3, 4, 4, 2)))
		val crossing = play(5, 1, 2, 3, 6, 5, 0, 4, 4, 6, 6, 6, 1, 0, 2, 5, 0, 4, 1, 3, 4, 1, 5, 1, 6, 0, 1, 4, 6, 0, 5, 3, 5, 0, 4, 2)
		assertEquals(1, ConnectFourRules.outcome(crossing)?.winnerSeat)
		assertEquals("[7,15,23,24,25,26,31,39]", highlight(crossing))
	}

	@Test
	fun fullBoardIsADrawUnlessTheLastDiscWins() {
		val drawn = play(*DRAW_GAME)
		val draw = assertNotNull(ConnectFourRules.outcome(drawn))
		assertTrue(draw.draw)
		assertNull(draw.winnerSeat)
		assertNull(draw.highlight)
		val won = play(*WON_BY_LAST_DISC)
		assertTrue(won.board.none { it == -1 })
		assertEquals(1, ConnectFourRules.outcome(won)?.winnerSeat)
		assertEquals("[1,9,17,25]", highlight(won))
	}

	@Test
	fun fullColumnsAreIllegal() {
		val state = play(0, 0, 0, 0, 0, 0)
		assertNull(ConnectFourRules.outcome(state))
		assertEquals(listOf(1, 2, 3, 4, 5, 6), ConnectFourRules.legalActions(state, 0).map { it.column })
		assertEquals(GameErrors.ILLEGAL_MOVE, ConnectFourRules.check(state, 0, json("""{"column":0}""")))
	}

	@Test
	fun validatesInTheDocumentedOrder() {
		val state = play(3)
		assertEquals(GameErrors.NOT_YOUR_TURN, ConnectFourRules.check(state, 0, json("""{"column":0}""")))
		assertEquals(GameErrors.NOT_YOUR_TURN, ConnectFourRules.check(state, 0, json("""{"bogus":1}""")))
		for (malformed in listOf("""{"column":7}""", """{"column":-1}""", """{"column":1.5}""", """{"column":"1"}""", """{"column":1,"extra":true}""", "{}")) {
			assertEquals(GameErrors.INVALID_ACTION, ConnectFourRules.check(state, 1, json(malformed)), malformed)
		}
		assertNull(ConnectFourRules.check(state, 1, json("""{"column":3}""")))
		val finished = play(0, 1, 0, 1, 0, 1, 0)
		assertEquals(GameErrors.GAME_OVER, ConnectFourRules.check(finished, 1, json("""{"column":2}""")))
		assertEquals(GameErrors.GAME_OVER, ConnectFourRules.validate(finished, 1, ConnectFourAction(2)))
	}

	@Test
	fun hasNoOptions() {
		assertEquals(JsonObject(), ConnectFourRules.normalizeOptions(null))
		assertEquals(JsonObject(), ConnectFourRules.normalizeOptions(JsonObject()))
		assertNull(ConnectFourRules.normalizeOptions(json("""{"size":4}""")))
	}

	@Test
	fun viewIsTheSameForEverySeat() {
		val state = play(3, 3, 4)
		val view = ConnectFourRules.view(state, 0)
		assertEquals(setOf("turn", "width", "height", "board", "lastMove"), view.keySet())
		assertEquals(CanonicalJson.stringify(view), CanonicalJson.stringify(ConnectFourRules.view(state, 1)))
		assertEquals(CanonicalJson.stringify(view), CanonicalJson.stringify(ConnectFourRules.view(state, null)))
		assertEquals(1, view.get("turn").asInt)
		assertEquals(42, view.getAsJsonArray("board").size())
		assertEquals(39, view.get("lastMove").asInt)
	}

	@Test
	fun encodesAndDecodesLosslessly() {
		val empty = ConnectFourRules.initialState(JsonObject(), 1, Random(0))
		assertEquals("connectfour;start=1;turn=1;last=-;board=" + ".".repeat(42), ConnectFourRules.encode(empty))
		val state = play(3, 3)
		val encoded = ConnectFourRules.encode(state)
		assertEquals("connectfour;start=0;turn=0;last=31;board=" + ".".repeat(31) + "1" + ".".repeat(6) + "0...", encoded)
		assertEquals(state, ConnectFourRules.decode(encoded))
		assertEquals(empty, ConnectFourRules.decode(ConnectFourRules.encode(empty)))
	}

	@Test
	fun legalActionsOnlyForTheSeatToMove() {
		val state = play(2, 4)
		assertEquals(emptyList<ConnectFourAction>(), ConnectFourRules.legalActions(state, 1))
		val legal = ConnectFourRules.legalActions(state, 0)
		assertEquals(7, legal.size)
		legal.forEach { assertNull(ConnectFourRules.validate(state, 0, it)) }
	}

	private companion object {
		// Found by seeded random playouts: a full board without four in a row, and a game won by the 42nd disc.
		val DRAW_GAME = intArrayOf(5, 1, 0, 4, 3, 4, 1, 3, 3, 3, 3, 4, 2, 1, 5, 5, 2, 1, 4, 6, 6, 5, 3, 0, 2, 5, 1, 4, 1, 0, 4, 6, 0, 0, 5, 2, 0, 6, 2, 2, 6, 6)
		val WON_BY_LAST_DISC = intArrayOf(6, 6, 0, 6, 6, 3, 2, 5, 4, 0, 2, 2, 1, 4, 0, 1, 3, 0, 0, 0, 1, 4, 3, 4, 6, 3, 5, 2, 6, 5, 5, 5, 3, 2, 1, 5, 4, 3, 4, 1, 2, 1)
	}
}

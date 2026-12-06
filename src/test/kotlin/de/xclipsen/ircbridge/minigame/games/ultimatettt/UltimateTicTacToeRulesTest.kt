package de.xclipsen.ircbridge.minigame.games.ultimatettt

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.check
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToePosition
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeAction
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeRules
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Same scenarios as the backend's ultimatettt.test.js, plus a check that the AI's bitboards follow the rules. */
class UltimateTicTacToeRulesTest {
	private val rules = UltimateTicTacToeRules

	private fun play(vararg moves: Pair<Int, Int>, startingSeat: Int = 0): UltimateTicTacToeState {
		var state = rules.initialState(JsonObject(), startingSeat, Random(0))
		for ((board, cell) in moves) {
			val action = UltimateTicTacToeAction(board, cell)
			assertNull(rules.validate(state, state.turn, action), "move $board/$cell rejected")
			state = rules.apply(state, state.turn, action)
		}
		return state
	}

	/** A running state with the given small board contents and decided boards; seat 0 to move. */
	private fun position(
		boardCells: Map<Int, List<Int>> = emptyMap(),
		boards: Map<Int, Int> = emptyMap(),
		activeBoard: Int? = null,
		turn: Int = 0,
	): UltimateTicTacToeState {
		val cells = MutableList(81) { -1 }
		for ((board, values) in boardCells) values.forEachIndexed { cell, value -> cells[board * 9 + cell] = value }
		val decided = MutableList(9) { -1 }
		for ((board, value) in boards) decided[board] = value
		return UltimateTicTacToeState(cells, decided, turn, 0, activeBoard, null)
	}

	private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

	@Test
	fun theCellOfAMoveSendsTheOpponentToThatBoard() {
		val state = play(4 to 2)
		assertEquals(0, state.cells[38])
		assertEquals(2, state.activeBoard)
		assertEquals((0 until 9).map { UltimateTicTacToeAction(2, it) }, rules.legalActions(state, 1))
		assertEquals(GameErrors.ILLEGAL_MOVE, rules.validate(state, 1, UltimateTicTacToeAction(4, 0)))
	}

	@Test
	fun aWonBoardIsClosedAndSendingThereGivesAFreeChoice() {
		val state = play(0 to 0, 0 to 8, 8 to 4, 4 to 0, 0 to 1, 1 to 0, 0 to 2)
		assertEquals(0, state.boards[0])
		assertEquals(2, state.activeBoard)
		val free = rules.apply(state, 1, UltimateTicTacToeAction(2, 0))
		assertNull(free.activeBoard)
		val legal = rules.legalActions(free, 0)
		assertEquals(81 - 9 - 4, legal.size)
		assertTrue(legal.none { it.board == 0 })
		assertEquals(GameErrors.ILLEGAL_MOVE, rules.validate(free, 0, UltimateTicTacToeAction(0, 5)))
	}

	@Test
	fun aFullBoardWithoutALineIsDrawnAndSendingThereGivesAFreeChoice() {
		for (seat in 0..1) {
			val state = position(mapOf(5 to listOf(0, 1, 0, 1, 0, -1, 1, 0, 1)), activeBoard = 5, turn = seat)
			val next = rules.apply(state, seat, UltimateTicTacToeAction(5, 5))
			assertEquals(UltimateTicTacToeRules.DRAWN, next.boards[5])
			assertNull(next.activeBoard)
			assertEquals(72, rules.legalActions(next, 1 - seat).size)
		}
	}

	@Test
	fun threeBoardsInALineWinAndDrawnBoardsCountForNobody() {
		val won = position(boards = mapOf(2 to 1, 4 to 1, 6 to 1, 0 to 0, 8 to 0))
		val outcome = assertNotNull(rules.outcome(won))
		assertEquals(1, outcome.winnerSeat)
		assertEquals("[2,4,6]", CanonicalJson.stringify(outcome.highlight))
		assertEquals(emptyList(), rules.actors(won))
		assertTrue(rules.view(won.copy(activeBoard = 3), null).get("activeBoard").isJsonNull)
		assertNull(rules.outcome(position(boards = mapOf(0 to 0, 1 to 2, 2 to 0, 3 to 1, 5 to 1, 4 to 2))))
		val drawn = assertNotNull(rules.outcome(position(boards = mapOf(0 to 0, 1 to 1, 2 to 0, 3 to 0, 4 to 1, 5 to 1, 6 to 1, 7 to 0, 8 to 2))))
		assertTrue(drawn.draw)
		assertNull(drawn.winnerSeat)
	}

	@Test
	fun validatesJsonActionsInTheDocumentedOrder() {
		val state = play(4 to 2)
		assertEquals(GameErrors.NOT_YOUR_TURN, rules.check(state, 0, json("""{"board":2,"cell":0}""")))
		for (text in listOf("""{"board":9,"cell":0}""", """{"board":2,"cell":-1}""", """{"board":2,"cell":1.5}""", """{"board":"2","cell":0}""",
			"""{"board":2}""", """{"board":2,"cell":0,"extra":true}""", "{}")) {
			assertEquals(GameErrors.INVALID_ACTION, rules.check(state, 1, json(text)), text)
		}
		assertEquals(GameErrors.ILLEGAL_MOVE, rules.check(state, 1, json("""{"board":3,"cell":0}""")))
		assertNull(rules.check(state, 1, json("""{"board":2,"cell":0}""")))
		assertEquals(GameErrors.GAME_OVER, rules.check(position(boards = mapOf(0 to 0, 4 to 0, 8 to 0)), 1, json("{}")))
	}

	@Test
	fun legalActionsAreExactlyTheValidActions() {
		val random = Random(5)
		val every = (0 until UltimateTicTacToeRules.CELLS).map { UltimateTicTacToeAction(it / 9, it % 9) }
		repeat(30) { game ->
			var state = rules.initialState(JsonObject(), game % 2, random)
			while (rules.outcome(state) == null) {
				val legal = rules.legalActions(state, state.turn)
				assertEquals(every.filter { rules.validate(state, state.turn, it) == null }, legal, rules.encode(state))
				assertTrue(every.all { rules.validate(state, 1 - state.turn, it) == GameErrors.NOT_YOUR_TURN })
				state = rules.apply(state, state.turn, legal.random(random))
			}
		}
	}

	@Test
	fun encodesAndDecodesTheFullState() {
		val state = play(4 to 2, startingSeat = 1)
		val encoded = "ultimatettt;start=1;turn=0;active=2;last=38;boards=.........;cells=${".".repeat(38)}1${".".repeat(42)}"
		assertEquals(encoded, rules.encode(state))
		assertEquals(state, rules.decode(encoded))
		assertEquals("""["O","X"]""", CanonicalJson.stringify(rules.view(state, 0).get("marks")))
	}

	@Test
	fun bitboardPositionsFollowTheRules() {
		val random = Random(11)
		val moves = IntArray(81)
		repeat(100) {
			var state = rules.initialState(JsonObject(), random.nextInt(2), random)
			val position = UltimateTicTacToePosition.of(state)
			while (rules.outcome(state) == null) {
				val legal = rules.legalActions(state, state.turn).map { it.index }
				assertContentEquals(legal.toIntArray(), moves.copyOf(position.moves(moves)), rules.encode(state))
				assertEquals(legal.size, position.moveCount())
				assertEquals(legal[legal.size / 2], position.moveAt(legal.size / 2))
				val winningMoves = legal.filter { rules.outcome(rules.apply(state, state.turn, UltimateTicTacToeAction(it / 9, it % 9)))?.winnerSeat == state.turn }
				val winning = position.winningMove()
				assertEquals(winningMoves.isNotEmpty(), winning >= 0, rules.encode(state))
				if (winning >= 0) assertTrue(winning in winningMoves, "winning move $winning in ${rules.encode(state)}")
				val move = legal.random(random)
				state = rules.apply(state, state.turn, UltimateTicTacToeAction(move / 9, move % 9))
				position.play(move)
				assertSame(UltimateTicTacToePosition.of(state), position, rules.encode(state))
			}
		}
	}

	private fun assertSame(expected: UltimateTicTacToePosition, actual: UltimateTicTacToePosition, where: String) {
		assertContentEquals(expected.marks, actual.marks, where)
		assertContentEquals(expected.won, actual.won, where)
		assertEquals(expected.drawn, actual.drawn, where)
		assertEquals(expected.active, actual.active, where)
		assertEquals(expected.toMove, actual.toMove, where)
		assertEquals(expected.winner, actual.winner, where)
	}
}

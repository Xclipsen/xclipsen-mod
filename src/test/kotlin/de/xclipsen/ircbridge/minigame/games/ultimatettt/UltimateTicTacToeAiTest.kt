package de.xclipsen.ircbridge.minigame.games.ultimatettt

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToePosition
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeAction
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeAi
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeMcts
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeRules
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeSearch
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UltimateTicTacToeAiTest {
	private val rules = UltimateTicTacToeRules

	/** Unfinished positions reached by random play, 0 to 59 plies deep. */
	private fun randomPositions(count: Int, seed: Int): List<UltimateTicTacToeState> {
		val random = Random(seed)
		val positions = ArrayList<UltimateTicTacToeState>(count)
		while (positions.size < count) {
			var state = rules.initialState(JsonObject(), random.nextInt(2), random)
			repeat(random.nextInt(60)) {
				if (rules.outcome(state) == null) state = rules.apply(state, state.turn, rules.legalActions(state, state.turn).random(random))
			}
			if (rules.outcome(state) == null) positions += state
		}
		return positions
	}

	/**
	 * Seat 0 to move in board [activeBoard]. [owner] has won boards 0 and 1 and holds cells 0 and 1 of
	 * board 2, so whoever owns those wins the game by taking cell 2 of board 2.
	 */
	private fun threatPosition(owner: Int, activeBoard: Int?): UltimateTicTacToeState {
		val cells = MutableList(81) { -1 }
		for (cell in listOf(0, 1, 2, 9, 10, 11, 18, 19)) cells[cell] = owner
		for (cell in listOf(21, 22, 30, 31, 57, 58)) cells[cell] = 1 - owner
		val boards = MutableList(9) { -1 }.also {
			it[0] = owner
			it[1] = owner
		}
		return UltimateTicTacToeState(cells, boards, turn = 0, startingSeat = 0, activeBoard = activeBoard, lastMove = null)
	}

	private fun choose(state: UltimateTicTacToeState, difficulty: Difficulty, budget: AiBudget = AiBudget.of(difficulty), seed: Int = 1): UltimateTicTacToeAction =
		UltimateTicTacToeAi.chooseAction(state, state.turn, difficulty, Random(seed), budget)

	/** Plays one game and returns the winning seat (null for a draw). */
	private fun duel(difficulties: List<Difficulty>, budgets: List<Long>, startingSeat: Int, seed: Int): Int? {
		val random = Random(seed)
		var state = rules.initialState(JsonObject(), startingSeat, random)
		while (rules.outcome(state) == null) {
			val seat = state.turn
			val action = UltimateTicTacToeAi.chooseAction(state, seat, difficulties[seat], random, AiBudget.millis(budgets[seat]))
			assertNull(rules.validate(state, seat, action), "${difficulties[seat]} chose an illegal move")
			state = rules.apply(state, seat, action)
		}
		return rules.outcome(state)!!.winnerSeat
	}

	/** Wins of [strong] and [weak] over [games] games with alternating seats and starting seats. */
	private fun series(strong: Difficulty, strongBudget: Long, weak: Difficulty, games: Int): Pair<Int, Int> {
		var strongWins = 0
		var weakWins = 0
		repeat(games) { game ->
			val strongSeat = game / 2 % 2
			val difficulties = if (strongSeat == 0) listOf(strong, weak) else listOf(weak, strong)
			val budgets = if (strongSeat == 0) listOf(strongBudget, weak.budgetMillis) else listOf(weak.budgetMillis, strongBudget)
			when (duel(difficulties, budgets, startingSeat = game % 2, seed = 5_000 + game)) {
				strongSeat -> strongWins++
				1 - strongSeat -> weakWins++
			}
		}
		return strongWins to weakWins
	}

	@Test
	fun returnsLegalActionsInRandomPositions() {
		for (difficulty in Difficulty.entries) {
			val random = Random(difficulty.ordinal)
			for (state in randomPositions(200, seed = 100 + difficulty.ordinal)) {
				// A short budget keeps 600 decisions fast; legality does not depend on it.
				val budget = AiBudget.millis(minOf(difficulty.budgetMillis, 10L))
				val action = UltimateTicTacToeAi.chooseAction(state, state.turn, difficulty, random, budget)
				assertNull(rules.validate(state, state.turn, action), "$difficulty chose $action in ${rules.encode(state)}")
			}
		}
	}

	@Test
	fun takesAnImmediateWin() {
		for (activeBoard in listOf(2, null)) {
			val state = threatPosition(owner = 0, activeBoard = activeBoard)
			for (difficulty in listOf(Difficulty.NORMAL, Difficulty.HARD)) {
				assertEquals(UltimateTicTacToeAction(2, 2), choose(state, difficulty, AiBudget.millis(200L)), "$difficulty, active $activeBoard")
			}
		}
	}

	@Test
	fun neverSendsTheOpponentToAWinningBoard() {
		// Cell 2 sends the opponent to board 2, cells 0 and 1 to a decided board (free choice): both lose at once.
		val state = threatPosition(owner = 1, activeBoard = 4)
		for (difficulty in listOf(Difficulty.NORMAL, Difficulty.HARD)) {
			repeat(4) { seed ->
				val action = choose(state, difficulty, AiBudget.millis(200L), seed)
				assertTrue(action.board == 4 && action.cell >= 3, "$difficulty played $action")
			}
		}
	}

	@Test
	fun hardBeatsEasyClearly() {
		// Hard gets 30 ms instead of 1.2 s per move to keep the test fast; that is still ~10k playouts.
		val (hard, easy) = series(Difficulty.HARD, 30L, Difficulty.EASY, games = 16)
		assertTrue(hard + easy > 0 && hard * 10 >= (hard + easy) * 8, "Hard won $hard, Easy won $easy")
	}

	@Test
	fun normalBeatsEasyAndHardBeatsNormal() {
		val (normal, easy) = series(Difficulty.NORMAL, Difficulty.NORMAL.budgetMillis, Difficulty.EASY, games = 20)
		assertTrue(normal * 10 >= (normal + easy) * 7, "Normal won $normal, Easy won $easy")
		val (hard, normalAgainstHard) = series(Difficulty.HARD, 60L, Difficulty.NORMAL, games = 8)
		assertTrue(hard > normalAgainstHard, "Hard won $hard, Normal won $normalAgainstHard")
	}

	@Test
	fun decisionsStayWithinTheirBudget() {
		val opening = rules.initialState(JsonObject(), 0, Random(0))
		val midgame = randomPositions(1, seed = 77).single()
		choose(midgame, Difficulty.HARD, AiBudget.millis(300L)) // JIT warm-up
		choose(midgame, Difficulty.NORMAL)
		for (difficulty in Difficulty.entries) {
			for (state in listOf(opening, midgame)) {
				val started = System.nanoTime()
				choose(state, difficulty)
				val elapsedMillis = (System.nanoTime() - started) / 1_000_000L
				assertTrue(elapsedMillis <= difficulty.budgetMillis * 3 / 2, "$difficulty took $elapsedMillis ms")
			}
		}
	}

	@Test
	fun hardRunsManyPlayoutsWithinItsBudget() {
		val opening = UltimateTicTacToePosition.of(rules.initialState(JsonObject(), 0, Random(0)))
		UltimateTicTacToeMcts(AiBudget.millis(300L), Random(1)).bestMove(opening) // JIT warm-up
		val search = UltimateTicTacToeMcts(AiBudget.of(Difficulty.HARD), Random(2))
		search.bestMove(opening)
		assertTrue(search.iterations >= 50_000, "Hard only ran ${search.iterations} playouts")
	}

	@Test
	fun normalCompletesThreePliesFromTheOpeningWithinItsBudget() {
		// The opening is the widest position: a free choice of 81 cells.
		val search = UltimateTicTacToeSearch(AiBudget.of(Difficulty.NORMAL))
		search.bestMove(UltimateTicTacToePosition.of(rules.initialState(JsonObject(), 0, Random(0))), 3, Random(1))
		assertEquals(3, search.completedDepth)
	}

	@Test
	fun tinyBudgetStillYieldsALegalMove() {
		val state = randomPositions(1, seed = 9).single()
		for (difficulty in Difficulty.entries) {
			val action = UltimateTicTacToeAi.chooseAction(state, state.turn, difficulty, Random(5), AiBudget.millis(1L))
			assertNull(rules.validate(state, state.turn, action), "$difficulty")
		}
	}
}

package de.xclipsen.ircbridge.minigame.games.connectfour

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourAction
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourAi
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourRules
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourSearch
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourState
import java.lang.management.ManagementFactory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectFourAiTest {
	private val rules = ConnectFourRules

	private fun play(vararg columns: Int): ConnectFourState {
		var state = rules.initialState(JsonObject(), 0, Random(0))
		for (column in columns) state = rules.apply(state, state.turn, ConnectFourAction(column))
		return state
	}

	/** Unfinished positions reached by random play, 0 to 39 plies deep. */
	private fun randomPositions(count: Int, seed: Int): List<ConnectFourState> {
		val random = Random(seed)
		val positions = ArrayList<ConnectFourState>(count)
		while (positions.size < count) {
			var state = rules.initialState(JsonObject(), random.nextInt(2), random)
			repeat(random.nextInt(40)) {
				if (rules.outcome(state) == null) state = rules.apply(state, state.turn, rules.legalActions(state, state.turn).random(random))
			}
			if (rules.outcome(state) == null) positions += state
		}
		return positions
	}

	private fun choose(state: ConnectFourState, difficulty: Difficulty, budget: AiBudget = AiBudget.of(difficulty), seed: Int = 1): Int =
		ConnectFourAi.chooseAction(state, state.turn, difficulty, Random(seed), budget).column

	/** True when the move wins at once or leaves the opponent without an immediate win. */
	private fun isSafe(state: ConnectFourState, column: Int): Boolean {
		val next = rules.apply(state, state.turn, ConnectFourAction(column))
		if (rules.outcome(next) != null) return true
		return rules.legalActions(next, next.turn).none { rules.outcome(rules.apply(next, next.turn, it))?.winnerSeat == next.turn }
	}

	/** Plays one game and returns the winning seat (null for a draw). */
	private fun duel(difficulties: List<Difficulty>, budgets: List<Long>, startingSeat: Int, seed: Int): Int? {
		val random = Random(seed)
		var state = rules.initialState(JsonObject(), startingSeat, random)
		while (rules.outcome(state) == null) {
			val seat = state.turn
			val action = ConnectFourAi.chooseAction(state, seat, difficulties[seat], random, AiBudget.millis(budgets[seat]))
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
			when (duel(difficulties, budgets, startingSeat = game % 2, seed = 7_000 + game)) {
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
				val budget = AiBudget.millis(minOf(difficulty.budgetMillis, 15L))
				val action = ConnectFourAi.chooseAction(state, state.turn, difficulty, random, budget)
				assertNull(rules.validate(state, state.turn, action), "$difficulty chose $action in ${rules.encode(state)}")
			}
		}
	}

	@Test
	fun takesAnImmediateWin() {
		val state = play(0, 1, 0, 1, 0, 2)
		for (difficulty in listOf(Difficulty.NORMAL, Difficulty.HARD)) assertEquals(0, choose(state, difficulty), "$difficulty")
	}

	@Test
	fun blocksAnImmediateThreat() {
		val state = play(0, 1, 0, 1, 0)
		for (difficulty in listOf(Difficulty.NORMAL, Difficulty.HARD)) assertEquals(0, choose(state, difficulty), "$difficulty")
	}

	@Test
	fun answersForcedMovesWithoutSearchingDeeper() {
		// Every move except blocking column 0 loses at once, so Hard must not spend its whole budget here.
		val state = play(0, 1, 0, 1, 0)
		val search = ConnectFourSearch(AiBudget.of(Difficulty.HARD), ConnectFourAi.level(Difficulty.HARD).tableBits)
		assertEquals(0, search.bestColumn(state, state.turn, ConnectFourRules.CELLS, Random(1)))
		assertTrue(search.completedDepth <= 2, "Hard searched ${search.completedDepth} plies for a forced move")
	}

	@Test
	fun hardPlaysEndgamesPerfectly() {
		val random = Random(11)
		var checked = 0
		while (checked < 40) {
			// 30 to 34 discs leave at most 12 empty cells, small enough for the brute-force solver below.
			val discs = 30 + random.nextInt(5)
			var state = rules.initialState(JsonObject(), random.nextInt(2), random)
			while (rules.outcome(state) == null && state.board.count { it >= 0 } < discs) {
				state = rules.apply(state, state.turn, rules.legalActions(state, state.turn).random(random))
			}
			if (rules.outcome(state) != null) continue
			val memo = HashMap<List<Int>, Int>()
			// No deadline: a dozen empty cells are solved in milliseconds, and a slow machine must not change the move.
			val column = choose(state, Difficulty.HARD, AiBudget.unlimited())
			val after = rules.apply(state, state.turn, ConnectFourAction(column))
			assertEquals(solve(state, memo), -solve(after, memo), "Hard gave away the result with $column in ${rules.encode(state)}")
			checked++
		}
	}

	/** Exact value for the side to move (1 win, 0 draw, -1 loss) by plain negamax over the public rules; one [memo] per game. */
	private fun solve(state: ConnectFourState, memo: MutableMap<List<Int>, Int>): Int = memo.getOrPut(state.board) {
		val outcome = rules.outcome(state)
		// A finished game was won by the previous mover.
		if (outcome != null) return@getOrPut if (outcome.draw) 0 else -1
		var best = -1
		for (action in rules.legalActions(state, state.turn)) {
			best = maxOf(best, -solve(rules.apply(state, state.turn, action), memo))
			if (best == 1) break
		}
		best
	}

	@Test
	fun createsAnOpenThreeOnTheBottomRow() {
		val state = play(2, 2, 3, 3)
		for (difficulty in listOf(Difficulty.NORMAL, Difficulty.HARD)) {
			repeat(4) { seed -> assertTrue(choose(state, difficulty, seed = seed) in setOf(1, 4), "$difficulty missed the double threat") }
		}
	}

	@Test
	fun neverHandsTheOpponentAnImmediateWinWhenAvoidable() {
		for (difficulty in listOf(Difficulty.NORMAL, Difficulty.HARD)) {
			for (state in randomPositions(100, seed = 300 + difficulty.ordinal)) {
				val columns = rules.legalActions(state, state.turn).map { it.column }
				if (columns.none { isSafe(state, it) }) continue
				val column = choose(state, difficulty, AiBudget.millis(minOf(difficulty.budgetMillis, 30L)))
				assertTrue(isSafe(state, column), "$difficulty played $column in ${rules.encode(state)}")
			}
		}
	}

	@Test
	fun hardBeatsEasyClearly() {
		// Hard gets 60 ms instead of 1.2 s per move to keep the test fast; that already reaches depth 10+.
		val (hard, easy) = series(Difficulty.HARD, 60L, Difficulty.EASY, games = 20)
		assertTrue(hard + easy > 0 && hard * 10 >= (hard + easy) * 8, "Hard won $hard, Easy won $easy")
	}

	@Test
	fun normalBeatsEasyAndHardBeatsNormal() {
		val (normal, easy) = series(Difficulty.NORMAL, Difficulty.NORMAL.budgetMillis, Difficulty.EASY, games = 20)
		assertTrue(normal * 10 >= (normal + easy) * 7, "Normal won $normal, Easy won $easy")
		val (hard, normalAgainstHard) = series(Difficulty.HARD, 60L, Difficulty.NORMAL, games = 12)
		assertTrue(hard > normalAgainstHard, "Hard won $hard, Normal won $normalAgainstHard")
	}

	@Test
	fun decisionsStayWithinTheirBudget() {
		val opening = rules.initialState(JsonObject(), 0, Random(0))
		val midgame = play(3, 3, 2, 4, 4, 2, 3, 3)
		choose(midgame, Difficulty.HARD, AiBudget.millis(300L)) // JIT warm-up
		// The search thread's CPU time proves it stops on its deadline; wall time alone fails whenever the machine is
		// busy (other builds, swapping), although a busy machine only makes the search do less work.
		val threads = ManagementFactory.getThreadMXBean()
		fun clockNanos(): Long = if (threads.isCurrentThreadCpuTimeSupported) threads.currentThreadCpuTime else System.nanoTime()
		for (difficulty in Difficulty.entries) {
			for (state in listOf(opening, midgame)) {
				val started = clockNanos()
				choose(state, difficulty)
				val spentMillis = (clockNanos() - started) / 1_000_000L
				assertTrue(spentMillis <= difficulty.budgetMillis * 3 / 2, "$difficulty took $spentMillis ms")
			}
		}
	}

	@Test
	fun hardSearchesDeeplyWithinItsBudget() {
		val level = ConnectFourAi.level(Difficulty.HARD)
		val search = ConnectFourSearch(AiBudget.of(Difficulty.HARD), level.tableBits)
		search.bestColumn(rules.initialState(JsonObject(), 0, Random(0)), 0, level.maxDepth, Random(1))
		assertTrue(search.completedDepth >= 8, "Hard only completed depth ${search.completedDepth}")
	}

	@Test
	fun tinyBudgetStillYieldsALegalMove() {
		val state = play(3, 3, 2)
		val action = ConnectFourAi.chooseAction(state, state.turn, Difficulty.HARD, Random(5), AiBudget.millis(1L))
		assertNull(rules.validate(state, state.turn, action))
	}
}

package de.xclipsen.ircbridge.minigame.games.reversi

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.games.reversi.ReversiPositions.initial
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiAction
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiAi
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiEvaluation
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiRules
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiSearch
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiState
import java.lang.Long.bitCount
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReversiAiTest {
	private val rules = ReversiRules

	private fun choose(state: ReversiState, difficulty: Difficulty, budget: AiBudget = AiBudget.of(difficulty), seed: Int = 1): Int =
		ReversiAi.chooseAction(state, state.turn, difficulty, Random(seed), budget).cell

	/** Final disc margin for [seat] with perfect play from both sides, computed through the public rules. */
	private fun exactMargin(state: ReversiState, seat: Int): Int {
		if (rules.outcome(state) != null) return bitCount(state.discs(seat)) - bitCount(state.discs(1 - seat))
		val margins = rules.legalActions(state, state.turn).map { exactMargin(rules.apply(state, state.turn, it), seat) }
		return if (state.turn == seat) margins.max() else margins.min()
	}

	/** Plays one game and returns the winning seat (null for a draw). */
	private fun duel(difficulties: List<Difficulty>, budgets: List<Long>, startingSeat: Int, seed: Int): Int? {
		val random = Random(seed)
		var state = initial(startingSeat)
		while (rules.outcome(state) == null) {
			val seat = state.turn
			val action = ReversiAi.chooseAction(state, seat, difficulties[seat], random, AiBudget.millis(budgets[seat]))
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
			when (duel(difficulties, budgets, startingSeat = game % 2, seed = 4_000 + game)) {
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
			for (state in ReversiPositions.random(200, seed = 100 + difficulty.ordinal)) {
				// A short budget keeps 600 decisions fast; legality does not depend on it.
				val budget = AiBudget.millis(minOf(difficulty.budgetMillis, 15L))
				val action = ReversiAi.chooseAction(state, state.turn, difficulty, random, budget)
				assertNull(rules.validate(state, state.turn, action), "$difficulty chose $action in ${rules.encode(state)}")
			}
		}
	}

	@Test
	fun hardPlaysEndgamesPerfectly() {
		for (state in ReversiPositions.random(40, seed = 77, minPlies = 53, maxPlies = 58)) {
			val seat = state.turn
			val best = rules.legalActions(state, seat).maxOf { exactMargin(rules.apply(state, seat, it), seat) }
			val cell = choose(state, Difficulty.HARD)
			val chosen = exactMargin(rules.apply(state, seat, ReversiAction(cell)), seat)
			assertEquals(best, chosen, "Hard played $cell in ${rules.encode(state)}")
		}
	}

	@Test
	fun hardBeatsEasyClearly() {
		// Hard gets 40 ms instead of 1.2 s per move to keep the test fast; that already searches 5-7 plies.
		val (hard, easy) = series(Difficulty.HARD, 40L, Difficulty.EASY, games = 12)
		assertTrue(hard + easy > 0 && hard * 10 >= (hard + easy) * 9, "Hard won $hard, Easy won $easy")
	}

	@Test
	fun normalBeatsEasyAndHardBeatsNormal() {
		val (normal, easy) = series(Difficulty.NORMAL, Difficulty.NORMAL.budgetMillis, Difficulty.EASY, games = 20)
		assertTrue(normal * 10 >= (normal + easy) * 7, "Normal won $normal, Easy won $easy")
		val (hard, normalAgainstHard) = series(Difficulty.HARD, 40L, Difficulty.NORMAL, games = 12)
		assertTrue(hard * 10 >= (hard + normalAgainstHard) * 7, "Hard won $hard, Normal won $normalAgainstHard")
	}

	@Test
	fun decisionsStayWithinTheirBudget() {
		val positions = listOf(initial(0)) + ReversiPositions.random(1, seed = 5, minPlies = 20, maxPlies = 24) +
			ReversiPositions.random(1, seed = 6, minPlies = 40, maxPlies = 44)
		choose(positions[1], Difficulty.HARD, AiBudget.millis(300L)) // JIT warm-up
		for (difficulty in Difficulty.entries) {
			for (state in positions) {
				val started = System.nanoTime()
				choose(state, difficulty)
				val elapsedMillis = (System.nanoTime() - started) / 1_000_000L
				assertTrue(elapsedMillis <= difficulty.budgetMillis * 3 / 2, "$difficulty took $elapsedMillis ms in ${rules.encode(state)}")
			}
		}
	}

	@Test
	fun hardSearchesDeeplyWithinItsBudget() {
		val midgame = ReversiPositions.random(1, seed = 5, minPlies = 20, maxPlies = 24).single()
		val search = ReversiSearch(AiBudget.of(Difficulty.HARD), ReversiEvaluation.STRATEGIC, tableBits = 18)
		search.bestCell(midgame.discs(midgame.turn), midgame.discs(1 - midgame.turn), 64, Random(1))
		assertTrue(search.completedDepth >= 7, "Hard only completed depth ${search.completedDepth}")
	}

	@Test
	fun tinyBudgetStillYieldsALegalMove() {
		val state = ReversiPositions.random(1, seed = 3, minPlies = 30, maxPlies = 30).single()
		val action = ReversiAi.chooseAction(state, state.turn, Difficulty.HARD, Random(5), AiBudget.millis(1L))
		assertNull(rules.validate(state, state.turn, action))
	}
}

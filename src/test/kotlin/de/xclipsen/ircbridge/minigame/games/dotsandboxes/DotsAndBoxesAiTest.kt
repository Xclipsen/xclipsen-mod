package de.xclipsen.ircbridge.minigame.games.dotsandboxes

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesPositions.anyLines
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesPositions.bruteForce
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesPositions.carefulLines
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesPositions.draw
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesPositions.fresh
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesPositions.isEndgame
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesPositions.lineValue
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesPositions.randomPositions
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesAi
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesGeometry
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesRules
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesSearch
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DotsAndBoxesAiTest {
	private val rules = DotsAndBoxesRules

	private fun choose(state: DotsAndBoxesState, difficulty: Difficulty, budget: AiBudget = AiBudget.of(difficulty), seed: Int = 1): Int =
		DotsAndBoxesAi.chooseAction(state, state.turn, difficulty, Random(seed), budget).line

	/**
	 * 3x3 board, seat 0 to move. Top row: a three-box chain (boxes 0-1-2) the opponent just opened by drawing
	 * line 12. Below: one six-box chain 3-4-5-8-7-6 with both ends on the border. Undrawn: 13, 14, 15 (top chain)
	 * and 16, 17, 18, 8, 22, 21, 20.
	 */
	private fun openedChainBeforeALongChain(): DotsAndBoxesState {
		val drawn = setOf(0, 1, 2, 3, 4, 5, 12, 6, 7, 9, 10, 11, 19, 23)
		val base = fresh(size = 3)
		return base.copy(lines = List(base.lines.size) { if (it in drawn) 1 else -1 }, turn = 0)
	}

	/** Plays one game and returns the winning seat (null for a draw). */
	private fun duel(size: Int, difficulties: List<Difficulty>, budgets: List<Long>, startingSeat: Int, seed: Int): Int? {
		val random = Random(seed)
		var state = fresh(size, startingSeat)
		while (rules.outcome(state) == null) {
			val seat = state.turn
			val action = DotsAndBoxesAi.chooseAction(state, seat, difficulties[seat], random, AiBudget.millis(budgets[seat]))
			assertNull(rules.validate(state, seat, action), "${difficulties[seat]} chose an illegal line")
			state = rules.apply(state, seat, action)
		}
		return rules.outcome(state)!!.winnerSeat
	}

	/** Wins of [strong] and [weak] over [games] games with alternating seats, starting seats and board sizes. */
	private fun series(strong: Difficulty, strongBudget: Long, weak: Difficulty, games: Int): Pair<Int, Int> {
		var strongWins = 0
		var weakWins = 0
		repeat(games) { game ->
			val strongSeat = game / 2 % 2
			val difficulties = if (strongSeat == 0) listOf(strong, weak) else listOf(weak, strong)
			val budgets = if (strongSeat == 0) listOf(strongBudget, weak.budgetMillis) else listOf(weak.budgetMillis, strongBudget)
			val size = DotsAndBoxesGeometry.SIZES[game / 4 % 3]
			when (duel(size, difficulties, budgets, startingSeat = game % 2, seed = 9_000 + game)) {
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
				val action = DotsAndBoxesAi.chooseAction(state, state.turn, difficulty, random, budget)
				assertNull(rules.validate(state, state.turn, action), "$difficulty chose $action in ${rules.encode(state)}")
			}
		}
	}

	@Test
	fun everyDifficultyTakesAFreeBox() {
		// Open lines: 12 completes box 0; 11 and 23 would each hand box 8 to the opponent.
		val base = fresh(size = 3)
		val open = setOf(11, 12, 23)
		val state = base.copy(lines = List(base.lines.size) { if (it in open) -1 else 0 }, boxes = List(9) { if (it == 0 || it == 8) -1 else it % 2 })
		for (difficulty in Difficulty.entries) repeat(5) { seed -> assertEquals(12, choose(state, difficulty, seed = seed), "$difficulty") }
	}

	@Test
	fun hardDoubleDealsToKeepControl() {
		val opened = openedChainBeforeALongChain()
		assertEquals(13, choose(opened, Difficulty.HARD), "Hard must take the first box of the opened chain")
		val lastTwo = opened.draw(13)
		assertEquals(0, lastTwo.turn)
		// Taking boxes 1 and 2 would force Hard to open the six-chain; declining them keeps control (+4 instead of -4).
		assertEquals(15, choose(lastTwo, Difficulty.HARD), "Hard must decline the last two boxes")
		val greedy = choose(lastTwo, Difficulty.NORMAL)
		assertEquals(14, greedy, "Normal always takes every box it is offered")
	}

	@Test
	fun hardTakesEverythingWhenNoChainIsLeftToOpen() {
		// Same top chain, but the board below is already finished: there is nothing to keep control for.
		val opened = openedChainBeforeALongChain()
		val finishedBelow = opened.copy(lines = opened.lines.mapIndexed { line, owner -> if (line in setOf(16, 17, 18, 8, 22, 21, 20)) 1 else owner }, boxes = List(9) { if (it < 3) -1 else 1 })
		val state = finishedBelow.draw(13)
		assertEquals(14, choose(state, Difficulty.HARD))
	}

	@Test
	fun searchMatchesBruteForceInEndgames() {
		// Without safe lines every pruning rule is meant to be exact: the value and the chosen line must be optimal.
		for (size in listOf(3, 4)) {
			val geometry = DotsAndBoxesGeometry.of(size)!!
			val random = Random(70 + size)
			var checked = 0
			while (checked < 60) {
				val lines = carefulLines(geometry, open = 8 + random.nextInt(9), random = random)
				if (!isEndgame(geometry, lines)) continue
				val memo = HashMap<Long, Int>()
				val exact = bruteForce(geometry, lines, memo)
				val where = "size $size, lines ${java.lang.Long.toBinaryString(lines)}"
				assertEquals(exact, DotsAndBoxesSearch(geometry, AiBudget.unlimited(), 16).solve(lines), "value of $where")
				val line = DotsAndBoxesSearch(geometry, AiBudget.unlimited(), 16).bestLine(lines, Random(checked))
				assertEquals(exact, lineValue(geometry, lines, line, memo), "Hard chose a worse line $line in $where")
				checked++
			}
		}
	}

	@Test
	fun searchIsExactWithBoxesToTakeAndHalfOpenedChains() {
		// Random line orders reach what careful play rarely does: capturable boxes, chains opened in the middle or at both
		// ends, several offers at once. The forced captures and double-deal candidates must stay exact there too.
		for ((size, maxOpen, count) in listOf(Triple(3, 15, 300), Triple(4, 13, 150))) {
			val geometry = DotsAndBoxesGeometry.of(size)!!
			val random = Random(90 + size)
			repeat(count) { index ->
				val lines = anyLines(geometry, open = 1 + random.nextInt(maxOpen), random = random)
				val memo = HashMap<Long, Int>()
				val exact = bruteForce(geometry, lines, memo)
				val where = "size $size, lines ${java.lang.Long.toBinaryString(lines)}"
				assertEquals(exact, DotsAndBoxesSearch(geometry, AiBudget.unlimited(), 16).solve(lines), "value of $where")
				val line = DotsAndBoxesSearch(geometry, AiBudget.unlimited(), 16).bestLine(lines, Random(index))
				assertEquals(exact, lineValue(geometry, lines, line, memo), "Hard chose a worse line $line in $where")
			}
		}
	}

	@Test
	fun hardPlaysPerfectlyOnceTheEndIsInSight() {
		// 3x3 positions with 6 to 16 open lines, safe lines included: Hard's line must be optimal.
		val geometry = DotsAndBoxesGeometry.of(3)!!
		val random = Random(78)
		repeat(150) { index ->
			val lines = carefulLines(geometry, open = 6 + random.nextInt(11), random = random)
			val memo = HashMap<Long, Int>()
			val exact = bruteForce(geometry, lines, memo)
			val line = DotsAndBoxesSearch(geometry, AiBudget.unlimited(), 16).bestLine(lines, Random(index))
			assertEquals(exact, lineValue(geometry, lines, line, memo), "Hard chose line $line in ${java.lang.Long.toBinaryString(lines)}")
		}
	}

	@Test
	fun hardBeatsEasyClearly() {
		// Hard gets 40 ms instead of 1.2 s per move to keep the test fast.
		val (hard, easy) = series(Difficulty.HARD, 40L, Difficulty.EASY, games = 24)
		assertTrue(hard + easy > 0 && hard * 10 >= (hard + easy) * 8, "Hard won $hard, Easy won $easy")
	}

	@Test
	fun normalBeatsEasyAndHardBeatsNormal() {
		val (normal, easy) = series(Difficulty.NORMAL, Difficulty.NORMAL.budgetMillis, Difficulty.EASY, games = 24)
		assertTrue(normal * 10 >= (normal + easy) * 7, "Normal won $normal, Easy won $easy")
		val (hard, normalAgainstHard) = series(Difficulty.HARD, 40L, Difficulty.NORMAL, games = 24)
		assertTrue(hard * 10 >= (hard + normalAgainstHard) * 7, "Hard won $hard, Normal won $normalAgainstHard")
	}

	@Test
	fun decisionsStayWithinTheirBudget() {
		val positions = listOf(
			fresh(size = 5),
			fresh(size = 5).draw(0, 59, 13, 40, 22, 31, 7, 50, 18, 35, 2, 44),
			fresh(size = 4).draw(0, 39, 9, 30, 17, 22, 5, 35),
			openedChainBeforeALongChain(),
		)
		choose(positions[1], Difficulty.HARD, AiBudget.millis(300L)) // JIT warm-up
		for (difficulty in Difficulty.entries) {
			for (state in positions) {
				val started = System.nanoTime()
				choose(state, difficulty)
				val elapsedMillis = (System.nanoTime() - started) / 1_000_000L
				assertTrue(elapsedMillis <= difficulty.budgetMillis * 3 / 2, "$difficulty took $elapsedMillis ms on ${rules.encode(state)}")
			}
		}
	}

	@Test
	fun hardSolvesA4x4BoardWith24LinesLeft() {
		val geometry = DotsAndBoxesGeometry.of(4)!!
		var searched = 0
		for (seed in 1..8) {
			val random = Random(seed)
			val lines = carefulLines(geometry, open = 24, random = random)
			val search = DotsAndBoxesSearch(geometry, AiBudget.of(Difficulty.HARD), DotsAndBoxesAi.tableBits(geometry))
			search.bestLine(lines, random)
			// Depth 0 means the line was forced (a capture or a single candidate) and needed no search.
			if (search.completedDepth == 0) continue
			searched++
			assertTrue(search.solved, "Hard did not solve ${java.lang.Long.toBinaryString(lines)} (depth ${search.completedDepth})")
		}
		assertTrue(searched >= 4, "only $searched positions needed a search")
	}

	@Test
	fun tinyBudgetStillYieldsALegalMove() {
		val state = fresh(size = 5).draw(0, 59, 13)
		val action = DotsAndBoxesAi.chooseAction(state, state.turn, Difficulty.HARD, Random(5), AiBudget.millis(1L))
		assertNull(rules.validate(state, state.turn, action))
	}
}

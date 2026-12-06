package de.xclipsen.ircbridge.minigame.games.memory

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryAction
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryAi
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryLayout
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryRules
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryState
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryStrategy
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemoryAiTest {
	private val rules = MemoryRules

	/** An unfinished position reached by random play on a random layout. */
	private fun randomPosition(random: Random): MemoryState {
		while (true) {
			val layout = MemoryLayout.entries.random(random)
			var state = rules.initialState(rules.options(layout), random.nextInt(2), random)
			repeat(random.nextInt(layout.cards * layout.pairs)) {
				if (rules.outcome(state) == null) state = rules.apply(state, state.turn, rules.legalActions(state, state.turn).random(random))
			}
			if (rules.outcome(state) == null) return state
		}
	}

	/** Plays one game and returns the winning seat (null for a draw). */
	private fun duel(difficulties: List<Difficulty>, layout: MemoryLayout, seed: Int): Int? {
		val random = Random(seed)
		var state = rules.initialState(rules.options(layout), seed % 2, random)
		while (rules.outcome(state) == null) {
			val seat = state.turn
			val action = MemoryAi.chooseAction(state, seat, difficulties[seat], random, AiBudget.of(difficulties[seat]))
			assertNull(rules.validate(state, seat, action), "${difficulties[seat]} chose an illegal card $action")
			state = rules.apply(state, seat, action)
		}
		return rules.outcome(state)!!.winnerSeat
	}

	/** Share of decisive games [strong] wins against [weak], seats alternating every game. */
	private fun winShare(strong: Difficulty, weak: Difficulty, games: Int, layout: MemoryLayout = MemoryLayout.DEFAULT): Double {
		var wins = 0
		var decisive = 0
		for (seed in 0 until games) {
			val strongSeat = (seed / 2) % 2
			val winner = duel(if (strongSeat == 0) listOf(strong, weak) else listOf(weak, strong), layout, seed) ?: continue
			decisive++
			if (winner == strongSeat) wins++
		}
		return wins.toDouble() / decisive
	}

	@Test
	fun returnsValidActionsInReachablePositions() {
		for (difficulty in Difficulty.entries) {
			val random = Random(difficulty.ordinal * 1_000 + 7)
			repeat(200) {
				val state = randomPosition(random)
				val action = MemoryAi.chooseAction(state, state.turn, difficulty, random, AiBudget.of(difficulty))
				assertNull(rules.validate(state, state.turn, action), "$difficulty chose $action in ${rules.encode(state)}")
			}
		}
	}

	@Test
	fun hardBeatsEasyClearly() {
		val share = winShare(Difficulty.HARD, Difficulty.EASY, 120)
		assertTrue(share >= 0.85, "Hard won only ${share * 100} % of decisive games against Easy")
		val small = winShare(Difficulty.HARD, Difficulty.EASY, 60, MemoryLayout.SMALL)
		assertTrue(small >= 0.7, "Hard won only ${small * 100} % of decisive 4x4 games against Easy")
	}

	@Test
	fun strengthGrowsWithDifficulty() {
		val normalOverEasy = winShare(Difficulty.NORMAL, Difficulty.EASY, 120)
		assertTrue(normalOverEasy >= 0.7, "Normal won only ${normalOverEasy * 100} % against Easy")
		val hardOverNormal = winShare(Difficulty.HARD, Difficulty.NORMAL, 160)
		assertTrue(hardOverNormal >= 0.55, "Hard won only ${hardOverNormal * 100} % against Normal")
	}

	@Test
	fun takesARememberedPair() {
		// Seat 0 shows cards 0 and 2 (values 0 and 1); seat 1 then flips card 3, the partner of card 2.
		val ordered = rules.initialState(rules.options(MemoryLayout.SMALL), 0, Random(1)).copy(deck = List(16) { it / 2 })
		var state = rules.apply(ordered, 0, MemoryAction(0))
		state = rules.apply(state, 0, MemoryAction(2))
		state = rules.apply(state, 1, MemoryAction(3))
		for (difficulty in Difficulty.entries) {
			val picks = (0 until 40).count { MemoryAi.chooseAction(state, 1, difficulty, Random(it), AiBudget.unlimited()).card == 2 }
			val needed = when (difficulty) {
				Difficulty.EASY -> 20
				Difficulty.NORMAL -> 32
				Difficulty.HARD -> 40
			}
			assertTrue(picks >= needed, "$difficulty took the remembered pair only $picks of 40 times")
		}
		val known = rules.apply(rules.apply(ordered, 0, MemoryAction(0)), 0, MemoryAction(2))
		assertTrue(MemoryAi.chooseAction(known, 1, Difficulty.HARD, Random(3), AiBudget.unlimited()).card !in listOf(0, 2), "Hard re-flipped a known single")
	}

	@Test
	fun neverUsesHiddenCards() {
		// Swapping the values of two never-seen cards must not change any decision.
		val random = Random(23)
		var compared = 0
		while (compared < 200) {
			val state = randomPosition(random)
			val unseen = state.deck.indices.filter { state.seenAt[it] < 0 }
			val swap = unseen.shuffled(random).firstOrNull { state.deck[it] != state.deck[unseen.first()] } ?: continue
			val first = unseen.first()
			val deck = state.deck.toMutableList().also { it[first] = state.deck[swap]; it[swap] = state.deck[first] }
			val other = state.copy(deck = deck)
			assertEquals(CanonicalJson.stringify(rules.view(state, state.turn)), CanonicalJson.stringify(rules.view(other, state.turn)))
			for (difficulty in Difficulty.entries) {
				val seed = random.nextInt()
				val original = MemoryAi.chooseAction(state, state.turn, difficulty, Random(seed), AiBudget.unlimited())
				val alternative = MemoryAi.chooseAction(other, state.turn, difficulty, Random(seed), AiBudget.unlimited())
				assertEquals(original, alternative, "$difficulty used a hidden card in ${rules.encode(state)}")
			}
			compared++
		}
	}

	@Test
	fun decisionsStayWithinBudget() {
		val random = Random(11)
		val positions = List(40) { randomPosition(random) }
		for (difficulty in Difficulty.entries) {
			for (state in positions) {
				val started = System.nanoTime()
				MemoryAi.chooseAction(state, state.turn, difficulty, random, AiBudget.of(difficulty))
				val elapsedMillis = (System.nanoTime() - started) / 1_000_000
				assertTrue(elapsedMillis <= difficulty.budgetMillis * 3 / 2, "$difficulty took $elapsedMillis ms")
			}
		}
	}

	@Test
	fun strategyTableMatchesHandComputedValues() {
		assertEquals(1.0, MemoryStrategy.turnValue(1, 0))
		for (pairs in 1..18) assertEquals(pairs.toDouble(), MemoryStrategy.turnValue(pairs, pairs), 1e-9)
		// Two pairs, nothing known: the first two flips match with 1/3, otherwise the opponent sweeps both pairs.
		assertEquals(1.0 / 3 * 2 - 2.0 / 3 * 2, MemoryStrategy.turnValue(2, 0), 1e-9)
		for (pairs in 1..18) for (known in 0..pairs) assertTrue(abs(MemoryStrategy.turnValue(pairs, known)) <= pairs + 1e-9)
		// 3 pairs, 1 known single, new first card: gambling hands the opponent all 3 pairs half of the time.
		assertTrue(MemoryStrategy.prefersSafeSecondFlip(pairs = 3, knownSingles = 1, unseenCards = 4))
		// 2 pairs, 1 known single: the gamble can no longer feed the opponent a new card.
		assertFalse(MemoryStrategy.prefersSafeSecondFlip(pairs = 2, knownSingles = 1, unseenCards = 2))
		assertFalse(MemoryStrategy.prefersSafeSecondFlip(pairs = 5, knownSingles = 0, unseenCards = 9))
	}

	@Test
	fun hardPlaysSafeWhenGamblingFeedsTheOpponent() {
		// Pairs side by side. Seat 0 takes 4 pairs and shows 8 and 10; seat 1 takes 8+9 and flips 12, a new card.
		// Left: 3 pairs (cards 10-15), card 10 known, so Hard flips it instead of gambling on 11, 13, 14 or 15.
		var state = rules.initialState(rules.options(MemoryLayout.SMALL), 0, Random(1)).copy(deck = List(16) { it / 2 })
		for ((seat, card) in listOf(0 to 0, 0 to 1, 0 to 2, 0 to 3, 0 to 4, 0 to 5, 0 to 6, 0 to 7, 0 to 8, 0 to 10, 1 to 9, 1 to 8, 1 to 12)) {
			state = rules.apply(state, seat, MemoryAction(card))
		}
		assertEquals(listOf(12), state.revealed)
		repeat(20) { seed -> assertEquals(MemoryAction(10), MemoryAi.chooseAction(state, 1, Difficulty.HARD, Random(seed), AiBudget.unlimited())) }
		val normalPicks = (0 until 20).map { MemoryAi.chooseAction(state, 1, Difficulty.NORMAL, Random(it), AiBudget.unlimited()).card }.toSet()
		assertTrue(normalPicks.all { it in listOf(10, 11, 13, 14, 15) } && normalPicks != setOf(10), "Normal never gambles: $normalPicks")
	}
}

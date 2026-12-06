package de.xclipsen.ircbridge.minigame.games.rps

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsAction
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsAi
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsRules
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsState
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsPatterns
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RockPaperScissorsAiTest {
	private val rules = RockPaperScissorsRules

	private fun interface Player {
		fun choose(state: RockPaperScissorsState, seat: Int, random: Random): RpsChoice
	}

	private fun ai(difficulty: Difficulty) = Player { state, seat, random ->
		RockPaperScissorsAi.chooseAction(state, seat, difficulty, random, AiBudget.of(difficulty)).choice
	}

	/** Scripted opponents with patterns a good player should exploit. */
	private val alwaysRock = Player { _, _, _ -> RpsChoice.ROCK }
	private val cycler = Player { state, _, _ -> RpsChoice.entries[state.round % 3] }
	private val cyclerDown = Player { state, _, _ -> RpsChoice.entries[(3 - state.round % 3) % 3] }
	private val beatsYourLast = Player { state, seat, random -> state.history.lastOrNull()?.get(1 - seat)?.counter ?: RpsChoice.entries.random(random) }
	private val winStayLoseShift = Player { state, seat, random ->
		val last = state.history.lastOrNull() ?: return@Player RpsChoice.entries.random(random)
		if (last.winner == 1 - seat) last[seat].counter else last[seat]
	}

	/** Plays one game with the seats choosing in random order, as in a real simultaneous round; returns the winner. */
	private fun duel(players: List<Player>, seed: Int, winsNeeded: Int = 3): Int {
		val random = Random(seed)
		var state = rules.initialState(rules.options(winsNeeded), seed % 2, random)
		while (rules.outcome(state) == null) {
			val seat = rules.actors(state).random(random)
			val action = RockPaperScissorsAction(players[seat].choose(state, seat, random))
			assertNull(rules.validate(state, seat, action), "seat $seat chose illegally")
			state = rules.apply(state, seat, action)
		}
		return rules.outcome(state)!!.winnerSeat!!
	}

	/** Share of games [strong] wins against [weak], seats alternating every game. Every game is decisive. */
	private fun winShare(strong: Player, weak: Player, games: Int, winsNeeded: Int = 3): Double {
		val wins = (0 until games).count { seed ->
			val strongSeat = seed % 2
			duel(if (strongSeat == 0) listOf(strong, weak) else listOf(weak, strong), seed, winsNeeded) == strongSeat
		}
		return wins.toDouble() / games
	}

	/** An unfinished position reached by random play, sometimes after a long run of ties to fill the history. */
	private fun randomPosition(random: Random): RockPaperScissorsState {
		while (true) {
			var state = rules.initialState(rules.options(rules.WINS_NEEDED_CHOICES.random(random)), random.nextInt(2), random)
			if (random.nextInt(3) == 0) {
				repeat(random.nextInt(70)) {
					val tie = RpsChoice.entries.random(random)
					state = rules.apply(rules.apply(state, 0, RockPaperScissorsAction(tie)), 1, RockPaperScissorsAction(tie))
				}
			}
			repeat(random.nextInt(25)) {
				if (rules.outcome(state) == null) {
					val seat = rules.actors(state).random(random)
					state = rules.apply(state, seat, rules.legalActions(state, seat).random(random))
				}
			}
			if (rules.outcome(state) == null) return state
		}
	}

	@Test
	fun returnsValidActionsInReachablePositions() {
		for (difficulty in Difficulty.entries) {
			val random = Random(difficulty.ordinal * 1_000 + 11)
			repeat(200) {
				val state = randomPosition(random)
				val seat = rules.actors(state).random(random)
				val action = RockPaperScissorsAi.chooseAction(state, seat, difficulty, random, AiBudget.of(difficulty))
				assertNull(rules.validate(state, seat, action), "$difficulty chose $action in ${rules.encode(state)}")
			}
		}
	}

	@Test
	fun neverLooksAtThePendingChoice() {
		for (difficulty in Difficulty.entries) {
			repeat(60) { seed ->
				val base = randomPosition(Random(seed)).copy(choices = listOf(null, null))
				val variants = listOf(base) + RpsChoice.entries.map { rules.apply(base, 0, RockPaperScissorsAction(it)) }
				val picks = variants.map { RockPaperScissorsAi.chooseAction(it, 1, difficulty, Random(seed), AiBudget.unlimited()).choice }.toSet()
				assertEquals(1, picks.size, "$difficulty reacted to the opponent's hidden choice (seed $seed)")
			}
		}
	}

	@Test
	fun hardBeatsEasyClearly() {
		val share = winShare(ai(Difficulty.HARD), ai(Difficulty.EASY), 300)
		assertTrue(share >= 0.7, "Hard won only ${share * 100} % of games against Easy")
	}

	@Test
	fun strongerLevelsBeatWeakerOnes() {
		val normalVsEasy = winShare(ai(Difficulty.NORMAL), ai(Difficulty.EASY), 300)
		assertTrue(normalVsEasy >= 0.6, "Normal won only ${normalVsEasy * 100} % of games against Easy")
		val hardVsNormal = winShare(ai(Difficulty.HARD), ai(Difficulty.NORMAL), 300)
		assertTrue(hardVsNormal >= 0.6, "Hard won only ${hardVsNormal * 100} % of games against Normal")
	}

	@Test
	fun hardExploitsPredictablePlayers() {
		for ((name, opponent) in listOf(
				"always rock" to alwaysRock, "cycler" to cycler, "cycling down" to cyclerDown, "beats your last" to beatsYourLast,
				"win-stay lose-shift" to winStayLoseShift,
			)) {
			val share = winShare(ai(Difficulty.HARD), opponent, 200, winsNeeded = 4)
			assertTrue(share >= 0.8, "Hard won only ${share * 100} % of games against '$name'")
		}
	}

	@Test
	fun normalCountsPlainFrequencies() {
		assertEquals(-1, RpsPatterns.frequency(intArrayOf(), 0))
		assertEquals(-1, RpsPatterns.frequency(intArrayOf(0, 2, 1), 3), "a cycle has no favourite")
		assertEquals(0, RpsPatterns.frequency(intArrayOf(0, 2, 1, 0), 4))
		assertEquals(1, RpsPatterns.frequency(IntArray(25) { if (it < 13) 0 else 1 }, 25), "only recent rounds count")
		// Breaking ties by recency would make Normal a "beat their last" bot that loses every round to this pattern.
		val share = winShare(ai(Difficulty.NORMAL), cyclerDown, 300, winsNeeded = 4)
		assertTrue(share >= 0.1, "Normal won only ${share * 100} % of games against a player cycling down")
	}

	@Test
	fun decisionStaysWithinBudget() {
		val random = Random(5)
		val history = (0 until rules.HISTORY_LIMIT).joinToString(",") { "${"rps".random(random)}${"rps".random(random)}" }
		val state = rules.decode("rps;wins=4;round=180;scores=3,3;choices=--;history=$history")
		for (difficulty in Difficulty.entries) {
			repeat(50) { RockPaperScissorsAi.chooseAction(state, 0, difficulty, random, AiBudget.unlimited()) }
			val worst = (0 until 20).maxOf {
				val started = System.nanoTime()
				RockPaperScissorsAi.chooseAction(state, 0, difficulty, random, AiBudget.of(difficulty))
				(System.nanoTime() - started) / 1_000_000L
			}
			assertTrue(worst <= difficulty.budgetMillis * 3 / 2, "$difficulty needed $worst ms (budget ${difficulty.budgetMillis} ms)")
		}
	}
}

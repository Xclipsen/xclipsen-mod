package de.xclipsen.ircbridge.minigame.games.checkers

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.KING0
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.KING1
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.MAN0
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.MAN1
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.custom
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersPositions.sq
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersAi
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersRules
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class CheckersAiTest {
	/** A computer player: difficulty plus a fixed search depth so the series below is deterministic. */
	private data class Player(val difficulty: Difficulty, val depth: Int)

	private val easy = Player(Difficulty.EASY, 1)
	private val normal = Player(Difficulty.NORMAL, 4)
	private val hard = Player(Difficulty.HARD, 8)

	private fun play(first: Player, second: Player, seed: Int): Int? {
		val random = Random(seed)
		var state: CheckersState = CheckersRules.initialState(JsonObject(), seed % 2, random)
		var plies = 0
		while (CheckersRules.outcome(state) == null) {
			val seat = state.turn
			val player = if (seat == 0) first else second
			val action = CheckersAi.choose(state, seat, player.difficulty, random, AiBudget.unlimited(), player.depth)
			assertNull(CheckersRules.validate(state, seat, action), "AI chose an illegal move")
			state = CheckersRules.apply(state, seat, action)
			if (++plies > 2_000) fail("game did not end")
		}
		return CheckersRules.outcome(state)!!.winnerSeat
	}

	/** Plays [games] games with alternating colours; returns wins of [strong], wins of [weak] and draws. */
	private fun series(strong: Player, weak: Player, games: Int): Triple<Int, Int, Int> {
		var strongWins = 0
		var weakWins = 0
		repeat(games) { seed ->
			// play() lets seed % 2 start, so every combination of colour and first move occurs.
			val strongSeat = seed / 2 % 2
			val winner = if (strongSeat == 0) play(strong, weak, seed) else play(weak, strong, seed)
			when (winner) {
				null -> Unit
				strongSeat -> strongWins++
				else -> weakWins++
			}
		}
		return Triple(strongWins, weakWins, games - strongWins - weakWins)
	}

	@Test
	fun returnsLegalMovesInRandomPositions() {
		val random = Random(2026)
		for (difficulty in Difficulty.entries) {
			repeat(200) { index ->
				val state = if (index % 2 == 0) CheckersPositions.randomReachable(random) else CheckersPositions.randomScattered(random)
				// Hard gets a short budget here only to keep the test fast; strength is tested below.
				val budget = if (difficulty == Difficulty.HARD) AiBudget.millis(15) else AiBudget.of(difficulty)
				val action = CheckersAi.chooseAction(state, state.turn, difficulty, random, budget)
				assertNull(CheckersRules.validate(state, state.turn, action), "$difficulty chose ${action.path} in ${CheckersRules.encode(state)}")
			}
		}
	}

	@Test
	fun hardBeatsEasyClearly() {
		val (hardWins, easyWins, draws) = series(hard, easy, 20)
		assertTrue(hardWins >= 0.7 * (hardWins + easyWins) && hardWins >= 14, "Hard $hardWins, Easy $easyWins, draws $draws")
	}

	@Test
	fun normalBeatsEasy() {
		val (normalWins, easyWins, draws) = series(normal, easy, 20)
		assertTrue(normalWins >= 0.7 * (normalWins + easyWins) && normalWins >= 12, "Normal $normalWins, Easy $easyWins, draws $draws")
	}

	@Test
	fun hardIsAtLeastAsStrongAsNormal() {
		val (hardWins, normalWins, draws) = series(hard, normal, 12)
		assertTrue(hardWins > normalWins, "Hard $hardWins, Normal $normalWins, draws $draws")
	}

	@Test
	fun findsATwoForOneShot() {
		// 42-35 gives a man away: 28x42 is forced, then 49x35x17 takes both remaining men.
		val state = custom(
			mapOf(
				sq(5, 2) to MAN0, sq(6, 1) to MAN0, sq(5, 4) to MAN0, sq(7, 0) to MAN0,
				sq(3, 4) to MAN1, sq(3, 2) to MAN1, sq(0, 7) to KING1,
			),
		)
		for (difficulty in listOf(Difficulty.NORMAL, Difficulty.HARD)) {
			repeat(3) { seed ->
				val action = CheckersAi.chooseAction(state, 0, difficulty, Random(seed), AiBudget.of(difficulty))
				assertEquals(listOf(sq(5, 2), sq(4, 3)), action.path, "$difficulty missed the shot")
			}
		}
	}

	@Test
	fun doesNotHangAMan() {
		// 35-28 would allow 21x35; every other move is safe.
		val state = custom(mapOf(sq(4, 3) to MAN0, sq(7, 6) to KING0, sq(2, 5) to MAN1, sq(0, 1) to KING1))
		for (difficulty in listOf(Difficulty.NORMAL, Difficulty.HARD)) {
			repeat(5) { seed ->
				val action = CheckersAi.chooseAction(state, 0, difficulty, Random(seed), AiBudget.of(difficulty))
				assertTrue(action.path != listOf(sq(4, 3), sq(3, 4)), "$difficulty hung a man")
			}
		}
	}

	@Test
	fun staysWithinItsBudget() {
		val random = Random(5)
		val positions = listOf(CheckersRules.initialState(JsonObject(), 0, random)) + List(3) { CheckersPositions.randomReachable(random) }
		// Warm up the JIT so the timing reflects steady-state play.
		CheckersAi.chooseAction(positions[0], positions[0].turn, Difficulty.HARD, random, AiBudget.millis(300))
		for (difficulty in Difficulty.entries) {
			for (state in positions) {
				val started = System.nanoTime()
				CheckersAi.chooseAction(state, state.turn, difficulty, random, AiBudget.of(difficulty))
				val elapsedMillis = (System.nanoTime() - started) / 1_000_000
				assertTrue(elapsedMillis <= difficulty.budgetMillis * 3 / 2, "$difficulty took $elapsedMillis ms")
			}
		}
	}
}

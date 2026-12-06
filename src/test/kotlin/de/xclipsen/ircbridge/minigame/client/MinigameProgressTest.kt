package de.xclipsen.ircbridge.minigame.client

import com.google.gson.Gson
import de.xclipsen.ircbridge.minigame.core.Difficulty
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MinigameProgressTest {
	@Test
	fun recordsComputerResultsPerGameAndDifficulty() {
		val progress = MinigameProgress()
		assertTrue(progress.recordComputerResult("connectfour", Difficulty.HARD, SeatOutcome.WON, 10L))
		assertTrue(progress.recordComputerResult("connectfour", Difficulty.HARD, SeatOutcome.WON, 20L))
		assertTrue(progress.recordComputerResult("connectfour", Difficulty.HARD, SeatOutcome.DRAW, 30L))
		assertTrue(progress.recordComputerResult("connectfour", Difficulty.HARD, SeatOutcome.LOST, 40L))
		assertTrue(progress.recordComputerResult("connectfour", Difficulty.EASY, SeatOutcome.WON, 50L))

		val hard = progress.computerRecord("connectfour", Difficulty.HARD)
		assertEquals(2, hard.wins)
		assertEquals(1, hard.losses)
		assertEquals(1, hard.draws)
		assertEquals(0, hard.streak, "a loss ends the streak")
		assertEquals(2, hard.bestStreak)
		assertEquals(4, hard.played)
		assertEquals(40L, hard.lastPlayedAt)
		assertEquals(1, progress.computerRecord("connectfour", Difficulty.EASY).wins)
		assertEquals(0, progress.computerRecord("tictactoe", Difficulty.EASY).played)
		assertFalse(progress.recordComputerResult("Bad Id", Difficulty.EASY, SeatOutcome.WON, 1L))
	}

	@Test
	fun aDrawEndsTheWinStreakLikeOnlineStats() {
		val progress = MinigameProgress()
		progress.recordComputerResult("tictactoe", Difficulty.NORMAL, SeatOutcome.WON, 1L)
		progress.recordComputerResult("tictactoe", Difficulty.NORMAL, SeatOutcome.DRAW, 2L)
		val afterDraw = progress.computerRecord("tictactoe", Difficulty.NORMAL)
		assertEquals(0, afterDraw.streak, "a draw ends the streak")
		assertEquals(1, afterDraw.bestStreak)

		progress.recordComputerResult("tictactoe", Difficulty.NORMAL, SeatOutcome.WON, 3L)
		val record = progress.computerRecord("tictactoe", Difficulty.NORMAL)
		assertEquals(1, record.streak)
		assertEquals(1, record.bestStreak, "win, draw, win is a best streak of 1, as online")
		assertEquals(2, record.wins)
		assertEquals(1, record.draws)
	}

	@Test
	fun computerRecordReturnsACopy() {
		val progress = MinigameProgress()
		progress.recordComputerResult("reversi", Difficulty.NORMAL, SeatOutcome.WON, 1L)
		progress.computerRecord("reversi", Difficulty.NORMAL).wins = 99
		assertEquals(1, progress.computerRecord("reversi", Difficulty.NORMAL).wins)
	}

	@Test
	fun keepsTheBestSoloScoreInEitherDirection() {
		val progress = MinigameProgress()
		assertTrue(progress.recordSoloScore("game2048", "classic", 1_000L, higherIsBetter = true))
		assertFalse(progress.recordSoloScore("game2048", "classic", 900L, higherIsBetter = true))
		assertTrue(progress.recordSoloScore("game2048", "classic", 1_200L, higherIsBetter = true))
		assertEquals(1_200L, progress.bestSolo("game2048", "classic"))

		assertTrue(progress.recordSoloScore("minesweeper", "expert", 95_000L, higherIsBetter = false))
		assertFalse(progress.recordSoloScore("minesweeper", "expert", 99_000L, higherIsBetter = false))
		assertTrue(progress.recordSoloScore("minesweeper", "expert", 80_000L, higherIsBetter = false))
		assertEquals(80_000L, progress.bestSolo("minesweeper", "expert"))

		assertNull(progress.bestSolo("minesweeper", "easy"))
		assertFalse(progress.recordSoloScore("minesweeper", "bad variant", 1L, higherIsBetter = false))
		assertFalse(progress.recordSoloScore("minesweeper", "easy", -1L, higherIsBetter = false))
	}

	@Test
	fun recentOpponentsAreNewestFirstUniqueAndCapped() {
		val progress = MinigameProgress()
		(1..10).forEach { assertTrue(progress.addRecentOpponent("Player$it")) }
		assertEquals(MinigameProgress.MAX_RECENT_OPPONENTS, progress.recentOpponents.size)
		assertEquals("Player10", progress.recentOpponents.first())
		assertEquals("Player3", progress.recentOpponents.last())

		assertTrue(progress.addRecentOpponent("player5"))
		assertEquals("player5", progress.recentOpponents.first())
		assertEquals(1, progress.recentOpponents.count { it.equals("Player5", ignoreCase = true) })
		assertFalse(progress.addRecentOpponent("not valid!"))
	}

	@Test
	fun copyIsIndependent() {
		val progress = MinigameProgress()
		progress.recordComputerResult("tictactoe", Difficulty.EASY, SeatOutcome.WON, 1L)
		progress.addRecentOpponent("Steve")
		val copy = progress.copy()
		progress.recordComputerResult("tictactoe", Difficulty.EASY, SeatOutcome.WON, 2L)
		progress.addRecentOpponent("Alex")
		assertEquals(1, copy.computerRecord("tictactoe", Difficulty.EASY).wins)
		assertEquals(listOf("Steve"), copy.recentOpponents)
	}

	@Test
	fun normalizeRepairsDataFromDisk() {
		val raw = Gson().fromJson(
			"""
			{"computer":{"tictactoe:HARD":{"wins":3,"losses":-2,"draws":1,"streak":9,"bestStreak":1,"lastPlayedAt":5},
			             "tictactoe:IMPOSSIBLE":{"wins":1},"BAD:EASY":{"wins":1}},
			 "soloBest":{"game2048:classic":2048,"game2048:bad key!":5,"minesweeper:easy":-3},
			 "recentOpponents":["Steve","steve","bad name!","Alex"]}
			""".trimIndent(),
			MinigameProgress::class.java,
		)
		val normalized = MinigameProgress.normalize(raw)
		assertEquals(setOf("tictactoe:HARD"), normalized.computer.keys)
		val record = normalized.computerRecord("tictactoe", Difficulty.HARD)
		assertEquals(0, record.losses)
		assertEquals(3, record.streak, "a streak cannot exceed the wins")
		assertEquals(3, record.bestStreak, "the best streak is at least the current one")
		assertEquals(mapOf("game2048:classic" to 2048L), normalized.soloBest)
		assertEquals(listOf("Steve", "Alex"), normalized.recentOpponents)
	}

	@Test
	fun normalizeSurvivesNullsAndMissingData() {
		val raw = Gson().fromJson("""{"computer":null,"soloBest":null,"recentOpponents":null}""", MinigameProgress::class.java)
		val normalized = MinigameProgress.normalize(raw)
		assertTrue(normalized.computer.isEmpty())
		assertTrue(normalized.soloBest.isEmpty())
		assertTrue(normalized.recentOpponents.isEmpty())
		assertTrue(MinigameProgress.normalize(null).recentOpponents.isEmpty())
	}
}

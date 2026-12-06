package de.xclipsen.ircbridge.minigame

import de.xclipsen.ircbridge.minigame.games.game2048.Game2048Session
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048State
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Variant
import de.xclipsen.ircbridge.minigame.games.minesweeper.MinesweeperSession
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperState
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperVariant
import de.xclipsen.ircbridge.minigame.games.snake.SnakeSession
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeVariant
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * An unfinished solo run belongs to the account that played it: the controller resets every solo session on an
 * account change, so the next account neither resumes the run nor records its score as its own best.
 */
class SoloSessionResetTest {
	@AfterTest
	fun cleanUp() {
		MinigameCatalog.soloGames.forEach { it.resetSession() }
		MinesweeperSession.variant = MinesweeperVariant.DEFAULT
	}

	@Test
	fun accountChangeForgetsEveryUnfinishedSoloRun() {
		Game2048Session.game = Game2048State.create(Game2048Variant.CLASSIC, Random(3))
		Game2048Session.peakScore = 30_000
		Game2048Session.peakTile = 2_048
		Game2048Session.bestAtStart = 12_000L
		SnakeSession.game = SnakeState.create(SnakeVariant.CLASSIC, Random(3))
		SnakeSession.bestAtStart = 40L
		MinesweeperSession.game = MinesweeperState.create(MinesweeperVariant.EXPERT, Random(3))
		MinesweeperSession.variant = MinesweeperVariant.EXPERT

		// What MinigameController.onAccountChanged() does.
		MinigameCatalog.soloGames.forEach { it.resetSession() }

		assertNull(Game2048Session.game)
		assertEquals(0, Game2048Session.peakScore, "the old run's peak must not become the new account's best")
		assertEquals(0, Game2048Session.peakTile)
		assertNull(Game2048Session.bestAtStart)
		assertNull(SnakeSession.game)
		assertNull(SnakeSession.bestAtStart)
		assertNull(MinesweeperSession.game)
		assertEquals(MinesweeperVariant.EXPERT, MinesweeperSession.variant, "the chosen difficulty is a UI preference, not progress")
	}
}

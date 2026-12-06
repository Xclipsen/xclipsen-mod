package de.xclipsen.ircbridge.minigame.games.tictactoe

import de.xclipsen.ircbridge.minigame.core.ConformanceSupport
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeRules
import kotlin.test.Test
import kotlin.test.assertTrue

class TicTacToeConformanceTest {
	@Test
	fun matchesBackendEngine() {
		assertTrue(ConformanceSupport.replay(TicTacToeRules) > 50)
	}
}

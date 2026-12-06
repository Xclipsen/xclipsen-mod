package de.xclipsen.ircbridge.minigame.games.ultimatettt

import de.xclipsen.ircbridge.minigame.core.ConformanceSupport
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeRules
import kotlin.test.Test
import kotlin.test.assertTrue

class UltimateTicTacToeConformanceTest {
	@Test
	fun matchesBackendEngine() {
		assertTrue(ConformanceSupport.replay(UltimateTicTacToeRules) > 500)
	}
}

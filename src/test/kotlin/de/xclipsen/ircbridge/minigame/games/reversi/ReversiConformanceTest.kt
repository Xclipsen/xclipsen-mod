package de.xclipsen.ircbridge.minigame.games.reversi

import de.xclipsen.ircbridge.minigame.core.ConformanceSupport
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiRules
import kotlin.test.Test
import kotlin.test.assertTrue

class ReversiConformanceTest {
	@Test
	fun matchesBackendEngine() {
		assertTrue(ConformanceSupport.replay(ReversiRules) > 500)
	}
}

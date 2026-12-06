package de.xclipsen.ircbridge.minigame.games.connectfour

import de.xclipsen.ircbridge.minigame.core.ConformanceSupport
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourRules
import kotlin.test.Test
import kotlin.test.assertTrue

class ConnectFourConformanceTest {
	@Test
	fun matchesBackendEngine() {
		assertTrue(ConformanceSupport.replay(ConnectFourRules) > 300)
	}
}

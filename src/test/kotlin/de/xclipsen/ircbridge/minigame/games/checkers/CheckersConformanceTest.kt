package de.xclipsen.ircbridge.minigame.games.checkers

import de.xclipsen.ircbridge.minigame.core.ConformanceSupport
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersRules
import kotlin.test.Test
import kotlin.test.assertTrue

class CheckersConformanceTest {
	@Test
	fun matchesBackendEngine() {
		assertTrue(ConformanceSupport.replay(CheckersRules) > 500)
	}
}

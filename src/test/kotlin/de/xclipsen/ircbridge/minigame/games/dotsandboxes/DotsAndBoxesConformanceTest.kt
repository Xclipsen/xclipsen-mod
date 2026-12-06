package de.xclipsen.ircbridge.minigame.games.dotsandboxes

import de.xclipsen.ircbridge.minigame.core.ConformanceSupport
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesRules
import kotlin.test.Test
import kotlin.test.assertTrue

class DotsAndBoxesConformanceTest {
	@Test
	fun matchesBackendEngine() {
		assertTrue(ConformanceSupport.replay(DotsAndBoxesRules) > 500)
	}
}

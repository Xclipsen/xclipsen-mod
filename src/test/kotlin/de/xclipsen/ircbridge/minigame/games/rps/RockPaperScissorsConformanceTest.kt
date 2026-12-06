package de.xclipsen.ircbridge.minigame.games.rps

import de.xclipsen.ircbridge.minigame.core.ConformanceSupport
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsRules
import kotlin.test.Test
import kotlin.test.assertTrue

class RockPaperScissorsConformanceTest {
	@Test
	fun matchesBackendEngine() {
		assertTrue(ConformanceSupport.replay(RockPaperScissorsRules) > 200)
	}
}

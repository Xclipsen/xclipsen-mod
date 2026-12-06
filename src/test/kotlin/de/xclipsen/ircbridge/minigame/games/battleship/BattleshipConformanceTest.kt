package de.xclipsen.ircbridge.minigame.games.battleship

import de.xclipsen.ircbridge.minigame.core.ConformanceSupport
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipRules
import kotlin.test.Test
import kotlin.test.assertTrue

class BattleshipConformanceTest {
	@Test
	fun matchesBackendEngine() {
		assertTrue(ConformanceSupport.replay(BattleshipRules) > 300)
	}
}

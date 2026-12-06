package de.xclipsen.ircbridge.minigame.games.memory

import de.xclipsen.ircbridge.minigame.core.ConformanceSupport
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryRules
import kotlin.test.Test
import kotlin.test.assertTrue

class MemoryConformanceTest {
	@Test
	fun matchesBackendEngine() {
		assertTrue(ConformanceSupport.replay(MemoryRules) > 500)
	}
}

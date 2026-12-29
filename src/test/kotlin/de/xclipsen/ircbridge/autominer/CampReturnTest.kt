package de.xclipsen.ircbridge.autominer

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which world changes the miners' way back takes for Hypixel's restart ([CampReturn.expectsWorldChange]). */
class CampReturnTest {
	private val camp = CampReturn({}, {})

	init {
		// Its default asks the running game.
		AutoMinerDebug.set(false)
	}

	@Test
	fun `an announced restart is expected until the next run`() {
		val now = System.currentTimeMillis()
		assertFalse(camp.expectsWorldChange())
		camp.restart.onMessage("§c[Important] §eThis server will restart soon: §bScheduled Reboot", now - 60_000)
		assertTrue(camp.expectsWorldChange())
		// Also for a second world change: the evacuation may lead through a lobby.
		assertTrue(camp.expectsWorldChange())
		camp.reset()
		assertFalse(camp.expectsWorldChange())
	}

	@Test
	fun `an announcement more than 5 minutes ago is about another server`() {
		camp.restart.onMessage("[Important] This server will restart soon", System.currentTimeMillis() - 301_000)
		assertFalse(camp.expectsWorldChange())
	}
}

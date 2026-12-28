package de.xclipsen.ircbridge.autominer

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which world changes the miners' way back takes for Hypixel's restart ([CampReturn.expectsWorldChange]). */
class CampReturnTest {
	private val camp = CampReturn({}, {})

	@Test
	fun `an announced restart is expected until the run is over`() {
		assertFalse(camp.expectsWorldChange())
		camp.onMessage("§c[Important] §eThis server will restart soon: §bScheduled Reboot", overlay = false)
		assertTrue(camp.expectsWorldChange())
		// Also for a second change: the evacuation may lead through a lobby.
		assertTrue(camp.expectsWorldChange())
		camp.reset()
		assertFalse(camp.expectsWorldChange())
	}

	@Test
	fun `neither the action bar nor another line announces one`() {
		camp.onMessage("[Important] This server will restart soon", overlay = true)
		camp.onMessage("[MVP+] Steve: [Important] This server will restart soon", overlay = false)
		assertFalse(camp.expectsWorldChange())
	}
}

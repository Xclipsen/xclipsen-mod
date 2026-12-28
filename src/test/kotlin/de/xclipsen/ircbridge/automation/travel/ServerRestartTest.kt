package de.xclipsen.ircbridge.automation.travel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Whether a world change is Hypixel's announced restart ([ServerRestart]). */
class ServerRestartTest {
	private val now = FakeWarpWorld.START_MS
	private var closing = -1
	private val lines = ArrayList<String>()
	private val restart = ServerRestart({ closing }, lines::add)

	@Test
	fun `the chat announcement counts for 5 minutes`() {
		assertFalse(restart.isExpected(now))
		restart.onMessage("§c[Important] §eThis server will restart soon: §bScheduled Reboot", now)
		assertTrue(restart.isExpected(now + 299_999))
		assertFalse(restart.isExpected(now + 300_000))
		restart.onMessage("[Important] This server will restart soon: Scheduled Reboot", now + 60_000)
		assertTrue(restart.isExpected(now + 300_000))
		assertEquals(listOf("RESTART announced: '[Important] This server will restart soon: Scheduled Reboot'"), lines)
		restart.reset()
		assertFalse(restart.isExpected(now + 60_001))
	}

	@Test
	fun `nobody can fake it in chat`() {
		restart.onMessage("[MVP+] Steve: [Important] This server will restart soon", now)
		restart.onMessage("This server will restart soon", now)
		assertFalse(restart.isExpected(now))
	}

	@Test
	fun `the sidebar's countdown counts while it shows, and after it for whoever ticks`() {
		closing = 65
		assertTrue(restart.isExpected(now))
		closing = -1
		assertFalse(restart.isExpected(now))
		closing = 1
		restart.tick(now)
		closing = -1
		restart.tick(now + 50)
		assertTrue(restart.isExpected(now + 50))
	}
}

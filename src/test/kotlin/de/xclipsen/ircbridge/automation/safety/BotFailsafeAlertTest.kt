package de.xclipsen.ircbridge.automation.safety

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BotFailsafeAlertTest {
	@Test
	fun `a stop alert waits for a world or a menu`() {
		assertTrue(BotFailsafeAlert.isSettled(changing = false, screenOpen = false, outOfWorld = false, disconnect = false), "in the world")
		assertTrue(BotFailsafeAlert.isSettled(changing = false, screenOpen = true, outOfWorld = false, disconnect = false), "a menu in the world")
		assertTrue(BotFailsafeAlert.isSettled(changing = false, screenOpen = true, outOfWorld = true, disconnect = false), "out of the world on a menu")
		assertFalse(BotFailsafeAlert.isSettled(changing = false, screenOpen = false, outOfWorld = true, disconnect = false), "between two worlds")
		assertFalse(BotFailsafeAlert.isSettled(changing = true, screenOpen = true, outOfWorld = false, disconnect = false), "a loading screen")
	}

	@Test
	fun `a disconnect alert waits until the client left the world`() {
		assertFalse(BotFailsafeAlert.isSettled(changing = false, screenOpen = false, outOfWorld = false, disconnect = true), "still in the world")
		assertFalse(BotFailsafeAlert.isSettled(changing = false, screenOpen = true, outOfWorld = false, disconnect = true), "the pause menu in the world")
		assertFalse(BotFailsafeAlert.isSettled(changing = true, screenOpen = true, outOfWorld = true, disconnect = true), "a connecting screen")
		assertTrue(BotFailsafeAlert.isSettled(changing = false, screenOpen = true, outOfWorld = true, disconnect = true), "the disconnect screen")
	}

	@Test
	fun `an alert is decided after two settled ticks or 15 s`() {
		assertFalse(BotFailsafeAlert.isDue(settledTicks = 1, waitedMs = 0L))
		assertTrue(BotFailsafeAlert.isDue(settledTicks = 2, waitedMs = 0L))
		assertFalse(BotFailsafeAlert.isDue(settledTicks = 0, waitedMs = 14_999L))
		assertTrue(BotFailsafeAlert.isDue(settledTicks = 0, waitedMs = 15_000L))
	}

	@Test
	fun `a request waits until a tick decides it`() {
		val alert = BotFailsafeAlert { null }
		assertFalse(alert.pending)
		alert.request(disconnect = false)
		assertTrue(alert.pending)
	}
}

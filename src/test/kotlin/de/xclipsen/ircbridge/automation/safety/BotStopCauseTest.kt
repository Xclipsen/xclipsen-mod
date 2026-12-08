package de.xclipsen.ircbridge.automation.safety

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BotStopCauseTest {
	@Test
	fun `only a failsafe stop plays the alert`() {
		assertTrue(BotStopCause.FAILSAFE.alerts)
		assertFalse(BotStopCause.USER.alerts, "keybind, command, module off")
		assertFalse(BotStopCause.END.alerts, "max runtime and other normal ends")
		assertEquals(listOf(BotStopCause.FAILSAFE), BotStopCause.entries.filter { it.alerts })
	}

	@Test
	fun `a failsafe stop says so in chat`() {
		assertEquals("stopped by a failsafe: player died", BotStopCause.FAILSAFE.announcement("player died"))
		assertEquals("stopped: stopped by command", BotStopCause.USER.announcement("stopped by command"))
		assertEquals("stopped: max runtime reached (30 min)", BotStopCause.END.announcement(BotMaxRuntime.reason(30)))
	}
}

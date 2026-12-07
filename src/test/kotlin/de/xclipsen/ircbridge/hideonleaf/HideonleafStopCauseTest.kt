package de.xclipsen.ircbridge.hideonleaf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HideonleafStopCauseTest {
	@Test
	fun `only a failsafe stop plays the alert`() {
		assertTrue(HideonleafStopCause.FAILSAFE.alerts)
		assertFalse(HideonleafStopCause.USER.alerts, "keybind, command, module off")
		assertFalse(HideonleafStopCause.END.alerts, "max runtime and other normal ends")
		assertEquals(listOf(HideonleafStopCause.FAILSAFE), HideonleafStopCause.entries.filter { it.alerts })
	}

	@Test
	fun `a failsafe stop says so in chat`() {
		assertEquals("stopped by a failsafe: player died", HideonleafStopCause.FAILSAFE.announcement("player died"))
		assertEquals("stopped: stopped by command", HideonleafStopCause.USER.announcement("stopped by command"))
		assertEquals("stopped: max runtime reached (30 min)", HideonleafStopCause.END.announcement(HideonleafMaxRuntime.reason(30)))
	}
}

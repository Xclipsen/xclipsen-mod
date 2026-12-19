package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals

class MacroRowStateTest {
	@Test
	fun `a running macro is running whatever else holds`() {
		assertEquals(
			MacroRowState.Running,
			MacroRowState.of(running = true, starting = true, otherRunning = "Hideonleaf Macro", blocker = "only works on Galatea"),
		)
	}

	@Test
	fun `a macro waiting for its loadout is starting`() {
		assertEquals(
			MacroRowState.Starting,
			MacroRowState.of(running = false, starting = true, otherRunning = null, blocker = "only works on Galatea"),
		)
	}

	@Test
	fun `another running macro blocks before the macro's own reason`() {
		assertEquals(
			MacroRowState.Blocked("Stop Auto Experiments first"),
			MacroRowState.of(running = false, starting = false, otherRunning = "Auto Experiments", blocker = "only works on Galatea"),
		)
	}

	@Test
	fun `the macro's own reason becomes a sentence`() {
		assertEquals(
			MacroRowState.Blocked("Only works on Galatea"),
			MacroRowState.of(running = false, starting = false, otherRunning = null, blocker = "only works on Galatea"),
		)
		assertEquals(
			MacroRowState.Blocked("Not on your Private Island"),
			MacroRowState.of(running = false, starting = false, otherRunning = null, blocker = " Not on your Private Island. "),
		)
	}

	@Test
	fun `without a reason the macro is ready`() {
		assertEquals(MacroRowState.Ready, MacroRowState.of(running = false, starting = false, otherRunning = null, blocker = null))
	}
}

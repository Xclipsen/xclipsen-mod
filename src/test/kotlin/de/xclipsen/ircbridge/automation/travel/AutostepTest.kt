package de.xclipsen.ircbridge.automation.travel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [Autostep]: the talisman read from the step height (kept through a bot's sneaks), and when a plan and the walk take a
 * rise as a step-up.
 */
class AutostepTest {
	@Test
	fun `a full-block step height is the talisman, vanilla's is not`() {
		assertTrue(Autostep.isAutostep(1.0))
		assertTrue(Autostep.isAutostep(1.5))
		assertFalse(Autostep.isAutostep(0.6))
		assertFalse(Autostep.isAutostep(0.0))
	}

	@Test
	fun `the tracker keeps the talisman through sneaks and drops it only after unsneaked ticks without it`() {
		val tracker = Autostep.Tracker()
		assertFalse(tracker.available)
		// Seen at once, even while sneaking.
		assertTrue(tracker.sample(1.0, shiftSent = true))
		assertTrue(tracker.available)
		// Sneaking (the server drops the step height then): still on, however long.
		repeat(100) { assertFalse(tracker.sample(0.6, shiftSent = true)) }
		assertTrue(tracker.available)
		// Released: the step height comes back a round trip later; until the settle time a vanilla reading changes nothing.
		repeat(Autostep.SETTLE_TICKS - 1) { assertFalse(tracker.sample(0.6, shiftSent = false)) }
		assertTrue(tracker.available)
		// A sneak in between restarts the settle time.
		tracker.sample(0.6, shiftSent = true)
		repeat(Autostep.SETTLE_TICKS - 1) { tracker.sample(0.6, shiftSent = false) }
		assertTrue(tracker.available)
		// Unsneaked for the whole settle time without it: the talisman is off (toggled or gone).
		assertTrue(tracker.sample(0.6, shiftSent = false))
		assertFalse(tracker.available)
		// Switched on again: seen with the next tick.
		assertTrue(tracker.sample(1.0, shiftSent = false))
		tracker.reset()
		assertFalse(tracker.available)
	}

	@Test
	fun `the step height to plan with stays the same through a sneak`() {
		val tracker = Autostep.Tracker()
		assertEquals(0.6, tracker.planned(0.6))
		tracker.sample(1.2, shiftSent = false)
		assertEquals(1.2, tracker.planned(1.2))
		// Hypixel takes the talisman's step back while sneaking and a few ticks longer.
		repeat(5) { tracker.sample(0.6, shiftSent = true) }
		assertEquals(1.2, tracker.planned(0.6))
		repeat(Autostep.SETTLE_TICKS) { tracker.sample(0.6, shiftSent = false) }
		assertEquals(0.6, tracker.planned(0.6))
	}

	@Test
	fun `the planner steps up a rise of at most a full block, dry and not right after an etherwarp`() {
		assertTrue(Autostep.plannedStepUp(autostep = true, rise = 1.0, dry = true, afterEtherwarp = false))
		assertTrue(Autostep.plannedStepUp(autostep = true, rise = 0.5, dry = true, afterEtherwarp = false))
		assertFalse(Autostep.plannedStepUp(autostep = false, rise = 1.0, dry = true, afterEtherwarp = false))
		// A carpet or snow on the higher floor: more than a block, a jump.
		assertFalse(Autostep.plannedStepUp(autostep = true, rise = 1.0625, dry = true, afterEtherwarp = false))
		// Out of water the body climbs with the jump key.
		assertFalse(Autostep.plannedStepUp(autostep = true, rise = 1.0, dry = false, afterEtherwarp = false))
		// The etherwarp's sneak was just released: the server may not have given the step height back yet.
		assertFalse(Autostep.plannedStepUp(autostep = true, rise = 1.0, dry = true, afterEtherwarp = true))
	}

	@Test
	fun `the walk steps up without the jump key only unsneaked and within the step height in force`() {
		assertTrue(Autostep.stepsUpNow(stepHeight = 1.0, rise = 1.0, sneak = false))
		assertTrue(Autostep.stepsUpNow(stepHeight = 1.0, rise = 0.75, sneak = false))
		// The talisman is off while sneaking: jump.
		assertFalse(Autostep.stepsUpNow(stepHeight = 1.0, rise = 1.0, sneak = true))
		// Vanilla step height (no talisman, or not back yet after a sneak): jump.
		assertFalse(Autostep.stepsUpNow(stepHeight = 0.6, rise = 1.0, sneak = false))
		assertFalse(Autostep.stepsUpNow(stepHeight = 1.0, rise = 1.0625, sneak = false))
		// Below vanilla's own step nobody jumps anyway.
		assertFalse(Autostep.stepsUpNow(stepHeight = 1.0, rise = 0.5, sneak = false))
	}
}

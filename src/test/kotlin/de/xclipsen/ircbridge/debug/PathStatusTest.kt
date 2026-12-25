package de.xclipsen.ircbridge.debug

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.ServerTickTracker
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What `/xclipsen dev path status` works out itself. */
class PathStatusTest {
	@AfterTest
	fun resetTicks() = ServerTickTracker.reset()

	@Test
	fun `the Speed stat does not contain the sprint bonus`() {
		assertEquals(330.0, PathValues.speedStat(0.33, 0.0), 1.0E-9)
		assertEquals(330.0, PathValues.speedStat(0.33 * 1.3, 0.3), 1.0E-9)
	}

	@Test
	fun `known places without warps are named`() {
		assertEquals("no (Glacite Mineshaft)", PathValues.warpAllowed(true, IslandType.MINESHAFT, null))
		assertEquals("no (Jungle Temple)", PathValues.warpAllowed(true, IslandType.CRYSTAL_HOLLOWS, "Jungle Temple"))
		assertEquals("no ban known", PathValues.warpAllowed(true, IslandType.CRYSTAL_HOLLOWS, "Jungle"))
		assertEquals("?", PathValues.warpAllowed(false, IslandType.NONE, null))
	}

	@Test
	fun `the sneak look reads the step height a second into the sneak`() {
		val look = SneakLook()
		assertNull(look.tick(1L, true, 0.6))
		look.arm(10L, 1.2)
		assertNull(look.tick(11L, false, 1.2))
		for (tick in 12L..30L) assertNull(look.tick(tick, true, if (tick < 15L) 1.2 else 0.6))
		assertEquals("step=0.60, standing=1.20, changedAfter=3t", look.tick(31L, true, 0.6))
		assertFalse(look.waiting)
	}

	@Test
	fun `a short sneak starts over and the wait ends`() {
		val look = SneakLook()
		look.arm(0L, null)
		for (tick in 1L..10L) look.tick(tick, true, 1.2)
		look.tick(11L, false, 1.2)
		assertTrue(look.waiting)
		for (tick in 12L..30L) assertNull(look.tick(tick, true, 1.2))
		assertEquals("step=1.20, standing=?, changedAfter=-", look.tick(31L, true, 1.2))
		look.arm(100L, 1.2)
		look.tick(101L + SneakLook.WAIT_TICKS, false, 1.2)
		assertFalse(look.waiting)
	}

	@Test
	fun `TPS counts the server ticks of the last ten seconds`() {
		ServerTickTracker.reset()
		assertNull(ServerTickTracker.tps(0L))
		// 15 server ticks a second for the first minute, then 20.
		for (second in 0 until 80) {
			ServerTickTracker.onClientTick(second * 1_000_000_000L)
			repeat(19) { ServerTickTracker.onClientTick(-1L) }
			repeat(if (second < 60) 15 else 20) { ServerTickTracker.onServerTick() }
			if (second == 0) assertNull(ServerTickTracker.tps(1_000_000_000L))
			if (second == 30) assertEquals(15.0, ServerTickTracker.tps(31_000_000_000L)!!, 1.0E-6)
		}
		assertEquals(20.0, ServerTickTracker.tps(80_000_000_000L)!!, 1.0E-6)
	}

	@Test
	fun `a server without ping packets has no TPS`() {
		ServerTickTracker.reset()
		for (tick in 0 until 200) ServerTickTracker.onClientTick(tick * 50_000_000L)
		assertNull(ServerTickTracker.tps(10_000_000_000L))
		// A few stray ones are no tick count either.
		repeat(3) { ServerTickTracker.onServerTick() }
		assertNull(ServerTickTracker.tps(10_000_000_000L))
	}
}

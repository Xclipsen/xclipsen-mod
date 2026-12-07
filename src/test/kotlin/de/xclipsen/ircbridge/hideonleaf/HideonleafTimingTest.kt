package de.xclipsen.ircbridge.hideonleaf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The planner's cost model: turn, fall and walk times behave like the bot's camera and Minecraft's physics. */
class HideonleafTimingTest {
	@Test
	fun `turn time grows with the angle, ignores its sign and stops at a half turn`() {
		assertEquals(0.0, HideonleafTiming.turnTicks(0.0))
		var previous = 0.0
		var degrees = 0.0
		while (degrees <= 180.0) {
			val ticks = HideonleafTiming.turnTicks(degrees)
			assertTrue(ticks >= previous, "turnTicks($degrees) = $ticks < $previous")
			assertEquals(ticks, HideonleafTiming.turnTicks(-degrees))
			previous = ticks
			degrees += 0.5
		}
		// Any turn at all is one precise settle; a half turn is the slowest.
		assertEquals(HideonleafTiming.CORRECTION, HideonleafTiming.turnTicks(0.1))
		assertEquals(HideonleafTiming.turnTicks(180.0), HideonleafTiming.turnTicks(400.0))
	}

	@Test
	fun `angles wrap the yaw like a camera turn`() {
		assertEquals(20.0, HideonleafTiming.angle(170.0f, 0.0f, -170.0f, 0.0f), 1.0E-4)
		assertEquals(30.0, HideonleafTiming.angle(0.0f, 0.0f, 0.0f, 30.0f), 1.0E-4)
		assertEquals(50.0, HideonleafTiming.angle(0.0f, 0.0f, 30.0f, 40.0f), 1.0E-4)
		assertEquals(20.0, HideonleafTiming.yawAngle(-170.0f, 170.0f), 1.0E-4)
	}

	@Test
	fun `falls take the ticks of Minecraft gravity`() {
		assertEquals(0.0, HideonleafTiming.fallTicks(0.0))
		// v = (v + 0.08) * 0.98 per tick: 0.08, 0.23, 0.46, 0.77, 1.15, ... 2.69, 3.35 blocks fallen.
		assertEquals(5.0, HideonleafTiming.fallTicks(1.0))
		assertEquals(9.0, HideonleafTiming.fallTicks(3.0))
		assertTrue(HideonleafTiming.fallTicks(0.2) >= 1.0)
	}

	@Test
	fun `sprinting at Speed 350 covers about a block per tick`() {
		val request = HideonleafPlanRequest(
			1L, 0L, 0.5, 101.0, 0.5, HideonleafGoal(HideonleafGoal.Kind.NEAR, 10, 101, 0, 1.0), 57.0, 12.0,
			allowEther = true, allowAotv = true, blocked = it.unimi.dsi.fastutil.longs.LongOpenHashSet(), movementSpeed = 0.35,
		)
		assertEquals(0.98, 1.0 / request.walkTicksPerBlock, 0.01)
		// Without a known speed, the walk cost factor stands in for it (vanilla sprinting: about 3.6 ticks per block).
		val vanilla = HideonleafPlanRequest(
			1L, 0L, 0.5, 101.0, 0.5, HideonleafGoal(HideonleafGoal.Kind.NEAR, 10, 101, 0, 1.0), 57.0, 12.0,
			allowEther = true, allowAotv = true, blocked = it.unimi.dsi.fastutil.longs.LongOpenHashSet(),
		)
		assertEquals(3.56, vanilla.walkTicksPerBlock, 0.01)
	}
}

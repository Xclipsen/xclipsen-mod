package de.xclipsen.ircbridge.automation.safety

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ServerRotationsTest {
	@BeforeTest
	@AfterTest
	fun clear() = ServerRotations.clear()

	@Test
	fun `a turn across the yaw seam is the short way round`() {
		assertEquals(2.0f, ServerRotations.turnDegrees(179.0f, 0.0f, -179.0f, 0.0f), 1e-4f)
		assertEquals(2.0f, ServerRotations.turnDegrees(-179.0f, 0.0f, 179.0f, 0.0f), 1e-4f)
		assertEquals(20.0f, ServerRotations.turnDegrees(-170.0f, 0.0f, 170.0f, 0.0f), 1e-4f)
		assertEquals(180.0f, ServerRotations.turnDegrees(0.0f, 0.0f, 180.0f, 0.0f), 1e-4f)
	}

	@Test
	fun `a yaw beyond one turn counts modulo 360, as the camera's continuous yaw may run past 180`() {
		// HumanRotation never folds yaw back: 540 and 180 look the same way, a packet setting 175 turns 5 degrees.
		assertEquals(5.0f, ServerRotations.turnDegrees(540.0f, 0.0f, 175.0f, 0.0f), 1e-3f)
		assertEquals(0.0f, ServerRotations.turnDegrees(-720.0f, 10.0f, 0.0f, 10.0f), 1e-3f)
	}

	@Test
	fun `yaw and pitch add up`() {
		assertEquals(30.0f, ServerRotations.turnDegrees(10.0f, -20.0f, 30.0f, -30.0f), 1e-4f)
		assertEquals(90.0f, ServerRotations.turnDegrees(0.0f, -45.0f, 0.0f, 45.0f), 1e-4f)
	}

	@Test
	fun `a packet that keeps the rotation records nothing`() {
		ServerRotations.record("position packet", 5, 12.5f, 3.0f, 12.5f, 3.0f)
		assertEquals(0L, ServerRotations.sequence)
		assertNull(ServerRotations.largestSince(0) { true })
	}

	@Test
	fun `the largest new turn is read, older ones and excluded ticks are not`() {
		ServerRotations.record("position packet", 10, 0.0f, 0.0f, 40.0f, 0.0f)
		val seen = ServerRotations.sequence
		ServerRotations.record("rotation packet", 11, 0.0f, 0.0f, 10.0f, 0.0f)
		ServerRotations.record("position packet", 12, 0.0f, 0.0f, 0.0f, 30.0f)
		val turn = assertNotNull(ServerRotations.largestSince(seen) { true })
		assertEquals(30.0f, turn.degrees, 1e-4f)
		assertEquals(12L, turn.tick)
		assertEquals("position packet", turn.source)
		// Tick 12 belongs to the bot's own teleport: only the small turn of tick 11 is left.
		assertEquals(10.0f, assertNotNull(ServerRotations.largestSince(seen) { it != 12L }).degrees, 1e-4f)
		assertNull(ServerRotations.largestSince(ServerRotations.sequence) { true }, "nothing after the newest")
	}

	@Test
	fun `only the newest turns are kept`() {
		ServerRotations.record("position packet", 1, 0.0f, 0.0f, 90.0f, 0.0f)
		repeat(ServerRotations.CAPACITY) { ServerRotations.record("rotation packet", 2L + it, 0.0f, 0.0f, 5.0f, 0.0f) }
		assertEquals(5.0f, assertNotNull(ServerRotations.largestSince(0) { true }).degrees, 1e-4f)
	}
}

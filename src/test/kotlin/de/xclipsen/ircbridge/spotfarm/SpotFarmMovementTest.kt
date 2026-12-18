package de.xclipsen.ircbridge.spotfarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpotFarmMovementTest {
	private val minDistance = SpotFarmOptions.DEFAULT_TELEPORT_MIN_DISTANCE

	@Test
	fun `teleports to the spot need the option and an aotv in the hotbar`() {
		assertTrue(SpotFarmMovement.teleportsToSpot(option = true, hasAotv = true))
		assertFalse(SpotFarmMovement.teleportsToSpot(option = false, hasAotv = true), "option off: walking only")
		assertFalse(SpotFarmMovement.teleportsToSpot(option = true, hasAotv = false), "no AOTV in the hotbar: walking only")
	}

	@Test
	fun `inside the area a target closer than the minimum distance is walked to`() {
		assertFalse(SpotFarmMovement.teleportsInArea(true, true, 9.9, minDistance, otherLevel = false, obstructed = false))
		assertTrue(SpotFarmMovement.teleportsInArea(true, true, 10.0, minDistance, otherLevel = false, obstructed = false))
		assertTrue(SpotFarmMovement.teleportsInArea(true, true, 25.0, minDistance, otherLevel = false, obstructed = false))
		assertFalse(SpotFarmMovement.teleportsInArea(true, true, 25.0, 30, otherLevel = false, obstructed = false), "the setting moves the limit")
	}

	@Test
	fun `a close target on another level or behind an obstacle may be teleported to`() {
		assertTrue(SpotFarmMovement.teleportsInArea(true, true, 4.0, minDistance, otherLevel = true, obstructed = false))
		assertTrue(SpotFarmMovement.teleportsInArea(true, true, 4.0, minDistance, otherLevel = false, obstructed = true))
		assertTrue(SpotFarmMovement.otherLevel(64.0, 66.0))
		assertTrue(SpotFarmMovement.otherLevel(64.0, 61.5))
		assertFalse(SpotFarmMovement.otherLevel(64.0, 65.0), "a one-block step is the same level")
	}

	@Test
	fun `without the option or an aotv the bot never teleports inside the area`() {
		for (otherLevel in listOf(false, true)) for (obstructed in listOf(false, true)) {
			assertFalse(SpotFarmMovement.teleportsInArea(false, true, 50.0, minDistance, otherLevel, obstructed), "option off")
			assertFalse(SpotFarmMovement.teleportsInArea(true, false, 50.0, minDistance, otherLevel, obstructed), "no AOTV")
		}
	}

	@Test
	fun `a close target in a straight line is chased directly`() {
		assertEquals(SpotFarmMovement.Approach.DIRECT, SpotFarmMovement.approach(4.2, straightLine = true))
		assertEquals(SpotFarmMovement.Approach.DIRECT, SpotFarmMovement.approach(SpotFarmMovement.DIRECT_CHASE_DISTANCE, straightLine = true))
		assertEquals(SpotFarmMovement.Approach.PLAN, SpotFarmMovement.approach(4.2, straightLine = false))
		assertEquals(SpotFarmMovement.Approach.PLAN, SpotFarmMovement.approach(5.5, straightLine = true))
	}

	@Test
	fun `the direct chase walks toward the target and strafes when it lies to the side`() {
		// Yaw 0 looks along +Z; yaw grows clockwise seen from above (yaw 90 looks along -X).
		val ahead = SpotFarmMovement.chaseKeys(0f, 0.0, 4.5, blocked = false, onGround = true)
		assertTrue(ahead.forward && ahead.sprint && !ahead.left && !ahead.right && !ahead.jump, "ahead: $ahead")
		val near = SpotFarmMovement.chaseKeys(0f, 0.0, 2.0, blocked = false, onGround = true)
		assertTrue(near.forward && !near.sprint, "near: $near")
		val right = SpotFarmMovement.chaseKeys(0f, -2.0, 2.0, blocked = false, onGround = true)
		assertTrue(right.forward && right.right && !right.left && !right.sprint, "45 degrees to the right: $right")
		val left = SpotFarmMovement.chaseKeys(0f, 2.0, 2.0, blocked = false, onGround = true)
		assertTrue(left.forward && left.left && !left.right, "45 degrees to the left: $left")
		val turned = SpotFarmMovement.chaseKeys(90f, -4.0, 0.0, blocked = false, onGround = true)
		assertTrue(turned.forward && turned.sprint && !turned.left && !turned.right, "yaw 90 faces -X: $turned")
	}

	@Test
	fun `the direct chase turns first, jumps steps and stops on the target`() {
		assertTrue(SpotFarmMovement.chaseKeys(0f, 0.0, -3.0, blocked = false, onGround = true).none, "behind: turn first")
		val beside = SpotFarmMovement.chaseKeys(0f, -3.0, 0.0, blocked = false, onGround = true)
		assertTrue(beside.right && !beside.forward && !beside.left, "90 degrees off: strafe while the camera turns: $beside")
		val wide = SpotFarmMovement.chaseKeys(0f, -3.0, 1.0, blocked = false, onGround = true)
		assertTrue(wide.forward && wide.right, "72 degrees off: forward stays down while turning: $wide")
		assertTrue(SpotFarmMovement.chaseKeys(0f, 0.0, 0.0, blocked = false, onGround = true).none, "on the target")
		assertTrue(SpotFarmMovement.chaseKeys(0f, 0.0, 3.0, blocked = true, onGround = true).jump, "a step ahead")
		assertFalse(SpotFarmMovement.chaseKeys(0f, 0.0, 3.0, blocked = true, onGround = false).jump, "no jump in the air")
		assertTrue(SpotFarmMovement.chaseKeys(350f, 0.0, 3.0, blocked = false, onGround = true).forward, "yaw wraps around")
		assertFalse(
			SpotFarmMovement.chaseKeys(0f, 0.0, 3.0, blocked = true, onGround = true, stepsUp = true).jump,
			"the Autostep Talisman walks up the step: no jump",
		)
	}

	@Test
	fun `the choice between chase and trip has hysteresis`() {
		val limit = SpotFarmMovement.DIRECT_CHASE_DISTANCE
		val band = SpotFarmMovement.CHASE_HYSTERESIS
		assertEquals(SpotFarmMovement.Approach.DIRECT, SpotFarmMovement.approach(limit + band * 0.5, straightLine = true, chasing = true))
		assertEquals(SpotFarmMovement.Approach.PLAN, SpotFarmMovement.approach(limit + band * 1.5, straightLine = true, chasing = true))
		assertEquals(SpotFarmMovement.Approach.PLAN, SpotFarmMovement.approach(limit - band * 0.5, straightLine = true, tripRunning = true))
		assertEquals(SpotFarmMovement.Approach.DIRECT, SpotFarmMovement.approach(limit - band * 1.5, straightLine = true, tripRunning = true))
		assertEquals(SpotFarmMovement.Approach.PLAN, SpotFarmMovement.approach(1.0, straightLine = false, chasing = true))
	}

	@Test
	fun `a trip toward a target ends in attack range`() {
		// The fight measures from the eyes (1.62 above the feet) to the target's box (0.6 wide, 1.95 high); the trip
		// from feet to feet. On the same level, feet at the trip radius are in range from every side.
		for (range in doubleArrayOf(2.5, 3.0, 3.5, 4.5)) {
			val radius = SpotFarmMovement.tripRadius(range)
			for (degrees in 0 until 360 step 15) {
				val x = radius * kotlin.math.cos(Math.toRadians(degrees.toDouble()))
				val z = radius * kotlin.math.sin(Math.toRadians(degrees.toDouble()))
				val bx = x.coerceIn(-0.3, 0.3)
				val bz = z.coerceIn(-0.3, 0.3)
				val eyeToBox = kotlin.math.sqrt((x - bx) * (x - bx) + (z - bz) * (z - bz))
				assertTrue(eyeToBox <= range, "range $range at $degrees degrees: $eyeToBox")
			}
			assertTrue(radius < range, "the fight takes over before the trip would end")
		}
	}

	@Test
	fun `in range forward is let go so the coast ends near the target`() {
		// Sprinting at Speed 400 (about 0.6 blocks per tick after drag, 0.51 push) the coast with one more press is ~2.5.
		assertFalse(SpotFarmMovement.keepsClosing(3.3, 0.6, 0.51), "at the edge of range the coast already reaches the target")
		assertTrue(SpotFarmMovement.keepsClosing(5.0, 0.6, 0.51))
		assertTrue(SpotFarmMovement.keepsClosing(2.5, 0.0, 0.0), "standing: nothing to let go")
	}

	@Test
	fun `the reaction after a kill is short and jittered by the variation`() {
		val random = java.util.Random(5)
		val calm = (0 until 200).map { SpotFarmMovement.reactionMs(0.0, random) }
		val varied = (0 until 200).map { SpotFarmMovement.reactionMs(1.0, random) }
		assertTrue(calm.all { it in 150L..190L }, "variation 0: ${calm.min()}..${calm.max()}")
		assertTrue(varied.all { it in 150L..300L } && varied.max() > 260L, "variation 1: ${varied.min()}..${varied.max()}")
	}
}

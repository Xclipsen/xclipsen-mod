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
	fun `plans are requested again only when the target moved or the plan ended, at most once a second`() {
		assertTrue(SpotFarmMovement.replanDue(planActive = false, goalToTarget = 0.0, sinceLastRequestMs = 5_000L), "no plan runs")
		assertFalse(SpotFarmMovement.replanDue(planActive = false, goalToTarget = 0.0, sinceLastRequestMs = 999L), "never twice within a second")
		assertFalse(SpotFarmMovement.replanDue(planActive = true, goalToTarget = 2.9, sinceLastRequestMs = 5_000L), "the target is still near the goal")
		assertTrue(SpotFarmMovement.replanDue(planActive = true, goalToTarget = 3.5, sinceLastRequestMs = 1_000L), "the target moved away from the goal")
		assertFalse(SpotFarmMovement.replanDue(planActive = true, goalToTarget = 30.0, sinceLastRequestMs = 50L))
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
		assertTrue(SpotFarmMovement.chaseKeys(0f, -3.0, 0.0, blocked = false, onGround = true).none, "90 degrees off: turn first")
		assertTrue(SpotFarmMovement.chaseKeys(0f, 0.0, 0.0, blocked = false, onGround = true).none, "on the target")
		assertTrue(SpotFarmMovement.chaseKeys(0f, 0.0, 3.0, blocked = true, onGround = true).jump, "a step ahead")
		assertFalse(SpotFarmMovement.chaseKeys(0f, 0.0, 3.0, blocked = true, onGround = false).jump, "no jump in the air")
		assertTrue(SpotFarmMovement.chaseKeys(350f, 0.0, 3.0, blocked = false, onGround = true).forward, "yaw wraps around")
	}
}

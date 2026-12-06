package de.xclipsen.ircbridge.hideonleaf

import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Shulker centre at the origin (y 0.5), we stand on +x, the other player on +z. */
class HideonleafInterceptTest {
	private val limits = HideonleafIntercept.Limits(
		reach = 2.4, minBulletShulker = 1.8, minStandShulker = 3.5, startupTicks = 3, maxTicks = 30, hitMargin = 0.8,
	)

	private fun foreign(bx: Double, bz: Double, dx: Double, dz: Double, ourX: Double = 5.5, otherZ: Double = 3.0) =
		HideonleafIntercept.foreignMotion(
			bx, 0.5, bz, dx, 0.0, dz, 0.0, 0.5, 0.0,
			ourX, 1.62, 0.0, 0.0, 0.9, otherZ, 0.02,
		)

	@Test
	fun `a bullet flying from the shulker to the other player is foreign`() {
		assertTrue(foreign(0.0, 1.0, 0.0, 0.25))
	}

	@Test
	fun `a bullet flying at us is not foreign`() {
		assertFalse(foreign(1.0, 0.0, 0.25, 0.0))
	}

	@Test
	fun `a bullet flying back to the shulker is not foreign`() {
		assertFalse(foreign(0.0, 2.0, 0.0, -0.25))
	}

	@Test
	fun `a bullet pointing more at us than at the other player is not foreign`() {
		// Diagonal, mostly towards +x: it closes in on us faster than the epsilon.
		assertFalse(foreign(0.5, 0.5, 0.25, 0.1))
	}

	@Test
	fun `a standing bullet is not foreign`() {
		assertFalse(foreign(0.0, 1.0, 0.0, 0.0))
	}

	@Test
	fun `closing is the speed component towards the target`() {
		assertEquals(0.25, HideonleafIntercept.closing(0.0, 0.0, 0.0, 0.25, 0.0, 0.0, 5.0, 0.0, 0.0), 1.0E-9)
		assertEquals(0.0, HideonleafIntercept.closing(0.0, 0.0, 0.0, 0.0, 0.0, 0.25, 5.0, 0.0, 0.0), 1.0E-9)
	}

	private fun plan(
		feetX: Double, feetZ: Double, bz: Double, dz: Double, walkSpeed: Double = 0.5, otherZ: Double = Double.NaN,
		bx: Double = 0.0,
	) = HideonleafIntercept.plan(
		feetX, feetZ, 1.62,
		bx, 1.0, bz, 0.0, 0.0, dz,
		0.0, 0.5, 0.0,
		if (otherZ.isNaN()) Double.NaN else 0.0, 0.9, otherZ,
		walkSpeed, limits,
	)

	@Test
	fun `a bullet already in reach needs no walk`() {
		val plan = plan(feetX = 4.0, feetZ = 2.0, bz = 2.0, dz = 0.2, bx = 2.5)
		assertNull(plan.problem)
		assertEquals(4.0, plan.x, 1.0E-9)
		assertEquals(2.0, plan.z, 1.0E-9)
		assertEquals(0, plan.ticks)
	}

	@Test
	fun `the walk ends where the bullet path comes within reach, outside the shulker limit`() {
		// We stand at (5.5, 0); the bullet flies along +z from the shulker at x 0.
		val plan = plan(feetX = 5.5, feetZ = 0.0, bz = 1.0, dz = 0.25)
		assertNull(plan.problem)
		val reachHorizontal = sqrt(2.4 * 2.4 - 0.62 * 0.62)
		val bulletZ = 1.0 + 0.25 * plan.ticks
		val gap = sqrt((plan.x - 0.0) * (plan.x - 0.0) + (plan.z - bulletZ) * (plan.z - bulletZ))
		assertEquals(reachHorizontal, gap, 1.0E-6)
		assertTrue(sqrt(plan.x * plan.x + plan.z * plan.z) >= 3.5)
		val walk = sqrt((plan.x - 5.5) * (plan.x - 5.5) + plan.z * plan.z)
		assertTrue(walk <= 0.5 * (plan.ticks - 3) + 1.0E-9, "walk $walk in ${plan.ticks} ticks")
	}

	@Test
	fun `a path that only comes in reach inside the shulker limit is given up`() {
		// Standing at 3.6 on the far side: every reachable point needs a walk past the shell.
		val plan = plan(feetX = 0.0, feetZ = -3.6, bz = 1.0, dz = 0.25, walkSpeed = 2.0)
		assertNotNull(plan.problem)
	}

	@Test
	fun `a bullet that hits the other player first is given up`() {
		// The other player stands 2.5 out: the bullet is there long before a slow walk from 7 blocks gets close.
		val plan = plan(feetX = 7.0, feetZ = 0.0, bz = 1.0, dz = 0.3, walkSpeed = 0.1, otherZ = 2.5)
		assertNotNull(plan.problem)
	}

	@Test
	fun `points next to the shulker are skipped`() {
		// In reach of the feet right away, but the bullet is still at the shell: the plan waits for it to get out.
		val plan = plan(feetX = 1.5, feetZ = 2.5, bz = 0.6, dz = 0.25)
		assertNull(plan.problem)
		assertTrue(plan.ticks > 0)
		assertTrue(0.6 + 0.25 * plan.ticks > 1.8 - 0.5)
	}

	@Test
	fun `segment distance clamps to the end points`() {
		assertEquals(1.0, HideonleafIntercept.segmentDistance(-1.0, 1.0, 1.0, 1.0, 0.0, 0.0), 1.0E-9)
		assertEquals(5.0, HideonleafIntercept.segmentDistance(3.0, 4.0, 6.0, 8.0, 0.0, 0.0), 1.0E-9)
	}
}

package de.xclipsen.ircbridge.hideonleaf

import kotlin.math.abs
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

	// ── Throws: Hypixel reuses one bullet entity for the whole rally ──

	@Test
	fun `a bullet back at the shulker is a new throw that may be chased again`() {
		val throws = HideonleafIntercept.Throws(2.0)
		assertTrue(throws.observe(7, 0.6), "thrown: first seen at the shell")
		assertFalse(throws.observe(7, 1.4), "still the same throw")
		assertTrue(throws.mayChase(7))
		throws.markChased(7)
		assertFalse(throws.mayChase(7))
		assertFalse(throws.observe(7, 5.0), "out at the other player")
		assertFalse(throws.mayChase(7), "chased once per throw")
		assertTrue(throws.observe(7, 1.9), "back at the shell: thrown again")
		assertTrue(throws.mayChase(7))
	}

	@Test
	fun `a bullet already in flight at the fight start qualifies once it passes the shulker`() {
		val throws = HideonleafIntercept.Throws(2.0)
		assertFalse(throws.observe(3, 8.0))
		assertFalse(throws.fromShulker(3))
		assertFalse(throws.mayChase(3))
		assertFalse(throws.any())
		assertTrue(throws.observe(3, 1.0))
		assertTrue(throws.fromShulker(3))
		assertTrue(throws.mayChase(3))
		assertTrue(throws.any())
	}

	@Test
	fun `a lost bullet is never clicked or chased until its next throw`() {
		val throws = HideonleafIntercept.Throws(2.0)
		throws.observe(5, 0.5)
		throws.observe(5, 4.0)
		throws.markChased(5)
		throws.markLost(5)
		assertTrue(throws.isLost(5))
		assertFalse(throws.observe(5, 3.0))
		assertTrue(throws.isLost(5))
		assertFalse(throws.mayChase(5))
		assertTrue(throws.observe(5, 1.0))
		assertFalse(throws.isLost(5))
		assertTrue(throws.mayChase(5))
	}

	@Test
	fun `untracked bullets are forgotten`() {
		val throws = HideonleafIntercept.Throws(2.0)
		throws.observe(1, 0.5)
		throws.observe(2, 0.5)
		throws.retainAll(setOf(2))
		assertFalse(throws.fromShulker(1))
		assertTrue(throws.fromShulker(2))
		throws.clear()
		assertFalse(throws.any())
	}

	// ── A running chase checks its bullet ──

	private fun course(bz: Double, dz: Double, otherZ: Double = 3.0) = HideonleafIntercept.chaseCourse(
		0.0, 0.5, bz, 0.0, 0.0, dz, 0.0, 0.5, 0.0,
		if (otherZ.isNaN()) Double.NaN else 0.0, 0.9, otherZ, 0.02,
	)

	@Test
	fun `a bullet still flying to the other player stays on course`() {
		assertEquals(HideonleafIntercept.Course.ON_COURSE, course(bz = 1.5, dz = 0.25))
	}

	@Test
	fun `a bullet the other player deflected flies back to the shulker and ends the chase`() {
		assertEquals(HideonleafIntercept.Course.BACK_TO_SHULKER, course(bz = 2.5, dz = -0.25))
	}

	@Test
	fun `a bullet that no longer closes in on the other player is off course`() {
		// Past them at z 3.5, still flying on along +z.
		assertEquals(HideonleafIntercept.Course.OFF_COURSE, course(bz = 3.5, dz = 0.25))
	}

	@Test
	fun `without the other player only a return to the shulker counts`() {
		assertEquals(HideonleafIntercept.Course.ON_COURSE, course(bz = 3.5, dz = 0.25, otherZ = Double.NaN))
		assertEquals(HideonleafIntercept.Course.BACK_TO_SHULKER, course(bz = 2.5, dz = -0.25, otherZ = Double.NaN))
	}

	@Test
	fun `a standing chased bullet says nothing`() {
		assertEquals(HideonleafIntercept.Course.ON_COURSE, course(bz = 2.5, dz = 0.0))
	}

	@Test
	fun `a deflected bullet is returning, an incoming one or one coming through us is not`() {
		// Ours from the shulker at our eyes on +x, and the same bullet deflected back.
		assertFalse(HideonleafIntercept.returning(2.0, 0.5, 0.0, 0.25, 0.0, 0.0, 0.0, 0.5, 0.0, 5.5, 1.62, 0.0, 0.02))
		assertTrue(HideonleafIntercept.returning(2.0, 0.5, 0.0, -0.25, 0.0, 0.0, 0.0, 0.5, 0.0, 5.5, 1.62, 0.0, 0.02))
		// We stand in its way back: it comes at us as much as at the shulker.
		assertFalse(HideonleafIntercept.returning(4.0, 0.5, 0.0, -0.25, 0.0, 0.0, 0.0, 0.5, 0.0, 2.0, 0.5, 0.0, 0.02))
	}

	// ── Intercept Bullets off: bullets flying at another player are not ours ──

	@Test
	fun `a bullet passing close by on its way to the other player flies at them`() {
		// We stand at the origin (body y 0.9), the other player 6 blocks along +x and 1.5 to the side; the bullet passes
		// us 1.5 to the side, within click reach of the eyes.
		assertTrue(HideonleafIntercept.fliesAtOther(-2.0, 0.9, 1.5, 0.25, 0.0, 0.0, 0.0, 0.9, 0.0, 6.0, 0.9, 1.5, 0.02))
	}

	@Test
	fun `a bullet at us does not fly at a player beside or behind us`() {
		// From +x straight at our body; one player a block beside us, one right behind us.
		assertFalse(HideonleafIntercept.fliesAtOther(4.0, 0.9, 0.0, -0.25, 0.0, 0.0, 0.0, 0.9, 0.0, 0.0, 0.9, 1.0, 0.02))
		assertFalse(HideonleafIntercept.fliesAtOther(4.0, 0.9, 0.0, -0.25, 0.0, 0.0, 0.0, 0.9, 0.0, -1.0, 0.9, 0.0, 0.02))
		assertFalse(HideonleafIntercept.fliesAtOther(4.0, 0.9, 0.0, 0.0, 0.0, 0.0, 0.0, 0.9, 0.0, 6.0, 0.9, 0.0, 0.02))
	}

	// ── Chase walk: stops decided one tick ahead ──

	@Test
	fun `keys follow Minecraft's camera relative movement`() {
		// Yaw 0 faces +z; the left strafe moves along +x there.
		assertEquals(listOf(1, 0), HideonleafIntercept.keyAxes(0.0f, 0.0, 2.0, 0.15).toList())
		assertEquals(listOf(0, 1), HideonleafIntercept.keyAxes(0.0f, 2.0, 0.0, 0.15).toList())
		assertEquals(listOf(-1, -1), HideonleafIntercept.keyAxes(0.0f, -1.0, -1.0, 0.15).toList())
		assertEquals(listOf(1, 0), HideonleafIntercept.keyAxes(0.0f, 0.1, 2.0, 0.15).toList(), "the side axis stays in its deadzone")
		val diagonal = HideonleafIntercept.keyPush(0.0f, 1, 1, 0.2)
		assertEquals(0.2 / sqrt(2.0), diagonal[0], 1.0E-9)
		assertEquals(0.2 / sqrt(2.0), diagonal[1], 1.0E-9)
		val none = HideonleafIntercept.keyPush(90.0f, 0, 0, 0.2)
		assertEquals(0.0, none[0], 1.0E-9)
		assertEquals(0.0, none[1], 1.0E-9)
	}

	@Test
	fun `the next rest includes one more tick of the motion and the key push`() {
		// 5 out on +x, moving 0.3 towards the shulker with a 0.25 push the same way: rest at 5 - 2.3 * 0.55.
		assertEquals(5.0 - 2.3 * 0.55, HideonleafIntercept.nextRestDistance(5.0, 0.0, -0.3, 0.0, -0.25, 0.0, 2.3, 0.0, 0.0, 0.0), 1.0E-9)
		// The turn slack takes off its share of the push's coast.
		assertEquals(5.0 - 2.3 * 0.55 - 0.5 * 0.25 * 2.3, HideonleafIntercept.nextRestDistance(5.0, 0.0, -0.3, 0.0, -0.25, 0.0, 2.3, 0.5, 0.0, 0.0), 1.0E-9)
	}

	@Test
	fun `a walk stops nearest its stand point and a stopped one starts again only beyond its radius`() {
		// Far: one more tick ends nearer.
		assertTrue(HideonleafIntercept.keepWalking(2.0, 0.31, 0.25, 2.3, walking = true, startRadius = 0.3))
		// 0.9 to go: letting go now rests 0.19 short, one more tick 0.39 past.
		assertFalse(HideonleafIntercept.keepWalking(0.9, 0.31, 0.25, 2.3, walking = true, startRadius = 0.3))
		// Standing: only beyond the start radius.
		assertFalse(HideonleafIntercept.keepWalking(0.5, 0.0, 0.07, 2.3, walking = false, startRadius = 0.6))
		assertTrue(HideonleafIntercept.keepWalking(0.7, 0.0, 0.07, 2.3, walking = false, startRadius = 0.6))
	}

	/**
	 * Minecraft's ground movement (each tick: move by the motion plus the key push, keep 0.546 of it, zero below 0.003 per
	 * axis) walking towards a stand point with the chase's stop rule: [oneTickAhead] the bot's, otherwise the old one
	 * that decided from the coast of the current motion. The camera turns [turn] degrees before each tick. Returns the
	 * horizontal distance to the shulker (origin) where the player comes to rest after the first stop.
	 */
	private fun restAfterWalk(
		startX: Double, startZ: Double, standX: Double, standZ: Double, yaw: Float, attribute: Double, turn: Float,
		oneTickAhead: Boolean,
	): Double {
		val coast = 2.3
		val pushSpeed = attribute * 0.98
		var x = startX
		var z = startZ
		var vx = 0.0
		var vz = 0.0
		var camera = yaw
		var walking = false
		var stopped = false
		for (tick in 0 until 400) {
			var keys = intArrayOf(0, 0)
			if (!stopped) {
				val dx = standX - x
				val dz = standZ - z
				val remaining = sqrt(dx * dx + dz * dz)
				keys = HideonleafIntercept.keyAxes(camera, dx, dz, 0.15)
				val push = HideonleafIntercept.keyPush(camera, keys[0], keys[1], pushSpeed)
				val walk = if (oneTickAhead) {
					val along = if (remaining > 1.0E-6) (vx * dx + vz * dz) / remaining else 0.0
					val alongPush = if (remaining > 1.0E-6) (push[0] * dx + push[1] * dz) / remaining else 0.0
					HideonleafIntercept.nextRestDistance(x, z, vx, vz, push[0], push[1], coast, 0.5, 0.0, 0.0) > 3.5 &&
						HideonleafIntercept.keepWalking(remaining, along, alongPush, coast, walking, 0.3)
				} else {
					val velocity = sqrt(vx * vx + vz * vz)
					val coastX = x + vx * coast
					val coastZ = z + vz * coast
					remaining - velocity * coast > 0.3 && sqrt(coastX * coastX + coastZ * coastZ) > 3.5
				}
				if (walking && !walk) stopped = true
				walking = walk
			}
			camera += turn
			val push = if (walking && !stopped) HideonleafIntercept.keyPush(camera, keys[0], keys[1], pushSpeed) else doubleArrayOf(0.0, 0.0)
			val mx = vx + push[0]
			val mz = vz + push[1]
			x += mx
			z += mz
			vx = if (abs(mx * 0.546) < 0.003) 0.0 else mx * 0.546
			vz = if (abs(mz * 0.546) < 0.003) 0.0 else mz * 0.546
			if (stopped && vx == 0.0 && vz == 0.0) break
		}
		return sqrt(x * x + z * z)
	}

	@Test
	fun `a chase never comes to rest inside the shulker limit, even with 8-way keys and a turning camera`() {
		var oldInside = 0
		for (attribute in doubleArrayOf(0.1, 0.26, 0.4)) {
			for (yawStep in 0 until 24) {
				val yaw = yawStep * 15.0f + 7.0f
				for (turn in floatArrayOf(0.0f, 10.0f, -10.0f)) {
					for (start in 0 until 10) {
						val from = 6.0 + start * 0.13
						// Straight in to a stand point on the limit, and round the shulker to one just outside it.
						val radial = restAfterWalk(from, 0.0, 3.5, 0.0, yaw, attribute, turn, oneTickAhead = true)
						assertTrue(radial >= 3.5 - 1.0E-9, "radial rest $radial (attribute $attribute yaw $yaw turn $turn from $from)")
						val round = restAfterWalk(0.0, from, 2.6, 2.6, yaw, attribute, turn, oneTickAhead = true)
						assertTrue(round >= 3.5 - 1.0E-9, "round rest $round (attribute $attribute yaw $yaw turn $turn from $from)")
						if (restAfterWalk(from, 0.0, 3.5, 0.0, yaw, attribute, turn, oneTickAhead = false) < 3.5) oldInside++
					}
				}
			}
		}
		// The old stop, decided from the coast alone a tick late, did end inside the limit.
		assertTrue(oldInside > 0)
	}

	@Test
	fun `a chase stops about half a tick's walk from its stand point at most`() {
		for (attribute in doubleArrayOf(0.1, 0.26, 0.4)) {
			val push = attribute * 0.98
			for (start in 0 until 20) {
				val from = 7.0 + start * 0.11
				// Far from the shulker limit: only the arrival rule stops it (yaw 90 faces -x, straight at the stand point).
				// One more tick of the keys moves the rest about 2.3 × push on and the walk keeps the nearer rest, so it ends
				// within half of that, plus the few percent the coast factor overestimates and the motion cut-off.
				val rest = restAfterWalk(from, 0.0, 5.0, 0.0, 90.0f, attribute, 0.0f, oneTickAhead = true)
				assertTrue(abs(rest - 5.0) <= 0.6 * 2.3 * push + 0.02, "rest $rest for attribute $attribute from $from")
			}
		}
	}
}

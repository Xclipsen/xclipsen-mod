package de.xclipsen.ircbridge.hideonleaf

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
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
		bx: Double = 0.0, sneakSpeed: Double = walkSpeed, sneakRadius: Double = 0.0,
	) = HideonleafIntercept.plan(
		feetX, feetZ, 1.62,
		bx, 1.0, bz, 0.0, 0.0, dz,
		0.0, 0.5, 0.0,
		if (otherZ.isNaN()) Double.NaN else 0.0, 0.9, otherZ,
		walkSpeed, limits, sneakSpeed, sneakRadius,
	)

	@Test
	fun `a stopped chase plans a short step at the sneak speed and a longer walk at the walk speed`() {
		// The bullet passes 2.5 to the side along +z: a step of 0.31 reaches it 4 ticks ahead at the walk speed.
		val walk = plan(feetX = 5.0, feetZ = 2.0, bz = 2.0, dz = 0.2, bx = 2.5)
		assertNull(walk.problem)
		assertEquals(4, walk.ticks)
		// Sneaking at 0.3 per tick the step needs a tick more.
		val step = plan(feetX = 5.0, feetZ = 2.0, bz = 2.0, dz = 0.2, bx = 2.5, sneakSpeed = 0.3, sneakRadius = 1.0)
		assertNull(step.problem)
		assertEquals(5, step.ticks)
		assertTrue(sqrt((step.x - 5.0) * (step.x - 5.0) + (step.z - 2.0) * (step.z - 2.0)) <= 0.3 * (5 - 3))
		// Too slow for any point within the sneak radius: the first one beyond it, walked at full speed.
		val far = plan(feetX = 5.0, feetZ = 2.0, bz = 2.0, dz = 0.2, bx = 2.5, sneakSpeed = 0.1, sneakRadius = 1.0)
		assertNull(far.problem)
		assertEquals(11, far.ticks)
		val farWalk = sqrt((far.x - 5.0) * (far.x - 5.0) + (far.z - 2.0) * (far.z - 2.0))
		assertTrue(farWalk > 1.0 && farWalk <= 0.5 * (far.ticks - 3), "walk $farWalk")
	}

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

	/** [HideonleafIntercept.lostToChase] of bullet 5 at ([bx], [by], [bz]) moving ([dx], [dy], [dz]): our eyes at (5.5, 1.62, 0). */
	private fun lost(
		throws: HideonleafIntercept.Throws, bx: Double, by: Double, bz: Double, dx: Double, dy: Double, dz: Double, atOther: Boolean = false,
	) = HideonleafIntercept.lostToChase(throws, 5, bx, by, bz, dx, dy, dz, 5.5, 1.62, 0.0, 0.0, 0.5, 0.0, atOther, 0.02)

	@Test
	fun `a bullet a chase lost is not clicked until its next throw, unless it flies at us`() {
		val throws = HideonleafIntercept.Throws(2.0, 2.5)
		throws.observe(5, 0.5)
		throws.observe(5, 4.0)
		throws.markChased(5)
		assertFalse(lost(throws, 0.0, 0.9, 3.5, 0.0, 0.0, 0.25), "chased, not lost yet")
		throws.markLost(5)
		// It flew on past the other player, they deflected it back to the shulker, or it stands: not clicked.
		assertTrue(lost(throws, 0.0, 0.9, 3.5, 0.0, 0.0, 0.25), "flying on past the other player")
		assertTrue(lost(throws, 0.0, 0.9, 2.5, 0.0, 0.0, -0.25), "deflected back to the shulker (it closes in on us a little too)")
		assertTrue(lost(throws, 1.0, 0.9, 2.0, 0.0, 0.0, 0.0), "standing")
		// It curves round and comes at us: clicked after all, unless it is taken for one flying at another player.
		assertFalse(lost(throws, 3.0, 1.2, 0.5, 0.25, 0.03, -0.04), "coming at us")
		assertTrue(lost(throws, 3.0, 1.2, 0.5, 0.25, 0.03, -0.04, atOther = true), "at another player")
		assertFalse(throws.observe(5, 3.0))
		assertFalse(throws.mayChase(5))
		// Its next throw starts afresh.
		assertTrue(throws.observe(5, 1.0))
		assertFalse(throws.isLost(5))
		assertFalse(lost(throws, 0.0, 0.9, 3.5, 0.0, 0.0, 0.25))
		assertTrue(throws.mayChase(5))
	}

	@Test
	fun `a bullet wavering around the origin radius stays one throw until it is clearly away`() {
		val throws = HideonleafIntercept.Throws(2.0, 2.5)
		assertTrue(throws.observe(4, 1.2), "thrown")
		throws.markChased(4)
		assertFalse(throws.observe(4, 2.2), "just outside the origin radius: not away yet")
		assertFalse(throws.observe(4, 1.9), "back inside: the same throw")
		assertFalse(throws.mayChase(4), "chased once per throw")
		assertFalse(throws.observe(4, 2.6), "away")
		assertTrue(throws.observe(4, 1.9), "back at the shell after leaving it: thrown again")
		assertTrue(throws.mayChase(4))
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

	@Test
	fun `a bullet is skipped as flying at another player only twice in a row and never while it closes in on us in reach`() {
		// Far from us: one tick at the other player is noise, two in a row count.
		assertFalse(HideonleafIntercept.skipAsAtOther(1, 2, 6.0, 2.8, 0.0, 0.3))
		assertTrue(HideonleafIntercept.skipAsAtOther(2, 2, 6.0, 2.8, 0.0, 0.3))
		// Within click reach and closing in on our eyes at more than half its speed: it comes at us, whoever stands near.
		assertFalse(HideonleafIntercept.skipAsAtOther(5, 2, 2.0, 2.8, 0.2, 0.3))
		// In reach but passing by (closing at less than half its speed), or closing fast but still out of reach.
		assertTrue(HideonleafIntercept.skipAsAtOther(5, 2, 2.0, 2.8, 0.1, 0.3))
		assertTrue(HideonleafIntercept.skipAsAtOther(5, 2, 4.0, 2.8, 0.29, 0.3))
	}

	// ── Reclicks: a clicked bullet that still approaches ──

	@Test
	fun `a reclick waits for the round trip and the deflect to show`() {
		assertEquals(2, HideonleafIntercept.pingTicks(0, 100, 6), "no latency yet: the fallback")
		assertEquals(2, HideonleafIntercept.pingTicks(1, 100, 6))
		assertEquals(1, HideonleafIntercept.pingTicks(30, 100, 6))
		assertEquals(3, HideonleafIntercept.pingTicks(120, 100, 6))
		assertEquals(6, HideonleafIntercept.pingTicks(1500, 100, 6), "capped")
		assertEquals(4, HideonleafIntercept.reclickLockTicks(2, 2, 2, 0))
		assertEquals(3, HideonleafIntercept.reclickLockTicks(0, 2, 2, 1), "at least the minimum, plus the jitter")
		assertEquals(9, HideonleafIntercept.reclickLockTicks(6, 2, 2, 1))
	}

	@Test
	fun `a clicked bullet is clicked again after its lock, once sooner when urgent, and afresh after it receded`() {
		val reclicks = HideonleafIntercept.Reclicks(urgentMinTicks = 2)
		assertTrue(reclicks.mayClick(9, 100, urgent = false), "never clicked")
		assertFalse(reclicks.onClick(9, 100, lock = 4).urgent)
		for (tick in 101L..103L) assertFalse(reclicks.mayClick(9, tick, urgent = false), "locked at $tick")
		assertTrue(reclicks.mayClick(9, 104, urgent = false), "lock over")
		// Urgent: never the tick right after a click, and once per approach.
		assertFalse(reclicks.mayClick(9, 101, urgent = true))
		assertTrue(reclicks.mayClick(9, 102, urgent = true))
		assertTrue(reclicks.onClick(9, 102, lock = 4).urgent)
		assertFalse(reclicks.mayClick(9, 104, urgent = true), "the urgent reclick is used up")
		assertTrue(reclicks.mayClick(9, 106, urgent = false), "its own lock still runs out")
		// Flying away again: the next approach starts unclicked, with its own urgent reclick.
		reclicks.recede(9)
		assertNull(reclicks.clickedAt(9))
		assertTrue(reclicks.mayClick(9, 107, urgent = false))
		reclicks.onClick(9, 107, lock = 4)
		assertTrue(reclicks.mayClick(9, 109, urgent = true))
	}

	@Test
	fun `a click the game dropped is taken back`() {
		val reclicks = HideonleafIntercept.Reclicks(urgentMinTicks = 2)
		reclicks.undo(reclicks.onClick(3, 50, lock = 5))
		assertNull(reclicks.clickedAt(3))
		assertTrue(reclicks.mayClick(3, 51, urgent = false), "it never went out: clicked again at once")
		reclicks.onClick(3, 51, lock = 5)
		val urgent = reclicks.onClick(3, 53, lock = 5)
		assertTrue(urgent.urgent)
		reclicks.undo(urgent)
		assertEquals(51L, reclicks.clickedAt(3), "back to the click before it")
		assertTrue(reclicks.mayClick(3, 53, urgent = true), "the urgent reclick is free again")
		assertFalse(reclicks.mayClick(3, 53, urgent = false))
		// Taking back a click that a newer one replaced changes nothing.
		val replaced = reclicks.onClick(3, 56, lock = 5)
		reclicks.onClick(3, 58, lock = 5)
		reclicks.undo(replaced)
		assertEquals(58L, reclicks.clickedAt(3))
		reclicks.retainAll(emptySet())
		assertNull(reclicks.clickedAt(3))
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

	// ── Chase walk against vanilla's ground movement ──

	/**
	 * Vanilla 26.3's push of one tick of the movement keys [forward] / [left] for a camera at [yaw] degrees, written out
	 * from the game rather than from [HideonleafIntercept.keyPush] / [HideonleafIntercept.keyInputScale]: KeyboardInput
	 * normalises the key vector, LocalPlayer.modifyInput scales it by 0.98 and, [crouching], by the sneaking-speed
	 * attribute (0.3), then stretches it towards the unit square (modifyInputSpeedForSquareMovement, at most length 1);
	 * Entity.getInputVector turns it by the yaw and scales it by the movement speed [attribute] (normal ground).
	 */
	private fun vanillaPush(forward: Int, left: Int, crouching: Boolean, attribute: Double, yaw: Float): DoubleArray {
		var x = left.toDouble()
		var y = forward.toDouble()
		val keyLength = sqrt(x * x + y * y)
		if (keyLength < 1.0E-4) return doubleArrayOf(0.0, 0.0)
		val scale = 0.98 * (if (crouching) SNEAK_SPEED else 1.0)
		x = x / keyLength * scale
		y = y / keyLength * scale
		val length = sqrt(x * x + y * y)
		val ux = x / length
		val uy = y / length
		val tan = if (abs(uy) > abs(ux)) abs(ux) / abs(uy) else abs(uy) / abs(ux)
		val stretched = minOf(length * sqrt(1.0 + tan * tan), 1.0)
		x = ux * stretched * attribute
		y = uy * stretched * attribute
		val radians = yaw * (Math.PI / 180.0)
		return doubleArrayOf(x * cos(radians) - y * sin(radians), y * cos(radians) + x * sin(radians))
	}

	@Test
	fun `the key push is vanilla's, diagonals and sneaking included`() {
		assertEquals(0.98, HideonleafIntercept.keyInputScale(1, 0, sneaking = false, sneakSpeed = SNEAK_SPEED), 1.0E-9)
		assertEquals(1.0, HideonleafIntercept.keyInputScale(1, 1, sneaking = false, sneakSpeed = SNEAK_SPEED), 1.0E-9)
		assertEquals(0.294, HideonleafIntercept.keyInputScale(0, -1, sneaking = true, sneakSpeed = SNEAK_SPEED), 1.0E-9)
		assertEquals(0.98 * 0.3 * sqrt(2.0), HideonleafIntercept.keyInputScale(-1, 1, sneaking = true, sneakSpeed = SNEAK_SPEED), 1.0E-9)
		assertEquals(0.0, HideonleafIntercept.keyInputScale(0, 0, sneaking = true, sneakSpeed = SNEAK_SPEED), 1.0E-9)
		for (forward in -1..1) for (left in -1..1) for (crouching in listOf(false, true)) for (yaw in listOf(0.0f, 37.0f, 212.5f)) {
			val bot = HideonleafIntercept.keyPush(yaw, forward, left, 0.26 * HideonleafIntercept.keyInputScale(forward, left, crouching, SNEAK_SPEED))
			val game = vanillaPush(forward, left, crouching, 0.26, yaw)
			assertEquals(game[0], bot[0], 1.0E-9, "x of keys $forward/$left crouching=$crouching yaw $yaw")
			assertEquals(game[1], bot[1], 1.0E-9, "z of keys $forward/$left crouching=$crouching yaw $yaw")
		}
	}

	private class Walk(val rest: Double, val closest: Double, val stops: Int)

	/**
	 * A chase walk on flat ground from ([startX], [startZ]) to the stand point ([standX], [standZ]), the shulker at the
	 * origin. At the end of every tick the bot decides as HideonleafBot.tickFightIntercept does: 8-way keys relative to
	 * the camera, the stop one tick ahead with the push [HideonleafIntercept.keyInputScale] gives for the sneak key the
	 * next tick crouches by ([oldPushModel]: the push the chase assumed before, 0.98 × the attribute, × 0.3 once the sneak
	 * latched), the sneak held once stopped and latched for the chase near a ledge ([sneakLatched]) or after a stop at the
	 * shulker limit, the keys waiting for the sent sneak, a stand point beyond 1.0 walked at full speed again. The next
	 * tick runs vanilla: the camera has turned by [turn] degrees (a random turn up to that with [random]), the player
	 * crouches by the sneak key read the tick before, [vanillaPush], the move, 0.546 of the motion kept, and a player's
	 * horizontal motion below 0.003 zeroed. Once at rest after the first stop, [moveAfterStop] moves the stand point
	 * (the bullet curved) and the chase walks again. Returns where it ended, its closest approach to the shulker and its
	 * stops.
	 */
	private fun chaseWalk(
		startX: Double, startZ: Double, standX: Double, standZ: Double, yaw: Float, attribute: Double, turn: Float,
		sneakLatched: Boolean = false, random: Random? = null, moveAfterStop: ((Double, Double) -> DoubleArray)? = null,
		slack: Double = TURN_SLACK, oldPushModel: Boolean = false,
	): Walk {
		var x = startX
		var z = startZ
		var vx = 0.0
		var vz = 0.0
		var sx = standX
		var sz = standZ
		var camera = yaw
		var keysHeld = false
		var stopped = false
		var latched = sneakLatched
		// The sneak key vanilla read in the last tick: the next one crouches by it (isShiftKeyDown, lastSentInput.shift()).
		var shiftDown = sneakLatched
		var stops = 0
		var moved = false
		var closest = Double.MAX_VALUE
		var idle = 0
		for (tick in 0 until 400) {
			// End of the tick: the bot's keys for the next one.
			val dx = sx - x
			val dz = sz - z
			val remaining = sqrt(dx * dx + dz * dz)
			val keys = HideonleafIntercept.keyAxes(camera, dx, dz, DEADZONE)
			val scale = when {
				!oldPushModel -> HideonleafIntercept.keyInputScale(keys[0], keys[1], shiftDown, SNEAK_SPEED)
				keys[0] == 0 && keys[1] == 0 -> 0.0
				else -> 0.98 * (if (latched || stopped) SNEAK_SPEED else 1.0)
			}
			val push = HideonleafIntercept.keyPush(camera, keys[0], keys[1], attribute * scale)
			val atLimit = HideonleafIntercept.nextRestDistance(x, z, vx, vz, push[0], push[1], COAST, slack, 0.0, 0.0) <= LIMIT
			val along = if (remaining > 1.0E-6) (vx * dx + vz * dz) / remaining else 0.0
			val alongPush = if (remaining > 1.0E-6) (push[0] * dx + push[1] * dz) / remaining else 0.0
			var pressed = intArrayOf(0, 0)
			val sneak: Boolean
			if (atLimit || !HideonleafIntercept.keepWalking(remaining, along, alongPush, COAST, keysHeld, if (stopped) REWALK else ARRIVE)) {
				if (keysHeld) {
					stopped = true
					stops++
					if (atLimit) latched = true
				}
				sneak = keysHeld || latched || stopped
				keysHeld = false
			} else {
				if (stopped && !latched && remaining > UNSNEAK) stopped = false
				sneak = latched || stopped
				keysHeld = !sneak || shiftDown
				if (keysHeld) pressed = keys
			}
			// The next tick: the camera has turned, then vanilla moves the player.
			camera += if (random != null) (random.nextFloat() * 2.0f - 1.0f) * turn else turn
			val crouching = shiftDown
			shiftDown = sneak
			if (vx * vx + vz * vz < 9.0E-6) {
				vx = 0.0
				vz = 0.0
			}
			val move = vanillaPush(pressed[0], pressed[1], crouching, attribute, camera)
			vx += move[0]
			vz += move[1]
			x += vx
			z += vz
			closest = minOf(closest, sqrt(x * x + z * z))
			vx *= 0.546
			vz *= 0.546
			// At rest for a few ticks: the stand point moves once after the first stop, then the walk is over.
			idle = if (pressed[0] != 0 || pressed[1] != 0 || vx * vx + vz * vz >= 9.0E-6) 0 else idle + 1
			if (idle < 3) continue
			if (moveAfterStop != null && !moved && stops > 0) {
				val next = moveAfterStop(sx, sz)
				sx = next[0]
				sz = next[1]
				moved = true
				idle = 0
			} else if (moveAfterStop == null || moved) {
				break
			}
		}
		return Walk(sqrt(x * x + z * z), closest, stops)
	}

	/** Moves a stand point [arc] blocks round the shulker (the bullet curved; positive counterclockwise seen from above). */
	private fun around(arc: Double): (Double, Double) -> DoubleArray = { x, z ->
		val radius = sqrt(x * x + z * z)
		val angle = atan2(z, x) + arc / radius
		doubleArrayOf(radius * cos(angle), radius * sin(angle))
	}

	/**
	 * Chase walks at three speeds, 24 camera yaws, the camera turning each of [turns] degrees a tick (NaN: a random turn
	 * up to 30), with and without a latched sneak, from 10 starts: straight in to a stand point on the shulker limit,
	 * round the shulker to one just outside it, and walks after a stop to a stand point that moved (a short sneaking step
	 * and longer full-speed walks, near the limit and clear of it).
	 */
	private fun forEachWalk(slack: Double, turns: FloatArray, check: (Walk, String) -> Unit) {
		val random = Random(7)
		for (attribute in doubleArrayOf(0.1, 0.26, 0.4)) {
			for (yawStep in 0 until 24) {
				val yaw = yawStep * 15.0f + 7.0f
				for (turn in turns) {
					for (start in 0 until 10) {
						val from = 6.0 + start * 0.13
						for (latched in listOf(false, true)) {
							fun walk(startX: Double, startZ: Double, standX: Double, standZ: Double, after: ((Double, Double) -> DoubleArray)?) =
								chaseWalk(
									startX, startZ, standX, standZ, yaw, attribute, if (turn.isNaN()) 30.0f else turn, latched,
									if (turn.isNaN()) random else null, after, slack,
								)
							val what = "attribute $attribute yaw $yaw turn $turn from $from latched $latched"
							check(walk(from, 0.0, 3.5, 0.0, null), "straight in, $what")
							check(walk(0.0, from, 2.6, 2.6, null), "round, $what")
							check(walk(from, 0.0, 3.6, 0.0, around(0.8)), "step after a stop, $what")
							check(walk(from, 0.0, 3.6, 0.0, around(1.6)), "walk after a stop, $what")
							check(walk(0.0, from, 2.6, 2.6, around(-1.6)), "walk back after a stop, $what")
							check(walk(from + 1.0, 0.0, 4.5, 0.0, around(2.0)), "free walk after a stop, $what")
						}
					}
				}
			}
		}
	}

	@Test
	fun `a chase never comes closer than the shulker limit, with diagonals, sneaking, a walk after a stop and a camera turning up to 30 degrees a tick`() {
		forEachWalk(TURN_SLACK, floatArrayOf(0.0f, 10.0f, -10.0f, 20.0f, -20.0f, 30.0f, -30.0f, Float.NaN)) { walk, what ->
			assertTrue(walk.closest >= LIMIT - 1.0E-9, "closest ${walk.closest}, rest ${walk.rest}: $what")
		}
		// A slack of 0.5 (it covers a turn of about 29 degrees) let 30 degree turns come inside.
		var inside = 0
		forEachWalk(0.5, floatArrayOf(30.0f, -30.0f)) { walk, _ -> if (walk.closest < LIMIT - 1.0E-9) inside++ }
		assertTrue(inside > 0)
	}

	@Test
	fun `the push the chase assumed before let a sneaking walk with a turning camera end inside the shulker limit`() {
		// It took a sneaking diagonal for 0.98 × 0.3 of the attribute (vanilla: 0.98 × 0.3 × √2), so the slack meant for the
		// camera's turn went on the larger push.
		var inside = 0
		for (attribute in doubleArrayOf(0.1, 0.26, 0.4)) {
			for (yawStep in 0 until 24) {
				val yaw = yawStep * 15.0f + 7.0f
				for (turn in floatArrayOf(30.0f, -30.0f)) {
					for (start in 0 until 10) {
						val from = 6.0 + start * 0.13
						for (newPush in listOf(true, false)) {
							val straight = chaseWalk(from, 0.0, 3.5, 0.0, yaw, attribute, turn, sneakLatched = true, oldPushModel = !newPush)
							val round = chaseWalk(0.0, from, 2.6, 2.6, yaw, attribute, turn, sneakLatched = true, oldPushModel = !newPush)
							if (newPush) {
								assertTrue(straight.rest >= LIMIT - 1.0E-9 && round.rest >= LIMIT - 1.0E-9)
							} else {
								if (straight.rest < LIMIT) inside++
								if (round.rest < LIMIT) inside++
							}
						}
					}
				}
			}
		}
		assertTrue(inside > 0)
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
				val walk = chaseWalk(from, 0.0, 5.0, 0.0, 90.0f, attribute, 0.0f)
				assertEquals(1, walk.stops)
				assertTrue(abs(walk.rest - 5.0) <= 0.6 * 2.3 * push + 0.02, "rest ${walk.rest} for attribute $attribute from $from")
			}
		}
	}

	private companion object {
		/** The chase's settings in HideonleafBot (FIGHT_COAST_FACTOR, FIGHT_KEY_TURN_SLACK, FIGHT_INTERCEPT_*). */
		const val COAST = 2.3
		const val TURN_SLACK = 0.55
		const val LIMIT = 3.5
		const val ARRIVE = 0.3
		const val REWALK = 0.6
		const val UNSNEAK = 1.0
		const val DEADZONE = 0.15
		/** Vanilla's sneaking-speed attribute. */
		const val SNEAK_SPEED = 0.3
	}

	// ── Standing beside a player the shulker shoots at ──────────────────

	private fun shadow(feetX: Double, feetZ: Double, ox: Double, oz: Double, side: Int) =
		HideonleafIntercept.shadowStep(feetX, feetZ, 0.0, 0.0, ox, oz, side, 4.0, 5.0, 0.4, 1.2, 40.0)

	@Test
	fun `we stand on the side of the other player our feet are on`() {
		// Other player north (+z), we east (+x): counter-clockwise from them is towards -x, so we are clockwise of them.
		assertEquals(-1, HideonleafIntercept.shadowSide(5.4, 0.0, 0.0, 0.0, 0.0, 3.6))
		assertEquals(1, HideonleafIntercept.shadowSide(-5.4, 0.0, 0.0, 0.0, 0.0, 3.6))
	}

	@Test
	fun `next to the other player the step is the stand point beside them, outside their body and within reach of their bullets`() {
		val side = HideonleafIntercept.shadowSide(1.5, 4.0, 0.0, 0.0, 0.0, 3.6)
		val step = shadow(1.5, 4.0, 0.0, 3.6, side)
		assertTrue(step.last)
		assertEquals(4.0, step.radius, 1.0E-9)
		assertEquals(4.0, sqrt(step.x * step.x + step.z * step.z), 1.0E-9)
		val apart = sqrt((step.x - 0.0) * (step.x - 0.0) + (step.z - 3.6) * (step.z - 3.6))
		assertTrue(apart in 1.0..1.6, "stand point $apart from the other player")
		assertTrue(step.x > 0.0, "on our (+x) side of them")
	}

	@Test
	fun `from the far side the walk goes around the shulker in short arcs that stay outside the limit`() {
		// We east at 5.4, the other player west at 3.57: half a circle away.
		var x = 5.4
		var z = 0.0
		val side = HideonleafIntercept.shadowSide(x, z, 0.0, 0.0, -3.57, 0.0)
		var steps = 0
		while (true) {
			val step = shadow(x, z, -3.57, 0.0, side)
			assertTrue(HideonleafIntercept.segmentDistance(x, z, step.x, step.z, 0.0, 0.0) >= 3.7, "chord from $x/$z passes too close")
			x = step.x
			z = step.z
			steps++
			if (step.last) break
			assertTrue(steps < 10, "never reaches the stand point")
		}
		assertTrue(steps in 4..6, "$steps steps for half a circle")
		assertTrue(sqrt((x + 3.57) * (x + 3.57) + z * z) < 1.6, "ends beside the other player")
	}

	@Test
	fun `the stand radius follows the other player within its limits`() {
		assertEquals(4.0, shadow(4.0, 1.0, 0.0, 2.0, 1).radius, 1.0E-9)
		assertEquals(4.9, shadow(5.0, 1.0, 0.0, 4.5, 1).radius, 1.0E-9)
		assertEquals(5.0, shadow(6.0, 1.0, 0.0, 5.8, 1).radius, 1.0E-9)
	}
}

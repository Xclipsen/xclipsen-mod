package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [HideonleafAutostep]: the talisman read from the step height (kept through the bot's sneaks), when the planner and the
 * walk take a rise as a step-up, and [HideonleafRouteSearch]'s walk up a one-block ledge with and without it.
 */
class HideonleafAutostepTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)
	private val carpet = WarpBlockInfo(WarpBlocks.PASSABLE, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0625, 1.0), "carpet")

	/** Stone ground with its top at y 100, and from x 3 on a ledge one block higher (top 101); [roof] covers x <= 2 at y 103. */
	private fun ledge(roof: Boolean = false, carpeted: Boolean = false) = WarpCells { x, y, _ ->
		when {
			y in 90..100 -> stone
			y == 101 && x >= 3 -> stone
			y == 102 && x >= 3 && carpeted -> carpet
			y == 103 && x <= 2 && roof -> stone
			else -> air
		}
	}

	/** Walking only, to the ledge top 6 blocks east of the start. */
	private fun request(autostep: Boolean) = HideonleafPlanRequest(
		1L,
		START,
		0.5,
		101.0,
		0.5,
		HideonleafGoal(HideonleafGoal.Kind.NEAR, 6, 102, 0, 1.0),
		57.0,
		12.0,
		allowEther = false,
		allowAotv = false,
		blocked = LongOpenHashSet(),
		budgetMs = 60_000L,
		routeSeed = 7L,
		cameraYaw = -90.0f,
		cameraPitch = 0.0f,
		movementSpeed = 0.35,
		autostep = autostep,
	)

	private fun cells(plan: HideonleafPlan) = plan.steps.map { it.kind to it.to }

	@Test
	fun `a full-block step height is the talisman, vanilla's is not`() {
		assertTrue(HideonleafAutostep.isAutostep(1.0))
		assertTrue(HideonleafAutostep.isAutostep(1.5))
		assertFalse(HideonleafAutostep.isAutostep(0.6))
		assertFalse(HideonleafAutostep.isAutostep(0.0))
	}

	@Test
	fun `the tracker keeps the talisman through sneaks and drops it only after unsneaked ticks without it`() {
		val tracker = HideonleafAutostep.Tracker()
		assertFalse(tracker.available)
		// Seen at once, even while sneaking.
		assertTrue(tracker.sample(1.0, shiftSent = true))
		assertTrue(tracker.available)
		// Sneaking (the server drops the step height then): still on, however long.
		repeat(100) { assertFalse(tracker.sample(0.6, shiftSent = true)) }
		assertTrue(tracker.available)
		// Released: the step height comes back a round trip later; until the settle time a vanilla reading changes nothing.
		repeat(HideonleafAutostep.SETTLE_TICKS - 1) { assertFalse(tracker.sample(0.6, shiftSent = false)) }
		assertTrue(tracker.available)
		// A sneak in between restarts the settle time.
		tracker.sample(0.6, shiftSent = true)
		repeat(HideonleafAutostep.SETTLE_TICKS - 1) { tracker.sample(0.6, shiftSent = false) }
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
	fun `the planner steps up a rise of at most a full block, dry and not right after an etherwarp`() {
		assertTrue(HideonleafAutostep.plannedStepUp(autostep = true, rise = 1.0, dry = true, afterEtherwarp = false))
		assertTrue(HideonleafAutostep.plannedStepUp(autostep = true, rise = 0.5, dry = true, afterEtherwarp = false))
		assertFalse(HideonleafAutostep.plannedStepUp(autostep = false, rise = 1.0, dry = true, afterEtherwarp = false))
		// A carpet or snow on the higher floor: more than a block, a jump.
		assertFalse(HideonleafAutostep.plannedStepUp(autostep = true, rise = 1.0625, dry = true, afterEtherwarp = false))
		// Out of water the body climbs with the jump key.
		assertFalse(HideonleafAutostep.plannedStepUp(autostep = true, rise = 1.0, dry = false, afterEtherwarp = false))
		// The etherwarp's sneak was just released: the server may not have given the step height back yet.
		assertFalse(HideonleafAutostep.plannedStepUp(autostep = true, rise = 1.0, dry = true, afterEtherwarp = true))
	}

	@Test
	fun `the walk steps up without the jump key only unsneaked and within the step height in force`() {
		assertTrue(HideonleafAutostep.stepsUpNow(stepHeight = 1.0, rise = 1.0, sneak = false))
		assertTrue(HideonleafAutostep.stepsUpNow(stepHeight = 1.0, rise = 0.75, sneak = false))
		// The talisman is off while sneaking: jump.
		assertFalse(HideonleafAutostep.stepsUpNow(stepHeight = 1.0, rise = 1.0, sneak = true))
		// Vanilla step height (no talisman, or not back yet after a sneak): jump.
		assertFalse(HideonleafAutostep.stepsUpNow(stepHeight = 0.6, rise = 1.0, sneak = false))
		assertFalse(HideonleafAutostep.stepsUpNow(stepHeight = 1.0, rise = 1.0625, sneak = false))
		// Below vanilla's own step nobody jumps anyway.
		assertFalse(HideonleafAutostep.stepsUpNow(stepHeight = 1.0, rise = 0.5, sneak = false))
	}

	@Test
	fun `with the talisman the ledge is walked up at a step's price, without it jumped`() {
		val cells = ledge()
		val jumped = HideonleafPathPlanner.plan(request(autostep = false), cells)
		val stepped = HideonleafPathPlanner.plan(request(autostep = true), cells)
		assertTrue(jumped.complete, jumped.note)
		assertTrue(stepped.complete, stepped.note)
		assertTrue(stepped.steps.all { it.kind == HideonleafStepKind.WALK })
		assertEquals(cells(jumped), cells(stepped))
		assertTrue(stepped.steps.any { BlockPos.getY(it.to) == 102 }, "no step onto the ledge: ${stepped.steps.map { BlockPos.of(it.to) }}")
		assertEquals(HideonleafTiming.JUMP - HideonleafAutostep.STEP_UP_TICKS, jumped.ticks - stepped.ticks, 0.01)
	}

	@Test
	fun `a step-up needs the head room above the start, talisman or not`() {
		val cells = ledge(roof = true)
		for (autostep in listOf(false, true)) {
			val plan = HideonleafPathPlanner.plan(request(autostep), cells)
			assertFalse(plan.complete, "autostep=$autostep walked up under the roof: ${plan.steps.map { BlockPos.of(it.to) }}")
			assertTrue(plan.steps.none { BlockPos.getY(it.to) == 102 })
		}
	}

	@Test
	fun `a rise of more than a block is still jumped with the talisman`() {
		val cells = ledge(carpeted = true)
		val jumped = HideonleafPathPlanner.plan(request(autostep = false), cells)
		val stepped = HideonleafPathPlanner.plan(request(autostep = true), cells)
		assertTrue(jumped.complete, jumped.note)
		assertTrue(stepped.complete, stepped.note)
		assertEquals(cells(jumped), cells(stepped))
		assertEquals(jumped.ticks, stepped.ticks, 0.01)
	}

	private companion object {
		val START: Long = BlockPos.asLong(0, 101, 0)
	}
}

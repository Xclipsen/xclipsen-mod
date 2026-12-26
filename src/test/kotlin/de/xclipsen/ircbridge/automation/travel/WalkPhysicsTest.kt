package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The walk with the player's live attributes ([WalkPhysics]): the Autostep and Gravity talismans. */
class WalkPhysicsTest {
	private val out = LongArray(1)
	private val autostep = WalkPhysics(stepHeight = 1.0)
	private val heavy = WalkPhysics(gravity = 0.12)

	private fun east(grid: WalkGrid, physics: WalkPhysics, y: Int = 100): Pair<Int, Long> {
		val kind = WalkCells.move(grid, 0, y, 0, 0, out, physics)
		return kind to out[0]
	}

	private fun plan(grid: WalkGrid, from: Long, to: Long, physics: WalkPhysics): WalkPath {
		val search = WalkSearch(grid, from, to, physics = physics)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		return WalkPath.smooth(grid, assertNotNull(search.partialPath()))
	}

	@Test
	fun `vanilla values give the old limits`() {
		val vanilla = WalkPhysics.VANILLA
		assertEquals(1.2522, vanilla.jumpHeight, 1e-4)
		assertEquals(1.2, vanilla.jumpReach, 0.01)
		assertEquals(3, vanilla.maxDrop)
		assertEquals(4.5, vanilla.maxFall, 1e-9)
		assertFalse(vanilla.movesDiffer(WalkPhysics()))
	}

	@Test
	fun `the Gravity Talisman's gravity jumps lower, so a full block is no move`() {
		assertTrue(heavy.jumpHeight in 0.9..0.95, "apex ${heavy.jumpHeight}")
		val grid = WalkGrid.floor().set(1, 100, 0)
		assertEquals(WalkCells.JUMP, east(grid, WalkPhysics.VANILLA).first)
		assertEquals(WalkCells.NONE, east(grid, heavy).first)
		// A slab is still walked up.
		val slab = WalkGrid.floor().set(1, 100, 0, WalkGrid.SLAB)
		assertEquals(WalkCells.WALK, east(slab, heavy).first)
		assertTrue(heavy.movesDiffer(WalkPhysics.VANILLA))
	}

	@Test
	fun `the Autostep talisman walks up a full block, also with the Gravity Talisman`() {
		val grid = WalkGrid.floor().set(1, 100, 0)
		assertEquals(WalkCells.WALK to cell(1, 101, 0), east(grid, autostep))
		assertEquals(WalkCells.WALK, east(grid, WalkPhysics(stepHeight = 1.0, gravity = 0.12)).first)
		// Still no step without head room above the start, and never two blocks.
		grid.set(0, 102, 0)
		assertEquals(WalkCells.NONE, east(grid, autostep).first)
		grid.clear(0, 102, 0).set(1, 101, 0)
		assertEquals(WalkCells.NONE, east(grid, autostep).first)
	}

	@Test
	fun `drops follow the safe fall distance`() {
		// The floor two blocks lower east of x 0: a fall of two blocks.
		val grid = WalkGrid().box(-5, 99, -5, 0, 99, 5).box(1, 97, -5, 10, 97, 5)
		assertEquals(WalkCells.DROP, east(grid, WalkPhysics.VANILLA).first)
		assertEquals(WalkCells.NONE, east(grid, WalkPhysics(safeFallDistance = 2.0)).first)
		assertEquals(2.0 + WalkPhysics.UNPLANNED_FALL_MARGIN, WalkPhysics(safeFallDistance = 2.0).maxFall, 1e-9)
		// No fall damage at all: the usual cap still holds.
		assertEquals(WalkPhysics.MAX_DROP_CAP, WalkPhysics(fallDamageMultiplier = 0.0, safeFallDistance = 0.0).maxDrop)
	}

	@Test
	fun `Jump Boost adds to the safe fall distance only where the attribute has it not yet`() {
		assertEquals(2.0, WalkPhysics.safeFall(2.0, boost = 0.0, included = false), "a synced distance below vanilla's counts")
		assertEquals(7.0, WalkPhysics.safeFall(7.0, boost = 0.4, included = true))
		assertEquals(7.0, WalkPhysics.safeFall(3.0, boost = 0.4, included = false), 1e-9)
		assertEquals(5.0, WalkPhysics.safeFall(1.0, boost = 0.4, included = false), 1e-9)
	}

	@Test
	fun `a step the talisman takes is never jumped, one planned without it is`() {
		val grid = WalkGrid.floor().box(5, 100, -20, 40, 100, 20)
		val walked = plan(grid, cell(0, 100, 0), cell(10, 101, 0), autostep)
		assertEquals(0, walked.jumps)
		assertEquals(2, walked.waypoints.size, "one straight line over the step")
		assertFalse(WalkFollower(grid, walked, physics = autostep).update(4.3, 100.0, 0.5, 0.2, 0.0, true).jump)
		val jumped = plan(grid, cell(0, 100, 0), cell(10, 101, 0), WalkPhysics.VANILLA)
		assertEquals(1, jumped.jumps)
		assertTrue(WalkFollower(grid, jumped).update(4.3, 100.0, 0.5, 0.2, 0.0, true).jump)
	}

	@Test
	fun `Jump Boost jumps higher and further, but only what is no step`() {
		val boosted = WalkPhysics(jumpStrength = 0.82, safeFallDistance = 7.0)
		assertTrue(boosted.jumpHeight > 3.3, "${boosted.jumpHeight}")
		// From a slab onto the block a cell up behind it: a block and a half.
		val grid = WalkGrid.floor().set(0, 100, 0, WalkGrid.SLAB).set(1, 100, 0).set(1, 101, 0)
		val out = LongArray(1)
		assertEquals(WalkCells.NONE, WalkCells.move(grid, 0, 101, 0, 0, out, WalkPhysics.VANILLA))
		assertEquals(WalkCells.JUMP, WalkCells.move(grid, 0, 101, 0, 0, out, boosted))
		assertEquals(WalkCells.WALK, WalkCells.move(WalkGrid.floor().set(1, 100, 0, WalkGrid.SLAB), 0, 100, 0, 0, out, boosted))
	}
}

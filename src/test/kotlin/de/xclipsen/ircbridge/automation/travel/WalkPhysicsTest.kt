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
	fun `a step planned with the talisman is walked while it is on and jumped while it is off`() {
		val grid = WalkGrid.floor().box(5, 100, -20, 40, 100, 20)
		val path = plan(grid, cell(0, 100, 0), cell(10, 101, 0), autostep)
		assertEquals(0, path.jumps)
		val walking = WalkFollower(grid, path)
		assertFalse(walking.update(4.3, 100.0, 0.5, 0.2, 0.0, true, stepHeight = 1.0).jump)
		// The talisman's step is gone while the server has the sneak, or once the talisman is off.
		assertTrue(WalkFollower(grid, path).update(4.3, 100.0, 0.5, 0.2, 0.0, true, stepHeight = 1.0, sneak = true).jump)
		assertTrue(WalkFollower(grid, path).update(4.3, 100.0, 0.5, 0.2, 0.0, true, stepHeight = 0.6).jump)
		// Far from the step: no jump yet.
		assertFalse(WalkFollower(grid, path).update(1.5, 100.0, 0.5, 0.2, 0.0, true, stepHeight = 0.6).jump)
	}

	@Test
	fun `a planned jump needs no key with the talisman on`() {
		val grid = WalkGrid.floor().box(5, 100, -20, 40, 100, 20)
		val path = plan(grid, cell(0, 100, 0), cell(10, 101, 0), WalkPhysics.VANILLA)
		assertEquals(1, path.jumps)
		assertTrue(WalkFollower(grid, path).update(4.3, 100.0, 0.5, 0.2, 0.0, true).jump)
		assertFalse(WalkFollower(grid, path).update(4.3, 100.0, 0.5, 0.2, 0.0, true, stepHeight = 1.0).jump)
	}
}

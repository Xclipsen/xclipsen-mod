package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [EtherwarpHops]: the furthest path cell a robust etherwarp reaches, and the floor blocks it may target. */
class EtherwarpHopsTest {
	private fun path(grid: WalkGrid, from: Long, to: Long): WalkPath {
		val search = WalkSearch(grid, from, to)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		return WalkPath.smooth(grid, assertNotNull(search.partialPath()))
	}

	private val eyeY = 100 + EtherwarpRays.SNEAK_EYE_HEIGHT

	/** Ten steps down from x 0 (feet y 109) to a flat floor at y 99 that runs on to x 40: the far floor is seen from above. */
	private fun stairs(): WalkGrid {
		val grid = WalkGrid.floor(x0 = 0, x1 = 40, z0 = -1, z1 = 1)
		for (k in 0..9) grid.box(k, 99, -1, k, 108 - k, 1)
		return grid
	}

	private val stairsEyeY = 109 + EtherwarpRays.SNEAK_EYE_HEIGHT

	@Test
	fun `from above a long corridor warps to its far end`() {
		val grid = stairs()
		val walk = path(grid, cell(0, 109, 0), cell(40, 100, 0))
		val hop = assertNotNull(EtherwarpHops.find(grid, 0.5, stairsEyeY, 0.5, walk, 0, 57.0, minSaved = 15.0))
		assertEquals(cell(40, 100, 0), hop.landing)
		assertEquals(cell(40, 99, 0), hop.target)
		assertEquals(40.0, hop.saved, 1e-9)
	}

	@Test
	fun `on a flat floor the grazing ray reaches only about fifteen blocks`() {
		// The sneaking eye is 1.27 blocks above the floor: further floor tops are slivers a slightly-off ray misses.
		val grid = WalkGrid.floor(x0 = 0, x1 = 40, z0 = -1, z1 = 1)
		val walk = path(grid, cell(0, 100, 0), cell(40, 100, 0))
		val hop = assertNotNull(EtherwarpHops.find(grid, 0.5, eyeY, 0.5, walk, 0, 57.0, minSaved = 10.0))
		assertTrue(BlockPos.getX(hop.landing) in 12..17, "landing x ${BlockPos.getX(hop.landing)}")
	}

	@Test
	fun `a short walk is not worth a warp`() {
		val grid = WalkGrid.floor(x0 = 0, x1 = 10, z0 = -1, z1 = 1)
		val walk = path(grid, cell(0, 100, 0), cell(10, 100, 0))
		assertNull(EtherwarpHops.find(grid, 0.5, eyeY, 0.5, walk, 0, 57.0, minSaved = 15.0))
	}

	@Test
	fun `out of range or behind a corner it warps as far as it sees`() {
		// An L: 30 blocks along x, then 30 along z behind a wall; the eye at the start sees only the first leg.
		val grid = WalkGrid()
			.box(0, 99, -1, 31, 99, 1).box(29, 99, 0, 31, 99, 30)
			.box(0, 100, 2, 28, 102, 40)
		val walk = path(grid, cell(0, 100, 0), cell(30, 100, 30))
		val hop = assertNotNull(EtherwarpHops.find(grid, 0.5, eyeY, 0.5, walk, 0, 57.0, minSaved = 15.0))
		// The landing is on the first leg (z near 0), not behind the wall.
		assertTrue(BlockPos.getZ(hop.landing) <= 2, "landing ${BlockPos.getX(hop.landing)},${BlockPos.getZ(hop.landing)}")
		assertTrue(hop.saved >= 15.0)
		// With a short range only nearer cells count.
		val near = assertNotNull(EtherwarpHops.find(grid, 0.5, eyeY, 0.5, walk, 0, 20.0, minSaved = 15.0))
		assertTrue(near.distance <= 20.0)
	}

	@Test
	fun `skipped targets are left out`() {
		val grid = stairs()
		val walk = path(grid, cell(0, 109, 0), cell(40, 100, 0))
		val first = assertNotNull(EtherwarpHops.find(grid, 0.5, stairsEyeY, 0.5, walk, 0, 57.0, minSaved = 15.0))
		val second = assertNotNull(EtherwarpHops.find(grid, 0.5, stairsEyeY, 0.5, walk, 0, 57.0, minSaved = 15.0, skip = { it == first.target }))
		assertTrue(second.saved < first.saved)
	}

	@Test
	fun `floor targets need an open feet cell and a plain floor`() {
		val grid = WalkGrid.floor(x0 = 0, x1 = 5, z0 = 0, z1 = 0)
		assertEquals(cell(1, 99, 0), EtherwarpHops.floorTarget(grid, cell(1, 100, 0)))
		// Snow layers: their walk cell is the one above them, and the warp onto the snow lands there.
		grid.set(2, 100, 0, WalkGrid.SNOW_4)
		assertEquals(EtherwarpRays.NONE, EtherwarpHops.floorTarget(grid, cell(2, 100, 0)))
		assertEquals(cell(2, 100, 0), EtherwarpHops.floorTarget(grid, cell(2, 101, 0)))
		// No floor under the cell.
		assertEquals(EtherwarpRays.NONE, EtherwarpHops.floorTarget(grid, cell(9, 100, 0)))
	}
}

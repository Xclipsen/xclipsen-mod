package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [WalkWarp]: a warp whose mana is scarce, as the one move of a way that spares a long detour. */
class WalkWarpTest {
	private val physics = WalkPhysics(speed = 0.105)

	private fun search(grid: WalkGrid, from: Long, to: Long, range: Double = 4.0, banned: LongOpenHashSet? = null, skip: (Long) -> Boolean = { false }): WalkSearch =
		WalkSearch(grid, from, to, physics = physics, bannedEdges = banned, warps = WalkWarp(grid, range, PRICE, skip)).also { it.runAll() }

	private fun warps(search: WalkSearch): List<Pair<Long, Long>> {
		val raw = assertNotNull(search.partialPath())
		return (1 until raw.cells.size).filter { raw.kinds[it].toInt() == WalkWarp.WARP }.map { raw.cells[it - 1] to raw.cells[it] }
	}

	/** Ground at y 100 and a ledge [height] blocks over it from x 10 on, with steps up to it at z [steps]. */
	private fun ledge(height: Int, steps: Int): WalkGrid {
		val grid = WalkGrid().box(-10, 99, -10, 30, 99, 60).box(10, 100, -10, 30, 99 + height, 60)
		for (step in 1 until height) grid.box(10 - step, 100, steps, 10 - step, 99 + height - step, steps + 2)
		return grid
	}

	@Test
	fun `up a ledge that is a long way round`() {
		val grid = ledge(height = 3, steps = 40)
		val from = cell(0, 100, 0)
		val to = cell(20, 103, 0)
		val found = search(grid, from, to)
		assertTrue(found.found)
		val (begins, lands) = warps(found).single()
		assertEquals(100, BlockPos.getY(begins))
		assertEquals(103, BlockPos.getY(lands))
		assertTrue(found.costOf(to) < 20 + PRICE + 3)
		// It is what the walker clicks there: from about the middle of the cell it lands on that very one.
		val x = BlockPos.getX(begins) + 0.6
		val z = BlockPos.getZ(begins) + 0.4
		val path = WalkPath.smooth(grid, assertNotNull(found.partialPath()))
		assertEquals(lands, path.cells[path.ownAt])
		val hop = assertNotNull(EtherwarpHops.findTransmission(grid, x, 100.0, z, path, path.ownAt - 1, 4.0, minSaved = 4.0))
		assertTrue(hop.replaces && hop.pathIndex >= path.ownAt)
		assertTrue(Transmission.landsOn(grid, x, 100.0, z, hop.yaw, hop.pitch, 4.0, hop.landing))
	}

	@Test
	fun `not where the steps are near, nor higher than it goes`() {
		assertEquals(emptyList(), warps(search(ledge(height = 3, steps = 5), cell(0, 100, 0), cell(20, 103, 0))))
		assertEquals(emptyList(), warps(search(ledge(height = 5, steps = 40), cell(0, 100, 0), cell(20, 105, 0))))
		assertEquals(emptyList(), warps(search(WalkGrid.floor(), cell(-15, 100, 0), cell(35, 100, 0))))
	}

	@Test
	fun `over a gap, as far as its tier goes`() {
		// Four blocks of nothing with a bridge far off.
		val grid = WalkGrid().box(-10, 99, -10, 9, 99, 60).box(13, 99, -10, 30, 99, 60).box(10, 99, 50, 12, 99, 52)
		val (begins, lands) = warps(search(grid, cell(0, 100, 0), cell(25, 100, 0))).single()
		assertTrue(BlockPos.getX(begins) == 9 && BlockPos.getX(lands) == 13, "from ${BlockPos.getX(begins)} to ${BlockPos.getX(lands)}")
		assertEquals(emptyList(), warps(search(grid, cell(0, 100, 0), cell(25, 100, 0), range = 3.0)))
	}

	@Test
	fun `into a window no step reaches`() {
		val grid = WalkGrid().box(-10, 99, -10, 30, 99, 60).box(10, 100, -10, 10, 106, 50).carve(10, 102, 0, 10, 103, 0)
		assertEquals(cell(10, 102, 0), warps(search(grid, cell(0, 100, 0), cell(20, 100, 0))).single().second)
		// Half as high no body fits into it, wherever the ray goes.
		assertEquals(emptyList(), warps(search(grid.set(10, 103, 0), cell(0, 100, 0), cell(20, 100, 0))))
	}

	@Test
	fun `a way has one, and none that was turned down`() {
		// Two ledges, one on the other, both with their steps far off: two warps would be the quickest.
		val grid = ledge(height = 3, steps = 40).box(20, 103, -10, 30, 105, 60)
		for (step in 1 until 3) grid.box(20 - step, 103, 30, 20 - step, 105 - step, 32)
		val from = cell(0, 100, 0)
		val to = cell(28, 106, 0)
		val first = warps(search(grid, from, to)).single()
		val without = search(grid, from, to, banned = LongOpenHashSet(longArrayOf(WalkSearch.edgeKey(first.first, first.second))))
		assertTrue(without.found && first !in warps(without))
		assertEquals(emptyList(), warps(search(grid, from, to) { true }))
	}

	// ── Along a way on foot ─────────────────────────────────────────────

	private fun scan(grid: WalkGrid, path: WalkPath, manaTicks: Double): HopScan.Launch? {
		val gear = WarpGear(-1, 0.0, 0, 4.0, manaTicks)
		val pace = HopScan.Pace(ticksPerBlock = 3.4, etherwarpTicks = 12.0, transmissionTicks = 7.5 + manaTicks)
		val scan = HopScan(grid, path)
		repeat(12) { scan.step(0.0, 0.0, gear, pace) { false } }
		return scan.best(0.0, pace, gear)
	}

	private fun walk(grid: WalkGrid, from: Long, to: Long): WalkPath {
		val search = WalkSearch(grid, from, to, physics = physics)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		return WalkPath.smooth(grid, assertNotNull(search.partialPath()))
	}

	@Test
	fun `its mana is only worth a detour`() {
		val hall = WalkGrid.floor()
		val straight = walk(hall, cell(-15, 100, 0), cell(35, 100, 0))
		assertNull(scan(hall, straight, manaTicks = 40.0))
		// Around the end of a pit: straight over it from where the way comes along it.
		for ((length, warps) in listOf(4 to false, 14 to true)) {
			val pit = WalkGrid.floor().carve(0, 99, -20, 1, 99, length)
			assertEquals(warps, scan(pit, walk(pit, cell(-1, 100, 0), cell(2, 100, 0)), manaTicks = 40.0) != null, "$length blocks along the pit")
		}
	}

	private companion object {
		/** Blocks: 60 of 100 mana and the warp's own time at Speed 105. */
		const val PRICE = 17.0
	}
}

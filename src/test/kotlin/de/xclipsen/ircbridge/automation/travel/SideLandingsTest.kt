package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** [SideLandings]: ways led over a place beside them that an etherwarp gets to. */
class SideLandingsTest {
	/** Along a floor, up a long slope at its far end and all the way back on a plateau 20 blocks higher, of which only the rim (z 20) shows from below. */
	private fun plateau(): WalkGrid {
		val grid = WalkGrid().box(0, 99, 0, 100, 99, 19).box(0, 99, 20, 126, 119, 30).box(121, 119, 0, 126, 119, 19)
		for (step in 1..20) grid.box(100 + step, 99, 0, 100 + step, 99 + step, 8)
		return grid
	}

	private fun search(grid: WalkGrid, from: Long, to: Long, blocks: Double = Double.MAX_VALUE): WalkPath? {
		val search = WalkSearch(grid, from, to, maxBlocks = blocks)
		search.runAll()
		return if (search.found) WalkPath.smooth(grid, assertNotNull(search.partialPath())) else null
	}

	private fun through(grid: WalkGrid, way: WalkPath, skip: (Long) -> Boolean = { false }, spent: () -> Double = { 0.0 }): WalkPath =
		SideLandings(grid, RANGE, skip, spent) { from, to, blocks -> search(grid, from, to, blocks) }.through(way)

	/** The most blocks one etherwarp from the first [blocks] of [way] saves. */
	private fun saves(grid: WalkGrid, way: WalkPath, blocks: Int = 30): Double = (0..blocks).maxOf {
		val at = DoubleArray(3)
		way.pointAt(it.toDouble(), at)
		EtherwarpHops.find(grid, at[0], at[1] + EtherwarpRays.SNEAK_EYE_HEIGHT, at[2], way, way.cellAt(it.toDouble()), RANGE, 0.0)?.saved ?: 0.0
	}

	@Test
	fun `a way is led over the rim of a plateau that shows from below`() {
		val grid = plateau()
		val way = assertNotNull(search(grid, cell(0, 100, 4), cell(0, 120, 25)))
		assertTrue(saves(grid, way) < 40.0, "the way shows by itself: ${saves(grid, way)}")
		val led = through(grid, way)
		assertTrue(saves(grid, led) > 120.0, "only ${saves(grid, led)} blocks")
		assertTrue(led.gridLength <= way.gridLength + 16.0, "${led.gridLength} blocks for ${way.gridLength}")
		assertEquals(way.start, led.start)
		assertEquals(way.end, led.end)
		for (i in 1 until led.cells.size) {
			val a = led.cells[i - 1]
			val b = led.cells[i]
			assertTrue(abs(BlockPos.getX(a) - BlockPos.getX(b)) <= 1 && abs(BlockPos.getY(a) - BlockPos.getY(b)) <= 1 && abs(BlockPos.getZ(a) - BlockPos.getZ(b)) <= 1, "cell $i is no step")
			assertTrue(WalkCells.standable(grid, b))
		}
	}

	@Test
	fun `a way stays as it is where nothing beside it helps`() {
		val floor = WalkGrid.floor(x0 = 0, x1 = 80, z0 = -10, z1 = 10)
		val along = assertNotNull(search(floor, cell(0, 100, 0), cell(80, 100, 0)))
		assertSame(along, through(floor, along))
		// No warp goes to the rim.
		val grid = plateau()
		val way = assertNotNull(search(grid, cell(0, 100, 4), cell(0, 120, 25)))
		assertSame(way, through(grid, way, skip = { BlockPos.getZ(it) < 23 }))
	}

	@Test
	fun `a place no way leads on from is none`() {
		// A wall right behind the rim, and a gap in that at its near end.
		val grid = plateau().box(0, 120, 21, 120, 122, 21).carve(110, 99, 20, 120, 119, 20)
		val way = assertNotNull(search(grid, cell(0, 100, 4), cell(0, 120, 25)))
		assertNull(search(grid, cell(0, 120, 20), cell(0, 120, 25), 40.0))
		assertSame(way, through(grid, way))
	}

	@Test
	fun `what is found when the time is over counts, and nothing is looked for after that`() {
		val grid = plateau()
		val way = assertNotNull(search(grid, cell(0, 100, 4), cell(0, 120, 25)))
		assertSame(way, through(grid, way) { 1.0 })
		// Time for the first few launch points of a hundred.
		var asked = 0
		val led = through(grid, way) { if (asked++ < 4) 0.0 else 0.9 }
		assertTrue(saves(grid, led) > 120.0, "only ${saves(grid, led)} blocks")
		assertTrue(asked < 20, "asked $asked times")
	}

	private companion object {
		const val RANGE = 61.0
	}
}

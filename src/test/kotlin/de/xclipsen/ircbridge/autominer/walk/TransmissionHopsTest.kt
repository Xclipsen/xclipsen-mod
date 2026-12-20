package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.autominer.walk.WalkGrid.Companion.cell
import de.xclipsen.ircbridge.hideonleaf.HideonleafAotv
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [EtherwarpHops.findTransmission]: the AOTV's plain right click along a straight stretch of a walk. */
class TransmissionHopsTest {
	private fun path(grid: WalkGrid, from: Long, to: Long): WalkPath {
		val search = WalkSearch(grid, from, to)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		return WalkPath.smooth(grid, assertNotNull(search.partialPath()))
	}

	/** A one-wide tunnel along x from 0 to [length] (floor y 99, walk cells y 100, headroom to y 101, stone around). */
	private fun tunnel(length: Int): WalkGrid =
		WalkGrid().box(-1, 99, -1, length + 1, 102, 1).carve(0, 100, 0, length, 101, 0)

	@Test
	fun `a long straight tunnel lands the full range ahead on the path`() {
		val grid = tunnel(30)
		val walk = path(grid, cell(0, 100, 0), cell(30, 100, 0))
		val hop = assertNotNull(EtherwarpHops.findTransmission(grid, 0.5, 100.0, 0.5, walk, 0, 12.0, minSaved = 6.0))
		assertTrue(hop.isTransmission)
		assertEquals(100, BlockPos.getY(hop.landing))
		assertEquals(0, BlockPos.getZ(hop.landing))
		assertTrue(BlockPos.getX(hop.landing) in 10..12, "landing x ${BlockPos.getX(hop.landing)}")
		assertEquals(BlockPos.getX(hop.landing).toDouble(), hop.saved, 1e-9)
		// The rotation it found lands there for real, under both close-floor outcomes.
		assertTrue(HideonleafAotv.landsOn(grid, 0.5, 100.0, 0.5, hop.yaw, hop.pitch, 12.0, hop.landing))
	}

	@Test
	fun `a stretch that ends at a wall lands in front of the wall where the path turns`() {
		// Eight blocks along x, then the tunnel turns along z; the wall at x 8 stops the transmission at x 7.
		val grid = WalkGrid().box(-1, 99, -1, 8, 102, 12).carve(0, 100, 0, 7, 101, 0).carve(7, 100, 0, 7, 101, 11)
		val walk = path(grid, cell(0, 100, 0), cell(7, 100, 11))
		val hop = assertNotNull(EtherwarpHops.findTransmission(grid, 0.5, 100.0, 0.5, walk, 0, 12.0, minSaved = 5.0))
		assertEquals(cell(7, 100, 0), hop.landing)
	}

	@Test
	fun `a short way or one turning out of sight is walked`() {
		val short = tunnel(5)
		assertNull(EtherwarpHops.findTransmission(short, 0.5, 100.0, 0.5, path(short, cell(0, 100, 0), cell(5, 100, 0)), 0, 12.0, minSaved = 6.0))
		// A zigzag: no straight line of the path is long enough to save six blocks.
		val zigzag = WalkGrid().box(-1, 99, -1, 6, 102, 6).carve(0, 100, 0, 2, 101, 0).carve(2, 100, 0, 2, 101, 2)
			.carve(2, 100, 2, 4, 101, 2).carve(4, 100, 2, 4, 101, 4)
		val turns = path(zigzag, cell(0, 100, 0), cell(4, 100, 4))
		assertNull(EtherwarpHops.findTransmission(zigzag, 0.5, 100.0, 0.5, turns, 0, 12.0, minSaved = 6.0))
	}

	@Test
	fun `a landing over a gap in the floor is refused`() {
		// Three wide; the floor block under the range end is missing (lava below): the walk goes around it, and no
		// transmission lands in the hole.
		val grid = WalkGrid().box(-1, 96, -2, 31, 102, 2).carve(0, 100, -1, 30, 101, 1).carve(12, 97, 0, 12, 99, 0).set(12, 97, 0, WalkGrid.LAVA)
		val walk = path(grid, cell(0, 100, 0), cell(30, 100, 0))
		val hop = assertNotNull(EtherwarpHops.findTransmission(grid, 0.5, 100.0, 0.5, walk, 0, 12.0, minSaved = 6.0))
		assertTrue(walk.cells.contains(hop.landing))
		assertTrue(BlockPos.getX(hop.landing) != 12 || BlockPos.getZ(hop.landing) != 0)
		assertTrue(HideonleafAotv.landsOn(grid, 0.5, 100.0, 0.5, hop.yaw, hop.pitch, 12.0, hop.landing))
	}

	@Test
	fun `skipped cells are left out`() {
		val grid = tunnel(30)
		val walk = path(grid, cell(0, 100, 0), cell(30, 100, 0))
		val first = assertNotNull(EtherwarpHops.findTransmission(grid, 0.5, 100.0, 0.5, walk, 0, 12.0, minSaved = 6.0))
		val second = EtherwarpHops.findTransmission(grid, 0.5, 100.0, 0.5, walk, 0, 12.0, minSaved = 6.0, skip = { it == first.landing })
		if (second != null) assertTrue(second.landing != first.landing)
	}
}

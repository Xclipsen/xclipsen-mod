package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import de.xclipsen.ircbridge.automation.travel.WalkPath
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Where the judge of the crossings sees the body along its way ([CrossWay.nearest]). */
class JudgedWayTest {
	private val floor = WalkGrid.floor()

	private fun way(from: Long, to: Long): WalkPath = WalkPath.smooth(floor, assertNotNull(WalkSearch(floor, from, to).also { it.runAll() }.partialPath()))

	/** 30 blocks along x, 20 back over the same cells, and on again to x 40: what legs into the unknown come to. */
	private fun folded(): WalkPath {
		val out = way(cell(0, 100, 0), cell(30, 100, 0))
		val back = WalkPath.joined(floor, out, out.cells.lastIndex, way(out.cells.last(), cell(10, 100, 0)), ahead = out.cells.lastIndex)
		return WalkPath.joined(floor, back, back.cells.lastIndex, way(back.cells.last(), cell(40, 100, 0)), ahead = back.cells.lastIndex)
	}

	/** The places along [way] of a body that walks its cells one after the other, [off] beside them. */
	private fun walked(way: CrossWay, path: WalkPath, off: Double): List<Double> {
		var along = Double.NaN
		return path.cells.map { cell ->
			along = way.nearest(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5 + off, along)
			along
		}
	}

	@Test
	fun `a body on a way that turns round goes on along it`() {
		val path = folded()
		assertEquals(81, path.cells.size, "30 out, 20 back, 30 on")
		for (off in listOf(0.0, 0.4)) {
			val places = walked(CrossWay(path), path, off)
			for ((cell, along) in places.withIndex()) assertTrue(abs(along - cell) < 0.01, "at cell $cell the judge sees it at $along")
			assertEquals(80.0, places.last(), 0.01)
		}
	}

	@Test
	fun `a body lost from its place on the way is found again`() {
		val way = CrossWay(folded())
		assertEquals(5.0, way.nearest(5.5, 100.0, 0.5, 20.0), 1.5)
		assertEquals(0.0, way.distance, 0.01)
		// Off all of the way it stays where it was.
		val beside = way.nearest(12.5, 100.0, 9.5, 12.0)
		assertEquals(12.0, beside, 0.01)
		assertEquals(9.0, way.distance, 0.01)
	}

	@Test
	fun `set down beside a way that passes under itself further on, a body is on the upper part`() {
		val grid = WalkGrid().box(0, 99, 0, 12, 99, 0)
		for (i in 0..6) grid.set(12, 98 - i, 1 + i)
		grid.box(6, 92, 8, 12, 92, 8).box(6, 92, -4, 6, 92, 8)
		val way = CrossWay(WalkPath.smooth(grid, assertNotNull(WalkSearch(grid, cell(0, 100, 0), cell(6, 93, -4)).also { it.runAll() }.partialPath())))
		for (off in listOf(0.0, 1.0, 1.8, 2.5)) {
			assertEquals(6.0, way.nearest(6.5, 100.0, 0.5 + off, Double.NaN), 0.01, "$off beside it")
			assertEquals(off, way.distance, 0.01)
		}
		// Down there it is on the lower part.
		assertTrue(way.nearest(6.5, 93.0, 0.5, Double.NaN) > 30.0)
	}

	@Test
	fun `a way planned on goes on, another one does not`() {
		val short = way(cell(0, 100, 0), cell(30, 100, 0))
		val on = WalkPath.joined(floor, short, 25, way(short.cells[25], cell(40, 100, 12)))
		assertTrue(CrossWay(short).goesOn(CrossWay(on), 15.0))
		assertFalse(CrossWay(short).goesOn(CrossWay(on), 29.0), "past where it turns off")
		assertFalse(CrossWay(short).goesOn(CrossWay(way(cell(3, 100, 4), cell(30, 100, 0))), 15.0))
		assertFalse(CrossWay(short).goesOn(CrossWay(on), Double.NaN))
	}
}

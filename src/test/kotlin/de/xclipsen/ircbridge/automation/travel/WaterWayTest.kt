package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ways through, into and out of water: [LiquidCells.move], its prices in [WalkSearch] and the choice between a warp over it and the way round ([WaterWay]). */
class WaterWayTest {
	private val out = LongArray(1)

	/** A floor with its top at y 100 and a river [depth] deep from x 0 to [width] - 1 through all of it, or only up to z [until]. */
	private fun river(width: Int, depth: Int = 3, until: Int = 20): WalkGrid =
		WalkGrid(bottom = 80).box(-20, 85, -20, 60, 99, 20).box(0, 100 - depth, -20, width - 1, 99, until, WalkGrid.WATER)

	private fun move(grid: WalkGrid, x: Int, y: Int, z: Int, direction: Int, physics: WalkPhysics = WalkPhysics.VANILLA): Pair<Int, Long>? {
		val kind = LiquidCells.move(grid, x, y, z, direction, out, physics)
		return if (kind == WalkCells.NONE) null else kind to out[0]
	}

	private fun search(grid: WalkGrid, from: Long, to: Long, water: WaterWay? = WaterWay(LiquidPhysics(0.4)), physics: WalkPhysics = WalkPhysics(speed = 0.4)): WalkPath? {
		val search = WalkSearch(grid, from, to, maxNodes = 40_000, physics = physics, water = water)
		return if (search.runAll() == WalkSearch.Status.FOUND) WalkPath.smooth(grid, search.partialPath()!!) else null
	}

	private fun wet(grid: WalkGrid, path: WalkPath): Int = path.cells.count { LiquidCells.wet(grid, it) }

	@Test
	fun `into the water, through it and out of it`() {
		val grid = river(4)
		assertEquals(LiquidCells.SWIM to cell(0, 99, 0), move(grid, -1, 100, 0, 0))
		assertNull(move(grid, -1, 100, 0, 4), "not across the corner of the bank")
		assertEquals(LiquidCells.SWIM to cell(1, 99, 1), move(grid, 0, 99, 0, 4))
		assertEquals(LiquidCells.SWIM to cell(4, 100, 0), move(grid, 3, 99, 0, 0))
		assertNull(move(grid, 3, 99, 0, 4))
		// A bank one block higher holds a body back, one of half a block more does not.
		assertNull(move(river(4).box(4, 100, -20, 60, 100, 20), 3, 99, 0, 0))
		assertEquals(LiquidCells.SWIM to cell(4, 101, 0), move(river(4).box(4, 100, -20, 60, 100, 20, WalkGrid.SLAB), 3, 99, 0, 0))
	}

	@Test
	fun `over a slab under water and from it`() {
		val grid = river(4, depth = 1).box(2, 99, -20, 2, 99, 20, WalkGrid.WET_SLAB)
		assertEquals(LiquidCells.WADE, LiquidCells.kind(grid, cell(2, 100, 0)))
		assertEquals(LiquidCells.SWIM to cell(2, 100, 0), move(grid, 1, 99, 0, 0))
		assertEquals(LiquidCells.SWIM to cell(3, 99, 0), move(grid, 2, 100, 0, 0))
	}

	@Test
	fun `a fall into water is as deep as a drop onto the ground`() {
		fun cliff(depth: Int) = WalkGrid(bottom = 40).box(-20, 85, -20, -1, 99, 20).box(0, 70, -20, 20, 99 - depth, 20).box(0, 97 - depth, -20, 20, 99 - depth, 20, WalkGrid.WATER)
		assertEquals(WalkCells.DROP to cell(0, 97, 0), move(cliff(2), -1, 100, 0, 0))
		assertEquals(WalkCells.DROP to cell(0, 95, 0), move(cliff(4), -1, 100, 0, 0))
		assertNull(move(cliff(5), -1, 100, 0, 0))
		val soft = WalkPhysics(featherFalling = 10)
		assertEquals(WalkCells.DROP to cell(0, 79, 0), move(cliff(20), -1, 100, 0, 0, soft))
		assertNull(move(cliff(20).set(0, 90, 0, WalkGrid.VINE), -1, 100, 0, 0, soft), "a vine holds the body on the way down")
		assertNull(move(cliff(20).set(1, 79, 1, WalkGrid.LAVA), -1, 100, 0, 0, soft), "lava beside where it comes down")
		assertTrue(LiquidCells.below(cliff(14), 0.5, 100.0, 0.5))
		assertFalse(LiquidCells.below(cliff(14).set(0, 90, 0), 0.5, 100.0, 0.5))
	}

	@Test
	fun `lily pads are walked over`() {
		val grid = river(4).box(0, 100, 0, 3, 100, 0, WalkGrid.PAD)
		assertEquals(LiquidCells.PAD, LiquidCells.kind(grid, cell(1, 100, 0)))
		val path = assertNotNull(search(grid, cell(-3, 100, 0), cell(7, 100, 0), water = null))
		assertEquals(0, wet(grid, path))
		assertEquals(2, path.waypoints.size)
	}

	@Test
	fun `across or round, whichever is quicker`() {
		// Six blocks of deep water at Speed 400 take as long as some 65 blocks of run.
		val short = assertNotNull(search(river(6, until = 5), cell(-3, 100, 0), cell(9, 100, 0)))
		assertEquals(0, wet(river(6, until = 5), short))
		val across = assertNotNull(search(river(6), cell(-3, 100, 0), cell(9, 100, 0)))
		assertEquals(6, wet(river(6), across))
		// Into it, through it, out of it.
		assertEquals(listOf(LiquidCells.SWIM, LiquidCells.SWIM, LiquidCells.SWIM), (1 until across.waypoints.size).map(across::segmentKind).filter { it != WalkCells.WALK })
		assertNull(search(river(6), cell(-3, 100, 0), cell(9, 100, 0), water = null))
	}

	@Test
	fun `no way into water without a way out`() {
		val pool = river(6).box(6, 100, -20, 6, 100, 20).box(6, 99, -20, 6, 99, 20)
		assertNull(search(pool, cell(-3, 100, 0), cell(9, 100, 0)))
		assertNotNull(search(pool, cell(2, 99, 0), cell(-3, 100, 0)), "but out of it")
	}

	/** The way of the planner's rounds: search, look for the warps, search again. */
	private fun plan(grid: WalkGrid, from: Long, to: Long, gear: WarpGear): Pair<WalkPath, Int> {
		val water = WaterWay(LiquidPhysics(0.4), WaterWay.Warps(gear, pace))
		var rounds = 1
		while (true) {
			val path = search(grid, from, to, water)!!
			if (!water.again(grid, path)) return path to rounds
			rounds++
		}
	}

	private val pace = HopScan.Pace(Traveler.WALK_SLACK_FACTOR / WalkPhysics(speed = 0.4).runSpeed, 12.0, 7.5, LiquidPhysics(0.4))
	private val ether = WarpGear(slot = 0, range = 57.0)
	private val transmission = WarpGear(slot = -1, range = 0.0, transmissionSlot = 0, transmissionRange = 12.0)

	@Test
	fun `a warp leads over it, unless there is none`() {
		val grid = river(8, until = 12)
		val (over, rounds) = plan(grid, cell(-3, 100, 0), cell(11, 100, 0), ether)
		assertEquals(8, wet(grid, over))
		assertEquals(1, rounds)
		assertTrue(wet(grid, plan(grid, cell(-3, 100, 0), cell(11, 100, 0), transmission).first) > 0)
		// Too wide for a transmission: round it.
		val wide = river(16, until = 12)
		assertEquals(0, wet(wide, plan(wide, cell(-3, 100, 0), cell(19, 100, 0), transmission).first))
		// Not even a warp pays off for a corner.
		val corner = river(8, until = 2)
		assertEquals(0, wet(corner, plan(corner, cell(-3, 100, 0), cell(11, 100, 0), ether).first))
		// No sight of the far bank: all the same as on foot.
		val hidden = river(8).box(9, 100, -20, 9, 103, 20).carve(9, 100, 0, 9, 101, 0).box(-1, 100, -20, -1, 103, 20).carve(-1, 100, 6, -1, 101, 6)
		val (swum, tries) = plan(hidden, cell(-3, 100, 6), cell(12, 100, 0), WarpGear(slot = 0, range = 4.0))
		assertTrue(wet(hidden, swum) >= 8)
		assertTrue(tries in 2..4, "$tries searches")
	}

	@Test
	fun `only a warp the walk makes counts`() {
		fun swims(width: Int, to: Int, endsShort: Boolean = false): Boolean {
			val grid = river(width)
			val water = WaterWay(LiquidPhysics(0.4), WaterWay.Warps(ether, pace))
			return water.again(grid, search(grid, cell(-1, 100, 0), cell(to, 100, 0), water)!!, endsShort)
		}
		// No warp for less than five blocks, nor onto the last blocks of a leg.
		assertTrue(swims(3, to = 3))
		assertFalse(swims(3, to = 9))
		assertTrue(swims(8, to = 20, endsShort = true))
		assertFalse(swims(8, to = 20))
	}

	@Test
	fun `a warp from the bank goes before one from the water behind it`() {
		// A river, a terrace down behind it and a wider river there.
		val grid = WalkGrid(bottom = 80).box(-20, 85, -20, 60, 95, 20).box(-20, 96, -20, 6, 99, 20).box(7, 96, -20, 9, 97, 20)
			.box(0, 97, -20, 5, 99, 20, WalkGrid.WATER).box(13, 93, -20, 22, 95, 20, WalkGrid.WATER)
		val scan = HopScan(grid, search(grid, cell(-3, 100, 0), cell(40, 96, 0))!!)
		// The last cell of the bank has a warp over the first river, one far out in it over both.
		val far = WarpGear(slot = 0, range = 30.0)
		scan.step(2.0, 0.0, WarpGear(slot = 0, range = 12.0), pace) { false }
		repeat(4) { scan.step(2.0, 0.0, WarpGear(slot = -1, range = 0.0), pace) { false } }
		scan.step(2.0, 0.0, far, pace) { false }
		assertEquals(2.0, scan.best(2.0, pace, far)?.arc)
		val later = assertNotNull(scan.best(2.0, pace, far) { if (it.arc > 2.0) 0.0 else null })
		assertTrue(later.arc == 7.0 && later.landingArc > 25.0, "from ${later.arc} to ${later.landingArc}")
	}

	@Test
	fun `the cell of a body in the water is the one at the surface over it`() {
		val grid = river(8, depth = 6)
		val top = cell(3, 99, 0)
		for (y in listOf(94.0, 96.4, 99.0, 99.7, 100.2)) assertEquals(top, LiquidCells.standingCell(grid, 3.5, y, 0.5), "at $y")
		assertNull(LiquidCells.standingCell(grid, 3.5, 101.5, 0.5))
		// On the bank it stands dry, also with its middle over the water.
		assertEquals(cell(-1, 100, 0), LiquidCells.standingCell(grid, 0.2, 100.0, 0.5))
		assertEquals(cell(0, 99, 0), LiquidCells.standingCell(grid, 0.2, 99.3, 0.5))
		assertNull(LiquidCells.standingCell(grid.set(3, 100, 0, WalkGrid.PAD), 3.5, 97.0, 0.5))
	}
}

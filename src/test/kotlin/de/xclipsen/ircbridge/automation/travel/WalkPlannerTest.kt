package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [WalkCells] moves, [WalkSearch], [WalkPath] smoothing and [WalkFollower] steering on small block worlds. */
class WalkPlannerTest {
	private val out = LongArray(1)

	private fun move(grid: WalkGrid, x: Int, y: Int, z: Int, dx: Int, dz: Int): Pair<Int, Long> {
		val direction = (0 until 8).first { WalkCells.DIRECTIONS_X[it] == dx && WalkCells.DIRECTIONS_Z[it] == dz }
		val kind = WalkCells.move(grid, x, y, z, direction, out)
		return kind to (if (kind == WalkCells.NONE) Long.MIN_VALUE else out[0])
	}

	// ── Moves ───────────────────────────────────────────────────────────

	@Test
	fun `flat ground walks in all eight directions`() {
		val grid = WalkGrid.floor()
		for (direction in 0 until 8) {
			assertEquals(WalkCells.WALK, WalkCells.move(grid, 0, 100, 0, direction, out))
			assertEquals(cell(WalkCells.DIRECTIONS_X[direction], 100, WalkCells.DIRECTIONS_Z[direction]), out[0])
		}
	}

	@Test
	fun `one block up is a jump with head room, two blocks up is no move`() {
		val grid = WalkGrid.floor().set(1, 100, 0)
		assertEquals(WalkCells.JUMP to cell(1, 101, 0), move(grid, 0, 100, 0, 1, 0))
		// A ceiling right above the head here: no jump.
		grid.set(0, 102, 0)
		assertEquals(WalkCells.NONE, move(grid, 0, 100, 0, 1, 0).first)
		grid.clear(0, 102, 0).set(1, 101, 0)
		assertEquals(WalkCells.NONE, move(grid, 0, 100, 0, 1, 0).first)
	}

	@Test
	fun `a slab is a step without a jump`() {
		val grid = WalkGrid.floor().set(1, 100, 0, WalkGrid.SLAB)
		val (kind, target) = move(grid, 0, 100, 0, 1, 0)
		assertEquals(WalkCells.WALK, kind)
		assertEquals(cell(1, 101, 0), target)
		assertEquals(100.5, WalkCells.feetY(grid, target), 1e-9)
	}

	@Test
	fun `drops land up to five blocks down and never in lava or deeper`() {
		// From x 1 on the floor lies 2 lower (top at 98).
		val grid = WalkGrid().box(-5, 99, -5, 0, 99, 5).box(1, 97, -5, 10, 97, 5)
		assertEquals(WalkCells.DROP to cell(1, 98, 0), move(grid, 0, 100, 0, 1, 0))
		// Six down: no move for a body without boots.
		val deep = WalkGrid().box(-5, 99, -5, 0, 99, 5).box(1, 93, -5, 10, 93, 5)
		assertEquals(WalkCells.NONE, move(deep, 0, 100, 0, 1, 0).first)
		// Lava on the landing: no move.
		grid.set(1, 98, 0, WalkGrid.LAVA)
		assertEquals(WalkCells.NONE, move(grid, 0, 100, 0, 1, 0).first)
	}

	@Test
	fun `diagonals never cut a corner`() {
		val grid = WalkGrid.floor().box(1, 100, 0, 1, 101, 0)
		assertEquals(WalkCells.NONE, move(grid, 0, 100, 0, 1, 1).first)
		assertEquals(WalkCells.WALK, move(grid, 0, 100, 0, -1, 1).first)
	}

	@Test
	fun `water and harmful cells are not standable`() {
		val grid = WalkGrid.floor().set(2, 100, 0, WalkGrid.WATER).set(3, 99, 0, WalkGrid.LAVA)
		assertFalse(WalkCells.standable(grid, 2, 100, 0))
		assertFalse(WalkCells.standable(grid, 3, 100, 0))
		assertTrue(WalkCells.standable(grid, 4, 100, 0))
	}

	@Test
	fun `four snow layers are floor a step above the ground, and a player on them has a standing cell`() {
		val grid = WalkGrid.floor().box(1, 100, -1, 3, 100, 1, WalkGrid.SNOW_4)
		assertTrue(WalkCells.standable(grid, 2, 101, 0))
		assertEquals(100.375, WalkCells.feetY(grid, 2, 101, 0), 1e-9)
		// Feet at 100.375 rest inside the snow block's cell: the standing cell is the one above.
		assertEquals(cell(2, 101, 0), TravelRays.feetCell(grid, 2.5, 100.375, 0.5))
		assertEquals(WalkCells.WALK to cell(1, 101, 0), move(grid, 0, 100, 0, 1, 0))
		assertEquals(WalkCells.WALK to cell(3, 101, 0), move(grid, 2, 101, 0, 1, 0))
		assertEquals(WalkCells.WALK to cell(4, 100, 0), move(grid, 3, 101, 0, 1, 0))
		val search = WalkSearch(grid, cell(2, 101, 0), cell(8, 100, 0))
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
	}

	// ── Search ──────────────────────────────────────────────────────────

	@Test
	fun `A star finds the straight walk on open ground`() {
		val grid = WalkGrid.floor()
		val search = WalkSearch(grid, cell(0, 100, 0), cell(10, 100, 0))
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		assertEquals(10.0, search.costOf(cell(10, 100, 0)), 1e-6)
		val raw = assertNotNull(search.partialPath())
		assertEquals(11, raw.cells.size)
	}

	/** A wall across x 5 (z -20..20) with gaps at z 8 and z -12. */
	private fun wallWithGaps(): WalkGrid = WalkGrid.floor().box(5, 100, -20, 5, 102, 20).carve(5, 100, 8, 5, 101, 8).carve(5, 100, -12, 5, 101, -12)

	@Test
	fun `the search goes through the nearest gap and around a banned step`() {
		val grid = wallWithGaps()
		val search = WalkSearch(grid, cell(0, 100, 0), cell(10, 100, 0))
		search.runAll()
		val raw = assertNotNull(search.partialPath())
		assertTrue(raw.cells.contains(cell(5, 100, 8)))
		// Ban the step into the gap: the far gap is taken.
		val banned = LongOpenHashSet()
		val gap = raw.cells.indexOf(cell(5, 100, 8))
		banned.add(WalkSearch.edgeKey(raw.cells[gap - 1], raw.cells[gap]))
		banned.add(WalkSearch.edgeKey(raw.cells[gap], raw.cells[gap + 1]))
		// Every way into the gap cell from the west.
		for (dz in -1..1) banned.add(WalkSearch.edgeKey(cell(4, 100, 8 + dz), cell(5, 100, 8)))
		val again = WalkSearch(grid, cell(0, 100, 0), cell(10, 100, 0), bannedEdges = banned)
		assertEquals(WalkSearch.Status.FOUND, again.runAll())
		val around = assertNotNull(again.partialPath())
		assertTrue(around.cells.contains(cell(5, 100, -12)))
		assertFalse(around.cells.contains(cell(5, 100, 8)))
	}

	@Test
	fun `a capped search returns the path towards the nearest cell it settled`() {
		// The goal sits in a closed room.
		val grid = WalkGrid.floor().box(14, 100, -3, 20, 102, 3).carve(15, 100, -2, 19, 101, 2)
		val search = WalkSearch(grid, cell(0, 100, 0), cell(17, 100, 0), maxNodes = 5_000)
		assertEquals(WalkSearch.Status.EXHAUSTED, search.runAll())
		assertFalse(search.found)
		val raw = assertNotNull(search.partialPath())
		assertEquals(cell(13, 100, 0), raw.cells.last())
	}

	@Test
	fun `a leg ends away from anything harmful`() {
		// The way to the closed room ends beside its wall at x 13; fire burns beside the last two cells.
		val fire = WarpBlockInfo(WarpBlocks.AIR or WarpBlocks.HARMFUL, WalkGrid.LAVA.aotv, DoubleArray(0), "fire")
		val grid = WalkGrid.floor().box(14, 100, -3, 20, 102, 3).carve(15, 100, -2, 19, 101, 2).set(13, 100, 1, fire)
		val raw = assertNotNull(WalkSearch(grid, cell(0, 100, 0), cell(17, 100, 0), maxNodes = 5_000).also { it.runAll() }.partialPath())
		assertTrue(WalkCells.nearHarm(grid, raw.cells.last()))
		val leg = assertNotNull(raw.endAwayFromHarm(grid))
		assertFalse(WalkCells.nearHarm(grid, leg.cells.last()))
		assertEquals(raw.cells.take(leg.cells.size), leg.cells.toList())
		assertEquals(leg.cells.size, leg.kinds.size)
		assertTrue(leg.cells.size >= raw.cells.size - 4, "only the end is cut: ${leg.cells.size} of ${raw.cells.size}")
		// Nowhere to stop on the whole way: better go on than stay.
		val burning = WalkGrid.floor().box(-20, 100, 1, 40, 100, 1, WalkGrid.LAVA).box(-20, 100, -1, 40, 100, -1, WalkGrid.LAVA)
		val along = assertNotNull(WalkSearch(burning, cell(0, 100, 0), cell(3, 100, 0)).also { it.runAll() }.partialPath())
		assertEquals(along.cells.size, along.endAwayFromHarm(burning)?.cells?.size)
		// Only the start is safe: stay there.
		val ahead = WalkGrid.floor().box(2, 100, 1, 40, 100, 1, WalkGrid.LAVA).box(2, 100, -1, 40, 100, -1, WalkGrid.LAVA)
		val into = assertNotNull(WalkSearch(ahead, cell(0, 100, 0), cell(5, 100, 0)).also { it.runAll() }.partialPath())
		assertFalse(WalkCells.nearHarm(ahead, into.cells.first()))
		assertNull(into.endAwayFromHarm(ahead))
	}

	@Test
	fun `the flood reaches as far at every speed, up jumps and stairs too`() {
		// Ten blocks away, up nine blocks: a jump costs a run at Speed 400 about nine blocks, the way stays as long.
		val grid = WalkGrid.floor(-3, 0, 0, 0)
		for (step in 1..9) grid.set(step, 99 + step, 0)
		grid.set(10, 108, 0)
		val reached = listOf(0.1, 0.4, 0.5).map { speed ->
			val search = WalkSearch(grid, cell(0, 100, 0), maxBlocks = 40.0, physics = WalkPhysics(speed = speed)).also { it.runAll() }
			assertFalse(search.costOf(cell(10, 109, 0)).isNaN(), "speed $speed")
			search.settled
		}
		assertEquals(1, reached.toSet().size)
		assertTrue(WalkSearch(grid, cell(0, 100, 0), maxBlocks = 9.9).also { it.runAll() }.costOf(cell(10, 109, 0)).isNaN())
	}

	@Test
	fun `the Dijkstra flood settles every cell within its cost`() {
		val grid = wallWithGaps()
		val search = WalkSearch(grid, cell(0, 100, 0), maxBlocks = 16.0)
		assertEquals(WalkSearch.Status.EXHAUSTED, search.runAll())
		var count = 0
		search.forEachSettled { cell, cost ->
			assertTrue(cost <= 16.0)
			assertEquals(cost, search.costOf(cell))
			count++
		}
		assertTrue(count > 100)
		// Behind the wall: just through the near gap, not through the far one.
		assertFalse(search.costOf(cell(6, 100, 8)).isNaN())
		assertTrue(search.costOf(cell(8, 100, -12)).isNaN())
	}

	@Test
	fun `paths keep off walls`() {
		// A 3-wide corridor along x: the middle lane costs nothing extra, the lanes at the walls do.
		val grid = WalkGrid.floor().box(-20, 100, -2, 40, 102, -2).box(-20, 100, 2, 40, 102, 2)
		val search = WalkSearch(grid, cell(0, 100, -1), cell(20, 100, 1))
		search.runAll()
		val raw = assertNotNull(search.partialPath())
		val middle = raw.cells.count { BlockPos.getZ(it) == 0 }
		assertTrue(middle >= raw.cells.size - 4, "path should run in the middle lane: ${raw.cells.map { BlockPos.getZ(it) }}")
	}

	@Test
	fun `a path goes around a fire and not between it and a wall`() {
		val grid = WalkGrid.floor().box(-20, 100, -1, 40, 102, -1).set(5, 100, 1, WalkGrid.LAVA)
		val search = WalkSearch(grid, cell(2, 100, 0), cell(8, 100, 0))
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		val raw = assertNotNull(search.partialPath())
		assertFalse(raw.cells.contains(cell(5, 100, 0)), "${raw.cells.map { BlockPos.getZ(it) }}")
	}

	// ── Smoothing ───────────────────────────────────────────────────────

	private fun plan(grid: WalkGrid, from: Long, to: Long): WalkPath {
		val search = WalkSearch(grid, from, to)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		return WalkPath.smooth(grid, assertNotNull(search.partialPath()))
	}

	@Test
	fun `a grid staircase on open ground becomes one straight segment`() {
		val path = plan(WalkGrid.floor(), cell(0, 100, 0), cell(9, 100, 4))
		assertEquals(2, path.waypoints.size, "waypoints ${path.waypoints.toList()}")
		assertEquals(sqrt(81.0 + 16.0), path.length, 1e-9)
		assertTrue(path.gridLength > path.length)
	}

	@Test
	fun `around a corner the polyline bends once and stays clear`() {
		// An L: a corridor east along z 0..2, then north along x 10..12.
		val grid = WalkGrid.floor().box(-2, 100, -2, 16, 101, 18).carve(0, 100, 0, 12, 101, 2).carve(10, 100, 0, 12, 101, 14)
		val path = plan(grid, cell(0, 100, 1), cell(11, 100, 14))
		assertTrue(path.waypoints.size in 3..4, "waypoints ${path.waypoints.size}")
		for (i in 1 until path.waypoints.size) {
			assertTrue(
				WalkCells.lineClear(grid, path.pointX(i - 1), path.pointZ(i - 1), path.pointX(i), path.pointZ(i), 100, 100.0),
				"segment $i blocked",
			)
		}
	}

	@Test
	fun `a jump keeps its own segment`() {
		// A one-block ledge from x 5 on.
		val grid = WalkGrid.floor().box(5, 100, -20, 40, 100, 20)
		val path = plan(grid, cell(0, 100, 0), cell(10, 101, 0))
		assertEquals(1, path.jumps)
		val jump = (1 until path.waypoints.size).single { path.segmentKind(it) == WalkCells.JUMP }
		assertEquals(cell(4, 100, 0), path.cells[path.waypoints[jump - 1]])
		assertEquals(cell(5, 101, 0), path.cells[path.waypoints[jump]])
		assertEquals(4, path.waypoints.size)
	}

	// ── Follower ────────────────────────────────────────────────────────

	@Test
	fun `the follower pursues ahead, sprints on long straights, brakes and arrives`() {
		val grid = WalkGrid.floor()
		val path = plan(grid, cell(0, 100, 0), cell(15, 100, 0))
		val follower = WalkFollower(grid, path)
		var steer = follower.update(0.5, 100.0, 0.5, 0.0, 0.0, true)
		assertFalse(steer.arrived)
		assertTrue(steer.targetX > 0.5 && abs(steer.targetZ - 0.5) < 1e-9)
		steer = follower.update(3.5, 100.0, 0.5, 0.28, 0.0, true)
		assertTrue(steer.sprint)
		assertFalse(steer.brake)
		assertEquals(3.0, steer.progress, 1e-9)
		// 0.6 blocks before the end at sprint speed: release and coast.
		steer = follower.update(14.9, 100.0, 0.5, 0.28, 0.0, true)
		assertTrue(steer.brake)
		steer = follower.update(15.4, 100.0, 0.55, 0.02, 0.0, true)
		assertTrue(steer.arrived)
	}

	@Test
	fun `the follower jumps at the step and not before`() {
		val grid = WalkGrid.floor().box(5, 100, -20, 40, 100, 20)
		val path = plan(grid, cell(0, 100, 0), cell(10, 101, 0))
		val follower = WalkFollower(grid, path)
		var steer = follower.update(2.5, 100.0, 0.5, 0.2, 0.0, true)
		assertFalse(steer.jump)
		steer = follower.update(4.3, 100.0, 0.5, 0.2, 0.0, true)
		assertTrue(steer.jump, "segment ${steer.segment}")
		// In the air: no second jump.
		steer = follower.update(4.6, 100.8, 0.5, 0.2, 0.0, false)
		assertFalse(steer.jump)
		// Landed on the ledge: walks on.
		steer = follower.update(5.5, 101.0, 0.5, 0.15, 0.0, true)
		assertFalse(steer.jump)
		assertTrue(steer.segment > 2)
	}

	@Test
	fun `on ice the follower brakes far earlier, never sprints and holds a pace it can stop from`() {
		assertEquals(2.2, WalkFollower.coastFactor(0.6), 0.01)
		assertEquals(9.2, WalkFollower.coastFactor(0.98), 0.1)
		val grid = WalkGrid.floor()
		val path = plan(grid, cell(0, 100, 0), cell(15, 100, 0))
		val follower = WalkFollower(grid, path)
		// 1.2 blocks before the end at 0.13: stone lets it walk on, ice already coasts in.
		assertFalse(follower.update(14.3, 100.0, 0.5, 0.13, 0.0, true).brake)
		assertTrue(follower.update(14.3, 100.0, 0.5, 0.13, 0.0, true, friction = 0.98).brake)
		val steer = WalkFollower(grid, path).update(3.5, 100.0, 0.5, 0.5, 0.0, true, friction = 0.98)
		assertFalse(steer.sprint)
		assertTrue(steer.brake, "above the top ice pace")
		// Two blocks of floor left in front: slower.
		val short = WalkGrid.floor(x1 = 5)
		assertTrue(WalkFollower(short, plan(short, cell(0, 100, 0), cell(4, 100, 9))).update(3.5, 100.0, 0.5, 0.3, 0.0, true, friction = 0.98).brake)
	}

	@Test
	fun `a drop onto the end arrives once landed near the spot`() {
		// The floor ends at x 5; from x 6 on it lies one lower (top at 98): the walk ends with a drop onto 6, 99, 0.
		val grid = WalkGrid().box(-5, 99, -5, 5, 99, 5).box(6, 98, -5, 15, 98, 5)
		val path = plan(grid, cell(0, 100, 0), cell(6, 99, 0))
		val follower = WalkFollower(grid, path)
		follower.update(4.5, 100.0, 0.5, 0.2, 0.0, true)
		// Still in the air above the landing: not yet.
		assertFalse(follower.update(6.6, 99.4, 0.5, 0.2, 0.0, false).arrived)
		// Landed 1.1 blocks past the spot's centre: arrived (a plain walk end would steer back).
		assertTrue(follower.update(7.6, 99.0, 0.5, 0.12, 0.0, true).arrived)
	}

	@Test
	fun `vines beside a high step do not take the feet up its wall`() {
		// One and a half up at x 3; over slabs along z -1 it is a step of one from there. The keys pushed the body up the vines at (2, 0).
		val grid = WalkGrid.floor(x0 = -6, x1 = 2, z0 = -4, z1 = 4).box(3, 99, -4, 20, 100, 4).box(3, 101, -4, 20, 101, 4, WalkGrid.SLAB)
			.box(-6, 100, -1, 2, 100, -1, WalkGrid.SLAB).set(2, 100, 0, WalkGrid.VINE)
		val body = WalkPhysics(speed = 0.4, stepHeight = 1.2)
		val from = assertNotNull(WalkCells.standingCell(grid, -3.5, 100.0, 0.5))
		val to = assertNotNull(WalkCells.standingCell(grid, 12.5, 101.5, 0.5))
		val path = WalkPath.smooth(grid, assertNotNull(WalkSearch(grid, from, to, physics = body).also { it.runAll() }.partialPath()))
		val follower = WalkFollower(grid, path, physics = body)
		follower.update(1.9, 100.0, 0.5, 0.2, 0.0, true)
		for (y in listOf(100.6, 100.95, 101.05)) {
			val steer = follower.update(2.7, y, 0.5, 0.0, 0.0, false)
			assertFalse(steer.clear, "straight over the step from $y")
			assertTrue(steer.targetZ < 0.2 && steer.targetX < 3.2, "not over to the slabs from $y: ${steer.targetX}, ${steer.targetZ}")
		}
	}

	@Test
	fun `past the end the follower steers back instead of coasting on`() {
		val grid = WalkGrid.floor()
		val path = plan(grid, cell(0, 100, 0), cell(15, 100, 0))
		val follower = WalkFollower(grid, path)
		follower.update(14.0, 100.0, 0.5, 0.1, 0.0, true)
		// Slid 0.9 past the centre and still moving away: no brake, the target is the end.
		val steer = follower.update(16.4, 100.0, 0.5, 0.05, 0.0, true, friction = 0.98)
		assertFalse(steer.arrived)
		assertFalse(steer.brake)
		assertEquals(15.5, steer.targetX, 1e-9)
	}

	@Test
	fun `pushed off the line the follower reports it`() {
		val grid = WalkGrid.floor()
		val path = plan(grid, cell(0, 100, 0), cell(15, 100, 0))
		val follower = WalkFollower(grid, path)
		val steer = follower.update(6.5, 100.0, 2.8, 0.1, 0.0, true)
		assertEquals(2.3, steer.offPath, 1e-9)
	}

	@Test
	fun `no path when the start is not standable`() {
		val grid = WalkGrid.floor()
		val search = WalkSearch(grid, cell(0, 105, 0), cell(5, 100, 0))
		assertEquals(WalkSearch.Status.EXHAUSTED, search.status)
		assertNull(search.partialPath())
	}
}

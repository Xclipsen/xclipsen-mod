package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.longs.LongSet
import it.unimi.dsi.fastutil.longs.LongSets
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [EtherwarpWay]: up a ledge, into a room or over a gap that no way on foot leads to, and out of such a place again. */
class EtherwarpWayTest {
	private val physics = WalkPhysics(speed = 0.4)

	/** The chunks from -[CHUNKS] to [CHUNKS] of [grid], and those that are not loaded around them. */
	private fun known(grid: WalkGrid): WarpCells =
		WarpCells { x, y, z -> if (x shr 4 in -CHUNKS..<CHUNKS && z shr 4 in -CHUNKS..<CHUNKS) grid.info(x, y, z) else WarpBlocks.UNKNOWN_INFO }

	private fun goOn(search: WalkSearch, isEnough: (WalkSearch) -> Boolean) {
		while (search.run(256) == WalkSearch.Status.RUNNING && !isEnough(search)) Unit
	}

	/** A search on foot over all but what is [known], as the traveler makes it. */
	private fun flood(cells: WarpCells, from: Long, physics: WalkPhysics = this.physics, known: (Long) -> Boolean): WalkSearch = WalkSearch(
		cells, from, maxNodes = 60_000, maxBlocks = 1.0E6, physics = physics, climbs = WalkClimb(cells, physics),
		floorCost = { x, y, z -> if (known(BlockPos.asLong(x, y, z))) Double.POSITIVE_INFINITY else 0.0 },
	)

	private fun way(
		cells: WarpCells, start: Long, most: Int = 3, range: Double = 61.0, banned: LongSet = LongSets.EMPTY_SET, budget: EtherwarpWay.Budget = EtherwarpWay.Budget(), feet: DoubleArray? = null,
		skip: (Long) -> Boolean = { false },
	): EtherwarpWay {
		val map = StandMap(cells, physics, -CHUNKS, -CHUNKS, 2 * CHUNKS, Array(4 * CHUNKS * CHUNKS) { ChunkStands.read(cells, it % (2 * CHUNKS) - CHUNKS, it / (2 * CHUNKS) - CHUNKS, 90, 150) })
		return EtherwarpWay(
			cells, start, map, EtherwarpWay.Gear(range, PRICE, most), { leaps -> GoalField(map, physics, null, climbs = 1.0, leaps = if (leaps) 1.0 else null) },
			{ from, goal, leaps ->
				WalkSearch(
					cells, from, maxNodes = 60_000, physics = physics, climbs = WalkClimb(cells, physics), leaps = if (leaps) WalkLeap(cells, physics) else null, goals = goal.cells,
					instead = goal::detour, insteadWithin = goal.reach, stands = StandSource { map },
				)
			},
			{ from, known -> flood(cells, from, known = known) }, WalkLeap(cells, physics),
			::goOn,
			skip, banned, feet, budget,
		)
	}

	/** The warps of [raw], which begin where the feet come from and lead to where they go on, each one hits from there, and all else is a way on foot. */
	private fun warps(cells: WarpCells, raw: WalkPath.Raw?, range: Double = 61.0): List<Pair<Long, Long>> {
		assertNotNull(raw)
		val warps = (1 until raw.cells.size).filter { raw.kinds[it].toInt() == WalkWarp.WARP }.map { raw.cells[it - 1] to raw.cells[it] }
		for ((from, to) in warps) {
			val target = EtherwarpHops.floorTarget(cells, to)
			assertTrue(target != EtherwarpRays.NONE && EtherwarpHops.shows(cells, BlockPos.getX(from) + 0.5, WalkCells.feetY(cells, from) + EtherwarpRays.SNEAK_EYE_HEIGHT, BlockPos.getZ(from) + 0.5, target, range))
		}
		for (index in 1 until raw.cells.size) {
			if (raw.kinds[index].toInt() != WalkCells.WALK) continue
			assertTrue(WalkSearch.straight(raw.cells[index - 1], raw.cells[index]) < 1.5, "a step from ${name(raw.cells[index - 1])} to ${name(raw.cells[index])}")
		}
		return warps
	}

	private fun name(cell: Long): String = BlockPos.of(cell).toShortString()

	/** Ground at y 100 with a tower on it from x 20 on, [height] blocks high. */
	private fun tower(height: Int = 12): WalkGrid = WalkGrid.floor(x0 = -30, x1 = 60, z0 = -30, z1 = 30).box(20, 100, -4, 30, 99 + height, 4)

	@Test
	fun `straight up a tower without stairs`() {
		val grid = tower()
		val goal = TravelGoal.AnyOf(cell(25, 112, 0))
		val start = cell(-20, 100, 0)
		val raw = way(grid, start).to(goal)
		val (from, to) = warps(grid, raw).single()
		assertEquals(start, raw!!.cells.first())
		assertEquals(cell(25, 112, 0), raw.cells.last())
		assertEquals(100, BlockPos.getY(from))
		assertEquals(112, BlockPos.getY(to))
		// From below only the rim shows: the last steps are on foot.
		assertEquals(20, BlockPos.getX(to))
	}

	@Test
	fun `what it finds is a way for the walker`() {
		val grid = tower()
		val path = WalkPath.smooth(grid, assertNotNull(way(grid, cell(-20, 100, 0), range = 30.0).to(TravelGoal.AnyOf(cell(25, 112, 0)))))
		val last = path.ownAt - 1
		assertTrue(last > 0 && path.kindAt(path.ownAt) == WalkWarp.WARP)
		assertEquals(path.cellArc(last), path.walked().length)
		// Feet that came to rest a little beside the middle of the last cell on foot find that very warp.
		val from = path.cells[last]
		val hop = assertNotNull(
			EtherwarpHops.find(grid, BlockPos.getX(from) + 0.7, 100.0 + EtherwarpRays.SNEAK_EYE_HEIGHT, BlockPos.getZ(from) + 0.35, path, last, 30.0, minSaved = 4.0),
		)
		assertTrue(hop.replaces && hop.pathIndex >= path.ownAt)
	}

	@Test
	fun `not farther than it goes, nor without mana`() {
		val grid = tower(height = 30)
		val goal = TravelGoal.AnyOf(cell(25, 130, 0))
		assertEquals(1, warps(grid, way(grid, cell(0, 100, 0)).to(goal)).size)
		assertNull(way(grid, cell(0, 100, 0), range = 25.0, most = 1).to(goal))
		assertNull(way(grid, cell(0, 100, 0), most = 0).to(goal))
	}

	@Test
	fun `from right where the feet stand`() {
		// Two pillars and a taller one between them: past it leads only the view from the edge of the first (or a warp onto it and on from there).
		val grid = WalkGrid.floor(x0 = 0, x1 = 0, z0 = 0, z1 = 0).box(30, 90, 0, 30, 99, 0).box(2, 90, 0, 2, 110, 0)
		val goal = TravelGoal.AnyOf(cell(30, 100, 0))
		assertNull(way(grid, cell(0, 100, 0), most = 1).to(goal))
		assertNotNull(way(grid, cell(0, 100, 0), most = 1, feet = doubleArrayOf(0.5, -0.2)).to(goal))
	}

	@Test
	fun `into a room through its window`() {
		// Closed all around but for a hole two blocks high, four blocks over the ground.
		val grid = WalkGrid.floor(x0 = -30, x1 = 60, z0 = -30, z1 = 30).box(20, 100, -5, 30, 112, 5).carve(21, 104, -4, 29, 108, 4).carve(20, 105, 0, 20, 106, 0)
		val goal = TravelGoal.AnyOf(cell(28, 104, 3))
		val raw = way(grid, cell(-20, 100, 0)).to(goal)
		val (_, to) = warps(grid, raw).single()
		assertTrue(BlockPos.getX(to) in 20..29, name(to))
		assertEquals(cell(28, 104, 3), raw!!.cells.last())
	}

	@Test
	fun `a goal nobody sees the block of is walked to from the nearest landing`() {
		// Behind a wall on the tower.
		val grid = tower().box(27, 112, -4, 27, 116, 2)
		val raw = way(grid, cell(-20, 100, 0)).to(TravelGoal.Near(29.5, 112.0, -2.5, 1.5))
		warps(grid, raw).single()
		assertTrue(TravelGoal.Near(29.5, 112.0, -2.5, 1.5).contains(raw!!.cells.last()))
	}

	@Test
	fun `over a second place where the first is too far from it`() {
		// A ledge 45 blocks up, and a tower beside it that is half as high.
		val grid = WalkGrid.floor(x0 = -30, x1 = 60, z0 = -30, z1 = 30).box(20, 100, -4, 24, 124, 4).box(30, 145, -4, 34, 145, 4)
		val goal = TravelGoal.AnyOf(cell(33, 146, 0))
		val raw = way(grid, cell(0, 100, 0), range = 30.0).to(goal)
		val warps = warps(grid, raw, range = 30.0)
		assertEquals(listOf(125, 146), warps.map { BlockPos.getY(it.second) }, warps.joinToString { "${name(it.first)} -> ${name(it.second)}" })
		assertEquals(cell(33, 146, 0), raw!!.cells.last())
		assertNull(way(grid, cell(0, 100, 0), most = 1, range = 30.0).to(goal))
	}

	@Test
	fun `nothing where all is closed, and soon`() {
		val grid = WalkGrid.floor(x0 = -30, x1 = 60, z0 = -30, z1 = 30).box(20, 100, -5, 30, 112, 5).carve(21, 104, -4, 29, 108, 4)
		val budget = EtherwarpWay.Budget(work = 300_000)
		assertNull(way(grid, cell(0, 100, 0), budget = budget).to(TravelGoal.AnyOf(cell(25, 104, 0))))
		assertTrue(budget.spent < 400_000, "${budget.spent} rays")
	}

	@Test
	fun `no block that is refused, nor a move that did not work`() {
		val grid = tower()
		val goal = TravelGoal.AnyOf(cell(25, 112, 0))
		val start = cell(-20, 100, 0)
		val (from, to) = warps(grid, way(grid, start).to(goal)).single()
		val refused = EtherwarpHops.floorTarget(grid, to)
		assertTrue(warps(grid, way(grid, start) { it == refused }.to(goal)).single().second != to)
		assertTrue(warps(grid, way(grid, start, banned = LongOpenHashSet(longArrayOf(WalkSearch.edgeKey(from, to)))).to(goal)).single() != from to to)
		assertNull(way(grid, start) { true }.to(goal))
	}

	@Test
	fun `from a place that only a leap leads to, and by that leap`() {
		// Two blocks over wide ground, and a goal in range of the farther one alone: from the first the feet get down, but up the second only by a leap.
		val grid = WalkGrid(60).box(-30, 96, -30, 8, 96, 30).box(-2, 97, -2, 0, 99, 2).box(4, 97, -2, 8, 99, 2).box(30, 61, -1, 34, 119, 1)
		val raw = assertNotNull(way(grid, cell(-1, 100, 0), range = 30.0).to(TravelGoal.AnyOf(cell(32, 120, 0))))
		val leap = raw.kinds.indexOf(WalkLeap.LEAP.toByte())
		assertTrue(leap > 0 && BlockPos.getX(raw.cells[leap - 1]) <= 0 && BlockPos.getX(raw.cells[leap]) >= 4, raw.cells.joinToString { name(it) })
		assertTrue(BlockPos.getX(warps(grid, raw, range = 30.0).single().first) >= 4)
	}

	@Test
	fun `what shows from a single cell alone is found before any leap is looked for`() {
		// A pillar in a shaft whose wall has one slit, on ground full of holes that a leap would lead over.
		val grid = WalkGrid.floor(x0 = -40, x1 = 40, z0 = -40, z1 = 40).box(43, 90, -4, 51, 118, 4).carve(44, 90, -3, 50, 118, 3).box(47, 90, 0, 47, 107, 0).carve(43, 105, 0, 43, 108, 0)
		for (x in -36..36 step 6) for (z in -36..36 step 6) grid.carve(x, 90, z, x + 1, 99, z + 1)
		val budget = EtherwarpWay.Budget()
		val raw = way(grid, cell(-39, 100, -39), most = 1, budget = budget).to(TravelGoal.AnyOf(cell(47, 108, 0)))
		assertEquals(0, BlockPos.getZ(warps(grid, raw).single().first))
		assertTrue(budget.spent < 1_000_000, "${budget.spent} rays")
	}

	@Test
	fun `not from beside lava`() {
		// All the ground from which the rim shows has some beside it, but for a strip far off.
		val grid = tower()
		for (x in -10..19) for (z in -30..30 step 3) grid.set(x, 99, z, WalkGrid.LAVA)
		val lava = LavaEdges(grid)
		val raw = way(grid, cell(-20, 100, 0)).to(TravelGoal.AnyOf(cell(25, 112, 0)))
		assertTrue(warps(grid, raw).none { lava.harms(it.first) })
	}

	@Test
	fun `out of a place nothing leads out of`() {
		// A pillar in the middle of a pit so deep that nobody jumps, the ground around it goes on beyond the loaded world.
		val edge = 16 * CHUNKS
		val grid = WalkGrid().box(-edge, 120, -edge, edge - 1, 120, edge - 1).carve(-20, 120, -20, 20, 120, 20).box(-1, 120, -1, 1, 120, 1)
		val cells = known(grid)
		val goal = TravelGoal.AnyOf(cell(500, 121, 0))
		val start = cell(0, 121, 0)
		assertNull(way(cells, start).to(goal))
		val raw = way(cells, start).out(goal)
		val (from, to) = warps(cells, raw).single()
		assertTrue(BlockPos.getX(from) in -1..1 && maxOf(abs(BlockPos.getX(to)), abs(BlockPos.getZ(to))) >= 20, "${name(from)} -> ${name(to)}")
		// It ends where it lands: from there on the trip plans as ever.
		assertEquals(to, raw!!.cells.last())
		// Who gets to the border needs none.
		assertNull(way(cells, cell(30, 121, 0)).out(goal))
	}

	@Test
	fun `back from a tower to a goal on the ground that is too far below`() {
		val fragile = WalkPhysics(speed = 0.4, safeFallDistance = 3.0)
		assertTrue(fragile.maxDrop < 40)
		val grid = WalkGrid(60).box(-30, 79, -30, 60, 79, 30).box(20, 80, -1, 22, 119, 1)
		val cells: WarpCells = grid
		val map = StandMap(cells, fragile, -CHUNKS, -CHUNKS, 2 * CHUNKS, Array(4 * CHUNKS * CHUNKS) { ChunkStands.read(cells, it % (2 * CHUNKS) - CHUNKS, it / (2 * CHUNKS) - CHUNKS, 60, 150) })
		val search = { from: Long, goal: TravelGoal, _: Boolean -> WalkSearch(cells, from, maxNodes = 60_000, physics = fragile, goals = goal.cells) }
		val raw = EtherwarpWay(cells, cell(21, 120, 0), map, EtherwarpWay.Gear(61.0, PRICE, 1), { GoalField(map, fragile, null, 1.0, null) }, search, { from, known -> flood(cells, from, fragile, known) }, null, ::goOn).to(TravelGoal.AnyOf(cell(-10, 80, 0)))
		assertEquals(80, BlockPos.getY(warps(cells, raw).single().second))
	}

	@Test
	fun `the same way every time, and no long one where a short one does`() {
		val grid = tower()
		val goal = TravelGoal.AnyOf(cell(25, 112, 0))
		val raw = assertNotNull(way(grid, cell(-20, 100, 0)).to(goal))
		assertContentEquals(raw.cells, assertNotNull(way(grid, cell(-20, 100, 0)).to(goal)).cells)
		// From 40 blocks away the rim shows: nobody runs up to the tower first.
		val (from, to) = warps(grid, raw).single()
		assertTrue(BlockPos.getX(to) - BlockPos.getX(from) > 30, "${name(from)} -> ${name(to)}")
	}

	private companion object {
		const val CHUNKS = 5
		const val PRICE = 20.0
	}
}

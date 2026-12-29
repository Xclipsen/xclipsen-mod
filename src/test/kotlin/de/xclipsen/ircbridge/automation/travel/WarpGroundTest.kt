package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import java.util.SplittableRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [WarpGround]: all the feet get to, as a search with leaps finds it, but without flying those that lead nowhere new. */
class WarpGroundTest {
	private val physics = WalkPhysics(speed = 0.4)

	private class Found(val ground: WarpGround, val costs: Map<Long, Double>, val steps: Int)

	private fun ground(cells: WarpCells, start: Long, leaps: Boolean = true): Found {
		val costs = LinkedHashMap<Long, Double>()
		val ground = WarpGround(
			cells, start,
			{ from, known ->
				WalkSearch(
					cells, from, maxNodes = 60_000, maxBlocks = 1.0E6, physics = physics, climbs = WalkClimb(cells, physics),
					floorCost = { x, y, z -> if (known(BlockPos.asLong(x, y, z))) Double.POSITIVE_INFINITY else 0.0 },
				)
			},
			{ search, isEnough -> while (search.run(256) == WalkSearch.Status.RUNNING && !isEnough(search)) Unit },
			if (leaps) WalkLeap(cells, physics) else null,
		)
		var steps = 0
		while (!ground.isWhole) {
			ground.grow { cell, cost -> assertNull(costs.put(cell, cost), "twice: ${BlockPos.of(cell).toShortString()}") }
			assertTrue(++steps < 10_000)
		}
		return Found(ground, costs, steps)
	}

	private fun flood(cells: WarpCells, start: Long, leaps: Boolean = true): Map<Long, Double> {
		val search = WalkSearch(cells, start, maxNodes = 60_000, physics = physics, climbs = WalkClimb(cells, physics), leaps = if (leaps) WalkLeap(cells, physics) else null)
		search.runAll()
		return LinkedHashMap<Long, Double>().also { search.forEachSettled { cell, cost -> it[cell] = cost } }
	}

	/** Wide ground with pillars of one to four blocks on it. */
	private fun pillars(seed: Long): WalkGrid {
		val random = SplittableRandom(seed)
		val grid = WalkGrid.floor(x0 = -25, x1 = 25, z0 = -25, z1 = 25)
		repeat(60) {
			val x = random.nextInt(-24, 23)
			val z = random.nextInt(-24, 23)
			grid.box(x, 100, z, x + random.nextInt(3), 99 + random.nextInt(1, 5), z + random.nextInt(3))
		}
		return grid
	}

	/** On top of one of the tallest: from there leaps lead to the others. */
	private fun highest(grid: WalkGrid): Long =
		(100..104).flatMap { y -> (-24..24).flatMap { x -> (-24..24).map { z -> cell(x, y, z) } } }.last { WalkCells.standable(grid, it) }

	@Test
	fun `the same places as a search that flies every leap`() {
		var more = 0
		for (seed in 1L..12L) {
			val grid = pillars(seed)
			val start = highest(grid)
			val found = ground(grid, start)
			val all = flood(grid, start)
			assertEquals(all.keys, found.costs.keys, "seed $seed")
			more += all.size - flood(grid, start, leaps = false).size
			assertEquals(flood(grid, start, leaps = false).keys, ground(grid, start, leaps = false).costs.keys)
		}
		assertTrue(more > 0, "no leap led anywhere")
	}

	@Test
	fun `the way to each of them begins at the feet and costs what was said`() {
		val grid = pillars(3)
		val start = highest(grid)
		val found = ground(grid, start)
		var leaps = 0
		for ((cell, cost) in found.costs) {
			val way = assertNotNull(found.ground.pathTo(cell))
			assertEquals(start, way.cells.first())
			assertEquals(cell, way.cells.last())
			assertEquals(cost, way.cost, 1.0E-6)
			assertEquals(way.cells.size, way.kinds.size)
			for (index in 1 until way.cells.size) when (way.kinds[index].toInt()) {
				WalkLeap.LEAP -> {
					leaps++
					assertNotNull(WalkLeap(grid, physics).planned(way.cells[index - 1], way.cells[index]))
				}
				WalkCells.WALK -> assertTrue(WalkSearch.straight(way.cells[index - 1], way.cells[index]) < 1.5)
			}
		}
		assertTrue(leaps > 0)
		assertNull(found.ground.pathTo(cell(0, 140, 0)))
	}
}

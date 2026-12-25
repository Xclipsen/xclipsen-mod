package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.autominer.walk.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Other players as walls ([PlayerCells]): the way around one, and spots that see their ore past one. */
class PlayerCellsTest {
	private val players = PlayerCells()

	/** A player's hitbox with the feet at ([x], [y], [z]). */
	private fun body(x: Double, y: Double, z: Double) = AABB(x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3)

	private val own = body(0.5, 100.0, 0.5)

	private fun search(cells: de.xclipsen.ircbridge.automation.WarpCells) =
		WalkSearch(cells, cell(0, 100, 0), cell(6, 100, 0)).also { it.runAll() }

	@Test
	fun `the walk goes around a player on level ground`() {
		val grid = WalkGrid.floor()
		players.set(listOf(body(2.5, 100.0, 0.5)), own)
		val around = players.over(grid)
		val raw = assertNotNull(search(around).pathTo(cell(6, 100, 0)))
		val path = WalkPath.smooth(around, raw)
		// Every straight piece keeps the body clear of theirs.
		for (i in 1 until path.waypoints.size) {
			assertTrue(WalkCells.lineClear(around, path.pointX(i - 1), path.pointZ(i - 1), path.pointX(i), path.pointZ(i), 100, 100.0))
		}
		assertTrue(path.waypoints.any { abs(BlockPos.getZ(path.cells[it])) >= 1 }, "left the straight line")
		assertTrue(path.length < 8.0, "a short way around, not ${path.length}")
	}

	@Test
	fun `no way around in a corridor one block wide, and none over an edge`() {
		val corridor = WalkGrid.floor().box(-20, 100, -1, 40, 102, -1).box(-20, 100, 1, 40, 102, 1)
		players.set(listOf(body(2.5, 100.0, 0.5)), own)
		assertFalse(search(players.over(corridor)).found)
		assertTrue(search(corridor).found)
		// A bridge one block wide: going around would step off it.
		val bridge = WalkGrid().box(-5, 99, 0, 10, 99, 0)
		assertFalse(search(players.over(bridge)).found)
	}

	@Test
	fun `a player who stands in the walking player leaves their cell walkable`() {
		val grid = WalkGrid.floor()
		players.set(listOf(body(0.9, 100.0, 0.5)), own)
		val around = players.over(grid)
		assertTrue(WalkCells.standable(around, cell(0, 100, 0)))
		assertFalse(WalkCells.standable(around, cell(1, 100, 0)))
		players.set(emptyList(), own)
		assertTrue(WalkCells.standable(around, cell(1, 100, 0)))
	}

	@Test
	fun `the next spot is a step aside where the ore shows past the player`() {
		// Ore straight ahead at eye height; a player stands between it and the feet.
		val ore = cell(3, 101, 0)
		val grid = WalkGrid.floor().set(3, 101, 0).set(3, 100, 0)
		players.set(listOf(body(1.7, 100.0, 0.5)), own)
		fun choose(cells: de.xclipsen.ircbridge.automation.WarpCells): OreSpots.Choice {
			val reachable = WalkSearch(grid, cell(0, 100, 0), maxCost = 20.0).also { it.runAll() }
			return assertNotNull(OreSpots.choose(OreSpots.Request(cells, reachable, longArrayOf(ore), 70.0, 1.0, 20.0)))
		}
		assertEquals(cell(0, 100, 0), choose(grid).cell)
		val aside = choose(players.over(grid))
		assertNotEquals(cell(0, 100, 0), aside.cell)
		assertTrue(aside.walkTicks <= 3.0, "a block or two, not ${aside.walkTicks}")
	}
}

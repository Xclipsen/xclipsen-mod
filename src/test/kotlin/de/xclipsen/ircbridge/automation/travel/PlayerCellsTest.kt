package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Other players as walls ([PlayerCells]): the way around one. */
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
	fun `the way goes around a player the feet already press against, from every side`() {
		val grid = WalkGrid.floor()
		// Chest to chest: the hitbox of the walking player reaches into the other's column.
		for (own in listOf(body(1.9, 100.0, 0.5), body(1.9, 100.0, 0.28), body(1.9, 100.0, 0.75))) {
			players.set(listOf(body(2.5, 100.0, 0.5)), own)
			val around = players.over(grid)
			assertFalse(WalkCells.standable(around, cell(2, 100, 0)))
			val start = assertNotNull(WalkCells.standingCell(around, own.center.x, 100.0, own.center.z))
			val raw = assertNotNull(WalkSearch(around, start, cell(6, 100, 0)).also { it.runAll() }.pathTo(cell(6, 100, 0)))
			assertTrue(raw.cells.none { it == cell(2, 100, 0) })
		}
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
}

package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.CocoaBlock
import net.minecraft.world.level.block.HorizontalDirectionalBlock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Floors that do not reach over their cell ([WarpBlockInfo.narrow]): the Garden's cocoa rows, where two pods that face each other leave a gap. */
class WalkNarrowFloorTest {
	init {
		BlockWorld.boot()
	}

	private fun player(speed: Double) = WalkPhysics(stepHeight = 1.2, jumpStrength = 0.82, safeFallDistance = 57.0, speed = speed)

	private fun pod(side: Direction): WarpBlockInfo =
		BlockWorld.info(Blocks.COCOA.defaultBlockState().setValue(CocoaBlock.AGE, 2).setValue(HorizontalDirectionalBlock.FACING, side))

	/** Rows of logs along z, three blocks apart, with pods on both sides, their tops at 100, five above the ground; the plot's border at both ends. */
	private fun plot(length: Int = 24): WalkGrid {
		val grid = WalkGrid(60).box(-10, 94, -10, 20, 94, length + 10)
		for (row in 0..12 step 3) {
			grid.box(row, 95, 0, row, 99, length)
			// A pod faces its log.
			grid.box(row - 1, 97, 0, row - 1, 99, length, pod(Direction.EAST)).box(row + 1, 97, 0, row + 1, 99, length, pod(Direction.WEST))
		}
		return grid.box(-10, 99, -3, 20, 99, -1).box(-10, 99, length + 1, 20, 99, length + 3)
	}

	@Test
	fun `pods hold a body only where they are`() {
		assertTrue(pod(Direction.EAST).narrow)
		for (info in listOf(WalkGrid.STONE, WalkGrid.SLAB, WalkGrid.SNOW_4, WalkGrid.STAIRS[0], WalkGrid.AIR)) assertFalse(info.narrow, info.name)
		val grid = plot()
		val out = LongArray(1)
		// Along the pods and from the log onto them; over to the next row's only straight, and where a slip is no harm (five blocks deep).
		assertEquals(WalkCells.WALK, WalkCells.move(grid, 1, 100, 5, 2, out))
		assertEquals(WalkCells.WALK, WalkCells.move(grid, 0, 100, 5, 0, out))
		assertEquals(WalkCells.WALK, WalkCells.move(grid, 0, 100, 5, 4, out))
		assertEquals(WalkCells.NONE, WalkCells.move(grid, 1, 100, 5, 0, out))
		assertEquals(WalkCells.CORNER, WalkCells.move(grid, 1, 100, 5, 0, out, player(0.4)))
		assertEquals(cell(2, 100, 5), out[0])
		assertEquals(WalkCells.CORNER, WalkCells.move(grid, 2, 100, 5, 1, out, player(0.1)))
		assertEquals(WalkCells.NONE, WalkCells.move(grid, 1, 100, 5, 0, out, player(0.09)))
		assertEquals(WalkCells.NONE, WalkCells.move(grid, 1, 100, 5, 4, out, player(0.4)))
		assertFalse(WalkCells.lineWalkable(grid, 0.5, 5.5, 3.5, 5.5, 100, 100.0))
		assertFalse(WalkCells.lineWalkable(grid, 0.5, 2.5, 3.5, 20.5, 100, 100.0))
		assertTrue(WalkCells.lineWalkable(grid, 0.5, 2.5, 1.5, 20.5, 100, 100.0))
		assertTrue(WalkEdges.supported(grid, 1.8, 99.75, 5.5))
		assertFalse(WalkEdges.supported(grid, 2.0, 99.75, 5.5))
	}

	@Test
	fun `the way to another row crosses the gaps straight and nobody falls`() {
		val bad = ArrayList<String>()
		var runs = 0
		val times = java.util.TreeMap<Double, ArrayList<Int>>()
		for (length in listOf(8, 40)) for (speed in listOf(0.1, 0.2, 0.3, 0.4, 0.5)) for (off in listOf(-0.25, 0.0, 0.25)) for (goal in listOf(cell(6, 100, 3), cell(12, 100, length / 2 + 6), cell(3, 100, length / 2), cell(12, 100, 1), cell(9, 100, length))) {
			val grid = plot(length)
			val physics = player(speed)
			val walker = WalkBody(grid, 0.5 + off, 100.0, length / 2 + 0.5, speed)
			walker.yaw = 0.0f
			walker.stepHeight = physics.stepHeight
			walker.jumpStrength = physics.jumpStrength
			val what = "rows of $length, speed $speed, $off off the middle, to ${BlockPos.of(goal)}"
			val log = ArrayList<String>()
			val outcome = assertNotNull(walk(grid, walker, goal, planned = physics) { tick, keys ->
				if (walker.y > 99.0) log += "%d %.3f %.2f %.3f v %.2f %.2f yaw %.0f keys %d %d %s%s".format(tick, walker.x, walker.y, walker.z, walker.vx, walker.vz, walker.yaw, keys.forward, keys.left, if (keys.sprint) "S" else "", if (keys.sneak) "C" else "")
			}, what)
			runs++
			times.getOrPut(speed) { ArrayList() } += outcome.ticks
			if (!outcome.arrived || outcome.deepest >= 0.5) bad += "$what: ${outcome.at} fell ${outcome.deepest}\n   DBG " + outcome.path.waypoints.map { BlockPos.of(outcome.path.cells[it]).toShortString() } + "\n   DBG " + log.takeLast(14).joinToString("\n   DBG ")
		}
		java.io.File("/tmp/narrow.txt").writeText("$runs runs, ${bad.size} bad\n${times.mapValues { it.value.sum() }} $times\n" + bad.joinToString("\n"))
		assertEquals(0, bad.size)
	}
}

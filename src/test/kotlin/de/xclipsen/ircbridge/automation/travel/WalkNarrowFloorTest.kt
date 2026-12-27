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
	fun `the way to another row crosses the gaps and nobody falls`() {
		for (length in listOf(8, 40)) for (speed in listOf(0.1, 0.2, 0.3, 0.4, 0.5)) for (off in listOf(-0.25, 0.0, 0.25)) {
			for (goal in listOf(cell(3, 100, length / 2), cell(6, 100, 3), cell(9, 100, length), cell(12, 100, 1), cell(12, 100, length / 2 + 6))) {
				val grid = plot(length)
				val physics = player(speed)
				val walker = WalkBody(grid, 0.5 + off, 100.0, length / 2 + 0.5, speed)
				walker.yaw = 0.0f
				walker.stepHeight = physics.stepHeight
				walker.jumpStrength = physics.jumpStrength
				val what = "rows of $length, speed $speed, $off off the middle, to ${BlockPos.of(goal)}"
				val outcome = assertNotNull(walk(grid, walker, goal, planned = physics), what)
				assertTrue(outcome.arrived, "stands at ${outcome.at}: $what")
				assertTrue(outcome.deepest < 0.5, "fell ${outcome.deepest}: $what")
				assertTrue(outcome.ticks < outcome.path.length / physics.runSpeed * 1.5 + 25, "${outcome.ticks} ticks: $what")
			}
		}
	}

	@Test
	fun `a gap is ahead until the feet are over it`() {
		val grid = plot()
		val physics = player(0.1)
		val search = WalkSearch(grid, cell(3, 100, 5), cell(6, 100, 5), physics = physics)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		val follower = WalkFollower(grid, WalkPath.smooth(grid, assertNotNull(search.partialPath())), physics = physics)
		// The pod in front of it ends at 4.56 and holds the body up to 4.86, 0.64 off the middle of the next one's cell.
		for (x in listOf(4.4, 4.6, 4.7, 4.75, 4.8, 4.86)) assertTrue(follower.update(x, 99.75, 5.5, 0.05, 0.0, onGround = true).crosses, "at $x")
	}

	@Test
	fun `a run across the rows on a slant never misses the next pod by a hair`() {
		val grid = plot(70)
		val fallen = ArrayList<String>()
		// From anywhere on the last row's pod, and at any phase of the steps.
		for (speed in listOf(0.1, 0.2, 0.3, 0.4, 0.5)) for (across in listOf(8, 14, 20, 30)) for (start in 0 until 12) {
			val physics = player(speed)
			val walker = WalkBody(grid, 12.0 + start * 0.15, 100.0, 60.0 - start * 0.4, speed)
			walker.yaw = 90.0f
			walker.stepHeight = physics.stepHeight
			walker.jumpStrength = physics.jumpStrength
			val outcome = assertNotNull(walk(grid, walker, cell(0, 100, 60 - across), planned = physics))
			if (!outcome.arrived || outcome.deepest > 0.5) fallen += "speed $speed, $across blocks along the rows, start $start: ${outcome.at} after ${outcome.ticks}"
		}
		assertTrue(fallen.isEmpty(), "${fallen.size} fell: $fallen")
	}
}

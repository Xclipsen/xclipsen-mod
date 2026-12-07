package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.hideonleaf.bench.BenchWalkReplay
import de.xclipsen.ircbridge.hideonleaf.bench.BenchWalkReplay.Rules
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [HideonleafWalkModel] through the benchmark's coast replay ([BenchWalkReplay]): walk runs at Speed 350 to 500 with
 * turns of 45, 90 and 135° and starts facing away keep the feet on the columns the planner checked, on a bridge that
 * has ground nowhere else, without stalling. The rules before the walk fixes fail the same runs, so the replay sees
 * the difference.
 */
class HideonleafWalkModelTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)
	private val start = BlockPos.asLong(0, 101, 0)

	private fun path(vararg cells: Int): List<Long> = cells.toList().chunked(2).map { BlockPos.asLong(it[0], 101, it[1]) }

	private val shapes = mapOf(
		"90" to path(1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 6, 0, 6, 1, 6, 2, 6, 3, 6, 4, 6, 5),
		"45" to path(1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 6, 1, 7, 2, 8, 3, 9, 4),
		"135" to path(1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 4, 1, 3, 2, 2, 3, 1, 4),
		"u-turn" to path(1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 5, 1, 4, 1, 3, 1, 2, 1, 1, 1, 0, 1),
		"stairs" to path(1, 0, 2, 0, 3, 0, 3, 1, 4, 1, 5, 1, 5, 2, 6, 2, 7, 2, 7, 3, 8, 3, 9, 3),
		"diagonal" to path(1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 5, 7, 5, 8, 5),
		"straight" to path(*IntArray(24) { if (it % 2 == 0) it / 2 + 1 else 0 }),
	)

	/** Ground (top at y 100) only under the columns the planner checks for [path]: walk cells, corners, overshoot and coast cells. */
	private fun bridge(path: List<Long>): WarpCells {
		val columns = BenchWalkReplay.checkedColumns(path, start)
		return WarpCells { x, y, z -> if (y in 90..100 && columns.contains(BlockPos.asLong(x, 0, z))) stone else air }
	}

	/** Every shape, speed, start facing (along the first leg, across it, against it) and camera seed under [rules]. */
	private fun replayAll(speeds: DoubleArray, rules: Rules, check: (String, Double, BenchWalkReplay.Run) -> Unit) {
		for ((name, shape) in shapes) {
			val cells = bridge(shape)
			for (speed in speeds) {
				for (yaw in floatArrayOf(-90.0f, 0.0f, 180.0f)) {
					for (seed in 0L until 4L) check(name, speed, BenchWalkReplay(cells, speed).replay(shape, start, 0.5, 0.5, yaw, 0.0f, 10.0f, seed, rules))
				}
			}
		}
	}

	@Test
	fun `walk runs keep to the checked columns from Speed 350 to 500`() {
		replayAll(doubleArrayOf(0.35, 0.4, 0.45, 0.5), Rules.CURRENT) { name, speed, run ->
			val label = "$name at speed $speed"
			assertFalse(run.stalled, "$label stalled")
			assertEquals(0, run.unchecked, "$label entered columns the planner never checked")
			assertEquals(0, run.unsupportedTicks, "$label left the bridge")
			assertTrue(run.drift <= HideonleafWalkModel.TURN_OVERSHOOT + 0.05, "$label drifted ${run.drift} off a turn's next leg")
			// The planner checks the cell beyond the last one; the run comes to rest well inside it.
			assertTrue(run.endCoast < 1.0, "$label coasted ${run.endCoast} past its last cell")
		}
	}

	@Test
	fun `the walk rules before the fixes cut corners and coast off the leg`() {
		var before = 0
		replayAll(doubleArrayOf(0.35), Rules.BEFORE) { _, _, run -> before += run.unchecked }
		var firstFix = 0
		replayAll(doubleArrayOf(0.4), Rules.FIX3) { _, _, run -> firstFix += run.unchecked }
		assertTrue(before > 0, "the old rules at Speed 350 stayed on the checked columns")
		assertTrue(firstFix > 0, "the first walk fix at Speed 400 stayed on the checked columns")
	}

	@Test
	fun `a standing run short of a turn steps on or turns instead of stalling`() {
		val shape = shapes.getValue("90")
		val scratch = DoubleArray(2)
		// Standing 0.6 before the turn cell's centre line at Speed 500: one walking step would coast 1.08 on, past the
		// turn cell; the straight way to the next cell stays inside the turn cell, so the turn counts as reached.
		assertTrue(HideonleafWalkModel.turnReached(shape, 5, start, 5.9, 0.5, 0.0, scratch))
		// Moving, it does not: the run carries on along the old direction.
		assertFalse(HideonleafWalkModel.turnReached(shape, 5, start, 5.9, 0.5, 0.2, scratch))
		// Standing 0.5 before it at Speed 350, facing it: a sprinting step would coast 0.98 on (past 0.4), a walking one
		// 0.76 stays inside the turn cell.
		assertEquals(HideonleafWalkModel.STEP_ON, HideonleafWalkModel.forward(shape, 5, start, 6.0, 0.5, 0.0, 0.0, -90.0f, 0.35, true, scratch))
		// Moving there: held.
		assertEquals(HideonleafWalkModel.HOLD, HideonleafWalkModel.forward(shape, 5, start, 6.0, 0.5, 0.2, 0.0, -90.0f, 0.35, true, scratch))
		// Sprinting into the last cell of a straight walk: held for the end.
		val straight = shapes.getValue("straight")
		assertEquals(
			HideonleafWalkModel.HOLD_END,
			HideonleafWalkModel.forward(straight, straight.size - 1, start, 11.0, 0.5, 0.53, 0.0, -90.0f, 0.35, true, scratch),
		)
	}
}

package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The path-time flood of the farm bot's target choice: walls make detours, levels cost their rise, bounds and caps hold. */
class PathTimesTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)

	/** Stone floor (top at y 100, feet at 101); [wall] columns are two blocks high. */
	private fun terrain(wall: (Int, Int) -> Boolean = { _, _ -> false }, step: (Int, Int) -> Boolean = { _, _ -> false }) = WarpCells { x, y, z ->
		when {
			y in 90..100 -> stone
			y in 101..102 && wall(x, z) -> stone
			y == 101 && step(x, z) -> stone
			else -> air
		}
	}

	private val bounds = PathTimes.Bounds(-30, 95, -30, 30, 110, 30)
	private fun cell(x: Int, z: Int, y: Int = 101) = BlockPos.asLong(x, y, z)

	@Test
	fun openGroundCostsTheStraightWalk() {
		val times = PathTimes(terrain(), bounds, ticksPerBlock = 1.0, autostep = false).flood(cell(0, 0))
		assertEquals(0.0, times.get(cell(0, 0)))
		assertEquals(10.0, times.get(cell(10, 0)), 1.0E-9)
		assertEquals(10.0 * Math.sqrt(2.0), times.get(cell(10, 10)), 1.0E-9, "diagonals over open ground")
	}

	@Test
	fun aWallMakesTheTargetBehindItFartherThanItsStraightLine() {
		// A wall across z = -10..10 at x = 5: the mob at x = 10 is 10 blocks away in a straight line, far more on foot.
		val times = PathTimes(terrain(wall = { x, z -> x == 5 && z in -10..10 }), bounds, 1.0, false).flood(cell(0, 0))
		val behind = times.get(cell(10, 0))
		assertTrue(behind > 20.0, "around the wall: $behind")
		assertTrue(times.get(cell(-10, 0)) < behind, "the same straight distance on the open side is quicker")
	}

	@Test
	fun aRiseCostsAJumpOrAStepUpWithTheTalisman() {
		val raised = terrain(step = { x, _ -> x >= 3 })
		val jump = PathTimes(raised, bounds, 1.0, autostep = false).flood(cell(0, 0)).get(cell(5, 0, 102))
		val step = PathTimes(raised, bounds, 1.0, autostep = true).flood(cell(0, 0)).get(cell(5, 0, 102))
		assertEquals(5.0 + TravelTiming.JUMP, jump, 1.0E-9)
		assertEquals(5.0 + Autostep.STEP_UP_TICKS, step, 1.0E-9)
	}

	@Test
	fun theFloodStaysInsideItsBoundsAndItsCap() {
		val small = PathTimes.Bounds(-3, 95, -3, 3, 110, 3)
		val times = PathTimes(terrain(), small, 1.0, false).flood(cell(0, 0))
		assertEquals(49, times.size, "7 x 7 cells")
		assertTrue(times.get(cell(5, 0)).isNaN())
		val capped = PathTimes(terrain(), bounds, 1.0, false, maxExpansions = 20)
		capped.flood(cell(0, 0))
		assertTrue(capped.truncated)
		assertEquals(20, capped.expanded)
	}

	@Test
	fun aMobInTheAirStandsOnTheCellBelowIt() {
		assertEquals(cell(2, 3), PathTimes.feetCell(terrain(), 2.4, 102.7, 3.6))
		assertEquals(cell(-2, -3), PathTimes.feetCell(terrain(), -1.6, 101.0, -2.2))
	}
}

package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The executor's pure pieces: the settle ticks before a teleport click, the varied transmission aim and the landing estimate. */
class TravelExecutorTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)

	/** Stone ground with its top at y 100: feet stand at 101. */
	private val flat = WarpCells { _, y, _ -> if (y in 90..100) stone else air }

	@Test
	fun `an etherwarp click waits one settled tick, a transmission two, sometimes one or rarely two more`() {
		assertEquals(3, TravelExecutor.settleTicksFor(TravelStepKind.ETHER, 0.0))
		assertEquals(3, TravelExecutor.settleTicksFor(TravelStepKind.ETHER, 0.06))
		assertEquals(2, TravelExecutor.settleTicksFor(TravelStepKind.ETHER, 0.08))
		assertEquals(2, TravelExecutor.settleTicksFor(TravelStepKind.ETHER, 0.31))
		assertEquals(1, TravelExecutor.settleTicksFor(TravelStepKind.ETHER, 0.33))
		assertEquals(1, TravelExecutor.settleTicksFor(TravelStepKind.ETHER, 0.999))
		assertEquals(4, TravelExecutor.settleTicksFor(TravelStepKind.AOTV, 0.0))
		assertEquals(3, TravelExecutor.settleTicksFor(TravelStepKind.AOTV, 0.2))
		assertEquals(2, TravelExecutor.settleTicksFor(TravelStepKind.AOTV, 0.5))
		// Over evenly spread draws: about 7 % two extra ticks, 25 % one.
		val counts = IntArray(3)
		for (i in 0 until 10_000) counts[TravelExecutor.settleTicksFor(TravelStepKind.ETHER, (i + 0.5) / 10_000) - 1]++
		assertEquals(700, counts[2])
		assertEquals(2_500, counts[1])
		assertEquals(6_800, counts[0])
	}

	@Test
	fun `a transmission aim varies a little per hop and repeats for the same seed`() {
		val step = TravelStep(TravelStepKind.AOTV, BlockPos.asLong(10, 101, 0), yaw = -90.0f, pitch = 10.0f)
		var differs = false
		for (seed in 0L until 200L) {
			val aim = TravelExecutor.variedTransmissionAim(step, seed)
			assertContentEquals(aim, TravelExecutor.variedTransmissionAim(step, seed))
			assertTrue(abs(aim[0] - step.yaw) <= 1.5f + 1.0e-4f, "yaw ${aim[0]}")
			assertTrue(abs(aim[1] - step.pitch) <= 1.05f + 1.0e-4f, "pitch ${aim[1]}")
			if (aim[0] != step.yaw || aim[1] != step.pitch) differs = true
		}
		assertTrue(differs)
		// Straight down stays a valid pitch.
		val down = TravelStep(TravelStepKind.AOTV, BlockPos.asLong(0, 90, 0), yaw = 0.0f, pitch = 89.8f)
		for (seed in 0L until 50L) assertTrue(TravelExecutor.variedTransmissionAim(down, seed)[1] <= 90.0f)
	}

	@Test
	fun `an etherwarp lands on its cell's centre, a transmission where it was predicted over its cell's floor`() {
		val cell = BlockPos.asLong(7, 101, -3)
		val ether = TravelStep(TravelStepKind.ETHER, cell, target = BlockPos.asLong(7, 100, -3))
		assertContentEquals(doubleArrayOf(7.5, 101.0, -2.5), TravelExecutor.landingEstimate(flat, ether))
		val aotv = TravelStep(TravelStepKind.AOTV, cell, landing = doubleArrayOf(7.2, 101.6, -2.9))
		assertContentEquals(doubleArrayOf(7.2, 101.0, -2.9), TravelExecutor.landingEstimate(flat, aotv))
		// A walk ends on its cell's centre too.
		assertContentEquals(doubleArrayOf(7.5, 101.0, -2.5), TravelExecutor.landingEstimate(flat, TravelStep(TravelStepKind.WALK, cell)))
	}
}

package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The fight position prefers a stand one cell below the shulker floor (eyes level with the shulker; bullets returned
 * from above go through the shell): a terrace a step lower wins over the shulker's own level even when it lies a little
 * beyond the ideal distance.
 */
class HideonleafEscapeEyeLevelTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
	)

	/**
	 * Ground at [FLOOR_Y] (the shulker's level) out to [TERRACE_START] blocks from the shulker, then a terrace one block
	 * lower out to [OUTER_RADIUS]; solid below both.
	 */
	private val terrace = WarpCells { x, y, z ->
		val distance = hypot(x + 0.5 - SHULKER_X, z + 0.5 - SHULKER_Z)
		when {
			distance > OUTER_RADIUS -> if (y <= FLOOR_Y - 1) stone else air
			distance < TERRACE_START -> if (y <= FLOOR_Y) stone else air
			else -> if (y <= FLOOR_Y - 1) stone else air
		}
	}

	// Its own coordinates: [HideonleafEscape.find] reuses a short-lived grid cache keyed by the feet, and another escape
	// test searches from (0.5, 65, 0.5) in a different world.
	@Test
	fun `a terrace one step lower beats the shulker's own level`() {
		val blocked = LongOpenHashSet().apply { add(BlockPos.asLong(100, FLOOR_Y + 1, 100)) }
		val result = HideonleafEscape.find(
			terrace, SHULKER_X, FLOOR_Y + 2.0, SHULKER_Z, EYE_HEIGHT, SHULKER_X, FLOOR_Y + 1.5, SHULKER_Z, AOTV_RANGE, ETHER_RANGE, blocked,
			budget = HideonleafEscapeBudget(UNLIMITED_NANOS, UNLIMITED_NANOS, UNLIMITED_NANOS),
		)
		val aim = assertNotNull(result.aim, result.stats)
		val distance = hypot(aim.landingX - SHULKER_X, aim.landingZ - SHULKER_Z)
		// A transmission landing may still fall onto the terrace: the stand is the first air cell above the column's ground.
		val bx = floor(aim.landingX).toInt()
		val bz = floor(aim.landingZ).toInt()
		var standY = floor(aim.landingY + 1.0E-6).toInt()
		while (terrace.info(bx, standY - 1, bz) === air) standY--
		assertEquals(FLOOR_Y, standY, "feet one cell below the shulker cell, landing at d=$distance (${result.stats})")
	}

	private companion object {
		const val FLOOR_Y = 63
		const val SHULKER_X = 100.5
		const val SHULKER_Z = 100.5
		/** 0.8 beyond the preferred landing distance (it was 6.3 at the former fixed 5.5). */
		val TERRACE_START = HideonleafMacroOptions.landingDistance + 0.8
		const val OUTER_RADIUS = 11.0
		const val EYE_HEIGHT = 1.62
		const val AOTV_RANGE = 12.0
		const val ETHER_RANGE = 61.0
		const val UNLIMITED_NANOS = 60_000_000_000L
	}
}

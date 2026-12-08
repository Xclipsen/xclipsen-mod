package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A shulker on a small floating platform (void all around) gets a near landing beside the shell at about Click
 * Distance, never on a platform edge cell.
 */
class HideonleafEscapeCloseTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
	)

	/** A 7×7 stone platform at y [FLOOR_Y] around the shulker cell (0, [FLOOR_Y] + 1, 0), void below and around. */
	private val platform = WarpCells { x, y, z ->
		if (y == FLOOR_Y && abs(x) <= PLATFORM_RADIUS && abs(z) <= PLATFORM_RADIUS) stone else air
	}

	@Test
	fun `a small floating platform gets a near landing beside the shell`() {
		val blocked = LongOpenHashSet().apply { add(BlockPos.asLong(0, FLOOR_Y + 1, 0)) }
		val result = HideonleafEscape.find(
			platform, 0.5, FLOOR_Y + 2.0, 0.5, EYE_HEIGHT, 0.5, FLOOR_Y + 1.5, 0.5, AOTV_RANGE, ETHER_RANGE, blocked,
			// No time limit: a budget cut on a busy test machine would skip the last bands and make the test flaky.
			budget = HideonleafEscapeBudget(UNLIMITED_NANOS, UNLIMITED_NANOS, UNLIMITED_NANOS),
		)
		val aim = assertNotNull(result.aim, result.stats)
		assertTrue(aim.band in listOf(HideonleafEscape.STRICT, HideonleafEscape.WIDE, HideonleafEscape.ETHER_WIDE, HideonleafEscape.ANY), aim.band.name)
		val distance = hypot(aim.landingX - 0.5, aim.landingZ - 0.5)
		assertTrue(distance >= aim.band.minDistance && distance <= HideonleafMacroOptions.clickDistance + 1.0, "distance $distance")
		// Not on a platform edge cell (void beside it).
		assertTrue(abs(kotlin.math.floor(aim.landingX).toInt()) < PLATFORM_RADIUS && abs(kotlin.math.floor(aim.landingZ).toInt()) < PLATFORM_RADIUS)
	}

	private companion object {
		const val FLOOR_Y = 63
		const val PLATFORM_RADIUS = 3
		const val EYE_HEIGHT = 1.62
		const val AOTV_RANGE = 12.0
		const val ETHER_RANGE = 61.0
		const val UNLIMITED_NANOS = 60_000_000_000L
	}
}

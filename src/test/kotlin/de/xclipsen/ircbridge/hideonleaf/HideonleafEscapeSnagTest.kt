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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/**
 * Sugar cane (no collision, but its outline catches the crosshair) around the shulker: a stand inside it would hit the
 * cane with every left click, so the landing goes to the nearest stand outside it.
 */
class HideonleafEscapeSnagTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
	private val cane = WarpBlockInfo(WarpBlocks.AIR or WarpBlocks.SNAG, TransmissionFlags.PASSABLE, DoubleArray(0))
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
	)

	/** Flat ground at y [FLOOR_Y]; two-high sugar cane on it within [CANE_RADIUS] of the shulker (not in its own cell). */
	private val field = WarpCells { x, y, z ->
		val distance = hypot(x + 0.5 - SHULKER_X, z + 0.5 - SHULKER_Z)
		when {
			y <= FLOOR_Y -> stone
			(y == FLOOR_Y + 1 || y == FLOOR_Y + 2) && distance > 0.5 && distance <= CANE_RADIUS -> cane
			else -> air
		}
	}

	@Test
	fun `the landing never ends in sugar cane`() {
		val blocked = LongOpenHashSet().apply { add(BlockPos.asLong(200, FLOOR_Y + 1, 200)) }
		val result = HideonleafEscape.find(
			field, SHULKER_X, FLOOR_Y + 2.0, SHULKER_Z, EYE_HEIGHT, SHULKER_X, FLOOR_Y + 1.5, SHULKER_Z, AOTV_RANGE, ETHER_RANGE, blocked,
			budget = HideonleafEscapeBudget(UNLIMITED_NANOS, UNLIMITED_NANOS, UNLIMITED_NANOS),
		)
		val aim = assertNotNull(result.aim, result.stats)
		val bx = floor(aim.landingX).toInt()
		val bz = floor(aim.landingZ).toInt()
		assertFalse(HideonleafRays.isSnagged(field, bx, FLOOR_Y + 1, bz), "landing in cane at [$bx,$bz] (${result.stats})")
	}

	private companion object {
		const val FLOOR_Y = 63
		const val SHULKER_X = 200.5
		const val SHULKER_Z = 200.5
		const val CANE_RADIUS = 3.2
		const val EYE_HEIGHT = 1.62
		const val AOTV_RANGE = 12.0
		const val ETHER_RANGE = 61.0
		const val UNLIMITED_NANOS = 60_000_000_000L
	}
}

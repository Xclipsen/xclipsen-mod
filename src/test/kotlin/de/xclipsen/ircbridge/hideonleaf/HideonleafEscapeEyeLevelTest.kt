package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.TravelRays
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * No height preference (la, 2026-12-08: "up or down does not matter, just better spots"): when the only ground at Click
 * Distance lies a step lower or higher than the shulker, the escape ends on it (landing there or walking there), never
 * on the too-close ground at the shulker's own level.
 */
class HideonleafEscapeEyeLevelTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
	)

	/**
	 * Ground at [FLOOR_Y] (the shulker's level) out to [INNER_RADIUS] (closer than Click Distance), then a terrace
	 * [step] cells higher or lower out to [OUTER_RADIUS]; solid below both.
	 */
	private fun terrace(step: Int, shulkerX: Double) = WarpCells { x, y, z ->
		val distance = hypot(x + 0.5 - shulkerX, z + 0.5 - SHULKER_Z)
		when {
			distance > OUTER_RADIUS -> if (y <= FLOOR_Y - 2) stone else air
			distance < INNER_RADIUS -> if (y <= FLOOR_Y) stone else air
			else -> if (y <= FLOOR_Y + step) stone else air
		}
	}

	@Test
	fun `a lower terrace at Click Distance is taken`() = assertEndsOnTerrace(-1)

	@Test
	fun `a higher terrace at Click Distance is taken`() = assertEndsOnTerrace(1)

	private fun assertEndsOnTerrace(step: Int) {
		// Own coordinates per variant: [HideonleafEscape.find] reuses a short-lived grid cache keyed by the feet.
		val shulkerX = SHULKER_X + (step + 1) * 40
		val cells = terrace(step, shulkerX)
		val blocked = LongOpenHashSet().apply { add(BlockPos.asLong(floor(shulkerX).toInt(), FLOOR_Y + 1, 100)) }
		val result = HideonleafEscape.find(
			cells, shulkerX, FLOOR_Y + 2.0, SHULKER_Z, EYE_HEIGHT, shulkerX, FLOOR_Y + 1.5, SHULKER_Z, AOTV_RANGE, ETHER_RANGE, blocked,
			budget = HideonleafEscapeBudget(UNLIMITED_NANOS, UNLIMITED_NANOS, UNLIMITED_NANOS),
		)
		val aim = assertNotNull(result.aim, result.stats)
		val stand = finalStand(cells, aim)
		val distance = hypot(BlockPos.getX(stand) + 0.5 - shulkerX, BlockPos.getZ(stand) + 0.5 - SHULKER_Z)
		assertTrue(
			BlockPos.getY(stand) == FLOOR_Y + 1 + step,
			"final stand ${BlockPos.of(stand).toShortString()} not on the terrace (step $step), landing d=$distance (${result.stats})",
		)
		assertTrue(distance >= HideonleafMacroOptions.clickDistance - 1.0E-6, "final stand at d=$distance (${result.stats})")
	}

	private companion object {
		const val FLOOR_Y = 63
		const val SHULKER_X = 100.5
		const val SHULKER_Z = 100.5
		/** The shulker's own level reaches only this far: every stand on it is closer than Click Distance. */
		val INNER_RADIUS = HideonleafMacroOptions.clickDistance - 0.6
		const val OUTER_RADIUS = 11.0
		const val EYE_HEIGHT = 1.62
		const val AOTV_RANGE = 12.0
		const val ETHER_RANGE = 61.0
		const val UNLIMITED_NANOS = 60_000_000_000L

		/** Feet cell the escape ends on: the last walk cell, else the cell the landing settles in. */
		fun finalStand(cells: WarpCells, aim: HideonleafEscapeAim): Long {
			aim.walkPath?.lastOrNull()?.let { return it }
			val x = floor(aim.landingX).toInt()
			val z = floor(aim.landingZ).toInt()
			val y = TravelRays.settle(cells, x, floor(aim.landingY + 1.0E-6).toInt(), z, aim.band.maxFall, HideonleafNoGoZones) ?: Int.MIN_VALUE
			return BlockPos.asLong(x, y, z)
		}
	}
}

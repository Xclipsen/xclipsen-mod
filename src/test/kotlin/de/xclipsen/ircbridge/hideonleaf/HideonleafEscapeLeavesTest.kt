package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * An escape stand on leaves only qualifies away from a drop: a neighbour column dropping deeper than 3 blocks rules it
 * out, while the same stand on stone (where such an edge is not even a cliff edge) still qualifies.
 */
class HideonleafEscapeLeavesTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
	private val fullBox = doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)
	private val stone = WarpBlockInfo(WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, fullBox)
	private val leaves = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK or WarpBlocks.LEAVES, TransmissionFlags.FULL_CUBE, fullBox,
	)

	/**
	 * Flat ground with its top at [SUPPORT_Y] (the stand one cell below the shulker floor), the landing's support block
	 * [support], and a trench along x = [PIT_X] beside the landing whose floor lies [pitDepth] cells below the stand's floor.
	 */
	private fun world(support: WarpBlockInfo, pitDepth: Int) = WarpCells { x, y, z ->
		when {
			x == PIT_X -> if (y <= SUPPORT_Y - pitDepth) stone else air
			x == LAND_X && z == LAND_Z && y == SUPPORT_Y -> support
			else -> if (y <= SUPPORT_Y) stone else air
		}
	}

	private fun qualifies(cells: WarpCells): Boolean {
		val blocked = LongOpenHashSet().apply { add(BlockPos.asLong(LAND_X - 5, SUPPORT_Y + 2, LAND_Z)) }
		val landing = doubleArrayOf(LAND_X + 0.5, SUPPORT_Y + 1.0, LAND_Z + 0.5)
		return HideonleafEscape.qualifies(cells, landing, SHULKER_X, SHULKER_Y, SHULKER_Z, HideonleafEscape.STRICT, blocked)
	}

	@Test
	fun `leaves beside a drop deeper than three blocks are rejected`() {
		assertFalse(qualifies(world(leaves, DEEP_DROP)))
	}

	@Test
	fun `stone beside the same drop still qualifies`() {
		assertTrue(qualifies(world(stone, DEEP_DROP)))
	}

	@Test
	fun `leaves beside a drop of three blocks qualify`() {
		assertTrue(qualifies(world(leaves, SHALLOW_DROP)))
	}

	private companion object {
		// Far from the other escape tests' worlds (the search's grid cache is keyed by the feet; this test never searches).
		const val LAND_X = 305
		const val LAND_Z = 300
		const val PIT_X = LAND_X + 1
		const val SUPPORT_Y = 62
		/** Shulker 5 blocks west of the landing, its cell one above the stand ([SUPPORT_Y] + 2). */
		const val SHULKER_X = LAND_X - 4.5
		const val SHULKER_Y = SUPPORT_Y + 2.5
		const val SHULKER_Z = LAND_Z + 0.5
		/** Trench floor depths below the stand's floor: 4 is too deep for leaves (but no cliff edge on stone), 3 is fine. */
		const val DEEP_DROP = 4
		const val SHALLOW_DROP = 3
	}
}

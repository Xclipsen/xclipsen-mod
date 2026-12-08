package de.xclipsen.ircbridge.automation

import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Blocks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The real block classification: vines and the other thin hanging or wall plants catch the crosshair ([WarpBlocks.SNAG])
 * like sugar cane; ladders and scaffolding have collision and are never a stand's feet or head cell.
 */
class WarpBlocksSnagTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	@Test
	fun `vines and the other thin plants snag the crosshair`() {
		for (block in listOf(
			Blocks.VINE, Blocks.WEEPING_VINES, Blocks.WEEPING_VINES_PLANT, Blocks.TWISTING_VINES, Blocks.TWISTING_VINES_PLANT,
			Blocks.CAVE_VINES, Blocks.CAVE_VINES_PLANT, Blocks.GLOW_LICHEN, Blocks.HANGING_ROOTS, Blocks.SUGAR_CANE,
		)) {
			val flags = WarpBlocks.flags(block.defaultBlockState())
			assertTrue(flags and WarpBlocks.SNAG != 0, "$block not a snag")
			assertTrue(flags and WarpBlocks.PASSABLE != 0, "$block not passable")
		}
	}

	@Test
	fun `ladders, scaffolding and plain air are no snag`() {
		for (block in listOf(Blocks.LADDER, Blocks.SCAFFOLDING, Blocks.AIR, Blocks.STONE)) {
			assertEquals(0, WarpBlocks.flags(block.defaultBlockState()) and WarpBlocks.SNAG, "$block")
		}
		assertEquals(0, WarpBlocks.flags(Blocks.LADDER.defaultBlockState()) and WarpBlocks.PASSABLE, "a ladder has collision")
	}

	@Test
	fun `a lily pad caps the swim`() {
		val flags = WarpBlocks.flags(Blocks.LILY_PAD.defaultBlockState())
		assertTrue(flags and WarpBlocks.SWIM_LID != 0)
		assertTrue(flags and WarpBlocks.PASSABLE != 0)
	}
}

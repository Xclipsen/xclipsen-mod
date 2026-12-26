package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.automation.travel.BlockWorld
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.CampfireBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.state.BlockState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What holds a body, what hurts it and what only holds it back, on the game's own blocks. */
class WarpBlocksFloorTest {
	init {
		BlockWorld.boot()
	}

	private fun BlockState.has(flag: Int): Boolean = BlockWorld.info(this).flags and flag != 0

	@Test
	fun `a plate at the side and a rim hold no body, whatever they are high`() {
		val open = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true)
		val thin = listOf(open, Blocks.OAK_DOOR.defaultBlockState(), Blocks.LADDER.defaultBlockState(), Blocks.CAULDRON.defaultBlockState(), Blocks.COMPOSTER.defaultBlockState())
		for (state in thin) {
			assertFalse(state.has(WarpBlocks.SUPPORT), "$state")
			assertFalse(state.has(WarpBlocks.PASSABLE), "$state")
			assertTrue(BlockWorld.info(state).floor < 0.5, "$state")
		}
		for (block in listOf(Blocks.STONE, Blocks.OAK_SLAB, Blocks.OAK_STAIRS, Blocks.CHEST, Blocks.LANTERN, Blocks.HOPPER)) {
			assertTrue(block.defaultBlockState().has(WarpBlocks.SUPPORT), "$block")
		}
	}

	@Test
	fun `a body stands in a hopper's funnel, not on its rim`() {
		val hopper = BlockWorld.info(Blocks.HOPPER.defaultBlockState())
		assertEquals(1.0, hopper.top)
		assertEquals(0.6875, hopper.floor)
		assertEquals(0.5, BlockWorld.info(Blocks.OAK_SLAB.defaultBlockState()).floor)
	}

	@Test
	fun `only a lit campfire hurts, a cauldron of lava does`() {
		val campfire = Blocks.CAMPFIRE.defaultBlockState()
		assertTrue(campfire.setValue(CampfireBlock.LIT, true).has(WarpBlocks.HARMFUL))
		assertFalse(campfire.setValue(CampfireBlock.LIT, false).has(WarpBlocks.HARMFUL))
		assertTrue(Blocks.LAVA_CAULDRON.defaultBlockState().has(WarpBlocks.HARMFUL))
		assertFalse(Blocks.WATER_CAULDRON.defaultBlockState().has(WarpBlocks.HARMFUL))
	}

	@Test
	fun `a cobweb is the one block that holds a body without hurting it`() {
		assertTrue(Blocks.COBWEB.defaultBlockState().has(WarpBlocks.STICKY))
		assertTrue(Blocks.COBWEB.defaultBlockState().has(WarpBlocks.HARMFUL))
		for (block in listOf(Blocks.SWEET_BERRY_BUSH, Blocks.POWDER_SNOW, Blocks.CACTUS, Blocks.STONE)) assertFalse(block.defaultBlockState().has(WarpBlocks.STICKY), "$block")
	}
}

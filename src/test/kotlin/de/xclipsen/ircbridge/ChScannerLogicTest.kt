package de.xclipsen.ircbridge

import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChScannerLogicTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private class FakeLevel(private val fill: Block = Blocks.AIR) : ChBlockReader {
		private val blocks = HashMap<Long, BlockState>()

		fun set(x: Int, y: Int, z: Int, block: Block) {
			blocks[BlockPos.asLong(x, y, z)] = block.defaultBlockState()
		}

		override fun state(x: Int, y: Int, z: Int): BlockState = blocks[BlockPos.asLong(x, y, z)] ?: fill.defaultBlockState()
	}

	/** A spot inside each quarter; the Magma Fields are only the height below y 80. */
	private fun spotIn(quarter: ChQuarter): BlockPos = when (quarter) {
		ChQuarter.ANY, ChQuarter.JUNGLE -> BlockPos(300, 100, 300)
		ChQuarter.NUCLEUS -> BlockPos(512, 100, 512)
		ChQuarter.PRECURSOR -> BlockPos(700, 100, 700)
		ChQuarter.GOBLIN -> BlockPos(300, 100, 700)
		ChQuarter.MITHRIL -> BlockPos(700, 100, 300)
		ChQuarter.MAGMA -> BlockPos(300, 40, 300)
	}

	private fun placeColumn(level: FakeLevel, structure: ChStructure, bottom: BlockPos) {
		structure.column.forEachIndexed { index, block ->
			level.set(bottom.x, bottom.y + index, bottom.z, block ?: Blocks.DIRT)
		}
	}

	@Test
	fun `every structure column is found at its anchor and gives the marker`() {
		for (structure in ChStructure.entries) {
			val level = FakeLevel()
			val bottom = spotIn(structure.quarter)
			placeColumn(level, structure, bottom)
			val marker = structure.matchAt(level, bottom.x, bottom.y + structure.anchorIndex, bottom.z)
			assertEquals(BlockPos(bottom.x + structure.offsetX, bottom.y + structure.offsetY, bottom.z + structure.offsetZ), marker, structure.name)
		}
	}

	@Test
	fun `a column with one wrong block or in the wrong quarter is no match`() {
		val king = ChStructure.KING
		val level = FakeLevel()
		val bottom = spotIn(ChQuarter.GOBLIN)
		placeColumn(level, king, bottom)
		level.set(bottom.x, bottom.y + 2, bottom.z, Blocks.OAK_STAIRS)
		assertNull(king.matchAt(level, bottom.x, bottom.y, bottom.z))

		val mithril = FakeLevel()
		val elsewhere = spotIn(ChQuarter.MITHRIL)
		placeColumn(mithril, king, elsewhere)
		assertNull(king.matchAt(mithril, elsewhere.x, elsewhere.y, elsewhere.z))
	}

	@Test
	fun `air in a column also accepts cave air`() {
		val pete = ChStructure.PETE
		val level = FakeLevel(Blocks.CAVE_AIR)
		val bottom = spotIn(ChQuarter.GOBLIN)
		level.set(bottom.x, bottom.y, bottom.z, Blocks.NETHERRACK)
		level.set(bottom.x, bottom.y + 1, bottom.z, Blocks.FIRE)
		level.set(bottom.x, bottom.y + 2, bottom.z, Blocks.IRON_BARS)
		assertNotNull(pete.matchAt(level, bottom.x, bottom.y + pete.anchorIndex, bottom.z))
	}

	@Test
	fun `anchors are the rare blocks of each column, never stone or air`() {
		for (structure in ChStructure.entries) {
			val anchor = structure.anchor
			assertFalse(anchor === Blocks.STONE || anchor === Blocks.AIR, structure.name)
			assertTrue(structure in ChStructure.byAnchor.getValue(anchor), structure.name)
		}
	}

	/** The Mines of Divan around Shizo's marker at [marker]: gold at y 64 with hardstone below, like lobby 1332. */
	private fun minesOfDivan(marker: BlockPos): FakeLevel {
		val level = FakeLevel()
		for (dx in -45..53) for (dz in -45..53) {
			level.set(marker.x + dx, 63, marker.z + dz, Blocks.STONE)
			level.set(marker.x + dx, 64, marker.z + dz, Blocks.GOLD_BLOCK)
		}
		// A path of polished andesite through the field: no gold there, so not part of the layer.
		for (dz in -45..53) level.set(marker.x, 64, marker.z + dz, Blocks.POLISHED_ANDESITE)
		return level
	}

	@Test
	fun `the Mines of Divan gold lies 28 below Shizo's marker`() {
		assertEquals(64, MinesOfDivan.expectedGoldY(BlockPos(740, 92, 397)))
		assertEquals(49, MinesOfDivan.fieldChunks(BlockPos(740, 92, 397)).size)
	}

	@Test
	fun `the hardstone under the Mines of Divan gold counts holes only under gold columns`() {
		val marker = BlockPos(740, 92, 397)
		val level = minesOfDivan(marker)
		val all = { _: Int, _: Int -> true }
		val fresh = MinesOfDivan.measure(level, marker, 64, all)
		assertEquals(99 * 98, fresh.cells)
		assertEquals(0, fresh.broken)
		assertEquals(64, fresh.goldY())

		// Two holes and a cobblestone under gold; ores, gemstones and Mithril there still hold it.
		level.set(730, 63, 400, Blocks.AIR)
		level.set(731, 63, 400, Blocks.CAVE_AIR)
		level.set(732, 63, 400, Blocks.COBBLESTONE)
		level.set(733, 63, 400, Blocks.COAL_ORE)
		level.set(734, 63, 400, Blocks.STAINED_GLASS.pick(DyeColor.RED))
		level.set(735, 63, 400, Blocks.PRISMARINE_BRICKS)
		// Bottom gold mined, gold above and hardstone intact: counted, not broken.
		level.set(750, 64, 410, Blocks.AIR)
		level.set(750, 65, 410, Blocks.GOLD_BLOCK)
		// A column mined through gold and hardstone, and a hole under the andesite path: not part of the gold field.
		level.set(760, 64, 420, Blocks.AIR)
		level.set(760, 63, 420, Blocks.AIR)
		level.set(740, 63, 420, Blocks.AIR)
		val dug = MinesOfDivan.measure(level, marker, 64, all)
		assertEquals(99 * 98 - 1, dug.cells)
		assertEquals(3, dug.broken)
		assertEquals(64, dug.goldY())
	}

	@Test
	fun `only Hard Stone and ores under the gold hold it`() {
		val holding = listOf(
			Blocks.STONE, Blocks.WOOL.pick(DyeColor.GRAY), Blocks.DYED_TERRACOTTA.pick(DyeColor.CYAN), Blocks.IRON_ORE,
			Blocks.DIAMOND_ORE, Blocks.STAINED_GLASS_PANE.pick(DyeColor.YELLOW), Blocks.WOOL.pick(DyeColor.LIGHT_BLUE),
			Blocks.PRISMARINE, Blocks.OBSIDIAN, Blocks.GOLD_BLOCK,
		)
		for (block in holding) assertTrue(MinesOfDivan.holdsGold(block.defaultBlockState()), "$block")
		for (block in listOf(Blocks.AIR, Blocks.CAVE_AIR, Blocks.COBBLESTONE, Blocks.GRAVEL, Blocks.LAVA, Blocks.POLISHED_ANDESITE)) {
			assertFalse(MinesOfDivan.holdsGold(block.defaultBlockState()), "$block")
		}
	}

	@Test
	fun `only loaded chunks of the Mines of Divan are measured`() {
		val marker = BlockPos(740, 92, 397)
		val level = minesOfDivan(marker)
		val westOnly = MinesOfDivan.measure(level, marker, 64) { chunkX, _ -> chunkX <= 740 shr 4 }
		assertTrue(westOnly.cells in 1 until 99 * 98)
		val none = MinesOfDivan.measure(level, marker, 64) { _, _ -> false }
		assertEquals(0, none.cells)
		assertNull(none.goldY())
	}

	@Test
	fun `players count inside the Mines of Divan field and under its roof only`() {
		val marker = BlockPos(740, 92, 397)
		assertTrue(MinesOfDivan.contains(marker, 740.5, 66.0, 397.5))
		assertTrue(MinesOfDivan.contains(marker, 695.0, 56.0, 352.0))
		assertTrue(MinesOfDivan.contains(marker, 793.9, 95.9, 450.9))
		assertFalse(MinesOfDivan.contains(marker, 694.9, 66.0, 397.5))
		assertFalse(MinesOfDivan.contains(marker, 794.0, 66.0, 397.5))
		assertFalse(MinesOfDivan.contains(marker, 740.5, 55.9, 397.5))
		assertFalse(MinesOfDivan.contains(marker, 790.0, 115.0, 440.0))
		assertTrue(MinesOfDivan.seesPlayersIn(marker, 680.0, 397.5))
		assertFalse(MinesOfDivan.seesPlayersIn(marker, 600.0, 397.5))
		assertEquals("1 player seen", MinesOfDivan.playersText(1))
		assertEquals("no players seen", MinesOfDivan.playersText(0))
		assertEquals("3 players seen", MinesOfDivan.playersText(3))
	}

	@Test
	fun `the broken share stays readable for a few blocks`() {
		assertEquals("0%", ChScanRules.percentText(0, 676))
		assertEquals("<1%", ChScanRules.percentText(1, 676))
		assertEquals("10%", ChScanRules.percentText(68, 676))
		assertEquals("100%", ChScanRules.percentText(676, 676))
		assertEquals("?", ChScanRules.percentText(0, 0))
	}

	@Test
	fun `dragon eggs lie a few blocks above the nest marker`() {
		val nest = BlockPos(400, 100, 400)
		assertTrue(ChScanRules.isDragonEgg(nest, 410, 104, 405))
		assertFalse(ChScanRules.isDragonEgg(nest, 410, 102, 405))
		assertFalse(ChScanRules.isDragonEgg(nest, 420, 104, 400))
	}

	@Test
	fun `worm fishing sections cover the whole region`() {
		assertTrue(ChScanRules.isWormRegion(600, 64, 520))
		assertFalse(ChScanRules.isWormRegion(600, 63, 520))
		assertFalse(ChScanRules.isWormRegion(500, 100, 500))
		for (x in 480 until 720 step 7) for (z in 480 until 720 step 7) for (y in 48 until 96 step 5) {
			if (ChScanRules.isWormRegion(x, y, z)) {
				assertTrue(ChScanRules.sectionMayHoldWorm(x shr 4, z shr 4, y and 15.inv()), "$x $y $z")
			}
		}
		assertFalse(ChScanRules.sectionMayHoldWorm(37, 37, 32))
		assertFalse(ChScanRules.sectionMayHoldWorm(20, 20, 96))
	}
}

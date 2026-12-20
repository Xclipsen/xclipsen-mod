package de.xclipsen.ircbridge

import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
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

	/** The template of the Mines of Divan gold room: a 26x26 slab floor at [floorY] with hardstone below. */
	private fun goldRoom(minX: Int, floorY: Int, minZ: Int): FakeLevel {
		val level = FakeLevel()
		for (x in minX until minX + 26) for (z in minZ until minZ + 26) {
			level.set(x, floorY - 1, z, Blocks.STONE)
			level.set(x, floorY, z, Blocks.SMOOTH_STONE_SLAB)
		}
		// The stone blob in the middle of the floor and gold standing on slabs around it.
		for (x in minX + 10 until minX + 15) for (z in minZ + 10 until minZ + 15) level.set(x, floorY, z, Blocks.STONE)
		for (x in minX + 6 until minX + 20) level.set(x, floorY + 1, minZ + 8, Blocks.GOLD_BLOCK)
		return level
	}

	@Test
	fun `the Mines of Divan gold room is found from a gold block on its slab floor`() {
		val level = goldRoom(734, 66, 458)
		assertTrue(MinesOfDivanRoom.isAnchor(level, 740, 67, 466))
		assertFalse(MinesOfDivanRoom.isAnchor(level, 740, 68, 466))

		val room = assertNotNull(MinesOfDivanRoom.locate(level, 740, 66, 466))
		assertEquals(MinesOfDivanRoom(734, 66, 458, 759, 483), room)
		assertEquals(67, room.goldY)
		assertEquals(676, room.hardstoneCells)
		assertEquals(0, room.brokenHardstone(level))

		level.set(750, 65, 470, Blocks.AIR)
		level.set(751, 65, 470, Blocks.CAVE_AIR)
		assertEquals(2, room.brokenHardstone(level))
	}

	@Test
	fun `gold on slabs outside the Mithril Deposits or in the Nucleus is no anchor`() {
		val jungle = goldRoom(300, 100, 300)
		assertFalse(MinesOfDivanRoom.isAnchor(jungle, 306, 101, 308))
		val nucleus = goldRoom(500, 100, 500)
		assertFalse(MinesOfDivanRoom.isAnchor(nucleus, 506, 101, 508))
	}

	@Test
	fun `loose slabs or a partly loaded floor are no room`() {
		val loose = FakeLevel()
		loose.set(744, 66, 472, Blocks.SMOOTH_STONE_SLAB)
		loose.set(744, 66, 473, Blocks.SMOOTH_STONE_SLAB)
		val pocket = MinesOfDivanRoom.fillFloor(loose, 744, 66, 472)
		assertEquals(2, pocket.slabs)
		assertNull(pocket.room)

		// Only the western half is loaded: the floor ends at the chunk border, many slabs but not room-sized.
		val half = goldRoom(734, 66, 458)
		for (x in 744 until 760) for (z in 458 until 484) half.set(x, 66, z, Blocks.AIR)
		val partial = MinesOfDivanRoom.fillFloor(half, 740, 66, 466)
		assertNull(partial.room)
		assertTrue(partial.slabs >= 40, "partial floor has ${partial.slabs} slabs")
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

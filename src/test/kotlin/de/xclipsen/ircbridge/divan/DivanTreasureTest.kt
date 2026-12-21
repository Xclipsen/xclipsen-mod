package de.xclipsen.ircbridge.divan

import de.xclipsen.ircbridge.ChBlockReader
import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [DivanTreasure]: the action bar, the find line, the base point and the candidate filter of the Metal Detector solver. */
class DivanTreasureTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private class FakeLevel : ChBlockReader {
		private val blocks = HashMap<Long, BlockState>()

		fun set(x: Int, y: Int, z: Int, block: Block) {
			blocks[BlockPos.asLong(x, y, z)] = block.defaultBlockState()
		}

		override fun state(x: Int, y: Int, z: Int): BlockState = blocks[BlockPos.asLong(x, y, z)] ?: Blocks.AIR.defaultBlockState()
	}

	private val base = BlockPos(500, 110, 450)
	private val spots = DivanTreasure.spots(base)

	/** The action bar's reading for the treasure on [spot] with the feet at [x], [y], [z]: one decimal, as Hypixel shows it. */
	private fun shown(spot: Long, x: Double, y: Double, z: Double): Double = round(DivanTreasure.readingAt(spot, x, y, z) * 10.0) / 10.0

	@Test
	fun `the TREASURE distance is read from the action bar`() {
		assertEquals(12.4, DivanTreasure.parseReading("§3§lTREASURE: §b12.4m"))
		assertEquals(7.0, DivanTreasure.parseReading("§c2,404/2,404❤     §3§lTREASURE: §b7.0m     §b1,281/1,362✎ Mana"))
		assertNull(DivanTreasure.parseReading("§c2,404/2,404❤     §a321❈ Defense     §b1,281/1,362✎ Mana"))
	}

	@Test
	fun `the find line is recognised with colours`() {
		assertTrue(DivanTreasure.isFoundLine("§aYou found §r§9Flawed Jade Gemstone §r§8x4 §r§awith your Metal Detector!"))
		assertTrue(DivanTreasure.isFoundLine("You found Scavenged Lapis Sword with your Metal Detector!"))
		assertFalse(DivanTreasure.isFoundLine("You found a Mithril Powder chest!"))
	}

	@Test
	fun `there are 39 distinct spots`() {
		assertEquals(39, DivanTreasure.SPOT_COUNT)
		assertEquals(39, spots.toSet().size)
		for (spot in spots) assertTrue(BlockPos.getY(spot) in base.y - 39..base.y - 36)
	}

	@Test
	fun `the base point is the barrier next to the marker`() {
		val marker = BlockPos(400, 90, 380)
		val level = FakeLevel()
		val guess = DivanTreasure.baseGuess(marker)
		assertEquals(BlockPos(409, 102, 389), guess)
		assertNull(DivanTreasure.findBase(level, marker))
		level.set(guess.x, guess.y, guess.z, Blocks.BARRIER)
		assertEquals(guess, DivanTreasure.findBase(level, marker))
	}

	@Test
	fun `without the barrier the base point comes from the quartz stairs and the barrier walk`() {
		val marker = BlockPos(400, 90, 380)
		val level = FakeLevel()
		level.set(405, 80, 383, Blocks.QUARTZ_STAIRS)
		// A stairs block without its barrier 13 above does not count, even nearer the marker.
		level.set(401, 90, 381, Blocks.QUARTZ_STAIRS)
		level.set(405, 93, 383, Blocks.BARRIER)
		level.set(406, 93, 383, Blocks.BARRIER)
		level.set(407, 93, 383, Blocks.BARRIER)
		level.set(407, 94, 383, Blocks.BARRIER)
		level.set(407, 94, 384, Blocks.BARRIER)
		level.set(407, 94, 385, Blocks.BARRIER)
		assertEquals(BlockPos(407, 94, 385), DivanTreasure.findBase(level, marker))
	}

	@Test
	fun `gold spots need two air blocks above`() {
		val level = FakeLevel()
		for (index in 0 until 5) level.set(BlockPos.getX(spots[index]), BlockPos.getY(spots[index]), BlockPos.getZ(spots[index]), Blocks.GOLD_BLOCK)
		level.set(BlockPos.getX(spots[0]), BlockPos.getY(spots[0]) + 2, BlockPos.getZ(spots[0]), Blocks.STONE)
		assertEquals(4, DivanTreasure.countGoldSpots(level, spots))
	}

	@Test
	fun `a reading counts only from a still player`() {
		val candidates = DivanTreasure.Candidates(spots)
		val (x, y, z) = Triple(base.x + 0.5, base.y - 37.0, base.z + 0.5)
		val reading = shown(spots[3], x + 0.3, y, z)
		assertFalse(candidates.onReading(reading, x, y, z))
		// The same reading after a move is no sample yet: the server's line may be from before it.
		assertFalse(candidates.onReading(reading, x + 0.3, y, z))
		assertTrue(candidates.onReading(reading, x + 0.3, y, z))
		assertEquals(1, candidates.samples)
		assertTrue(candidates.isCandidate(3))
	}

	@Test
	fun `moving to separating spots solves every treasure`() {
		val options = LongArray(spots.size) { DivanTreasure.standCell(spots[it]) }
		for (treasure in spots.indices) {
			val candidates = DivanTreasure.Candidates(spots)
			// Start a few blocks off the first spot.
			var x = BlockPos.getX(options[0]) + 0.5
			var y = BlockPos.getY(options[0]).toDouble()
			var z = BlockPos.getZ(options[0]) + 0.5
			var moves = 0
			while (candidates.solved < 0 && moves < 8) {
				val reading = shown(spots[treasure], x, y, z)
				candidates.onReading(reading, x, y, z)
				candidates.onReading(reading, x, y, z)
				assertTrue(candidates.isCandidate(treasure), "treasure $treasure dropped after $moves moves")
				if (candidates.solved >= 0) break
				val option = DivanTreasure.separatingOption(spots, candidates.indices(), options, x, y, z)
				x = BlockPos.getX(options[option]) + 0.5
				y = BlockPos.getY(options[option]).toDouble()
				z = BlockPos.getZ(options[option]) + 0.5
				moves++
			}
			assertEquals(treasure, candidates.solved, "treasure $treasure not solved")
			assertTrue(moves <= 3, "treasure $treasure took $moves moves")
		}
	}

	@Test
	fun `ignored spots never count and a reading nothing matches starts over`() {
		val candidates = DivanTreasure.Candidates(spots)
		val stand = DivanTreasure.standCell(spots[7])
		val (x, y, z) = Triple(BlockPos.getX(stand) + 0.5, BlockPos.getY(stand).toDouble(), BlockPos.getZ(stand) + 0.5)
		// Standing on the treasure itself: only it reads that close.
		val onIt = shown(spots[7], x, y, z)
		candidates.onReading(onIt, x, y, z, ignored = { it == 7 })
		candidates.onReading(onIt, x, y, z, ignored = { it == 7 })
		assertFalse(candidates.isCandidate(7))
		candidates.reset()
		candidates.onReading(onIt, x, y, z)
		candidates.onReading(onIt, x, y, z)
		assertEquals(7, candidates.solved)
		// The treasure moved to spot 20: its reading here matches nothing left, so the filter starts over.
		val moved = shown(spots[20], x, y, z)
		candidates.onReading(moved, x, y, z)
		assertTrue(candidates.onReading(moved, x, y, z))
		assertTrue(candidates.isCandidate(20))
		assertFalse(candidates.isCandidate(7))
	}
}

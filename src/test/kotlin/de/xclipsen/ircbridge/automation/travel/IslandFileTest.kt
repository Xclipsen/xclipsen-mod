package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import java.io.IOException
import java.security.MessageDigest
import java.util.HexFormat
import java.util.SplittableRandom
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What is remembered of an island comes out of its file as it went in, or not at all. */
class IslandFileTest {
	/** Every state of every block, each on a floor of its own with room around it, by name: [HIGH] floors in a chunk. The last chunk has a cliff with a ladder and a vine. */
	private class Everything : BlockWorld() {
		private val stone = Blocks.STONE.defaultBlockState()
		private val air = Blocks.AIR.defaultBlockState()
		private val states: List<BlockState> = BuiltInRegistries.BLOCK.toList().sortedBy { BuiltInRegistries.BLOCK.getKey(it).toString() }.flatMap { block: Block -> block.stateDefinition.possibleStates.sortedBy(BlockState::toString) }
		private val ladder = Blocks.LADDER.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH)
		private val vine = Blocks.VINE.defaultBlockState().setValue(BlockStateProperties.SOUTH, true)
		private val cliff = (states.size + A_CHUNK - 1) / A_CHUNK
		val chunks = cliff + 1

		override fun state(x: Int, y: Int, z: Int): BlockState {
			if (z shr 4 != 0 || x shr 4 !in 0 until chunks || y < 0) return air
			if (x shr 4 == cliff) return if (y == 0 || z > 8 && y <= 10) stone else if (z == 8 && y <= 10 && x and 15 == 4) ladder else if (z == 8 && y <= 10 && x and 15 == 10) vine else air
			val floor = y / STEP
			if (floor >= HIGH) return air
			return when {
				y % STEP == 0 -> stone
				y % STEP == 1 && x % 4 == 2 && z % 4 == 2 -> states.getOrNull((((x shr 4) * HIGH + floor) * 4 + (x and 15) / 4) * 4 + z / 4) ?: air
				else -> air
			}
		}
	}

	private fun read(cells: WarpCells, chunks: Int, high: Int): List<IslandMap.Known> {
		val stands = Array<ChunkStands?>(chunks) { ChunkStands.read(cells, it, 0, -1, high) }
		val map = StandMap(cells, WalkPhysics.VANILLA, 0, 0, chunks, stands)
		return stands.indices.map { IslandMap.Known(stands[it]!!, map.laddersFrom(it)) }
	}

	private val everything by lazy {
		BlockWorld.boot()
		Everything().let { read(it.cells, it.chunks, HIGH * STEP + 1) }
	}

	private fun assertSame(expected: List<IslandMap.Known>, known: List<IslandMap.Known>) {
		assertEquals(expected.size, known.size)
		for (chunk in expected) {
			val other = known.single { it.stands.chunkX == chunk.stands.chunkX && it.stands.chunkZ == chunk.stands.chunkZ }
			assertTrue(chunk.stands.sameAs(other.stands))
			for (stand in 0 until chunk.stands.size) assertEquals(chunk.stands.column(stand), other.stands.column(stand))
			assertContentEquals(chunk.ladders, other.ladders)
		}
	}

	@Test
	fun `an island comes out of its file as it went in`() {
		assertTrue(everything.sumOf { it.stands.size } > 100_000, "${everything.sumOf { it.stands.size }} places")
		assertTrue(everything.last().ladders.size >= 4, "${everything.last().ladders.size / 2} climbs")
		assertSame(everything, IslandFile.read(IslandFile.write(everything)))
		assertSame(emptyList(), IslandFile.read(IslandFile.write(emptyList())))
	}

	/**
	 * What a block is taken for, or how it is written, is not what it was when files of this version were made: raise [IslandFile.VERSION], put its new sum
	 * here, and make the files anew (scripts/island-files.sh). When only blocks were added to the game the sum alone will do.
	 */
	@Test
	fun `files of the same version say the same`() {
		val sum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(IslandFile.content(everything)))
		assertEquals(1 to "c38d67dc60ec8ebc5d6f241b748b6501c15fdc4556b60078b9ed960491578649", IslandFile.VERSION to sum)
	}

	@Test
	fun `a damaged file is not read`() {
		val file = IslandFile.write(everything.take(1))
		val random = SplittableRandom(1)
		repeat(150) {
			val damaged = file.copyOf()
			val at = random.nextInt(file.size)
			damaged[at] = (damaged[at] + random.nextInt(1, 256)).toByte()
			assertFailsWith<IOException> { IslandFile.read(damaged) }
		}
		for (size in listOf(0, 3, 43, 44, 100, file.size - 1)) assertFailsWith<IOException> { IslandFile.read(file.copyOf(size)) }
		assertFailsWith<IOException> { IslandFile.read(file + 0) }
		assertFailsWith<IOException> { IslandFile.read(ByteArray(IslandFile.MOST_BYTES + 1)) }
	}

	/** Somebody made it so: the sum is right, and what is in it is not. */
	@Test
	fun `nothing in a file breaks what reads it`() {
		val content = IslandFile.content(everything.take(2))
		val random = SplittableRandom(2)
		var refused = 0
		repeat(150) {
			val wrong = content.copyOf(if (random.nextInt(10) == 0) random.nextInt(content.size) else content.size)
			repeat(random.nextInt(1, 4)) { if (wrong.isNotEmpty()) wrong[if (random.nextBoolean()) random.nextInt(minOf(60, wrong.size)) else random.nextInt(wrong.size)] = random.nextInt(256).toByte() }
			try {
				for (known in IslandFile.read(IslandFile.pack(wrong))) for (stand in 0 until known.stands.size) known.stands.top(stand)
			} catch (_: IOException) {
				refused++
			}
		}
		assertTrue(refused > 75, "only $refused refused")
	}

	private companion object {
		const val STEP = 5
		const val HIGH = 60
		const val A_CHUNK = HIGH * 16
	}
}

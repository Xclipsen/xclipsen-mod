package de.xclipsen.ircbridge.automation.travel

import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where a cast ends ([Bobber]) and where one stands for it ([FishingStands]). */
class FishingStandsTest {
	init {
		BlockWorld.boot()
	}

	private val stone = Blocks.STONE.defaultBlockState()
	private val water = Blocks.WATER.defaultBlockState()
	private val lava = Blocks.LAVA.defaultBlockState()

	/** A lake of 17 by 17 blocks, [depth] deep, its shore at y 100 and its surface cells at y 99. */
	private fun lake(depth: Int, liquid: BlockState = water): BlockWorld =
		BlockWorld().box(-30, 70, -30, 30, 99, 30, stone).box(-8, 100 - depth, -8, 8, 99, 8, liquid)

	private val spot = FishingStands.Spot(0.5, 0.5, 99, 3.0)

	@Test
	fun `straight down under water the bobber comes up in front of the player`() {
		for (depth in 2..10) for (pitch in listOf(80f, 85f, 90f)) {
			val rest = assertNotNull(Bobber.cast(lake(depth).cells, 0.5, 100.0 - depth + 1.62, 0.5, 0f, pitch), "$depth deep, pitch $pitch")
			assertEquals(Bobber.NEAREST, rest[2] - 0.5, 0.08, "$depth deep, pitch $pitch")
			assertEquals(0.5, rest[0], 1.0E-6)
			assertEquals(99.89, rest[1], 0.3, "$depth deep: at the surface")
		}
		// With the head out it hits the ground first and comes up even nearer.
		val shallow = assertNotNull(Bobber.cast(lake(1).cells, 0.5, 100.62, 0.5, 0f, 85f))
		assertTrue(shallow[2] - 0.5 in 0.4..1.0 && abs(shallow[1] - 99.89) < 0.3, shallow.toList().toString())
	}

	@Test
	fun `a cast from the shore flies as far as the game throws it`() {
		// Worked out before from the game's numbers alone: level it meets a surface 0.1 below the feet 8.9 blocks out, 30 degrees down 3.0.
		// It glides on a little there.
		val shore = lake(3)
		for ((pitch, far) in listOf(0f to 8.9, 30f to 3.0)) {
			val rest = assertNotNull(Bobber.cast(shore.cells, 0.5, 101.62, -8.0, 0f, pitch))
			assertTrue(rest[2] + 8.0 - far in 0.0..2.0, "pitch $pitch: ${rest[2] + 8.0}")
		}
		assertNull(Bobber.cast(shore.cells, 0.5, 101.62, -20.0, 0f, 45f), "onto dry ground")
	}

	@Test
	fun `on the ground inside the circle, looking down so that the bobber stays in it`() {
		for (depth in listOf(1, 2, 5, 9)) {
			val world = lake(depth)
			val stands = FishingStands.find(world.cells, spot)
			assertTrue(stands.size > 15, "$depth deep: ${stands.size}")
			for (stand in stands) {
				val x = BlockPos.getX(stand.cell) + 0.5
				val z = BlockPos.getZ(stand.cell) + 0.5
				assertEquals(100 - depth, BlockPos.getY(stand.cell))
				assertEquals(depth, stand.depth)
				assertTrue(hypot(x - spot.x, z - spot.z) <= spot.radius)
				val rest = assertNotNull(Bobber.cast(world.cells, x, 100.0 - depth + 1.62, z, stand.yaw, stand.pitch))
				assertTrue(hypot(rest[0] - spot.x, rest[2] - spot.z) < spot.radius)
			}
		}
	}

	@Test
	fun `on a ledge rather than on a deep ground`() {
		val stands = FishingStands.find(lake(9).box(-8, 96, -8, 8, 96, -2, stone).cells, spot)
		assertTrue(stands.isNotEmpty() && stands.all { it.depth == 3 })
	}

	@Test
	fun `beside another player only when there is no other place`() {
		val world = lake(3)
		val one = listOf(doubleArrayOf(0.5, 97.0, 0.5))
		val stands = FishingStands.find(world.cells, spot, one)
		assertTrue(stands.isNotEmpty() && stands.all { it.depth == 3 && hypot(BlockPos.getX(it.cell).toDouble(), BlockPos.getZ(it.cell).toDouble()) >= 2.0 })
		val crowd = (-4..4).flatMap { x -> (-4..4).map { z -> doubleArrayOf(x + 0.5, 97.0, z + 0.5) } }
		assertTrue(FishingStands.find(world.cells, spot, crowd).all { it.depth == 0 }, "from the shore")
	}

	@Test
	fun `from the shore where the water is too deep, and at lava, its rim included`() {
		val deep = FishingStands.find(lake(20).cells, spot)
		assertTrue(deep.isNotEmpty() && deep.all { it.depth == 0 })
		val stands = FishingStands.find(lake(3, lava).cells, FishingStands.Spot(0.5, 0.5, 99, 5.0, lava = true))
		assertTrue(stands.isNotEmpty() && stands.all { it.depth == 0 && BlockPos.getY(it.cell) == 100 })
		assertTrue(stands.any { maxOf(abs(BlockPos.getX(it.cell)), abs(BlockPos.getZ(it.cell))) == 9 }, "right beside the lava")
	}

	@Test
	fun `not beside a lily pad where there is another place`() {
		val world = lake(3).set(0, 100, 0, Blocks.LILY_PAD.defaultBlockState())
		val stands = FishingStands.find(world.cells, spot)
		assertTrue(stands.isNotEmpty() && stands.all { maxOf(abs(BlockPos.getX(it.cell)), abs(BlockPos.getZ(it.cell))) > 1 })
	}
}

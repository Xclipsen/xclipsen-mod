package de.xclipsen.ircbridge

import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PickobulusCubeTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val air = Blocks.AIR.defaultBlockState()
	private val stone = Blocks.STONE.defaultBlockState()
	private val ore = Blocks.PRISMARINE.defaultBlockState()
	private val origin = BlockPos(100, 60, -40)

	private fun cube(reach: Int, excluded: Set<BlockPos> = emptySet(), world: (Int, Int, Int) -> BlockState) = PickobulusCube(reach).also { cube ->
		cube.snapshot.fill(origin) { world(it.x - origin.x, it.y - origin.y, it.z - origin.z) }
		cube.rank(excluded) { if (it === ore) 1.0 else 0.0 }
	}

	@Test
	fun `the best place is the one whose blast takes the most open ore`() {
		// A floor of ore under air: a patch of 6 by 6 at one end, a single block at the other, ore under the patch is closed.
		val cube = cube(7) { x, y, z ->
			when {
				y >= 0 -> air
				x in -7..-2 && z in -3..2 && y >= -2 -> ore
				x == 6 && z == 6 && y == -1 -> ore
				else -> stone
			}
		}
		assertEquals(36.0, cube.total(0))
		val best = cube.place(0)
		assertEquals(-4 to 0, best.x - origin.x to best.z - origin.z)
		assertEquals(1.0, cube.total(cube.count - 1))
		assertEquals(1.0, cube.value(origin.offset(-7, -1, -3)))
		assertEquals(0.0, cube.value(origin.offset(-7, -2, -3)), "closed ore")
		assertEquals(0.0, cube.value(origin.offset(60, 0, 0)), "outside")
		assertTrue((1 until cube.count).all { cube.total(it) <= cube.total(it - 1) })
	}

	@Test
	fun `ore given up on does not count, and without any there is no place`() {
		val lonely = origin.offset(3, -1, 2)
		val world = { x: Int, y: Int, z: Int -> if (y >= 0) air else if (x == 3 && y == -1 && z == 2) ore else stone }
		// Six places on each axis have it in their blast.
		assertEquals(216, cube(12, world = world).count)
		assertEquals(0, cube(12, excluded = setOf(lonely, origin.offset(90, 0, 0)), world = world).count)
	}

	@Test
	fun `the practice looks find ore`() {
		assertTrue(PickobulusCube.practice(12) > 1_000)
	}
}

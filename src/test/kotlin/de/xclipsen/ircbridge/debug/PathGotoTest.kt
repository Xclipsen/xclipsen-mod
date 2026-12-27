package de.xclipsen.ircbridge.debug

import de.xclipsen.ircbridge.automation.travel.BlockWorld
import net.minecraft.world.level.block.Blocks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where `/xclipsen dev path goto` takes a typed block to ([feetY]), and how long it stays under water ([UnderwaterStay]). */
class PathGotoTest {
	init {
		BlockWorld.boot()
	}

	/** Dry floor at y 100, with a lake [depth] deep in the middle: its surface cells are at y 99. */
	private fun lake(depth: Int): BlockWorld =
		BlockWorld().box(-9, 70, -9, 9, 99, 9, Blocks.STONE.defaultBlockState()).box(-3, 100 - depth, -3, 3, 99, 3, Blocks.WATER.defaultBlockState())

	private fun BlockWorld.feet(x: Int, y: Int): Int? = feetY(cells, x, y, 0)

	@Test
	fun `dry ground, its floor block and the air over it`() {
		val world = lake(5)
		for (y in 98..102) assertEquals(100, world.feet(6, y), "$y")
		assertNull(world.feet(6, 97))
		assertNull(world.feet(6, 103))
	}

	@Test
	fun `the ground under water, its floor block and the water over it`() {
		for (depth in 1..12) for (y in 98 - depth..102 - depth) assertEquals(100 - depth, lake(depth).feet(0, y), "$depth deep, $y")
		assertNull(lake(5).feet(0, 99), "at the surface")
		assertNull(lake(20).feet(0, 80), "too deep to come up again")
	}

	@Test
	fun `the stay is over back on the ground after the second breath`() {
		val stay = UnderwaterStay()
		repeat(2) {
			repeat(100) { assertFalse(stay.tick(true)) }
			stay.goesUp()
			repeat(40) { assertFalse(stay.tick(false)) }
		}
		assertTrue(stay.tick(true))
		assertEquals("Over: it went up for air after 5.0 s and 5.0 s on the ground.", stay.summary())
	}

	@Test
	fun `with endless air the stay ends by itself`() {
		val stay = UnderwaterStay()
		repeat(3_599) { assertFalse(stay.tick(true)) }
		assertTrue(stay.tick(true))
		assertEquals("Over after 3 minutes under water: no need to go up for air.", stay.summary())
	}
}

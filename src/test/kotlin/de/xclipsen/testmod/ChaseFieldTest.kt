package de.xclipsen.testmod

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The mobs' way to the player, on small made-up grounds. Feet stand at y 10. */
class ChaseFieldTest {
	/** [height] is where the feet stand, null = nothing there. */
	private fun field(height: (Int, Int) -> Int?): ChaseField {
		val air = TripReference.Cell(0.0, 0.0)
		val stone = TripReference.Cell(0.0, 1.0)
		val terrain = TripReference.Terrain { x, y, z -> if (abs(x) <= 40 && abs(z) <= 40 && height(x, z)?.let { y < it && y >= it - 6 } == true) stone else air }
		return ChaseField(TripReference(terrain, TripReference.Body(100, 0.6, 0.42, 0, 0.08, 3.0)))
	}

	/** Follows the headings from ([x], [z]) as a body does; the heights it came by, or null when it never gets there. */
	private fun follow(field: ChaseField, x: Double, y: Double, z: Double, height: (Int, Int) -> Int?): List<Int>? {
		var at = Triple(x, y, z)
		val heights = arrayListOf(y.toInt())
		repeat(60) {
			if (field.steps(at.first, at.second, at.third) == 0) return heights
			val to = field.heading(at.first, at.second, at.third) ?: return null
			val floor = height(to.x.toInt(), to.z.toInt()) ?: return null
			assertEquals(floor > at.second, to.jump, "jump from $at to ${to.x}, ${to.z}")
			at = Triple(to.x, floor.toDouble(), to.z)
			if (heights.last() != floor) heights += floor
		}
		return null
	}

	@Test
	fun `over open ground it goes straight ahead`() {
		val field = field { _, _ -> 10 }
		field.aim(0.5, 10.0, 0.5)
		val heading = assertNotNull(field.heading(12.5, 10.0, 0.5))
		assertEquals(0.5, heading.z)
		assertTrue(heading.x < 6.0, "${heading.x}")
		assertFalse(heading.jump)
	}

	@Test
	fun `around a wall, never through it`() {
		val ground = { x: Int, z: Int -> if (x == 5 && z in -6..6) 14 else 10 }
		val field = field(ground)
		field.aim(0.5, 10.0, 0.5)
		assertEquals(24, field.steps(10.5, 10.0, 0.5))
		assertEquals(listOf(10), follow(field, 10.5, 10.0, 0.5, ground))
	}

	@Test
	fun `up a block with a jump and down three, not up two`() {
		val step = { x: Int, _: Int -> if (x < 4) 11 else 10 }
		val up = field(step)
		up.aim(0.5, 11.0, 0.5)
		assertEquals(listOf(10, 11), follow(up, 8.5, 10.0, 0.5, step))
		val ledge = { x: Int, _: Int -> if (x < 4) 7 else 10 }
		val down = field(ledge)
		down.aim(0.5, 7.0, 0.5)
		assertEquals(listOf(10, 7), follow(down, 8.5, 10.0, 0.5, ledge))
		down.aim(8.5, 10.0, 0.5)
		assertEquals(ChaseField.NO_WAY, down.steps(0.5, 7.0, 0.5))
		assertNull(down.heading(0.5, 7.0, 0.5))
	}

	@Test
	fun `a jumping player is still where they jumped, and one far off is not followed`() {
		val field = field { _, _ -> 10 }
		field.aim(0.5, 11.2, 0.5)
		assertEquals(5, field.steps(5.5, 10.0, 0.5))
		assertEquals(ChaseField.NO_WAY, field.steps(35.5, 10.0, 0.5))
	}

	@Test
	fun `strolls stay on level ground`() {
		val field = field { x, _ -> if (x in 0..4) 10 else null }
		assertTrue(field.strolls(1.5, 10.0, 0.5, 3, 2))
		assertFalse(field.strolls(1.5, 10.0, 0.5, 6, 0))
	}
}

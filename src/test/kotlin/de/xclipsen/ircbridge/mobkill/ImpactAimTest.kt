package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.mobkill.ImpactAim.Body
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where a Wither Impact goes; the feet stand at (0.5, 100, 0.5) on a floor, looking to the south. */
class ImpactAimTest {
	private val floor = WalkGrid.floor()

	private fun mob(id: Int, x: Double, z: Double, y: Double = 100.0, wanted: Boolean = true) = Body(id, x, y, z, 1.95, wanted)

	private fun choose(bodies: List<Body>, first: Set<Int> = bodies.map { it.id }.toSet(), cells: WalkGrid = floor, yaw: Float = 0.0f) =
		ImpactAim.choose(cells, 0.5, 100.0, 0.5, yaw, bodies, first)

	@Test
	fun `mobs around the feet are hit from where they are`() {
		val cast = assertNotNull(choose(listOf(mob(1, 2.5, 0.5), mob(2, -1.5, 1.5), mob(3, 0.5, 4.5))))
		assertEquals(setOf(1, 2, 3), cast.ids.toSet())
		assertTrue(hypot(cast.x - 0.5, cast.z - 0.5) < 4.0, "moved to ${cast.x} ${cast.z}")
	}

	@Test
	fun `it goes to a mob farther away and lands beside it`() {
		val cast = assertNotNull(choose(listOf(mob(1, 0.5, 9.5))))
		assertEquals(listOf(1), cast.ids)
		assertTrue(abs(cast.z - 9.5) <= 3.0, "landed at ${cast.z}")
		assertEquals(100.0, cast.y)
	}

	@Test
	fun `the look that hits the most wins`() {
		val group = listOf(mob(1, 0.5, 11.5), mob(2, 2.5, 11.5), mob(3, -1.5, 12.5))
		assertEquals(setOf(1, 2, 3), assertNotNull(choose(group + mob(4, 0.5, -9.5))).ids.toSet())
	}

	@Test
	fun `one of those that come first is always among them`() {
		val group = listOf(mob(1, 0.5, 11.5), mob(2, 2.5, 11.5), mob(3, -1.5, 12.5), mob(4, 0.5, -9.5))
		assertEquals(listOf(4), assertNotNull(choose(group, first = setOf(4))).ids)
	}

	@Test
	fun `a mob in a crowd is found even when eight others are nearer`() {
		val crowd = (0 until 10).map { mob(it, 0.5 + it % 3, 2.5 + it / 3) }
		assertTrue(20 in assertNotNull(choose(crowd + mob(20, 0.5, -11.5), first = setOf(20))).ids)
	}

	@Test
	fun `a crowd that must be left alone does not hide the others`() {
		val crowd = (0..5).map { mob(it, 0.5 + (it % 3 - 1) * 1.5, 8.5 + it / 3 * 2.0) } + mob(9, 0.5, 9.5, wanted = false)
		val cast = assertNotNull(choose(crowd + mob(7, 0.5, -7.5) + mob(8, 1.5, -8.5), first = (0..8).toSet()))
		assertEquals(setOf(7, 8), cast.ids.toSet())
	}

	@Test
	fun `nothing is wanted or in range`() {
		assertNull(choose(emptyList()))
		assertNull(choose(listOf(mob(1, 0.5, 18.5))), "too far")
	}

	@Test
	fun `a wall stops the teleport but not the hit`() {
		val walled = WalkGrid.floor().box(-20, 100, 3, 40, 104, 3)
		val cast = assertNotNull(choose(listOf(mob(1, 0.5, 5.5)), cells = walled))
		assertTrue(cast.z < 3.0, "landed at ${cast.z}")
		assertNull(choose(listOf(mob(1, 0.5, 9.5)), cells = walled), "too far behind it")
	}

	@Test
	fun `it lands between two mobs when that hits both`() {
		val cast = assertNotNull(choose(listOf(mob(1, -3.5, 8.5), mob(2, 4.5, 8.5))))
		assertEquals(setOf(1, 2), cast.ids.toSet())
		assertTrue(abs(cast.x - 0.5) <= 1.5, "landed at ${cast.x} ${cast.z}")
	}

	@Test
	fun `a mob that is left alone is not hit`() {
		assertNull(choose(listOf(mob(1, 0.5, 3.5), mob(2, 1.5, 3.5, wanted = false))))
		assertNotNull(choose(listOf(mob(1, 0.5, 3.5), mob(2, 1.5, -9.5, wanted = false))))
	}

	@Test
	fun `it never leads over an edge or into lava`() {
		// The floor ends at z 5; the mob stands on an island of its own.
		val gap = WalkGrid().box(-20, 99, -20, 40, 99, 5).box(-1, 99, 13, 2, 99, 15)
		val cast = choose(listOf(mob(1, 0.5, 13.5)), cells = gap)
		assertTrue(cast == null || cast.z < 6.0 || cast.z > 13.0, "landed at ${cast?.z}")
		val lava = WalkGrid.floor().box(-20, 99, 6, 40, 99, 20, WalkGrid.LAVA)
		assertNull(choose(listOf(mob(1, 0.5, 12.5)), cells = lava))
	}

	@Test
	fun `a level look without a landing is no look at the floor`() {
		val wall = WalkGrid.floor().box(-20, 100, 1, 40, 104, 1)
		assertNull(ImpactAim.cast(wall, 0.5, 100.0, 0.5, 0.0f, 0.0f, listOf(mob(1, 1.5, 0.5))))
		assertNotNull(ImpactAim.cast(wall, 0.5, 100.0, 0.5, 0.0f, 85.0f, listOf(mob(1, 1.5, 0.5))))
	}
}

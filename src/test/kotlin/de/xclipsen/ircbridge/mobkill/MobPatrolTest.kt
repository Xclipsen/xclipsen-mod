package de.xclipsen.ircbridge.mobkill

import com.google.gson.Gson
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MobPatrolTest {
	private val patrol = MobPatrol()
	private val random = Random(7)

	private fun next(x: Double, z: Double, tick: Long = 0, last: MobPatrol.Place? = null, island: String = HUB) = patrol.next(island, setOf(GHOUL), x, z, tick, random, last)

	@Test
	fun `places close together are one, each island has its own`() {
		patrol.record(HUB, GHOUL, 10.0, 60.0, 10.0, tick = 0)
		patrol.record(HUB, GHOUL, 12.0, 61.0, 11.0, tick = 40)
		patrol.record(HUB, GHOUL, 10.0, 70.0, 10.0, tick = 50)
		patrol.record("THE_RIFT", GHOUL, 10.0, 60.0, 10.0, tick = 60)
		assertEquals(listOf(2 to 40L, 1 to 50L), patrol.places(HUB).map { it.count to it.tick }, "another floor is another place")
		assertEquals(1, patrol.places("THE_RIFT").size)
		assertTrue(patrol.places("THE_PARK").isEmpty())
		patrol.clear()
		assertTrue(patrol.places(HUB).isEmpty())
	}

	@Test
	fun `the oldest place goes when there are too many`() {
		for (i in 0 until MobPatrol.MAX_PLACES) patrol.record(HUB, GHOUL, i * 10.0, 60.0, 0.0, tick = i.toLong())
		patrol.record(HUB, GHOUL, 0.0, 60.0, 0.0, tick = 100)
		patrol.record(HUB, GHOUL, -50.0, 60.0, 0.0, tick = 101)
		assertEquals(MobPatrol.MAX_PLACES, patrol.places(HUB).size)
		assertTrue(patrol.places(HUB).none { it.x == 10.0 }, "the first one was seen again since")
		assertTrue(patrol.places(HUB).any { it.x == 0.0 } && patrol.places(HUB).any { it.x == -50.0 })
	}

	@Test
	fun `the walk goes to another place than the last, and not to one right here`() {
		assertNull(next(0.0, 0.0))
		patrol.record(HUB, GHOUL, 0.0, 60.0, 0.0, tick = 0)
		patrol.record(HUB, GHOUL, 30.0, 60.0, 0.0, tick = 0)
		patrol.record(HUB, GHOUL, 60.0, 60.0, 0.0, tick = 0)
		val (here, middle, far) = patrol.places(HUB)
		repeat(50) { assertTrue(next(2.0, 2.0) !== here) }
		repeat(50) { assertSame(far, next(2.0, 2.0, last = middle)) }
		assertNull(next(2.0, 2.0, island = "THE_RIFT"))
		patrol.forget(HUB, far)
		assertNull(next(2.0, 2.0, last = middle), "no way led to the only other one")
	}

	@Test
	fun `busy and recent places are visited more often`() {
		repeat(6) { patrol.record(HUB, GHOUL, 20.0, 60.0, 0.0, tick = 0) }
		patrol.record(HUB, GHOUL, 40.0, 60.0, 0.0, tick = 0)
		assertTrue(visits(20.0, tick = 0) > 700, "six mobs against one")
		// Ten minutes later one turns up at the quiet place.
		patrol.record(HUB, GHOUL, 40.0, 60.0, 0.0, tick = 12_000)
		assertTrue(visits(40.0, tick = 12_000) > 700, "where one was just now")
	}

	@Test
	fun `of two places the near one is visited more often`() {
		patrol.record(HUB, GHOUL, 20.0, 60.0, 0.0, tick = 0)
		patrol.record(HUB, GHOUL, 200.0, 60.0, 0.0, tick = 0)
		assertTrue(visits(20.0, tick = 0) > 700)
	}

	@Test
	fun `only places of mobs on the list are visited`() {
		patrol.record(HUB, "Zombie", 20.0, 60.0, 0.0, tick = 0)
		assertNull(next(0.0, 0.0))
		patrol.record(HUB, GHOUL, 21.0, 60.0, 0.0, tick = 0)
		assertEquals(GHOUL, assertNotNull(next(0.0, 0.0)).mob, "right beside the other one")
	}

	@Test
	fun `the places are kept for the next start of the game`() {
		patrol.record(HUB, GHOUL, 20.4, 60.0, -7.6, tick = 0)
		patrol.record(HUB, GHOUL, 20.0, 60.0, -7.0, tick = 0)
		assertTrue(patrol.isChanged)
		val text = Gson().toJson(patrol.save())
		assertFalse(patrol.isChanged)
		val later = MobPatrol()
		later.load(text, tick = 3)
		val place = later.places(HUB).single()
		assertEquals(listOf(GHOUL, 20.0, 60.0, -8.0, 2), listOf(place.mob, place.x, place.y, place.z, place.count))
		later.load("""{"HUB": [{"mob": "Zombie"}, 7], "THE_PARK": 3}""", tick = 3)
		later.load("no json", tick = 3)
		assertEquals(1, later.places(HUB).size)
	}

	/** How many of 1000 walks go to the place at [x]. */
	private fun visits(x: Double, tick: Long): Int = (1..1000).count { assertNotNull(next(0.0, 0.0, tick)).x == x }

	private companion object {
		const val HUB = "HUB"
		const val GHOUL = "Crypt Ghoul"
	}
}

package de.xclipsen.ircbridge.mobkill

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RiftStateTest {
	@Test
	fun `the Rift Time of the action bar`() {
		assertEquals(400, RiftClock.seconds("§a6m40s ф Left"))
		assertEquals(400, RiftClock.seconds("§c18/20❤   §76m 40sф Left   §b100/100✎ Mana"))
		assertEquals(45, RiftClock.seconds("45sф Left"))
		assertEquals(120, RiftClock.seconds("2mф Left"))
		assertEquals(0, RiftClock.seconds("0sф Left"))
	}

	@Test
	fun `an action bar without a Rift Time`() {
		assertNull(RiftClock.seconds(""))
		assertNull(RiftClock.seconds("1,200/1,200❤   350/350✎ Mana"))
		assertNull(RiftClock.seconds("ф Left"))
		assertNull(RiftClock.seconds("Healing Melon 5s"))
	}

	private val hearts = HeartSpots()

	private fun seen(x: Double, z: Double, tick: Long, y: Double = 60.0) = hearts.seen(x, y, z, ownX = 0.0, ownZ = 0.0, tick)

	@Test
	fun `hearts around one place are one spot, those on the player are his own healing`() {
		seen(5.0, 5.0, tick = 0)
		seen(5.8, 4.4, tick = 4)
		seen(0.3, -0.4, tick = 4)
		assertEquals(1, hearts.size)
		seen(5.0, 9.0, tick = 5)
		seen(5.0, 5.0, tick = 5, y = 66.0)
		assertEquals(3, hearts.open(0.0, 0.0, 6).size, "another place, another floor")
	}

	@Test
	fun `a spot whose hearts are gone is no goal any more`() {
		seen(5.0, 5.0, tick = 0)
		seen(9.0, 5.0, tick = 0)
		seen(9.0, 5.0, tick = 20)
		assertEquals(2, hearts.open(0.0, 0.0, HeartSpots.FRESH_TICKS).size)
		assertEquals(listOf(9.0), hearts.open(0.0, 0.0, HeartSpots.FRESH_TICKS + 1).map { it.x })
	}

	@Test
	fun `a spot that was walked over does not come back from its last particles`() {
		seen(5.0, 5.0, tick = 0)
		seen(9.0, 5.0, tick = 0)
		assertEquals(listOf(9.0), hearts.open(5.4, 4.7, tick = 10).map { it.x })
		seen(5.1, 5.1, tick = 12)
		assertEquals(1, hearts.size)
		// Long after, hearts there are new ones.
		seen(5.1, 5.1, tick = 11 + HeartSpots.TAKEN_TICKS)
		assertEquals(2, hearts.size)
	}

	@Test
	fun `a spot that cannot be reached is dropped, and the list has an end`() {
		seen(5.0, 5.0, tick = 0)
		hearts.drop(hearts.open(0.0, 0.0, 1).single(), tick = 1)
		seen(5.0, 5.0, tick = 2)
		assertEquals(0, hearts.size)
		repeat(20) { seen(10.0 + it * 3, 0.0, tick = 2) }
		assertEquals(HeartSpots.MAX_SPOTS, hearts.size)
		hearts.clear()
		seen(5.0, 5.0, tick = 3)
		assertTrue(hearts.size == 1, "a new run starts from nothing")
	}
}

package de.xclipsen.ircbridge.mobkill

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
		assertEquals(65, RiftClock.seconds("1m5s\u03c6 Left"), "the Greek letter")
		assertEquals(392, RiftClock.seconds("§a6m32s\uE020 Left     §b120/120✎ Mana"), "the sign of the server's own font")
	}

	@Test
	fun `the last warning in the chat`() {
		assertTrue(RiftClock.isEnding("  §5§lTHE RIFT IS COLLAPSING"))
		assertFalse(RiftClock.isEnding("[42] somebody: THE RIFT IS COLLAPSING"), "a player")
		assertFalse(RiftClock.isEnding("You do not have enough time left to enter this area!"))
	}

	@Test
	fun `an action bar without a Rift Time`() {
		assertNull(RiftClock.seconds(""))
		assertNull(RiftClock.seconds("1,200/1,200❤   350/350✎ Mana"))
		assertNull(RiftClock.seconds("ф Left"))
		assertNull(RiftClock.seconds("Healing Melon 5s"))
		assertNull(RiftClock.seconds("§bCooldown 5s\uE010"))
	}

	@Test
	fun `a Splatter is hit only with more hearts than it takes, until it has taken them`() {
		assertTrue(Splatter.needsHearts("Splatter", 160.0, ownHealth = Splatter.TAKES))
		assertFalse(Splatter.needsHearts("Splatter", 160.0, ownHealth = Splatter.TAKES + 1))
		assertTrue(Splatter.needsHearts("Splatter", 70.0, ownHealth = 4f), "it is still to come")
		assertFalse(Splatter.needsHearts("Splatter", 50.0, ownHealth = 4f), "it is over")
		assertTrue(Splatter.needsHearts("splatter", null, ownHealth = 4f), "without a health to be seen it may still come")
		assertFalse(Splatter.needsHearts("Thrall", 5.0, ownHealth = 4f))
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
	fun `the Splatter that took the hearts is known`() {
		val burst = SplatterBurst()
		burst.tick(20f) { 7 }
		assertEquals(-1, burst.by)
		burst.tick(4f) { 7 }
		assertEquals(7, burst.by)
		burst.tick(4f) { 8 }
		assertEquals(7, burst.by, "the next one has not done it yet")
		burst.tick(20f) { 8 }
		burst.tick(4f) { 8 }
		assertEquals(8, burst.by)
		burst.clear()
		burst.tick(4f) { 9 }
		assertEquals(-1, burst.by, "so little from the start says nothing")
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

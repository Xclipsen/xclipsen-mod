package de.xclipsen.ircbridge.mobkill

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FightLogTest {
	private val log = FightLog()

	/** The mob [id] runs at the player from 12 blocks off with [speed] blocks a second, from [tick] on; the tick after the last. */
	private fun runUp(id: Int, tick: Long, speed: Double, kind: String = "Fledgling"): Long {
		var x = 12.0
		var now = tick
		while (x > 1.5) {
			x -= speed / 20
			log.follow(id, kind, now++, atIt = false, hits = 0, dx = -x, dz = 0.0, vx = -speed / 20, vz = 0.0)
		}
		return now
	}

	/** [ticks] of a fight from [tick] on, a hit of ours every third one, a blow of [damage] every [every] ticks. */
	private fun fight(id: Int, tick: Long, ticks: Int, every: Int, damage: Double, kind: String = "Fledgling") {
		var health = 20.0
		for (i in 0 until ticks) {
			if (i % every == 0) {
				log.hurt(id, kind, tick + i, distance = 1.6)
				health -= damage
			}
			log.health(tick + i, health)
			log.follow(id, kind, tick + i, atIt = true, hits = i / 3 + 1, dx = -1.6, dz = 0.0, vx = 0.0, vz = 0.0)
		}
	}

	@Test
	fun `a fight is one line`() {
		log.health(0, 20.0)
		val from = runUp(1, tick = 1, speed = 5.0)
		fight(1, from, ticks = 60, every = 20, damage = 2.0)
		assertEquals("Fledgling killed: 3 s, hits 20, blows taken 3 (6 health, from 1.6 blocks, 1.6 at most, every 20 ticks), runs up at 5 blocks/s", log.over(1, "killed", 20))
		assertNull(log.over(1, "killed", 20), "once")
	}

	@Test
	fun `all fights with a kind are added up`() {
		log.health(0, 20.0)
		fight(1, tick = 0, ticks = 60, every = 20, damage = 2.0)
		log.over(1, "killed")
		log.health(499, 20.0)
		fight(2, tick = 500, ticks = 100, every = 50, damage = 1.0)
		log.over(2, "killed")
		log.health(799, 20.0)
		fight(3, tick = 800, ticks = 30, every = 40, damage = 1.0, kind = "Thrall")
		log.over(3, "killed")
		val (fledglings, thralls) = log.summary().split("; ")
		assertContains(fledglings, "2 of Fledgling: 4 s, hits 27, blows taken 2.5 (4 health, from 1.6 blocks, 1.6 at most, every 20 ticks)")
		assertContains(thralls, "1 of Thrall: 1.5 s, hits 10, blows taken 1 (1 health, from 1.6 blocks, 1.6 at most), never seen running up")
		log.clear()
		assertEquals("-", log.summary())
	}

	@Test
	fun `a mob that comes back as another entity is one fight`() {
		log.health(0, 20.0)
		fight(1, tick = 0, ticks = 30, every = 20, damage = 1.0)
		log.move(1, 7)
		log.move(5, 8)
		fight(7, tick = 100, ticks = 30, every = 20, damage = 1.0)
		assertContains(assertNotNull(log.over(7, "killed", 20)), "killed: 3 s, hits 20, blows taken 4")
		assertTrue(log.end().isEmpty())
	}

	@Test
	fun `only the health lost right after a blow is its damage`() {
		// The first one fell before anybody watched.
		log.hurt(1, "Fledgling", 0, 4.2)
		log.health(0, 20.0)
		log.hurt(1, "Fledgling", 10, 1.6)
		log.health(10, 20.0)
		log.health(12, 18.0)
		log.health(13, 20.0)
		log.health(30, 12.0)
		assertContains(assertNotNull(log.over(1, "killed", 9)), "blows taken 1 (2 health")
	}

	@Test
	fun `a mob that strolls by or is thrown back does not run up`() {
		for (tick in 0L until 40L) log.follow(1, "Thrall", tick, atIt = true, hits = 3, dx = -8.0, dz = 0.0, vx = 0.0, vz = 0.2)
		for (tick in 40L until 80L) log.follow(1, "Thrall", tick, atIt = true, hits = 3, dx = -8.0, dz = 0.0, vx = 0.3, vz = 0.0)
		// Three ticks towards the player, over and over, are chance.
		for (tick in 80L until 160L) log.follow(1, "Thrall", tick, atIt = true, hits = 3, dx = -8.0, dz = 0.0, vx = if (tick % 4 == 0L) 0.1 else -0.1, vz = 0.0)
		assertContains(assertNotNull(log.over(1, "killed")), "blows taken 0, never seen running up")
	}

	@Test
	fun `one hit is no fight, and one nothing is seen of any more ends by itself`() {
		log.follow(1, "Crypt Ghoul", 0, atIt = true, hits = 1, dx = 2.0, dz = 0.0, vx = 0.0, vz = 0.0)
		assertNull(log.over(1, "killed", 1))
		fight(2, tick = 0, ticks = 30, every = 20, damage = 2.0)
		assertTrue(log.prune(200).isEmpty())
		assertContains(log.prune(300).single(), "Fledgling left: 1.5 s")
		fight(3, tick = 400, ticks = 30, every = 20, damage = 2.0)
		assertContains(log.end().single(), "Fledgling left")
		assertTrue(log.end().isEmpty())
	}
}

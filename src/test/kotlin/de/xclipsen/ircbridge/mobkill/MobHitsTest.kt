package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.mobkill.MobHits.Outcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MobHitsTest {
	/** Mobs that stand at x = their id; one that is not in [health] is dead. */
	private class World {
		val health = HashMap<Int, Double?>()
		val hurt = HashSet<Int>()
		val hits = MobHits()

		fun state(id: Int) = MobHits.State(health[id], id in hurt, id.toDouble(), 70.0, 0.0)

		fun hit(id: Int, tick: Long, rule: String = "ghoul") = hits.sent(id, "Mob $id", rule, tick, state(id))

		fun update(tick: Long) = hits.update(tick, WINDOW) { id -> if (id in health) state(id) else null }

		/** One hit at [tick] kills the mob [id]. */
		fun kill(id: Int, tick: Long, rule: String = "ghoul") {
			health[id] = 100.0
			hit(id, tick, rule)
			health.remove(id)
			assertEquals(listOf(Outcome.KILL), update(tick + 2).map { it.outcome })
		}

		/** The mob [id] outlives its first hit at [tick]. */
		fun survive(id: Int, tick: Long, rule: String = "ghoul") {
			health[id] = 100.0
			hit(id, tick, rule)
			health[id] = 40.0
			assertEquals(listOf(Outcome.SURVIVED), update(tick + WINDOW + 1).map { it.outcome })
		}
	}

	private val world = World()
	private val hits = world.hits

	@Test
	fun `a kill counts also when the bot is at the next mob by then`() {
		world.health[1] = 100.0
		world.health[2] = 100.0
		world.hit(1, tick = 10)
		assertTrue(hits.isOpen(1, 12, WINDOW))
		world.hit(2, tick = 13)
		assertTrue(world.update(14).isEmpty())
		world.health.remove(1)
		val kill = world.update(17).single()
		assertEquals(listOf<Any>(Outcome.KILL, 1, "Mob 1", "ghoul", 1), listOf(kill.outcome, kill.id, kill.label, kill.ruleId, kill.hits))
		assertEquals(1.0, kill.x)
		assertEquals(setOf(2), hits.ids)
		assertTrue(world.update(18).isEmpty(), "a kill comes once")
	}

	@Test
	fun `a death long after our last hit is not ours`() {
		world.survive(1, tick = 0)
		world.health.remove(1)
		assertTrue(world.update(1 + MobHits.CREDIT_TICKS).isEmpty())
		assertTrue(hits.ids.isEmpty())
	}

	@Test
	fun `a killed mob is still known as hit, so its kill is not counted again`() {
		// The bot also looks for mobs Cleave killed beside the one it hit: this one lies beside mob 2, but its kill is counted.
		world.health[2] = 100.0
		world.kill(1, tick = 10)
		world.hit(2, tick = 13)
		assertTrue(hits.covers(1, 1.0, 70.0, 0.0, 15))
		assertEquals(1, hits.on(1), "counted already")
		world.update(14 + MobHits.CREDIT_TICKS)
		assertEquals(0, hits.on(1), "forgotten in the end")
	}

	@Test
	fun `damage right beside the mob that was hit is ours`() {
		world.health[1] = 100.0
		assertFalse(hits.covers(1, 1.0, 70.0, 0.0, 10))
		world.hit(1, tick = 10)
		assertTrue(hits.covers(1, 30.0, 70.0, 0.0, 11), "the mob itself, wherever it is now")
		assertTrue(hits.covers(9, 3.0, 71.0, 2.0, 11))
		assertFalse(hits.covers(9, 7.0, 70.0, 0.0, 11), "too far for Cleave")
		assertFalse(hits.covers(9, 3.0, 71.0, 2.0, 11 + MobHits.OWN_TICKS), "too long ago")
	}

	@Test
	fun `a first hit is open until its answer is here, further ones are not`() {
		world.health[1] = 100.0
		assertFalse(hits.isOpen(1, 0, WINDOW))
		world.hit(1, tick = 0)
		assertEquals(1, hits.on(1))
		assertTrue(hits.isOpen(1, WINDOW, WINDOW))
		assertFalse(hits.isOpen(1, WINDOW + 1, WINDOW))
		world.hit(1, tick = WINDOW + 2)
		assertEquals(2, hits.on(1))
		assertFalse(hits.isOpen(1, WINDOW + 3, WINDOW), "one that outlived a hit is stayed at")
	}

	@Test
	fun `one clean kill makes a one-hit mob, two survivors of the last six a tough one`() {
		assertFalse(hits.isOneHit("ghoul"), "nothing is known yet")
		world.kill(1, tick = 0)
		assertTrue(hits.isOneHit("ghoul"))
		assertFalse(hits.isOneHit("other"), "every entry learns for itself")
		world.survive(2, tick = 100)
		assertTrue(hits.isOneHit("ghoul"), "one may be a bad hit")
		world.survive(3, tick = 200)
		assertFalse(hits.isOneHit("ghoul"))
	}

	@Test
	fun `old survivors are forgotten`() {
		world.kill(1, tick = 0)
		world.survive(2, tick = 100)
		for (id in 3..8) world.kill(id, tick = id * 100L)
		world.survive(9, tick = 900)
		assertTrue(hits.isOneHit("ghoul"))
	}

	@Test
	fun `a tough mob needs three clean kills in a row to count as one-hit again`() {
		world.survive(1, tick = 0)
		world.kill(2, tick = 100)
		world.kill(3, tick = 200)
		assertFalse(hits.isOneHit("ghoul"))
		world.survive(4, tick = 300)
		world.kill(5, tick = 400)
		world.kill(6, tick = 500)
		assertFalse(hits.isOneHit("ghoul"), "the survivor in between starts it over")
		world.kill(7, tick = 600)
		assertTrue(hits.isOneHit("ghoul"))
		hits.clear()
		assertFalse(hits.isOneHit("ghoul"))
	}

	@Test
	fun `a mob that took two hits before the answer was here is no one-hit kill`() {
		world.health[1] = 100.0
		world.hit(1, tick = 0)
		world.hit(1, tick = 3)
		world.health.remove(1)
		assertEquals(2, world.update(5).single().hits)
		assertFalse(hits.isOneHit("ghoul"))
	}

	@Test
	fun `a mob that takes no damage is reported after six hits in two seconds`() {
		world.health[1] = 100.0
		// The flash alone is no damage where the label shows the health.
		world.hurt += 1
		assertEquals(listOf(Outcome.SURVIVED, Outcome.IMMUNE), clickAt(1, until = 200).map { it.second })
		assertTrue(hits.ids.isEmpty(), "the next try starts from the beginning")
	}

	@Test
	fun `a mob that loses health now and then is not immune, also when it heals itself`() {
		world.health[1] = 100.0
		val seen = clickAt(1, until = 400) { tick ->
			world.health[1] = if (tick % 35 == 0L) 80.0 else 100.0
		}
		assertEquals(listOf(Outcome.SURVIVED), seen.map { it.second })
	}

	@Test
	fun `without a health in its name the red flash tells`() {
		world.health[1] = null
		val seen = clickAt(1, until = 200) { tick -> if (tick % 20 == 0L) world.hurt += 1 else world.hurt -= 1 }
		assertEquals(listOf(Outcome.SURVIVED), seen.map { it.second })
		world.health[2] = null
		world.hurt.clear()
		assertEquals(listOf(Outcome.SURVIVED, Outcome.IMMUNE), clickAt(2, from = 300, until = 500).map { it.second })
	}

	@Test
	fun `a boss whose label only shows its health in steps is not taken for immune`() {
		// "10M": hits of 20,000 do not show in the label for many seconds, but the body flashes red.
		world.health[1] = 10_000_000.0
		val boss = clickAt(1, until = 200) { tick -> if (tick % 20 == 0L) world.hurt += 1 else world.hurt -= 1 }
		assertEquals(listOf(Outcome.SURVIVED), boss.map { it.second })
		// One that does not even flash is.
		world.health[2] = 10_000_000.0
		world.hurt.clear()
		assertEquals(listOf(Outcome.SURVIVED, Outcome.IMMUNE), clickAt(2, from = 300, until = 500).map { it.second })
	}

	@Test
	fun `a boss that flashes but never loses health is given up later`() {
		world.health[1] = 10_000_000.0
		world.hurt += 1
		val seen = clickAt(1, until = 1_000)
		assertEquals(Outcome.IMMUNE, seen.last().second)
		assertTrue(seen.last().first in 201L..600L, "after ${seen.last().first} ticks")
	}

	@Test
	fun `a mob the bot left is forgotten`() {
		world.survive(1, tick = 0)
		assertTrue(world.update(MobHits.FORGET_TICKS).isEmpty())
		assertEquals(1, hits.on(1))
		assertTrue(world.update(1 + MobHits.FORGET_TICKS).isEmpty())
		assertEquals(0, hits.on(1))
	}

	@Test
	fun `the answer takes the ping there and back`() {
		assertEquals(10L, MobHits.guess(0), "unknown")
		assertEquals(10L, MobHits.guess(1), "Hypixel's list for the others")
		assertEquals(8L, MobHits.guess(100))
		assertEquals(30L, MobHits.guess(5_000))
	}

	/** A click on the mob [id] every 5 ticks until it is given up; [each] changes it before every tick. The outcomes with their ticks. */
	private fun clickAt(id: Int, from: Long = 0, until: Long, each: (Long) -> Unit = {}): List<Pair<Long, Outcome>> {
		val seen = ArrayList<Pair<Long, Outcome>>()
		for (tick in from until until) {
			each(tick)
			if (tick % 5 == 0L) world.hit(id, tick)
			for (result in world.update(tick)) {
				seen += tick to result.outcome
				if (result.outcome == Outcome.IMMUNE) return seen
			}
		}
		return seen
	}

	@Test
	fun `a hit that is taken back says nothing about the mob`() {
		val world = World()
		world.health[1] = 100.0
		world.hit(1, 10)
		world.hits.takeBack(1)
		assertEquals(0, world.hits.on(1))
		assertTrue(world.update(200).isEmpty())
		world.hit(1, 210)
		world.hit(1, 214)
		world.hits.takeBack(1)
		assertEquals(1, world.hits.on(1))
	}

	private companion object {
		const val WINDOW = 6L
	}

	@Test
	fun `the wait for an answer follows the last ones`() {
		assertEquals(MobHits.guess(50), hits.window(50))
		for (id in 1..4) {
			world.health[id] = 100.0
			world.hit(id, tick = id * 100L)
			world.health.remove(id)
			world.update(id * 100L + 7)
		}
		assertEquals(9L, hits.window(50))
		// One whose first hit went past it.
		world.health[5] = 100.0
		world.hit(5, tick = 500)
		world.hit(5, tick = 520)
		world.health.remove(5)
		world.update(528)
		assertEquals(9L, hits.window(50))
		hits.clear()
		assertEquals(MobHits.guess(50), hits.window(50))
	}

	@Test
	fun `a mob that is only out of sight is no kill`() {
		world.health[1] = 100.0
		world.hit(1, tick = 0)
		assertTrue(hits.update(3, WINDOW, inSight = { _, _ -> false }) { null }.isEmpty())
		assertEquals(0, hits.on(1))
		assertFalse(hits.isOneHit("ghoul"))
	}
}

package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.spotfarm.SpotFarmPendingHits.Outcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpotFarmHitsTest {
	/** Mobs alive at the origin unless listed dead. */
	private class World {
		val dead = HashSet<Int>()
		val mobs = SpotFarmPendingHits.Mobs { id, out ->
			if (id in dead) return@Mobs false
			out[0] = id.toDouble()
			out[1] = 70.0
			out[2] = 0.0
			true
		}
	}

	private val window = 300L

	@Test
	fun `a kill after the bot turned away still counts as a one-hit kill`() {
		val hits = SpotFarmPendingHits()
		val world = World()
		hits.click(10, 1_000, 1, "ghoul", "Ghoul")
		assertTrue(hits.sent(10, 1_050, 1, "ghoul", "Ghoul", 1.0, 70.0, 0.0))
		assertTrue(hits.pending(1))
		// The bot turns to mob 2 at once; mob 1's death arrives 200 ms later.
		assertTrue(hits.resolve(1_100, window, world.mobs).isEmpty())
		world.dead += 1
		val out = hits.resolve(1_250, window, world.mobs)
		assertEquals(1, out.size)
		assertEquals(Outcome.KILL, out[0].outcome)
		assertTrue(out[0].firstHitKill)
		assertEquals(1, out[0].hits)
		assertFalse(hits.knows(1))
		assertTrue(hits.resolve(1_300, window, world.mobs).isEmpty(), "a kill is booked once")
	}

	@Test
	fun `a hit that landed on another mob is booked on that mob`() {
		val hits = SpotFarmPendingHits()
		val world = World()
		hits.click(5, 0, 1, "ghoul", "Ghoul")
		// Mob 2 walked into the crosshair: the guard saw it under the crosshair when the click went out.
		assertTrue(hits.sent(5, 50, 2, "ghoul", "Ghoul", 2.0, 70.0, 0.0))
		assertFalse(hits.knows(1))
		assertTrue(hits.knows(2))
		world.dead += 1 // the target died of someone else's hit
		world.dead += 2
		val out = hits.resolve(200, window, world.mobs)
		assertEquals(listOf(2), out.map { it.id })
		assertEquals(Outcome.KILL, out[0].outcome)
	}

	@Test
	fun `a dropped click never counts`() {
		val hits = SpotFarmPendingHits()
		val world = World()
		hits.click(7, 0, 1, "ghoul", "Ghoul")
		val drop = hits.dropped(7, "a player under the crosshair")
		assertEquals(Outcome.DROPPED, drop?.outcome)
		assertEquals("a player under the crosshair", drop?.why)
		assertFalse(hits.knows(1))
		world.dead += 1
		assertTrue(hits.resolve(100, window, world.mobs).isEmpty(), "a death without a sent hit is not ours")
		assertNull(hits.dropped(7, "again"), "a click resolves once")
	}

	@Test
	fun `a click the guard never saw is dropped after the timeout`() {
		val hits = SpotFarmPendingHits()
		val world = World()
		hits.click(3, 0, 4, "ghoul", "Ghoul")
		assertTrue(hits.resolve(SpotFarmPendingHits.QUEUE_TIMEOUT_MS, window, world.mobs).isEmpty())
		val out = hits.resolve(SpotFarmPendingHits.QUEUE_TIMEOUT_MS + 1, window, world.mobs)
		assertEquals(Outcome.DROPPED, out.single().outcome)
		assertEquals(4, out.single().id)
		assertEquals(0, hits.queuedClicks)
		assertFalse(hits.sent(3, 500, 4, "ghoul", "Ghoul", 0.0, 0.0, 0.0), "a late guard answer finds no click")
	}

	@Test
	fun `a survivor resolves its first hit once and every follow-up hit`() {
		val hits = SpotFarmPendingHits()
		val world = World()
		hits.click(1, 0, 1, "golden", "Golden")
		hits.sent(1, 0, 1, "golden", "Golden", 1.0, 70.0, 0.0)
		val first = hits.resolve(window + 1, window, world.mobs)
		assertEquals(listOf(Outcome.FIRST_SURVIVED, Outcome.SURVIVED), first.map { it.outcome })
		assertFalse(hits.pending(1))
		hits.click(20, 1_000, 1, "golden", "Golden")
		hits.sent(20, 1_000, 1, "golden", "Golden", 1.0, 70.0, 0.0)
		assertTrue(hits.pending(1))
		assertEquals(listOf(Outcome.SURVIVED), hits.resolve(1_000 + window + 1, window, world.mobs).map { it.outcome })
		world.dead += 1
		val kill = hits.resolve(1_500, window, world.mobs).single()
		assertEquals(Outcome.KILL, kill.outcome)
		assertFalse(kill.firstHitKill, "it outlived the first hit")
		assertEquals(2, kill.hits)
	}

	@Test
	fun `a death long after our last hit is not ours`() {
		val hits = SpotFarmPendingHits()
		val world = World()
		hits.click(1, 0, 1, "ghoul", "Ghoul")
		hits.sent(1, 0, 1, "ghoul", "Ghoul", 1.0, 70.0, 0.0)
		hits.resolve(window + 1, window, world.mobs)
		hits.resolve(SpotFarmPendingHits.CREDIT_MS + 1, window, world.mobs)
		assertFalse(hits.knows(1))
		world.dead += 1
		assertTrue(hits.resolve(SpotFarmPendingHits.CREDIT_MS + 100, window, world.mobs).isEmpty())
	}

	@Test
	fun `a mob hit again after the credit time keeps its hits and gets no second first hit`() {
		val hits = SpotFarmPendingHits()
		val world = World()
		hits.click(1, 0, 1, "golden", "Golden")
		hits.sent(1, 0, 1, "golden", "Golden", 1.0, 70.0, 0.0)
		hits.click(2, 100, 1, "golden", "Golden")
		hits.sent(2, 100, 1, "golden", "Golden", 1.0, 70.0, 0.0)
		val first = hits.resolve(window + 200, window, world.mobs)
		assertEquals(listOf(Outcome.FIRST_SURVIVED, Outcome.SURVIVED), first.map { it.outcome })
		hits.resolve(SpotFarmPendingHits.CREDIT_MS + 200, window, world.mobs)
		assertFalse(hits.knows(1))
		// The bot comes back to the mob much later; it dies of the next hit.
		hits.click(3, 10_000, 1, "golden", "Golden")
		hits.sent(3, 10_000, 1, "golden", "Golden", 1.0, 70.0, 0.0)
		world.dead += 1
		val kill = hits.resolve(10_100, window, world.mobs).single()
		assertEquals(Outcome.KILL, kill.outcome)
		assertFalse(kill.firstHitKill, "the mob survived our first hit long ago")
		assertEquals(3, kill.hits)
	}

	@Test
	fun `the window scales with the ping and the frame time within its bounds`() {
		assertEquals(SpotFarmPendingHits.MIN_WINDOW_MS, SpotFarmPendingHits.windowMs(0))
		assertEquals(350L, SpotFarmPendingHits.windowMs(100))
		assertEquals(390L, SpotFarmPendingHits.windowMs(100, frameMs = 20))
		assertEquals(SpotFarmPendingHits.MAX_WINDOW_MS, SpotFarmPendingHits.windowMs(50, frameMs = 1_000))
		assertEquals(SpotFarmPendingHits.MAX_WINDOW_MS, SpotFarmPendingHits.windowMs(5_000))
	}

	@Test
	fun `a rule turns multi-hit after survivals and back after clean kills`() {
		val oneHit = SpotFarmOneHit(survivalsToMulti = 2, killsToOneHit = 3, window = 6)
		assertTrue(oneHit.isOneHit("golden"), "unknown rules start as one-hit")
		assertFalse(oneHit.record("golden", oneHitKill = false))
		assertTrue(oneHit.isOneHit("golden"), "one survival is not enough")
		assertTrue(oneHit.record("golden", oneHitKill = false))
		assertFalse(oneHit.isOneHit("golden"))
		assertTrue(oneHit.isOneHit("ghoul"), "rules are separate")
		oneHit.record("golden", true)
		oneHit.record("golden", true)
		oneHit.record("golden", false)
		assertFalse(oneHit.isOneHit("golden"), "a survival breaks the streak")
		oneHit.record("golden", true)
		oneHit.record("golden", true)
		assertTrue(oneHit.record("golden", true))
		assertTrue(oneHit.isOneHit("golden"))
		oneHit.clear()
		assertTrue(oneHit.isOneHit("golden"))
	}

	@Test
	fun `old survivals roll out of the window`() {
		val oneHit = SpotFarmOneHit(survivalsToMulti = 2, killsToOneHit = 3, window = 4)
		oneHit.record("ghoul", false)
		repeat(4) { oneHit.record("ghoul", true) }
		oneHit.record("ghoul", false)
		assertTrue(oneHit.isOneHit("ghoul"), "the first survival left the window")
	}

	@Test
	fun `cleave claims matching neighbours within its radius while the zone lasts`() {
		val cleave = SpotFarmCleave(radius = 4.0)
		cleave.onHit(targetId = 1, x = 0.0, y = 70.0, z = 0.0, nowMs = 1_000, windowMs = 500)
		assertTrue(cleave.claims(2, 3.0, 70.0, 2.0, 1_200))
		assertFalse(cleave.claims(3, 5.0, 70.0, 0.0, 1_200), "outside the radius")
		assertFalse(cleave.claims(1, 0.0, 70.0, 0.0, 1_200), "the target itself is booked through its hit")
		assertFalse(cleave.claims(2, 3.0, 70.0, 2.0, 1_501), "the zone ran out")
		cleave.prune(1_501)
		assertEquals(0, cleave.size)
	}

	@Test
	fun `cleave neighbours are never contested while the zone lasts`() {
		val cleave = SpotFarmCleave(radius = 4.0)
		val contest = SpotFarmContest()
		cleave.onHit(1, 0.0, 70.0, 0.0, 1_000, 800)
		// Mob 2 beside our target is hurt by our Cleave while another player swings at it from close by.
		val player = listOf(SpotFarmContest.PlayerView(distance = 2.0, facingDegrees = 5.0, swinging = true))
		val ours = cleave.claims(2, 2.0, 70.0, 0.0, 1_100)
		assertTrue(ours)
		assertFalse(contest.observe(2, 1_100, hurtNow = true, msSinceOurHit = Long.MAX_VALUE, players = player, ours = ours))
		// The same sample outside every zone is another player's fight.
		val far = cleave.claims(3, 9.0, 70.0, 0.0, 1_100)
		assertFalse(far)
		assertTrue(contest.observe(3, 1_100, hurtNow = true, msSinceOurHit = Long.MAX_VALUE, players = player, ours = far))
		// Once the zone ran out, mob 2 counts like any other mob again.
		assertTrue(contest.observe(2, 1_900, hurtNow = true, msSinceOurHit = Long.MAX_VALUE, players = player, ours = cleave.claims(2, 2.0, 70.0, 0.0, 1_900)))
	}

	@Test
	fun `the cleave bonus grows with neighbours up to a cap`() {
		assertEquals(0.0, SpotFarmCleave.bonus(0))
		assertEquals(SpotFarmCleave.BONUS_PER_NEIGHBOUR * 2, SpotFarmCleave.bonus(2))
		assertEquals(SpotFarmCleave.bonus(SpotFarmCleave.MAX_BONUS_NEIGHBOURS), SpotFarmCleave.bonus(10))
	}
}

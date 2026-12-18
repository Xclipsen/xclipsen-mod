package de.xclipsen.ircbridge.spotfarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpotFarmTargetingTest {
	private fun mob(
		id: Int,
		priority: Int = 5,
		distance: Double = 5.0,
		health: Double? = null,
		inArea: Boolean = true,
		inChase: Boolean = inArea,
		contested: Boolean = false,
		travel: Double? = null,
		neighbours: Int = 0,
		pending: Boolean = false,
	) = SpotFarmCandidate(id, "Mob $id", priority, 0.0, 0.0, 0.0, distance, health, inArea, inChase, contested, travel, neighbours, pending)

	private fun choose(
		vararg mobs: SpotFarmCandidate, current: Int? = null, skipContested: Boolean = true, blacklisted: Set<Int> = emptySet(), chain: Int? = null,
	) = SpotFarmTargeting.choose(mobs.toList(), current, skipContested, { it in blacklisted }, chain)

	@Test
	fun `the walking time beats the straight line`() {
		// Mob 1 is nearer in a straight line but behind a wall; mob 2 is a short walk.
		assertEquals(2, choose(mob(1, distance = 3.0, travel = 14.0), mob(2, distance = 6.0, travel = 3.0))?.candidate?.id)
	}

	@Test
	fun `a pending hit keeps a mob from being chosen again until its answer`() {
		assertEquals(2, choose(mob(1, distance = 2.0, pending = true), mob(2, distance = 8.0))?.candidate?.id)
		assertNull(choose(mob(1, pending = true)))
		assertEquals(1, choose(mob(1, pending = true), current = 1)?.candidate?.id, "the current target is not dropped for it")
	}

	@Test
	fun `cleave neighbours earn a bonus`() {
		assertEquals(2, choose(mob(1, distance = 4.0), mob(2, distance = 6.0, neighbours = 2))?.candidate?.id)
	}

	@Test
	fun `the chain's first mob is taken while it is eligible and of the top priority`() {
		assertEquals(3, choose(mob(1, distance = 2.0), mob(3, distance = 7.0), chain = 3)?.candidate?.id)
		assertEquals(2, choose(mob(2, priority = 9, distance = 9.0), mob(3, distance = 7.0), chain = 3)?.candidate?.id, "priority first")
		assertEquals(1, choose(mob(1, distance = 2.0), mob(3, distance = 7.0, contested = true), chain = 3)?.candidate?.id, "an excluded chain head")
		assertTrue(choose(mob(3, distance = 7.0), chain = 3)!!.why.contains("chain"))
	}

	@Test
	fun `priority outweighs distance`() {
		assertEquals(2, choose(mob(1, priority = 5, distance = 2.0), mob(2, priority = 8, distance = 12.0))?.candidate?.id)
	}

	@Test
	fun `the nearer mob wins at equal priority`() {
		assertEquals(2, choose(mob(1, distance = 6.0), mob(2, distance = 3.0))?.candidate?.id)
	}

	@Test
	fun `low health breaks a near tie`() {
		val choice = choose(mob(1, distance = 3.0, health = 1.0), mob(2, distance = 4.0, health = 0.1))
		assertEquals(2, choice?.candidate?.id)
		assertTrue(choice!!.why.contains("10% health"))
	}

	@Test
	fun `the current target is finished before a better mob`() {
		val choice = choose(mob(1, priority = 5, distance = 6.0), mob(2, priority = 9, distance = 1.0), current = 1)
		assertEquals(1, choice?.candidate?.id)
		assertEquals("finishing the current kill", choice?.why)
	}

	@Test
	fun `the current target may step out of the area within the chase margin`() {
		val stepped = mob(1, inArea = false, inChase = true)
		assertEquals(1, choose(stepped, current = 1)?.candidate?.id)
		assertNull(choose(stepped), "a new target must stand inside the area")
	}

	@Test
	fun `a current target that left the chase area is dropped`() {
		assertEquals(2, choose(mob(1, inArea = false, inChase = false), mob(2, distance = 9.0), current = 1)?.candidate?.id)
	}

	@Test
	fun `contested mobs are skipped when the option is on, the current target too`() {
		assertNull(choose(mob(1, contested = true)))
		assertEquals(1, choose(mob(1, contested = true), skipContested = false)?.candidate?.id)
		assertEquals(2, choose(mob(1, contested = true), mob(2, distance = 9.0), current = 1)?.candidate?.id)
	}

	@Test
	fun `blacklisted mobs are skipped, the current target too`() {
		assertEquals(2, choose(mob(1, distance = 1.0), mob(2, distance = 9.0), current = 1, blacklisted = setOf(1))?.candidate?.id)
	}

	@Test
	fun `exclusion explains why a mob cannot be chosen`() {
		assertEquals("blacklisted after failed attempts", SpotFarmTargeting.exclusion(mob(1), null, blacklisted = true, skipContested = true))
		assertEquals("another player is fighting it", SpotFarmTargeting.exclusion(mob(1, contested = true), 1, blacklisted = false, skipContested = true))
		assertEquals("outside the farm area", SpotFarmTargeting.exclusion(mob(1, inArea = false), null, blacklisted = false, skipContested = true))
		assertNull(SpotFarmTargeting.exclusion(mob(1), null, blacklisted = false, skipContested = true))
	}

	@Test
	fun `three failures within the window blacklist a mob for a while`() {
		val blacklist = SpotFarmBlacklist(maxFailures = 3, windowMs = 20_000L, blacklistMs = 30_000L)
		assertFalse(blacklist.fail(7, 0L))
		assertFalse(blacklist.fail(7, 1_000L))
		assertTrue(blacklist.fail(7, 2_000L))
		assertTrue(blacklist.isBlacklisted(7, 2_001L))
		assertEquals(1, blacklist.size(3_000L))
		assertFalse(blacklist.isBlacklisted(7, 32_000L))
		assertFalse(blacklist.isBlacklisted(8, 3_000L))
		assertEquals(0, blacklist.size(40_000L))
	}

	@Test
	fun `failures outside the window start over`() {
		val blacklist = SpotFarmBlacklist(maxFailures = 3, windowMs = 20_000L, blacklistMs = 30_000L)
		assertFalse(blacklist.fail(7, 0L))
		assertFalse(blacklist.fail(7, 1_000L))
		assertFalse(blacklist.fail(7, 25_000L), "the first two failures are older than the window")
		assertFalse(blacklist.fail(7, 26_000L))
		assertTrue(blacklist.fail(7, 27_000L))
		blacklist.clear()
		assertFalse(blacklist.isBlacklisted(7, 28_000L))
	}

	@Test
	fun `a player swinging at the mob up close is evidence`() {
		val swinging = SpotFarmContest.PlayerView(distance = 4.0, facingDegrees = 15.0, swinging = true)
		assertTrue(SpotFarmContest.evidence(hurtNow = false, msSinceOurHit = Long.MAX_VALUE, players = listOf(swinging)))
		assertFalse(SpotFarmContest.evidence(false, Long.MAX_VALUE, listOf(swinging.copy(facingDegrees = 90.0))), "swinging elsewhere")
		assertFalse(SpotFarmContest.evidence(false, Long.MAX_VALUE, listOf(swinging.copy(distance = 7.0))), "too far to hit")
	}

	@Test
	fun `damage that is not ours with a player nearby is evidence`() {
		val nearby = SpotFarmContest.PlayerView(distance = 6.0, facingDegrees = 90.0, swinging = false)
		assertTrue(SpotFarmContest.evidence(hurtNow = true, msSinceOurHit = 2_000L, players = listOf(nearby)))
		assertFalse(SpotFarmContest.evidence(hurtNow = true, msSinceOurHit = 200L, players = listOf(nearby)), "our own hit")
		assertFalse(SpotFarmContest.evidence(hurtNow = true, msSinceOurHit = 2_000L, players = emptyList()), "no player around: fire, fall")
		assertFalse(SpotFarmContest.evidence(hurtNow = true, msSinceOurHit = 2_000L, players = listOf(nearby.copy(distance = 12.0))))
	}

	@Test
	fun `a player standing right at the mob facing it is evidence`() {
		val close = SpotFarmContest.PlayerView(distance = 2.5, facingDegrees = 10.0, swinging = false)
		assertTrue(SpotFarmContest.evidence(false, Long.MAX_VALUE, listOf(close)))
		assertFalse(SpotFarmContest.evidence(false, Long.MAX_VALUE, listOf(close.copy(facingDegrees = 45.0))), "only passing by")
		assertFalse(SpotFarmContest.evidence(false, Long.MAX_VALUE, listOf(close.copy(distance = 4.5))))
	}

	@Test
	fun `a contested mob stays contested for a few seconds after the last evidence`() {
		val contest = SpotFarmContest()
		val swinging = SpotFarmContest.PlayerView(2.0, 5.0, swinging = true)
		assertTrue(contest.observe(1, 0L, hurtNow = false, msSinceOurHit = Long.MAX_VALUE, players = listOf(swinging)))
		assertTrue(contest.observe(1, 1_000L, hurtNow = false, msSinceOurHit = Long.MAX_VALUE, players = emptyList()))
		assertTrue(contest.isContested(1, SpotFarmContest.MEMORY_MS))
		assertFalse(contest.isContested(1, SpotFarmContest.MEMORY_MS + 1))
		assertFalse(contest.isContested(2, 0L))
		contest.observe(3, 0L, false, Long.MAX_VALUE, listOf(swinging))
		contest.prune(10_000L)
		assertFalse(contest.isContested(3, 0L), "pruned evidence is gone")
	}

	@Test
	fun `scores weigh priority, distance and health`() {
		assertEquals(5 * SpotFarmTargeting.PRIORITY_WEIGHT - 4.0, SpotFarmTargeting.score(mob(1, distance = 4.0)))
		assertEquals(5 * SpotFarmTargeting.PRIORITY_WEIGHT - 4.0, SpotFarmTargeting.score(mob(1, distance = 4.0, health = 0.6)))
		assertEquals(5 * SpotFarmTargeting.PRIORITY_WEIGHT - 4.0 + SpotFarmTargeting.LOW_HEALTH_BONUS, SpotFarmTargeting.score(mob(1, distance = 4.0, health = 0.0)))
		assertNotNull(choose(mob(1)))
	}
}

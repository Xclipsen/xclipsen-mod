package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.mobkill.MobContest.PlayerView
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MobTargetingTest {
	private fun mob(id: Int, way: Double? = 10.0, distance: Double = way ?: 10.0, priority: Int = 5, attacks: Boolean = false, group: Int = 1) =
		MobCandidate(id, priority, attacks, distance, way, group)

	private fun choose(vararg mobs: MobCandidate, current: Int? = null) = MobTargeting.choose(mobs.toList(), current)?.id

	@Test
	fun `the one reached first goes first, whatever the straight distance`() {
		assertNull(choose())
		// Mob 1 stands right behind a wall.
		assertEquals(2, choose(mob(1, way = 30.0, distance = 3.0), mob(2, way = 12.0, distance = 11.0)))
		assertEquals(1, choose(mob(1, way = null, distance = 6.0), mob(2, way = null, distance = 9.0)), "the nearer one when no way is known")
		assertEquals(2, choose(mob(1, way = null, distance = 2.0), mob(2, way = 40.0)), "a known way beats none")
	}

	@Test
	fun `the priority goes before the way`() {
		assertEquals(2, choose(mob(1, way = 2.0), mob(2, way = 60.0, priority = 6)))
		assertEquals(2, choose(mob(1, way = 2.0), mob(2, way = null, distance = 70.0, priority = 6)))
		assertEquals(1, choose(mob(1, way = 2.0, priority = 6), mob(2, way = 60.0, priority = 6)))
	}

	@Test
	fun `with a Wither Impact a group is worth a longer way`() {
		assertEquals(2, choose(mob(1, way = 10.0), mob(2, way = 20.0, group = 3)))
		assertEquals(1, choose(mob(1, way = 10.0), mob(2, way = 60.0, group = 3)), "but not any way")
		assertEquals(1, choose(mob(1, way = 10.0), mob(2, way = null, distance = 12.0, group = 6)), "nor one nobody knows")
		assertEquals(1, choose(mob(1, way = 10.0, priority = 6), mob(2, way = 10.0, group = 5)), "the priority goes before it")
	}

	@Test
	fun `whoever attacks comes first of all`() {
		assertEquals(3, choose(mob(1, way = 1.0), mob(2, way = 5.0, priority = 10), mob(3, way = 20.0, priority = 0, attacks = true)))
		assertEquals(4, choose(mob(3, way = 20.0, attacks = true), mob(4, way = 6.0, attacks = true)))
		assertEquals(3, choose(mob(1, way = 1.0), mob(3, way = 20.0, attacks = true), current = 1), "also from the way to another")
	}

	@Test
	fun `the way to a mob is not given up for one that is only a little nearer`() {
		assertEquals(1, choose(mob(1, way = 20.0), mob(2, way = 14.0), current = 1), "nearer, but not by two fifths")
		assertEquals(2, choose(mob(1, way = 20.0), mob(2, way = 11.0), current = 1))
		assertEquals(1, choose(mob(1, way = 6.0), mob(2, way = 1.5), current = 1), "nor for less than five blocks")
		assertEquals(2, choose(mob(1, way = 20.0), mob(2, way = 19.0, priority = 6), current = 1), "a higher priority takes over at once")
		assertEquals(1, choose(mob(1, way = 20.0, priority = 6), mob(2, way = 1.0), current = 1))
		assertEquals(2, choose(mob(2, way = 30.0), mob(3, way = 31.0), current = 1), "the old one is gone")
	}

	@Test
	fun `the search ends once nothing it could still find is chosen`() {
		assertFalse(MobTargeting.isSure(listOf(mob(1, way = null)), reached = 50.0, currentId = null), "no way is known yet")
		assertTrue(MobTargeting.isSure(emptyList(), reached = 0.0, currentId = null))
		assertTrue(MobTargeting.isSure(listOf(mob(1, way = 8.0), mob(2, way = null)), reached = 8.0, currentId = null))
		assertFalse(MobTargeting.isSure(listOf(mob(1, way = 8.0), mob(2, way = null, group = 3)), reached = 8.0, currentId = null), "a group a little farther off is worth more")
		assertTrue(MobTargeting.isSure(listOf(mob(1, way = 8.0), mob(2, way = null, group = 3)), reached = 35.0, currentId = null))
		assertFalse(MobTargeting.isSure(listOf(mob(1, way = 8.0), mob(2, way = null, priority = 6)), reached = 60.0, currentId = null), "only the first rank counts")
		assertTrue(MobTargeting.isSure(listOf(mob(1, way = null), mob(2, way = 9.0, priority = 6)), reached = 9.0, currentId = null))
		assertFalse(MobTargeting.isSure(listOf(mob(1, way = null), mob(2, way = 9.0)), reached = 10.0, currentId = 1), "the current one may be a little farther")
	}

	@Test
	fun `ending the search early never changes the choice`() {
		val random = Random(5)
		var early = 0
		repeat(2_000) {
			val all = (1..random.nextInt(1, 9)).map { id ->
				mob(id, way = random.nextDouble(1.0, 60.0), priority = 5 + random.nextInt(2), attacks = random.nextInt(8) == 0, group = random.nextInt(1, 4))
			}
			val current = random.nextInt(0, 10).takeIf { it > 0 }
			val reached = (1..60).map(Int::toDouble).firstOrNull { far -> MobTargeting.isSure(all.map { it.over(it.way?.takeIf { way -> way <= far }) }, far, current) } ?: return@repeat
			if (all.any { it.way!! > reached }) early++
			assertEquals(MobTargeting.choose(all, current)?.id, MobTargeting.choose(all.map { it.over(it.way!!.coerceAtMost(reached)) }, current)?.id, "stopped at $reached of ${all.map { it.way }}")
		}
		assertTrue(early > 1_000, "it ended early only $early times")
	}

	@Test
	fun `a skipped mob gets another try later`() {
		val skips = MobSkips()
		skips.add(7, tick = 100, ticks = 300, why = "immune")
		assertTrue(skips.has(7, 100) && skips.has(7, 399))
		assertFalse(skips.has(7, 400))
		assertFalse(skips.has(8, 100))
		assertEquals("7 immune 200t", skips.describe(200))
		assertEquals("-", skips.describe(400))
		skips.add(8, tick = 100, ticks = 50, why = "no way")
		skips.prune(200)
		assertTrue(skips.has(7, 200))
		assertFalse(skips.has(8, 120), "pruned")
		skips.remove(7)
		assertFalse(skips.has(7, 200))
		skips.add(9, 0, 50, "no way")
		skips.clear()
		assertFalse(skips.has(9, 0))
	}

	@Test
	fun `another player who swings at the mob is at it`() {
		assertTrue(MobContest.isFought(hurt = false, players = listOf(PlayerView(4.0, 15.0, swinging = true))))
		assertFalse(MobContest.isFought(false, listOf(PlayerView(4.0, 90.0, swinging = true))), "at something else")
		assertFalse(MobContest.isFought(false, listOf(PlayerView(7.0, 15.0, swinging = true))), "too far to hit it")
	}

	@Test
	fun `damage with another player near counts, and one who stands right before it`() {
		assertTrue(MobContest.isFought(hurt = true, players = listOf(PlayerView(7.0, 90.0, swinging = false))))
		assertFalse(MobContest.isFought(true, listOf(PlayerView(12.0, 0.0, swinging = false))))
		assertFalse(MobContest.isFought(true, emptyList()), "fire or a fall")
		assertTrue(MobContest.isFought(false, listOf(PlayerView(2.5, 10.0, swinging = false))))
		assertFalse(MobContest.isFought(false, listOf(PlayerView(2.5, 45.0, swinging = false))), "only passing by")
	}

	@Test
	fun `a fought mob is left alone for a while, but not for damage of ours`() {
		val contest = MobContest()
		val swinging = listOf(PlayerView(2.0, 5.0, swinging = true))
		contest.observe(1, tick = 0, hurt = true, ours = true, players = swinging)
		assertFalse(contest.has(1, 0))
		contest.observe(1, tick = 10, hurt = false, ours = false, players = swinging)
		contest.observe(1, tick = 20, hurt = false, ours = false, players = emptyList())
		assertTrue(contest.has(1, 10 + MobContest.MEMORY_TICKS))
		assertFalse(contest.has(1, 11 + MobContest.MEMORY_TICKS))
		assertFalse(contest.has(2, 10))
		contest.observe(3, tick = 0, hurt = false, ours = false, players = swinging)
		contest.prune(1 + MobContest.MEMORY_TICKS)
		assertFalse(contest.has(3, 0))
		assertTrue(contest.has(1, 20))
		contest.clear()
		assertFalse(contest.has(1, 20))
	}
}

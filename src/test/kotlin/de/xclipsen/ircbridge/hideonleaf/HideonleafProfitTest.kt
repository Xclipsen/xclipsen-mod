package de.xclipsen.ircbridge.hideonleaf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafProfitTest {
	private val minute = 60_000L
	private val hour = 3_600_000L

	// ── Chat parsing ───────────────────────────────────────────────────

	@Test
	fun `caught lines give their shard count`() {
		assertEquals(3, HideonleafProfitChat.caughtShards("You caught x3 Hideonleaf Shards!"))
		assertEquals(1, HideonleafProfitChat.caughtShards("You caught x1 Hideonleaf Shard!"))
		assertEquals(1, HideonleafProfitChat.caughtShards("You caught a Hideonleaf Shard!"))
		assertEquals(1, HideonleafProfitChat.caughtShards("You caught an Hideonleaf Shard!"))
		assertEquals(12, HideonleafProfitChat.caughtShards("You caught x12 Hideonleaf Shards"))
	}

	@Test
	fun `caught lines with formatting codes and extra spaces still parse`() {
		assertEquals(2, HideonleafProfitChat.caughtShards("§aYou caught §bx2 §9Hideonleaf Shards§a!"))
		assertEquals(4, HideonleafProfitChat.caughtShards("  You  caught x4   Hideonleaf Shards! "))
	}

	@Test
	fun `other lines are not shards`() {
		assertNull(HideonleafProfitChat.caughtShards("You caught x3 Hideonring Shards!"))
		assertNull(HideonleafProfitChat.caughtShards("Hideonleaf lost the fight..."))
		assertNull(HideonleafProfitChat.caughtShards("[MVP+] Someone: You caught x3 Hideonleaf Shards!"))
		assertNull(HideonleafProfitChat.caughtShards("You caught x0 Hideonleaf Shards!"))
	}

	@Test
	fun `hunting xp is read from the action bar`() {
		val gain = assertNotNull(HideonleafProfitChat.huntingXp("§c1,523/1,523❤     §3+851.2 Hunting (58.72%)     §b812/812✎ Mana"))
		assertEquals(851.2, gain.xp, 1e-9)
		assertEquals("+851.2 Hunting (58.72%)", gain.key)
		assertEquals(1_250.0, assertNotNull(HideonleafProfitChat.huntingXp("+1,250 Hunting (12,000/50,000)")).xp, 1e-9)
		assertNull(HideonleafProfitChat.huntingXp("+851.2 Foraging (58.72%)"))
		assertNull(HideonleafProfitChat.huntingXp("1,523/1,523❤     812/812✎ Mana"))
	}

	// ── Session clock ──────────────────────────────────────────────────

	@Test
	fun `stopped time does not count`() {
		val session = HideonleafProfitSession()
		session.start(0L)
		session.stop(10 * minute)
		assertEquals(10 * minute, session.sessionActiveMs(70 * minute))
		session.start(70 * minute)
		assertEquals(15 * minute, session.sessionActiveMs(75 * minute))
		assertEquals(5 * minute, session.currentRunMs(75 * minute))
		assertEquals(2L, session.session.runs)
	}

	@Test
	fun `rates use running time only`() {
		val session = HideonleafProfitSession()
		session.start(0L)
		session.onShards(30, 10 * minute)
		session.stop(30 * minute)
		session.start(90 * minute)
		session.onShards(30, 100 * minute)
		val activeMs = session.sessionActiveMs(120 * minute)
		assertEquals(hour, activeMs)
		assertEquals(60.0, assertNotNull(HideonleafProfitMath.perHour(session.session.shards.toDouble(), activeMs)), 1e-9)
	}

	@Test
	fun `events count while running and shortly after a stop only`() {
		val session = HideonleafProfitSession()
		assertFalse(session.onShards(3, 1_000L))
		assertFalse(session.onKill(1_000L))
		session.start(2_000L)
		assertTrue(session.onKill(3_000L))
		session.stop(4_000L)
		assertTrue(session.onShards(3, 4_000L + HideonleafProfitSession.LATE_GRACE_MS))
		assertFalse(session.onShards(3, 4_001L + HideonleafProfitSession.LATE_GRACE_MS))
		assertFalse(session.onHit(5_000L + HideonleafProfitSession.LATE_GRACE_MS))
		assertEquals(3L, session.session.shards)
		assertEquals(1L, session.session.kills)
	}

	@Test
	fun `a repeated action bar gain counts once`() {
		val session = HideonleafProfitSession()
		session.start(0L)
		val first = HideonleafProfitChat.HuntingXp(851.2, "+851.2 Hunting (58.72%)")
		assertTrue(session.onHuntingXp(first, 1_000L))
		assertFalse(session.onHuntingXp(first, 2_000L))
		assertFalse(session.onHuntingXp(first, 3_000L))
		assertTrue(session.onHuntingXp(HideonleafProfitChat.HuntingXp(851.2, "+851.2 Hunting (59.10%)"), 9_000L))
		assertEquals(1_702.4, session.session.huntingXp, 1e-9)
	}

	@Test
	fun `checkpoints book time once into session and lifetime`() {
		val lifetime = HideonleafProfitTotals().also {
			it.activeMs = hour
			it.shards = 100
		}
		val session = HideonleafProfitSession(lifetime)
		session.start(0L)
		session.onShards(2, minute)
		session.checkpoint(10 * minute)
		session.checkpoint(10 * minute)
		assertEquals(10 * minute, session.session.activeMs)
		assertEquals(hour + 10 * minute, session.lifetime.activeMs)
		assertEquals(hour + 15 * minute, session.lifetimeActiveMs(15 * minute))
		assertEquals(15 * minute, session.sessionActiveMs(15 * minute))
		session.stop(20 * minute)
		assertEquals(hour + 20 * minute, session.lifetime.activeMs)
		assertEquals(102L, session.lifetime.shards)
	}

	@Test
	fun `a session reset keeps the lifetime and a running run`() {
		val session = HideonleafProfitSession()
		session.start(0L)
		session.onShards(5, minute)
		session.resetSession(10 * minute)
		assertEquals(0L, session.session.shards)
		assertEquals(1L, session.session.runs)
		assertEquals(5L, session.lifetime.shards)
		assertEquals(5 * minute, session.sessionActiveMs(15 * minute))
		assertEquals(15 * minute, session.lifetimeActiveMs(15 * minute))
	}

	@Test
	fun `a broken lifetime is sanitized`() {
		val broken = HideonleafProfitTotals().also {
			it.shards = -4
			it.huntingXp = Double.NaN
			it.activeMs = -1
		}
		val session = HideonleafProfitSession(broken)
		assertEquals(0L, session.lifetime.shards)
		assertEquals(0.0, session.lifetime.huntingXp)
		assertEquals(0L, session.lifetime.activeMs)
	}

	// ── Maths and formatting ───────────────────────────────────────────

	@Test
	fun `no rate during the first minute`() {
		assertNull(HideonleafProfitMath.perHour(5.0, HideonleafProfitMath.MIN_RATE_MS - 1))
		assertEquals(300.0, assertNotNull(HideonleafProfitMath.perHour(5.0, HideonleafProfitMath.MIN_RATE_MS)), 1e-9)
		assertEquals(2.5, assertNotNull(HideonleafProfitMath.perKill(10.0, 4)), 1e-9)
		assertNull(HideonleafProfitMath.perKill(10.0, 0))
	}

	@Test
	fun `compact numbers`() {
		assertEquals("0", HideonleafProfitMath.compact(0.0))
		assertEquals("412", HideonleafProfitMath.compact(412.4))
		assertEquals("1.0K", HideonleafProfitMath.compact(999.7))
		assertEquals("36.6K", HideonleafProfitMath.compact(36_610.0))
		assertEquals("1.00M", HideonleafProfitMath.compact(999_960.0))
		assertEquals("5.12M", HideonleafProfitMath.compact(5_121_536.0))
		assertEquals("1.25B", HideonleafProfitMath.compact(1_250_000_000.0))
		assertEquals("-2.0K", HideonleafProfitMath.compact(-2_000.0))
		assertEquals("?", HideonleafProfitMath.compact(Double.NaN))
	}

	@Test
	fun `durations`() {
		assertEquals("42s", HideonleafProfitMath.duration(42_000L))
		assertEquals("18m 42s", HideonleafProfitMath.duration(18 * minute + 42_000L))
		assertEquals("3h 05m", HideonleafProfitMath.duration(3 * hour + 5 * minute + 59_000L))
		assertEquals("0s", HideonleafProfitMath.duration(-5L))
	}
}

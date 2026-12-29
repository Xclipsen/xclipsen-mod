package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WarpLimits.Kind
import de.xclipsen.ircbridge.automation.travel.WarpLimits.Situation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** When a bot may send a `/warp` ([WarpLimits]): each rule holds it back on its own. */
class WarpLimitsTest {
	private val now = FakeWarpWorld.START_MS
	private val limits = WarpLimits()

	private fun blocker(at: Long = now, kind: Kind = Kind.TRIP, situation: Situation = Situation(), heldMs: Long = 0L) = limits.blocker(at, kind, heldMs) { situation }

	private val quotaKinds = Kind.entries - Kind.ISLAND

	@Test
	fun `nothing sent and nothing going on lets it go`() {
		for (kind in Kind.entries) assertNull(blocker(kind = kind))
	}

	@Test
	fun `what the player does holds back every kind`() {
		val busy = listOf(
			Situation(screenOpen = true), Situation(itemOnCursor = true), Situation(riding = true), Situation(hostileNear = true),
			Situation(lastFightMs = now - 7_999), Situation(lastCommandMs = now - 999),
		)
		for (kind in Kind.entries) for (situation in busy) assertNotNull(blocker(kind = kind, situation = situation))
		assertNull(blocker(situation = Situation(lastFightMs = now - 8_000, lastCommandMs = now - 1_000)))
	}

	@Test
	fun `5 seconds after any warp, but not for the same command once more`() {
		limits.onWarpCommand(now)
		assertNotNull(blocker(now + 4_999))
		assertNotNull(blocker(now + 4_999, Kind.STUCK))
		assertNull(blocker(now + 3_000, Kind.RETRY))
		assertNull(blocker(now + 5_000))
	}

	@Test
	fun `a second and a half after the answer that there is no such warp`() {
		limits.onBotSent(now)
		limits.onNoWarp(now + 300)
		for (kind in listOf(Kind.TRIP, Kind.STUCK, Kind.ISLAND)) {
			assertEquals("the gap after the last warp", blocker(now + 1_799, kind))
			assertNull(blocker(now + 1_800, kind))
		}
		// A late answer does not make the gap longer.
		limits.onNoWarp(now + 4_900)
		assertNull(blocker(now + 5_000))
	}

	@Test
	fun `30 seconds after a trip warp, but not for a stuck player`() {
		limits.onTripWarp(now)
		assertNotNull(blocker(now + 29_999))
		assertNull(blocker(now + 29_999, Kind.STUCK))
		assertNull(blocker(now + 30_000))
	}

	@Test
	fun `4 in 5 minutes`() {
		for (index in 0 until 4) {
			assertNull(blocker(now + index * 40_000L))
			limits.onBotSent(now + index * 40_000L)
		}
		for (kind in quotaKinds) assertEquals("4 warps in 5 minutes", blocker(now + 299_999, kind))
		assertEquals(1L, limits.waitMs(now + 299_999, Kind.STUCK))
		assertNull(blocker(now + 300_000))
	}

	@Test
	fun `20 in an hour`() {
		val gap = 100_000L
		for (index in 0 until 20) {
			assertNull(blocker(now + index * gap))
			limits.onBotSent(now + index * gap)
		}
		for (kind in quotaKinds) assertEquals("20 warps in an hour", blocker(now + 3_599_999, kind))
		assertNull(blocker(now + 3_600_000))
	}

	@Test
	fun `the way to another island waits for the gap, not for the numbers`() {
		for (index in 0 until 20) limits.onBotSent(now + index * 5_000L)
		val last = now + 95_000
		assertNotNull(blocker(last + 4_999, Kind.ISLAND))
		assertNull(blocker(last + 5_000, Kind.ISLAND))
		assertEquals(0L, limits.waitMs(last + 5_000, Kind.ISLAND))
		assertNotNull(blocker(last + 5_000, Kind.STUCK))
	}

	@Test
	fun `a mob that only stands there holds back the way to another island for 10 seconds, a fight for good`() {
		val near = Situation(hostileNear = true)
		assertNotNull(blocker(kind = Kind.ISLAND, situation = near, heldMs = 9_999))
		assertNull(blocker(kind = Kind.ISLAND, situation = near, heldMs = 10_000))
		assertNotNull(blocker(kind = Kind.TRIP, situation = near, heldMs = 10_000))
		assertEquals("a fight", blocker(kind = Kind.ISLAND, situation = Situation(hostileNear = true, lastFightMs = now), heldMs = 50_000))
	}

	@Test
	fun `a minute after a refusal`() {
		limits.pause(now)
		for (kind in Kind.entries) assertNotNull(blocker(now + 59_999, kind))
		assertNull(blocker(now + 60_000))
	}

	@Test
	fun `a mob's name tag shows its health, an NPC's does not`() {
		for (tag in listOf("[Lv50] Goblin 200/200❤", "[Lv100] Glacite Walker 888/888❤")) assertTrue(WarpLimits.isMobTag(tag), tag)
		for (tag in listOf(null, "", "Fetchur", "CLICK", "[Lv100] Player's Mole")) assertFalse(WarpLimits.isMobTag(tag), "$tag")
	}
}

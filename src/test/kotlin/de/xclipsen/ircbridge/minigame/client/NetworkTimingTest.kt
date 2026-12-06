package de.xclipsen.ircbridge.minigame.client

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkTimingTest {
	@Test
	fun backoffDoublesFromOneSecondUpToThirtySeconds() {
		val backoff = ReconnectBackoff(jitter = 0.0)
		val delays = List(8) { backoff.nextDelayMillis() }
		assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L, 30_000L), delays)
		assertEquals(8, backoff.failures)
		backoff.reset()
		assertEquals(1_000L, backoff.nextDelayMillis())
	}

	@Test
	fun backoffJitterStaysInBounds() {
		val backoff = ReconnectBackoff(jitter = 0.2, random = Random(7))
		repeat(200) {
			backoff.reset()
			val first = backoff.nextDelayMillis()
			assertTrue(first in 800L..1_200L, "first delay $first")
		}
		repeat(100) { assertTrue(backoff.nextDelayMillis() in 1L..30_000L) }
	}

	@Test
	fun backoffNeverOverflowsAfterManyFailures() {
		val backoff = ReconnectBackoff(jitter = 0.0)
		repeat(500) { backoff.nextDelayMillis() }
		assertEquals(30_000L, backoff.nextDelayMillis())
	}

	@Test
	fun clockUsesTheMidpointOfAnExchange() {
		var local = 10_000L
		val clock = ServerClock { local }
		assertFalse(clock.hasSamples())
		// Sent at 1000, answered at 1200: the server's 50_100 belongs to local 1100.
		clock.recordExchange(serverTime = 50_100L, sentAtMillis = 1_000L, receivedAtMillis = 1_200L)
		assertTrue(clock.hasSamples())
		assertEquals(49_000L, clock.offsetMillis())
		assertEquals(1_000L, clock.toLocal(50_000L))
		local = 2_000L
		assertEquals(51_000L, clock.serverNow())
	}

	@Test
	fun clockSmoothsSmallDriftAndReanchorsOnJumps() {
		val clock = ServerClock { 0L }
		clock.recordExchange(10_000L, 0L, 0L)
		clock.recordExchange(10_400L, 0L, 0L)
		assertEquals(10_100L, clock.offsetMillis(), "small differences move the offset by a quarter")
		clock.recordExchange(100_000L, 0L, 0L)
		assertEquals(100_000L, clock.offsetMillis(), "a jump beyond 10 s re-anchors")
	}

	@Test
	fun longPollArrivalsUseHalfTheBestRoundTrip() {
		val clock = ServerClock { 0L }
		clock.recordExchange(1_100L, 0L, 200L) // offset 1000, best round trip 200
		clock.recordArrival(serverTime = 31_000L, receivedAtMillis = 30_100L)
		assertEquals(1_000L, clock.offsetMillis())
		clock.recordExchange(5_000L, 0L, 6_000L) // too slow for a midpoint estimate: treated as an arrival
		assertEquals(1_000L + ((5_000L - (6_000L - 100L)) - 1_000L) / 4, clock.offsetMillis())
	}

	@Test
	fun clockIgnoresInvalidSamples() {
		val clock = ServerClock { 0L }
		clock.recordExchange(0L, 0L, 10L)
		clock.recordExchange(5_000L, 10L, 0L)
		clock.recordArrival(-1L, 0L)
		assertFalse(clock.hasSamples())
		assertEquals(0L, clock.offsetMillis())
	}
}

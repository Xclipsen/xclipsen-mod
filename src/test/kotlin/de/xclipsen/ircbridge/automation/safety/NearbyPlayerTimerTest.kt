package de.xclipsen.ircbridge.automation.safety

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class NearbyPlayerTimerTest {
	private val timer = NearbyPlayerTimer()

	private fun scan(nowMs: Long, vararg players: Pair<String, String>) {
		val keys = Array<Any?>(players.size) { players[it].first }
		val names = Array<String?>(players.size) { players[it].second }
		timer.update(nowMs, keys, names, players.size)
	}

	@Test
	fun `nobody near is no player`() {
		scan(0)
		assertNull(timer.longest(0))
		assertEquals(0, timer.count)
	}

	@Test
	fun `a player near in every scan adds up time`() {
		scan(1_000, "a" to "Alice")
		scan(1_500, "a" to "Alice")
		scan(11_000, "a" to "Alice")
		val near = assertNotNull(timer.longest(11_000))
		assertEquals("Alice", near.name)
		assertEquals(10_000L, near.ms)
	}

	@Test
	fun `a player missing from one scan starts over`() {
		scan(0, "a" to "Alice")
		scan(5_000, "a" to "Alice")
		scan(5_500)
		scan(6_000, "a" to "Alice")
		assertEquals(4_000L, assertNotNull(timer.longest(10_000)).ms)
	}

	@Test
	fun `the player near the longest is reported`() {
		scan(0, "a" to "Alice")
		scan(3_000, "a" to "Alice", "b" to "Bob")
		scan(4_000, "b" to "Bob")
		scan(9_000, "b" to "Bob", "a" to "Alice")
		val near = assertNotNull(timer.longest(9_000))
		assertEquals("Bob", near.name)
		assertEquals(6_000L, near.ms)
		assertEquals(2, timer.count)
	}

	@Test
	fun `a crowd is tracked up to the limit`() {
		val crowd = Array(NearbyPlayerTimer.MAX_TRACKED + 10) { "p$it" to "Player$it" }
		scan(0, *crowd)
		assertEquals(NearbyPlayerTimer.MAX_TRACKED, timer.count)
		timer.clear()
		assertNull(timer.longest(0))
	}
}

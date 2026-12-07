package de.xclipsen.ircbridge.hideonleaf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HideonleafLobbyRecoveriesTest {
	private val minute = 60_000L

	@Test
	fun `only the recoveries of the last five minutes count`() {
		val recoveries = HideonleafLobbyRecoveries()
		// One every four minutes: the old count only started over after five quiet minutes and stopped the run at the fourth.
		val counts = listOf(0L, 4L, 8L, 12L, 16L, 20L).map { recoveries.record(it * minute) }
		assertEquals(listOf(1, 2, 2, 2, 2, 2), counts)
		assertTrue(counts.all { it <= HideonleafLobbyRecoveries.MAX_RECOVERIES })
	}

	@Test
	fun `more than three within five minutes are too many`() {
		val recoveries = HideonleafLobbyRecoveries()
		val counts = listOf(0L, 60L, 150L, 290L).map { recoveries.record(it * 1_000L) }
		assertEquals(listOf(1, 2, 3, 4), counts)
		assertTrue(counts.last() > HideonleafLobbyRecoveries.MAX_RECOVERIES)
	}

	@Test
	fun `a recovery leaves the window five minutes after it`() {
		val recoveries = HideonleafLobbyRecoveries()
		recoveries.record(1_000L)
		assertEquals(1, recoveries.count(1_000L + HideonleafLobbyRecoveries.WINDOW_MS))
		assertEquals(0, recoveries.count(1_000L + HideonleafLobbyRecoveries.WINDOW_MS + 1L))
		assertEquals(1, recoveries.record(1_000L + 2 * HideonleafLobbyRecoveries.WINDOW_MS))
	}

	@Test
	fun `a fight or a new lobby clears them`() {
		val recoveries = HideonleafLobbyRecoveries()
		repeat(3) { recoveries.record(it * 1_000L) }
		recoveries.clear()
		assertEquals(0, recoveries.count(5_000L))
		assertEquals(1, recoveries.record(6_000L))
	}
}

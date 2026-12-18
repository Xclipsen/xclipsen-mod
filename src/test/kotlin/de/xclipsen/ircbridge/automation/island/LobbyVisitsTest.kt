package de.xclipsen.ircbridge.automation.island

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LobbyVisitsTest {
	@Test
	fun `a lobby left a minute ago is skipped, an unknown one is not`() {
		val visits = LobbyVisits()
		visits.reset("mini1A")
		visits.leave(1_000L)
		assertTrue(visits.shouldSkip("mini1A", 61_000L))
		assertFalse(visits.shouldSkip("mini2B", 61_000L))
		assertEquals(60_000L, visits.leftAgoMs("mini1A", 61_000L))
	}

	@Test
	fun `a lobby is forgotten three minutes after leaving it`() {
		val visits = LobbyVisits()
		visits.reset("mini1A")
		visits.leave(1_000L)
		assertTrue(visits.shouldSkip("mini1A", 1_000L + LobbyVisits.TTL_MS))
		assertFalse(visits.shouldSkip("mini1A", 1_001L + LobbyVisits.TTL_MS))
		assertEquals(0, visits.size)
	}

	@Test
	fun `the least recently left of several lobbies is accepted`() {
		val visits = LobbyVisits()
		visits.reset("mini1A")
		visits.leave(1_000L)
		visits.arrive("mini2B")
		visits.leave(2_000L)
		assertFalse(visits.shouldSkip("mini1A", 3_000L), "left first: its mobs had the longest time to respawn")
		assertTrue(visits.shouldSkip("mini2B", 3_000L))
	}

	@Test
	fun `after three skipped landings in a row the next one is accepted`() {
		val visits = LobbyVisits()
		visits.reset("mini1A")
		visits.leave(1_000L)
		repeat(LobbyVisits.MAX_REVISIT_REJECTS) {
			assertTrue(visits.shouldSkip("mini1A", 2_000L))
			visits.reject()
			visits.clearLobby()
		}
		assertFalse(visits.shouldSkip("mini1A", 2_000L))
		visits.arrive("mini1A")
		assertEquals(0, visits.revisitRejects)
		assertEquals("mini1A", visits.lobby)
	}

	@Test
	fun `a trip starts without a lobby, and a server named later is adopted`() {
		val visits = LobbyVisits()
		visits.reset("")
		assertEquals("none", visits.text())
		visits.leave(1_000L)
		assertEquals(0, visits.size, "no lobby, nothing left")
		visits.adopt("mini1A", 1_500L)
		assertEquals("mini1A", visits.lobby)
		visits.arrive("mini2B")
		assertEquals("mini1A/mini2B", visits.text())
	}

	@Test
	fun `a lobby the bot was moved out of counts as left when the new one is adopted`() {
		val visits = LobbyVisits()
		visits.reset("mini1A")
		visits.adopt("mini9Z", 5_000L)
		assertEquals("mini9Z", visits.lobby)
		assertEquals(1_000L, visits.leftAgoMs("mini1A", 6_000L))
		visits.adopt("mini9Z", 7_000L)
		assertEquals(5_000L, visits.leftAgoMs("mini1A", 10_000L), "adopting the same lobby again leaves nothing")
		visits.leave(8_000L)
		assertTrue(visits.shouldSkip("mini9Z", 9_000L))
		assertFalse(visits.shouldSkip("mini1A", 9_000L), "left first: the least recently left lobby is accepted")
	}

	@Test
	fun `a cancelled hop stays in its lobby, which is never forgotten`() {
		val visits = LobbyVisits()
		visits.reset("mini1A")
		visits.leave(1_000L)
		visits.stay()
		assertFalse(visits.shouldSkip("mini2B", 2_000L + LobbyVisits.TTL_MS))
		assertEquals(1, visits.size)
	}
}

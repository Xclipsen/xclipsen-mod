package de.xclipsen.testmod

import de.xclipsen.ircbridge.fairysouls.SoulEvidence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The simulated server's souls: clicks, answers and what was found before a run. */
class SimSoulStateTest {
	private val ids = (1..19).map { "spider_den_${it}_60_0" }

	@Test
	fun `a click finds a soul once`() {
		val state = SimSoulState(ids, emptySet(), clicksNeeded = 1)
		assertEquals(SimSoulState.Answer.FOUND, state.click(ids[3]))
		assertEquals(SimSoulState.Answer.ALREADY_FOUND, state.click(ids[3]))
		assertEquals(setOf(ids[3]), state.found)
		assertEquals(18, state.missing.size)
	}

	@Test
	fun `two clicks when it takes two, one on a found soul`() {
		val state = SimSoulState(ids, setOf(ids[0]), clicksNeeded = 2)
		assertEquals(SimSoulState.Answer.ALREADY_FOUND, state.click(ids[0]))
		assertNull(state.click(ids[1]))
		assertNull(state.click(ids[2]), "each soul counts its own clicks")
		assertEquals(SimSoulState.Answer.FOUND, state.click(ids[1]))
	}

	@Test
	fun `the mod understands both answers`() {
		assertEquals(SoulEvidence.CLICK, SoulEvidence.ofChat(SimSoulState.Answer.FOUND.line))
		assertEquals(SoulEvidence.ALREADY_FOUND, SoulEvidence.ofChat(SimSoulState.Answer.ALREADY_FOUND.line))
	}

	@Test
	fun `drawn souls are the same for a seed, and some of them unknown`() {
		val before = SimSoulState.before(ids, "", number = 6, unknown = 2, seed = 7)
		assertEquals(6, before.found.size)
		assertEquals(4, before.known.size)
		assertTrue(before.found.containsAll(before.known))
		assertEquals(before.found, SimSoulState.before(ids, "", number = 6, unknown = 2, seed = 7).found)
		assertEquals(before.unknown, SimSoulState.before(ids, "", number = 6, unknown = 2, seed = 7).unknown)
	}

	@Test
	fun `more than there are is all of them`() {
		val before = SimSoulState.before(ids, "", number = 100, unknown = 100, seed = 1)
		assertEquals(ids.toSet(), before.found)
		assertTrue(before.known.isEmpty())
	}

	@Test
	fun `named souls win over the number, a question mark hides one from the mod`() {
		val before = SimSoulState.before(ids, "${ids[1]}+${ids[4]}?", number = 9, unknown = 0, seed = 1)
		assertEquals(setOf(ids[1], ids[4]), before.found)
		assertEquals(setOf(ids[1]), before.known)
		assertEquals(setOf(ids[4]), before.unknown)
		assertFailsWith<IllegalArgumentException> { SimSoulState.before(ids, "hub_1_2_3", 0, 0, 1) }
	}
}

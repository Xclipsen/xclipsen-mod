package de.xclipsen.ircbridge.hideonleaf

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafRewardTest {
	private val a = UUID(0L, 1L)
	private val b = UUID(0L, 2L)

	@Test
	fun `nothing pending lets the bot leave`() {
		val gate = HideonleafRewardGate()
		assertTrue(gate.mayLeave(0L))
		assertFalse(gate.outstanding)
	}

	@Test
	fun `a kill holds the lobby until its shard line arrives`() {
		val gate = HideonleafRewardGate()
		assertTrue(gate.onKill(a, 7L, 1_000L))
		assertFalse(gate.mayLeave(1_000L))
		assertFalse(gate.mayLeave(3_000L))
		val caught = assertNotNull(gate.onCaught(3_200L))
		assertEquals(a, caught.id)
		assertEquals(2_200L, 3_200L - caught.killMs)
		assertTrue(gate.mayLeave(3_200L))
		assertFalse(gate.outstanding)
	}

	@Test
	fun `without a shard line the kill times out`() {
		val gate = HideonleafRewardGate()
		gate.onKill(a, 7L, 1_000L)
		val deadline = 1_000L + HideonleafRewardGate.TIMEOUT_MS
		assertFalse(gate.mayLeave(deadline - 1L))
		assertTrue(gate.expire(deadline - 1L).isEmpty())
		assertTrue(gate.mayLeave(deadline))
		assertEquals(listOf(a), gate.expire(deadline).map { it.id })
		assertFalse(gate.outstanding)
	}

	@Test
	fun `a shard line just before the kill closes it at once`() {
		val gate = HideonleafRewardGate()
		assertNull(gate.onCaught(1_000L))
		assertFalse(gate.onKill(a, 7L, 1_050L))
		assertTrue(gate.mayLeave(1_050L))
		// Consumed: the next kill waits for its own line.
		assertTrue(gate.onKill(b, 8L, 20_000L))
		assertFalse(gate.mayLeave(20_000L))
	}

	@Test
	fun `a kill whose shard line the caller already saw is not pending`() {
		val gate = HideonleafRewardGate()
		gate.onCaught(1_000L)
		assertFalse(gate.onKill(a, 7L, 1_000L + HideonleafRewardGate.MESSAGE_FIRST_WINDOW_MS + 500L, caught = true))
		assertTrue(gate.mayLeave(10_000L))
	}

	@Test
	fun `an old unmatched shard line does not close a later kill`() {
		val gate = HideonleafRewardGate()
		gate.onCaught(1_000L)
		assertTrue(gate.onKill(a, 7L, 1_000L + HideonleafRewardGate.MESSAGE_FIRST_WINDOW_MS + 1L))
		assertFalse(gate.mayLeave(5_000L))
	}

	@Test
	fun `every kill has its own deadline and lines close the oldest first`() {
		val gate = HideonleafRewardGate()
		gate.onKill(a, 7L, 1_000L)
		gate.onKill(b, 8L, 3_000L, timeoutMs = HideonleafRewardGate.VANISH_TIMEOUT_MS, won = false)
		assertEquals(a, gate.onCaught(3_500L)?.id)
		assertFalse(gate.mayLeave(3_500L))
		val bDeadline = 3_000L + HideonleafRewardGate.VANISH_TIMEOUT_MS
		assertEquals(bDeadline - 4_000L, gate.remainingMs(4_000L))
		val expired = gate.expire(bDeadline)
		assertEquals(listOf(b), expired.map { it.id })
		assertFalse(expired.single().won)
		assertTrue(gate.mayLeave(bDeadline))
	}

	@Test
	fun `a late line still matches an expired kill until it is dropped, reset clears all`() {
		val gate = HideonleafRewardGate()
		gate.onKill(a, 7L, 0L)
		assertTrue(gate.mayLeave(HideonleafRewardGate.TIMEOUT_MS))
		assertEquals(a, gate.onCaught(HideonleafRewardGate.TIMEOUT_MS + 100L)?.id)
		gate.onKill(b, 8L, 10_000L)
		gate.reset()
		assertTrue(gate.mayLeave(10_000L))
		assertFalse(gate.outstanding)
	}

	@Test
	fun `fight lines are matched anchored and chat quoting them is ignored`() {
		assertEquals(HideonleafFightMessages.Kind.WIN, HideonleafFightMessages.parse("§7Hideonleaf lost the fight..."))
		assertEquals(HideonleafFightMessages.Kind.RETURN, HideonleafFightMessages.parse("§7Hideonleaf throws the bullet back!"))
		assertEquals(HideonleafFightMessages.Kind.CAUGHT, HideonleafFightMessages.parse("§aYou caught §fx3 §aHideonleaf Shards!"))
		assertEquals(HideonleafFightMessages.Kind.CAUGHT, HideonleafFightMessages.parse("You caught a Hideonleaf Shard!"))
		assertNull(HideonleafFightMessages.parse("[MVP+] Someone: Hideonleaf lost the fight..."))
		assertNull(HideonleafFightMessages.parse("Guild > Someone: You caught x2 Hideonleaf Shards!"))
		assertNull(HideonleafFightMessages.parse("Party > [VIP] Foo: lol Hideonleaf throws the bullet back"))
		assertNull(HideonleafFightMessages.parse("You caught x2 Hideonbox Shards!"))
	}
}

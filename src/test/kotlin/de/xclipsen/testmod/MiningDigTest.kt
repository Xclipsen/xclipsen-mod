package de.xclipsen.testmod

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The fake server's per-player dig: break timing and the November 2026 high-ping rules. */
class MiningDigTest {
	private val all = MiningDig.Rules(keepProgress = true, carryOver = true, carryOverCap = 5)
	private val none = MiningDig.Rules(keepProgress = false, carryOver = false, carryOverCap = 5)

	/** Ticks [dig] until it breaks (the tick the start arrived in counts), or -1 after [limit] ticks. */
	private fun ticksToBreak(dig: MiningDig, required: Int, limit: Int = 100): Int {
		for (tick in 1..limit) if (dig.tick(required)) return tick
		return -1
	}

	@Test
	fun `a block breaks after its mining ticks, the start tick included`() {
		val dig = MiningDig()
		dig.start(A, now = 10, rules = all)
		assertEquals(5, ticksToBreak(dig, 5))
		assertEquals(10, dig.startedAt)
		assertEquals(5, dig.elapsed)
	}

	@Test
	fun `elapsed counts ticks without an ore too`() {
		val dig = MiningDig()
		dig.start(A, 0, all)
		repeat(2) { dig.tick(null) }
		assertEquals(5, ticksToBreak(dig, 5))
		assertEquals(7, dig.elapsed)
	}

	@Test
	fun `an instant block breaks in the tick its start arrives`() {
		val dig = MiningDig()
		dig.start(A, 0, all)
		assertTrue(dig.breaksOnStart(1))
		assertFalse(dig.breaksOnStart(2))
		assertTrue(dig.tick(1))
	}

	@Test
	fun `no ore or no reach makes no progress`() {
		val dig = MiningDig()
		dig.start(A, 0, all)
		repeat(10) { assertFalse(dig.tick(null)) }
		assertEquals(MiningDig.TickUse.NO_ORE, dig.use(null))
		assertEquals(0, dig.progress)
	}

	@Test
	fun `keepProgress resumes a block after switching away and back`() {
		val dig = MiningDig()
		dig.start(A, 0, all)
		repeat(3) { dig.tick(10) }
		dig.abort(A, 3, all)
		dig.start(B, 3, all)
		assertEquals(3, dig.keptProgress(A))
		repeat(2) { dig.tick(10) }
		dig.abort(B, 5, all)
		dig.start(A, 5, all)
		assertEquals(3, dig.resumed)
		assertEquals(7, ticksToBreak(dig, 10))
	}

	@Test
	fun `without keepProgress every start begins at zero`() {
		val dig = MiningDig()
		dig.start(A, 0, none)
		repeat(3) { dig.tick(10) }
		dig.start(B, 3, none)
		dig.start(A, 4, none)
		assertEquals(0, dig.resumed)
		assertEquals(10, ticksToBreak(dig, 10))
	}

	@Test
	fun `a repeated start of the same block changes nothing`() {
		val dig = MiningDig()
		dig.start(A, 0, all)
		repeat(3) { dig.tick(10) }
		dig.start(A, 3, all)
		assertEquals(3, dig.progress)
	}

	@Test
	fun `leftover ticks on a broken block carry over to the next one, capped`() {
		val dig = MiningDig()
		dig.start(A, 0, all)
		assertEquals(5, ticksToBreak(dig, 5))
		dig.onBroken(A)
		assertNull(dig.target)
		// The player cannot see the break yet and keeps attacking it for three ticks.
		repeat(3) { dig.tick(null) }
		assertEquals(MiningDig.TickUse.WAITING, dig.use(null))
		dig.abort(A, 8, all)
		dig.start(B, 8, all)
		assertEquals(3, dig.carried)
		assertEquals(2, ticksToBreak(dig, 5))
	}

	@Test
	fun `the carry-over never exceeds the cap`() {
		val dig = MiningDig()
		dig.start(A, 0, all)
		ticksToBreak(dig, 5)
		dig.onBroken(A)
		repeat(12) { dig.tick(null) }
		dig.start(B, 17, all)
		assertEquals(5, dig.carried)
	}

	@Test
	fun `no carry-over when it is off or the player let go too long ago`() {
		val off = MiningDig()
		off.start(A, 0, none)
		ticksToBreak(off, 5)
		off.onBroken(A)
		repeat(3) { off.tick(null) }
		off.start(B, 8, none)
		assertEquals(0, off.carried)

		val late = MiningDig()
		late.start(A, 0, all)
		ticksToBreak(late, 5)
		late.onBroken(A)
		repeat(3) { late.tick(null) }
		late.abort(A, 8, all)
		late.start(B, 8 + MiningDig.LEFTOVER_GRACE_TICKS + 1, all)
		assertEquals(0, late.carried)
	}

	@Test
	fun `a regenerated block forgets the progress kept on it`() {
		val dig = MiningDig()
		dig.start(A, 0, all)
		repeat(3) { dig.tick(10) }
		dig.start(B, 3, all)
		dig.forget(A)
		assertNull(dig.keptProgress(A))
	}

	@Test
	fun `kept progress is bounded`() {
		val dig = MiningDig(memory = 2)
		for ((index, pos) in listOf(A, B, C).withIndex()) {
			dig.start(pos, index * 2, all)
			dig.tick(10)
		}
		dig.start(D, 6, all)
		assertNull(dig.keptProgress(A))
		assertEquals(1, dig.keptProgress(B))
		assertEquals(1, dig.keptProgress(C))
	}

	@Test
	fun `idle without a target or a broken block`() {
		val dig = MiningDig()
		assertFalse(dig.tick(null))
		assertEquals(MiningDig.TickUse.IDLE, dig.use(null))
	}

	private companion object {
		const val A = 1L
		const val B = 2L
		const val C = 3L
		const val D = 4L
	}
}

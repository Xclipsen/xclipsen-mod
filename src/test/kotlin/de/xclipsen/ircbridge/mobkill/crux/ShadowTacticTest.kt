package de.xclipsen.ircbridge.mobkill.crux

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ShadowTacticTest {
	/** Burrows after the third hit and bumps up behind the player at [at] ticks; who stands or walks slowly then is hit. */
	private class Shadow(val at: List<Int> = listOf(60, 120, 180), val showsAtBumps: Boolean = false, val keepsTag: Boolean = false, val clicks: Boolean = true, val returns: Boolean = true) : ArenaMob("Shadow", 125.0) {
		var since = -1L
		var over = false
		var up = 0
		override var bumps = 0
		override val isVulnerable get() = since < 0
		private var showsUntil = 0L
		private var now = 0L
		override val tag get() = if (since >= 0 && !keepsTag && now >= showsUntil) null else super.tag

		override fun tick(arena: CruxArena) {
			now = arena.tick
			if (!over && since < 0 && arena.hits >= 3) since = arena.tick
			if (since < 0) return
			val ticks = (arena.tick - since).toInt()
			if (ticks in at) {
				up++
				if (clicks) bumps++
				if (showsAtBumps) showsUntil = arena.tick + 8
				if (arena.speed < 0.25) arena.lose(60)
			}
			if (up >= 3 && ticks > at.last() + 10 && returns) {
				since = -1
				over = true
			}
		}
	}

	private fun fight(shadow: Shadow) = CruxArena(ShadowTactic(), shadow)

	@Test
	fun `runs without a stop until it came up three times, then finishes it`() {
		val shadow = Shadow()
		val arena = fight(shadow)
		assertTrue(arena.run { order == MobOrder.Run })
		assertEquals(3, arena.hits)
		while (!shadow.over) {
			assertEquals(MobOrder.Run, arena.order)
			arena.step()
		}
		assertTrue(arena.run { shadow.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertEquals(6, arena.hits)
	}

	@Test
	fun `a tag that shows for a moment at a bump is not the end`() {
		val shadow = Shadow(showsAtBumps = true)
		val arena = fight(shadow)
		assertTrue(arena.run { shadow.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `bumps nobody heard end with the tag back for a second`() {
		val shadow = Shadow(clicks = false)
		val arena = fight(shadow)
		assertTrue(arena.run { shadow.over })
		assertTrue(arena.run(60) { order == MobOrder.Hit })
		assertTrue(arena.run { shadow.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `with the tag there all the time the bumps count`() {
		val shadow = Shadow(keepsTag = true)
		val arena = fight(shadow)
		assertTrue(arena.run { order == MobOrder.Run })
		assertTrue(arena.run { shadow.up == 3 })
		assertTrue(arena.run(2) { order == MobOrder.Hit })
	}

	@Test
	fun `one that never comes back is let go`() {
		val arena = fight(Shadow(at = emptyList(), returns = false))
		assertTrue(arena.run { order == MobOrder.Run })
		val since = arena.tick
		assertTrue(arena.run { !tactic.inPhase })
		assertEquals(ShadowTactic.NO_SIGN_TICKS, arena.tick - since)
	}

	@Test
	fun `one that shows its tag and is never done is left after 35 seconds`() {
		val arena = fight(Shadow(at = listOf(60), keepsTag = true, clicks = false, returns = false))
		assertTrue(arena.run { order is MobOrder.Leave })
	}

	@Test
	fun `the last hit makes the tag vanish and is no burrowing`() {
		val tactic = ShadowTactic()
		fun view(tick: Long, health: Double?) = MobView(tick, 0.0, 100.0, 2.0, 101.62, 180.0f, 0.0f, 0.0, 100.0, 0.0, health)
		assertEquals(MobOrder.Hit, tactic.order(view(1, 33.0)))
		assertEquals(MobOrder.Hit, tactic.order(view(2, null)))
		val fresh = ShadowTactic()
		assertEquals(MobOrder.Hit, fresh.order(view(1, 79.0)))
		assertIs<MobOrder.Run>(fresh.order(view(2, null)), "gone before the tag showed the third hit")
	}
}

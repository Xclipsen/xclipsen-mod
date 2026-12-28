package de.xclipsen.ircbridge.mobkill.crux

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ShadowTacticTest {
	/**
	 * At 85 health or less the next hit does nothing and makes it dig in, after [misses] that did not reach it; it follows as fast as a sprint and comes up at [at] ticks, where it
	 * hits who is within 1.5 blocks. The tag stays all the time.
	 */
	private class Shadow(
		val at: List<Int> = listOf(16, 49, 82), var misses: Int = 0, val peeks: Boolean = false, val tells: Boolean = true, val returns: Boolean = true, val clicks: Boolean = false,
		val limit: Double = 85.0,
	) : ArenaMob("Shadow", 125.0) {
		var since = -1L
		var hitTick = -1L
		var over = false
		var nearest = 100.0
		override var bumps = 0
		private var up = 0.5
		override val height get() = (up + 2.0).takeIf { tells }

		override fun takes(arena: CruxArena): Boolean {
			if (since >= 0) return false
			if (over || health > limit) return true
			if (misses-- > 0) return false
			since = arena.tick + 4
			hitTick = arena.tick
			return false
		}

		override fun tick(arena: CruxArena) {
			if (since < 0 || arena.tick < since) return
			val ticks = (arena.tick - since).toInt()
			up = (0.5 - ticks * 0.4).coerceAtLeast(-1.5)
			nearest = minOf(nearest, arena.distance)
			val length = hypot(arena.x - x, arena.z - z).coerceAtLeast(0.01)
			x += (arena.x - x) / length * 0.28
			z += (arena.z - z) / length * 0.28
			if (ticks in at) {
				if (clicks) bumps++
				if (arena.distance < 1.5) arena.lose(60)
			}
			if (peeks && at.any { ticks in it..it + 7 }) up = 0.5
			if (returns && ticks >= at.last() + 11) {
				up = 0.5
				since = -1
				over = true
			}
		}
	}

	private fun fight(shadow: Shadow) = CruxArena(ShadowTactic(), shadow)

	@Test
	fun `runs from the hit on that does nothing, until it is up again, then finishes it`() {
		val shadow = Shadow()
		val arena = fight(shadow)
		assertTrue(arena.run { shadow.hitTick >= 0 })
		assertEquals(2, arena.hits)
		assertTrue(arena.run(2) { order == MobOrder.Run }, "at once")
		while (!shadow.over) {
			assertEquals(MobOrder.Run, arena.order)
			arena.step()
		}
		assertTrue(arena.run(12) { order == MobOrder.Hit })
		assertTrue(arena.run { shadow.health <= 0.0 })
		assertTrue(shadow.nearest > 2.0, "${shadow.nearest} blocks")
		assertEquals(0, arena.secondsLost)
		assertEquals(6, arena.hits)
	}

	@Test
	fun `showing itself at a bump is not the end`() {
		val shadow = Shadow(peeks = true)
		val arena = fight(shadow)
		assertTrue(arena.run { shadow.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertTrue(arena.orders.count { it == MobOrder.Run } >= 90)
	}

	@Test
	fun `three bumps heard end it a little sooner`() {
		fun ticks(clicks: Boolean) = fight(Shadow(clicks = clicks)).also { arena -> arena.run { mob.health <= 0.0 } }.orders.count { it == MobOrder.Run }
		assertTrue(ticks(true) < ticks(false))
	}

	@Test
	fun `a hit that missed is made up for`() {
		val shadow = Shadow(misses = 1)
		val arena = fight(shadow)
		assertTrue(arena.run { order == MobOrder.Run })
		val since = arena.tick
		assertTrue(arena.run { order == MobOrder.Hit })
		assertEquals(ShadowTactic.DIG_TICKS, arena.tick - since)
		assertTrue(arena.run { shadow.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `one that digs in later than expected is hit until it does`() {
		val shadow = Shadow(limit = 60.0)
		val arena = fight(shadow)
		assertTrue(arena.run { shadow.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertEquals(6, arena.hits)
	}

	@Test
	fun `with no ground to tell by the time has to do`() {
		val shadow = Shadow(tells = false)
		val arena = fight(shadow)
		assertTrue(arena.run { shadow.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertTrue(arena.orders.count { it == MobOrder.Run } in ShadowTactic.BLIND_TICKS..ShadowTactic.BLIND_TICKS + 20)
	}

	@Test
	fun `one that never comes up is no reason to run for good`() {
		val arena = fight(Shadow(returns = false))
		assertTrue(arena.run { order == MobOrder.Run })
		assertTrue(arena.run(200) { order == MobOrder.Hit })
	}

	@Test
	fun `one that dies meanwhile is let go`() {
		val arena = fight(Shadow())
		assertTrue(arena.run { order == MobOrder.Run })
		arena.mob.health = 0.0
		assertTrue(arena.run(30) { order == MobOrder.Hit })
	}

	@Test
	fun `sinking tells also when the click was not noticed`() {
		val tactic = ShadowTactic()
		fun view(tick: Long, health: Double, height: Double) = MobView(tick, 0.0, 100.0, 2.0, 101.62, 180.0f, 0.0f, 0.0, 100.0, 0.0, health, mobHeight = height)
		for (tick in 1L..20L) assertEquals(MobOrder.Hit, tactic.order(view(tick, 102.0, if (tick % 8 < 4) 0.3 else 0.8)))
		assertEquals(MobOrder.Hit, tactic.order(view(21, 79.0, 0.5)))
		assertIs<MobOrder.Run>(tactic.order(view(24, 79.0, -0.9)))
	}
}

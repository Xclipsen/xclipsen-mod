package de.xclipsen.ircbridge.mobkill.crux

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ShadowTacticTest {
	/**
	 * At 85 health or less the next hit does nothing and makes it dig in, after [misses] that did not reach it: 10 ticks later the ground breaks open. It follows as fast as
	 * a sprint and comes up at [at] ticks after the hit, where it hits who is within 1.5 blocks; out of the ground 10 later. The tag stays all the time.
	 */
	private class Shadow(
		val at: List<Int> = listOf(52, 95, 139), var misses: Int = 0, val rests: Boolean = false, val returns: Boolean = true, val clicks: Boolean = true, val limit: Double = 85.0,
	) : ArenaMob("Shadow", 125.0) {
		var hitTick = -1L
		var over = false
		var upTick = -1L
		var nearest = 100.0
		var signs = false
		override var bumps = 0
		override val digs get() = signs
		override val isOpen get() = !signs

		override fun takes(arena: CruxArena): Boolean {
			if (hitTick >= 0 && !over) return false
			if (over || health > limit) return true
			if (misses-- > 0) return false
			hitTick = arena.tick
			return false
		}

		override fun tick(arena: CruxArena) {
			val ticks = (arena.tick - hitTick).toInt()
			// What it threw up falls for a little longer.
			signs = hitTick >= 0 && (if (over) arena.tick - upTick < 9 else ticks >= 10 && !(rests && at.any { ticks in it..it + 9 }))
			if (hitTick < 0 || over || ticks < 10) return
			nearest = minOf(nearest, arena.distance)
			val length = hypot(arena.x - x, arena.z - z).coerceAtLeast(0.01)
			x += (arena.x - x) / length * 0.28
			z += (arena.z - z) / length * 0.28
			if (clicks && ticks + 4 in at) bumps++
			if (ticks in at && arena.distance < 1.5) arena.lose(60)
			if (returns && ticks >= at.last() + 10) {
				over = true
				upTick = arena.tick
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
		assertTrue(arena.run(5) { order == MobOrder.Hit })
		assertTrue(arena.run { shadow.health <= 0.0 })
		assertTrue(shadow.nearest > 2.0, "${shadow.nearest} blocks")
		assertEquals(0, arena.secondsLost)
		assertEquals(6, arena.hits)
	}

	@Test
	fun `a pause at a bump is not the end`() {
		val shadow = Shadow(rests = true, clicks = false)
		val arena = fight(shadow)
		assertTrue(arena.run { shadow.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertTrue(arena.orders.count { it == MobOrder.Run } >= 149)
	}

	@Test
	fun `with no bump to be heard whole ground ends it`() {
		val shadow = Shadow(clicks = false)
		val arena = fight(shadow)
		assertTrue(arena.run { shadow.over })
		assertTrue(arena.run(35) { order == MobOrder.Hit })
		assertTrue(arena.run { shadow.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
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
	fun `one that never comes up is no reason to run for good`() {
		val arena = fight(Shadow(returns = false, clicks = false))
		assertTrue(arena.run { order == MobOrder.Run })
		assertTrue(arena.run(260) { order is MobOrder.Leave })
	}

	@Test
	fun `one that dies meanwhile is let go`() {
		val arena = fight(Shadow())
		assertTrue(arena.run { order == MobOrder.Run })
		arena.mob.health = 0.0
		assertTrue(arena.run(30) { order == MobOrder.Hit })
	}

	@Test
	fun `ground that breaks tells also when the click was not noticed, but not while it is still whole and healthy`() {
		val tactic = ShadowTactic()
		fun view(tick: Long, health: Double, dig: Long) = MobView(tick, 0.0, 100.0, 2.0, 101.62, 180.0f, 0.0f, 0.0, 100.0, 0.0, health, digTick = dig)
		assertEquals(MobOrder.Hit, tactic.order(view(1, 102.0, dig = 1)), "another one's")
		assertEquals(MobOrder.Hit, tactic.order(view(40, 79.0, dig = 1)))
		assertIs<MobOrder.Run>(tactic.order(view(60, 79.0, dig = 60)))
		assertIs<MobOrder.Run>(tactic.order(view(78, 79.0, dig = 60)))
		assertEquals(MobOrder.Hit, tactic.order(view(81, 79.0, dig = 60)))
		assertIs<MobOrder.Run>(tactic.order(view(120, 79.0, dig = 120)), "it was not up yet")
		assertEquals(MobOrder.Hit, tactic.order(view(145, 79.0, dig = 120)))
		assertEquals(MobOrder.Hit, tactic.order(view(400, 60.0, dig = 400)), "it digs once: another one's")
	}
}

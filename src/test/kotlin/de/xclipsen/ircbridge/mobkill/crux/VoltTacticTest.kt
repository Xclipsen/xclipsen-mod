package de.xclipsen.ircbridge.mobkill.crux

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class VoltTacticTest {
	/** Lightning around it at [strikes] ticks after 69 health. */
	private class Volt(val strikes: List<Int> = listOf(40, 120, 200), val radius: Double = 7.0, val phase: Int = 240, val tells: Boolean = true) : ArenaMob("Volt", 155.0) {
		var since = -1L
		var over = false
		var struckAt = -1.0
		override val isVulnerable get() = since < 0
		override val texture get() = if (!tells) null else if (since >= 0) STRIKING else HOSTILE

		override fun tick(arena: CruxArena) {
			if (!over && since < 0 && health <= 69.0) since = arena.tick
			if (since < 0) return
			val at = (arena.tick - since).toInt()
			if (at in strikes && arena.distance < radius) {
				struckAt = arena.distance
				arena.lose(60)
			}
			if (at >= phase) {
				since = -1
				over = true
			}
		}
	}

	private fun fight(volt: Volt) = CruxArena(VoltTactic(), volt)

	@Test
	fun `out of the circle before the first strike, back when the lightning is over`() {
		val volt = Volt()
		val arena = fight(volt)
		assertTrue(arena.run { order is MobOrder.KeepAway })
		assertEquals(4, arena.hits)
		assertTrue(arena.run { volt.over })
		assertTrue(arena.distance >= 10.0)
		assertTrue(arena.run { volt.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertEquals(7, arena.hits)
	}

	@Test
	fun `the order stands while the bot is elsewhere`() {
		val volt = Volt()
		val arena = fight(volt)
		var others = 0
		arena.elsewhere = { others++ }
		assertTrue(arena.run { volt.over })
		assertTrue(others > 150, "$others ticks for other mobs")
		assertTrue(arena.orders.filterIsInstance<MobOrder.KeepAway>().all { it.radius == 10.0 })
	}

	@Test
	fun `struck on the way out it goes on out`() {
		val volt = Volt(strikes = listOf(8, 12, 200))
		val arena = fight(volt)
		assertTrue(arena.run { volt.over })
		assertEquals(120, arena.secondsLost)
		assertTrue(arena.distance >= 10.0)
		assertEquals(10.0, arena.orders.filterIsInstance<MobOrder.KeepAway>().last().radius)
	}

	@Test
	fun `struck outside the circle it keeps farther away`() {
		val volt = Volt(radius = 12.0)
		val arena = fight(volt)
		assertTrue(arena.run { volt.over })
		assertTrue(arena.secondsLost in 60..120, "${arena.secondsLost}")
		val last = arena.orders.filterIsInstance<MobOrder.KeepAway>().last()
		assertTrue(last.radius >= 13.0)
		assertTrue(arena.distance >= 12.0)
	}

	@Test
	fun `without the head the time tells`() {
		val volt = Volt(tells = false)
		val arena = fight(volt)
		assertTrue(arena.run { volt.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `lightning that never ends is left alone after 20 seconds`() {
		val arena = fight(Volt(phase = 100_000))
		assertTrue(arena.run { order is MobOrder.Leave })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `one another player hit is kept away from as soon as it strikes`() {
		val tactic = VoltTactic()
		fun view(tick: Long, texture: String) = MobView(tick, 20.0, 100.0, 0.0, 101.62, 0.0f, 0.0f, 0.0, 100.0, 0.0, 60.0, texture)
		assertEquals(MobOrder.Hit, tactic.order(view(1, HOSTILE)))
		assertIs<MobOrder.KeepAway>(tactic.order(view(2, STRIKING)))
		assertIs<MobOrder.KeepAway>(tactic.order(view(100, HOSTILE)), "not before 12 s")
		assertEquals(MobOrder.Hit, tactic.order(view(242, HOSTILE)))
	}

	private companion object {
		const val STRIKING = "e1b1bfb536b6416b26a283d2d8ad4b1771bbe5b76896e2727d5e833bc894982d"
		const val HOSTILE = "8f9ede970d40c5b245cbd651349ee166f695d250345f8f0e63fcb10cfb5a2b78"
	}
}

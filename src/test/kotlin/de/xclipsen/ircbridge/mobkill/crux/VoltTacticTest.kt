package de.xclipsen.ircbridge.mobkill.crux

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class VoltTacticTest {
	/**
	 * From 69 health on lightning strikes at 64, 138 and 212 ticks, [radius] blocks around it but for the emerald, which is there 54 ticks before each: [spots]. The way
	 * to those in [walled] is shut.
	 */
	private class Volt(
		val spots: List<Pair<Int, Int>?> = listOf(4 to 1, -3 to 2, 0 to -5), val walled: Set<Int> = emptySet(), val radius: Double = 9.0, val phase: Int = 240, val tells: Boolean = true,
	) : ArenaMob("Volt", 155.0) {
		var since = -1L
		var over = false
		var saved = 0
		override val blocks = ArrayList<Long>()
		override val texture get() = if (!tells) null else if (since >= 0) STRIKING else HOSTILE
		override val isOpen get() = since < 0

		override fun takes(arena: CruxArena): Boolean {
			if (since >= 0) return false
			return true
		}

		override fun way(arena: CruxArena, block: Long): Double = if (spots.indexOf(BlockPos.getX(block) to BlockPos.getZ(block)) in walled) Double.POSITIVE_INFINITY else super.way(arena, block)

		override fun tick(arena: CruxArena) {
			if (!over && since < 0 && health <= 69.0) since = arena.tick
			if (since < 0) return
			val at = (arena.tick - since).toInt()
			for ((index, strike) in listOf(64, 138, 212).withIndex()) {
				val spot = spots.getOrNull(index)
				if (at == strike - 54 && spot != null) blocks += BlockPos.asLong(spot.first, 99, spot.second)
				if (at != strike) continue
				blocks.clear()
				val isSafe = spot != null && Bearings.distance(arena.x, arena.z, spot.first + 0.5, spot.second + 0.5) < 0.6
				if (isSafe) saved++ else if (arena.distance < radius) arena.lose(60)
			}
			if (at >= phase) {
				since = -1
				over = true
				blocks.clear()
			}
		}
	}

	private fun fight(volt: Volt) = CruxArena(VoltTactic(), volt)

	@Test
	fun `stands on all three emeralds and finishes it when the lightning is over`() {
		val volt = Volt()
		val arena = fight(volt)
		assertTrue(arena.run { order is MobOrder.Seek })
		assertEquals(4, arena.hits)
		assertTrue(arena.run { volt.over })
		assertEquals(3, volt.saved)
		assertTrue(arena.run { volt.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertEquals(7, arena.hits)
		assertTrue(arena.orders.none { it is MobOrder.KeepAway })
	}

	@Test
	fun `hits on until the emerald is there`() {
		val volt = Volt()
		val arena = fight(volt)
		assertTrue(arena.run { volt.since >= 0 })
		repeat(8) {
			arena.step()
			assertEquals(MobOrder.Hit, arena.order)
		}
	}

	@Test
	fun `with an emerald behind a wall it walks out of the circle, and stays out while there are others to fight`() {
		val volt = Volt(walled = setOf(0))
		val arena = fight(volt)
		arena.isIdle = false
		var others = 0
		arena.elsewhere = { others++ }
		assertTrue(arena.run { volt.over })
		assertEquals(0, arena.secondsLost)
		assertTrue(arena.distance >= 10.0)
		assertTrue(others > 100, "$others ticks for other mobs")
		assertTrue(arena.orders.none { it is MobOrder.Shelter })
		assertTrue(arena.run { volt.health <= 0.0 })
	}

	@Test
	fun `with nothing else to fight it comes back for the next emerald`() {
		val volt = Volt(spots = listOf(4 to 1, 0 to 5, 2 to 4), walled = setOf(0))
		val arena = fight(volt)
		assertTrue(arena.run { volt.over })
		assertEquals(0, arena.secondsLost)
		assertEquals(2, volt.saved)
	}

	@Test
	fun `ten blocks of way are done in time`() {
		// As on la's clip: it was refused, and the lightning struck on the way out.
		val volt = Volt(spots = listOf(6 to -6, null, null))
		val arena = fight(volt)
		assertTrue(arena.run { volt.saved == 1 })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `one that is too far to be on it in time is none`() {
		val volt = Volt(spots = listOf(9 to 9, 9 to -9, -9 to -9))
		val arena = fight(volt)
		assertTrue(arena.run { volt.over })
		assertTrue(arena.orders.none { it is MobOrder.Shelter })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `from the first emerald it still gets out when the second one is out of reach`() {
		val volt = Volt(walled = setOf(1))
		val arena = fight(volt)
		arena.isIdle = false
		assertTrue(arena.run { volt.over })
		assertEquals(1, volt.saved)
		assertTrue(arena.orders.last { it !is MobOrder.Hit } is MobOrder.KeepAway)
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `from the first emerald it still gets out when no second one comes`() {
		val volt = Volt(spots = listOf(2 to 3, null, null))
		val arena = fight(volt)
		assertTrue(arena.run { volt.over })
		assertEquals(0, arena.secondsLost)
		assertTrue(arena.distance >= 10.0)
	}

	@Test
	fun `without any emerald it is out before the first strike`() {
		val volt = Volt(spots = emptyList())
		val arena = fight(volt)
		assertTrue(arena.run { volt.over })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `struck outside the circle it keeps farther away`() {
		val volt = Volt(spots = emptyList(), radius = 12.0)
		val arena = fight(volt)
		assertTrue(arena.run { volt.over })
		assertEquals(60, arena.secondsLost)
		assertTrue(arena.orders.filterIsInstance<MobOrder.KeepAway>().last().radius >= 13.0)
		assertTrue(arena.distance >= 12.0)
	}

	@Test
	fun `without the head the health and the time tell`() {
		val volt = Volt(tells = false)
		val arena = fight(volt)
		assertTrue(arena.run { volt.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `the glyphs around it tell the end sooner than the time`() {
		val volt = Volt(tells = false, phase = 232)
		val arena = fight(volt)
		assertTrue(arena.run { volt.over })
		assertTrue(arena.run(2) { order == MobOrder.Hit })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `lightning that never ends is left alone after 20 seconds`() {
		val arena = fight(Volt(phase = 100_000))
		assertTrue(arena.run { order is MobOrder.Leave })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `a tag that goes on falling means it can be hurt`() {
		val volt = Volt(spots = emptyList())
		val arena = fight(volt)
		assertTrue(arena.run { order is MobOrder.KeepAway })
		repeat(15) { arena.step() }
		volt.health -= 23.0
		volt.since = -1
		volt.over = true
		assertTrue(arena.run(8) { order == MobOrder.Hit })
	}

	@Test
	fun `one another player hit has its circle as soon as it strikes, and no emerald for us`() {
		val tactic = VoltTactic(isOurs = false)
		fun view(tick: Long, texture: String) = MobView(tick, 20.0, 100.0, 0.0, 101.62, 0.0f, 0.0f, 0.0, 100.0, 0.0, 60.0, texture, blocks = listOf(BlockPos.asLong(3, 99, 0)))
		assertEquals(MobOrder.Hit, tactic.order(view(1, HOSTILE)))
		assertEquals(10.0, assertIs<MobOrder.KeepAway>(tactic.order(view(2, STRIKING))).radius)
		assertIs<MobOrder.KeepAway>(tactic.order(view(100, HOSTILE)), "not before 12 s")
		assertEquals(MobOrder.Hit, tactic.order(view(242, HOSTILE)))
	}

	private companion object {
		const val STRIKING = "e1b1bfb536b6416b26a283d2d8ad4b1771bbe5b76896e2727d5e833bc894982d"
		const val HOSTILE = "8f9ede970d40c5b245cbd651349ee166f695d250345f8f0e63fcb10cfb5a2b78"
	}
}

package de.xclipsen.ircbridge.mobkill.crux

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ShyTacticTest {
	/** Shows its line for [phase] ticks from 82 health on, and looks a little before the end who looks at it; [others] are more of its kind. */
	private class Shy(val phase: Int = 100, val shows: Boolean = true, val others: List<Pair<Double, Double>> = emptyList(), val keepsTag: Boolean = false, health: Double = 110.0) : ArenaMob("Shy", health) {
		var since = -1L
		var over = health <= 82.0
		var angle = -1.0
		var otherAngle = 180.0
		override val isVulnerable get() = since < 0
		override val tag get() = if (since >= 0 && !keepsTag) null else super.tag
		override val names: List<NameAt>
			get() = buildList {
				if (since >= 0 && shows) add(NameAt(1, "Eek!", x, y + 1, z))
				if (since >= 0) others.forEachIndexed { index, (x, z) -> add(NameAt(10 + index, "Look away!", x, 101.0, z)) }
			}

		override fun tick(arena: CruxArena) {
			if (!over && since < 0 && health <= 82.0) since = arena.tick
			if (since < 0) return
			if (arena.tick - since > 20) otherAngle = minOf(otherAngle, others.minOfOrNull { (x, z) -> arena.angleTo(x, 101.0, z) } ?: 180.0)
			if (arena.tick - since == phase - 4L) {
				angle = arena.angleTo(x, y + 1, z)
				if (angle < 90.0) arena.lose(60)
			}
			if (arena.tick - since >= phase) {
				since = -1
				over = true
			}
		}
	}

	private fun fight(shy: Shy) = CruxArena(ShyTactic(), shy)

	@Test
	fun `hits to the mark, turns fully away in half a second, and finishes it after the line is gone`() {
		val shy = Shy()
		val arena = fight(shy)
		assertTrue(arena.run { order is MobOrder.Avert })
		assertTrue(shy.health <= ShyTactic.HEALTH)
		repeat(10) { arena.step() }
		assertTrue(arena.angleTo(0.0, 101.0, 0.0) > 170.0, "${arena.angleTo(0.0, 101.0, 0.0)} degrees")
		assertEquals(0.0f, assertIs<MobOrder.Avert>(arena.order).pitch)
		assertTrue(arena.run { shy.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertEquals(5, arena.hits)
		assertTrue(shy.angle > 170.0)
	}

	@Test
	fun `steps a few blocks off and never turns its way while the line shows`() {
		val shy = Shy(phase = 150)
		val arena = fight(shy)
		assertTrue(arena.run { shy.since >= 0 && tick - shy.since == 20L })
		while (shy.since >= 0) {
			assertTrue(arena.angleTo(0.0, 101.0, 0.0) > 150.0)
			arena.step()
		}
		assertTrue(arena.distance in 3.8..4.5, "${arena.distance}")
		// The tag is back, but it waits a moment more.
		assertIs<MobOrder.Avert>(arena.order)
	}

	@Test
	fun `a line that never ends is left alone after 20 seconds, never looked at before`() {
		val shy = Shy(phase = 100_000)
		val arena = fight(shy)
		assertTrue(arena.run { order is MobOrder.Leave })
		assertTrue(arena.tick - shy.since in 395..410, "${arena.tick - shy.since}")
		assertTrue(arena.angleTo(0.0, 101.0, 0.0) > 150.0)
		assertFalse(arena.tactic.inPhase)
	}

	@Test
	fun `a second one behind the player is not looked at either`() {
		val shy = Shy(others = listOf(0.0 to 8.0))
		val arena = fight(shy)
		assertTrue(arena.run { shy.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertTrue(shy.angle >= 85.0, "${shy.angle} degrees off its own")
		assertTrue(shy.otherAngle >= 85.0, "${shy.otherAngle} degrees off the other")
	}

	@Test
	fun `Shys on all sides leave only the sky`() {
		val shy = Shy(others = listOf(5.0 to 6.0, -5.0 to 6.0))
		val arena = fight(shy)
		assertTrue(arena.run { order is MobOrder.Avert })
		repeat(12) { arena.step() }
		assertEquals(-90.0f, assertIs<MobOrder.Avert>(arena.order).pitch)
		assertTrue(shy.otherAngle >= 80.0 || arena.angleTo(5.0, 101.0, 6.0) >= 80.0)
	}

	@Test
	fun `without a line it stays turned for 8 seconds`() {
		val shy = Shy(phase = 100, shows = false)
		val arena = fight(shy)
		assertTrue(arena.run { order is MobOrder.Avert })
		val since = arena.tick
		assertTrue(arena.run { order == MobOrder.Hit })
		assertEquals(ShyTactic.UNSEEN_TICKS, arena.tick - since)
		assertTrue(arena.run { shy.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `a tag that stays beside the line changes nothing`() {
		val arena = fight(Shy(keepsTag = true))
		assertTrue(arena.run { mob.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `one that had its phase before is simply finished`() {
		val arena = fight(Shy(health = 60.0))
		assertTrue(arena.run { mob.health <= 0.0 })
		assertTrue(arena.orders.all { it == MobOrder.Hit })
	}

	@Test
	fun `the four lines are exact names`() {
		assertTrue(listOf("Don't look at me!", "Look away!", "Eek!", "I'm ugly! :(").all(ShyTactic::isLine))
		assertFalse(ShyTactic.isLine("Steve: Look away! now"))
		assertFalse(ShyTactic.isLine("[Lv1] Shy 110/110❤"))
	}

	@Test
	fun `the look keeps its side when both are alike`() {
		val first = Bearings.away(0.0, 0.0, listOf(0.0 to 5.0, 0.0 to -5.0), 80.0f)
		assertEquals(80.0f, Bearings.away(0.0, 0.0, listOf(0.2 to 5.0, 0.0 to -5.0), first[0])[0], 12.0f)
		assertTrue(abs(abs(first[0]) - 90.0f) <= 10.0f)
	}
}

package de.xclipsen.ircbridge.mobkill.crux

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ShyTacticTest {
	/**
	 * At 82 health or less the next hit does nothing, its line shows a moment later for [shown] ticks, and who looks at it when that ends loses 60 s; [others] are more
	 * of its kind. With [drifts] it goes round the player meanwhile.
	 */
	private class Shy(
		val shown: Int = 42, val shows: Boolean = true, val others: List<Pair<Double, Double>> = emptyList(), val drifts: Boolean = false, health: Double = 110.0,
	) : ArenaMob("Shy", health) {
		var since = -1L
		var over = health <= 82.0
		var angle = -1.0
		var otherAngle = 180.0
		var endTick = -1L
		private var now = 0L
		val isLined get() = since >= 0 && now - since >= 4
		override val names: List<NameAt>
			get() = buildList {
				if (isLined && shows) add(NameAt(1, "Eek!", x, y + 2, z))
				if (isLined) others.forEachIndexed { index, (x, z) -> add(NameAt(10 + index, "Look away!", x, 101.0, z)) }
			}

		override fun takes(arena: CruxArena): Boolean {
			if (since >= 0) return false
			if (!over && health <= 82.0) {
				since = arena.tick
				return false
			}
			return true
		}

		override fun tick(arena: CruxArena) {
			now = arena.tick
			if (since < 0) return
			val ticks = arena.tick - since
			if (drifts) {
				val angle = ticks * 0.05
				x = arena.x + sin(angle) * 3.0
				z = arena.z - cos(angle) * 3.0
			}
			if (ticks > 24) otherAngle = minOf(otherAngle, others.minOfOrNull { (x, z) -> arena.angleTo(x, 101.0, z) } ?: 180.0)
			if (ticks < shown + 4) return
			angle = arena.angleTo(x, y + 1, z)
			if (angle < 90.0) arena.lose(60)
			since = -1
			endTick = arena.tick
			over = true
		}
	}

	private fun fight(shy: Shy) = CruxArena(ShyTactic(), shy)

	@Test
	fun `hits on until the line shows, turns fully away and finishes it right after`() {
		val shy = Shy()
		val arena = fight(shy)
		assertTrue(arena.run { shy.since >= 0 })
		assertEquals(MobOrder.Hit, arena.order)
		assertEquals(2, arena.hits)
		assertTrue(arena.run(10) { order is MobOrder.Avert })
		repeat(10) { arena.step() }
		assertTrue(arena.angleTo(0.0, 101.0, 0.0) > 150.0, "${arena.angleTo(0.0, 101.0, 0.0)} degrees")
		assertEquals(0.0f, assertIs<MobOrder.Avert>(arena.order).pitch)
		assertTrue(arena.run { order == MobOrder.Hit })
		assertTrue(arena.tick - shy.endTick <= 12, "${arena.tick - shy.endTick} ticks after it")
		assertTrue(arena.run { shy.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertEquals(5, arena.hits)
		assertTrue(shy.angle > 150.0)
	}

	@Test
	fun `follows it while it drifts round the player`() {
		val shy = Shy(drifts = true)
		val arena = fight(shy)
		assertTrue(arena.run { shy.over })
		assertTrue(shy.angle > 150.0, "${shy.angle} degrees")
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `steps a few blocks off meanwhile`() {
		val shy = Shy()
		val arena = fight(shy)
		assertTrue(arena.run { shy.over })
		assertTrue(arena.distance in 3.8..4.5, "${arena.distance}")
	}

	@Test
	fun `a line that never ends is left alone after 10 seconds, never looked at before`() {
		val shy = Shy(shown = 100_000)
		val arena = fight(shy)
		assertTrue(arena.run { order is MobOrder.Leave })
		assertTrue(arena.tick - shy.since in 200..215, "${arena.tick - shy.since}")
		assertTrue(arena.angleTo(0.0, 101.0, 0.0) > 150.0)
		assertFalse(arena.tactic.inPhase)
	}

	@Test
	fun `a second one behind the player is not looked at either`() {
		val shy = Shy(others = listOf(0.0 to 8.0))
		val arena = fight(shy)
		assertTrue(arena.run { shy.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertTrue(shy.angle >= ShyTactic.SAFE_DEGREES, "${shy.angle} degrees off its own")
		assertTrue(shy.otherAngle >= ShyTactic.SAFE_DEGREES, "${shy.otherAngle} degrees off the other")
	}

	@Test
	fun `Shys on all sides leave only the sky`() {
		val shy = Shy(others = listOf(5.0 to 6.0, -5.0 to 6.0))
		val arena = fight(shy)
		assertTrue(arena.run { order is MobOrder.Avert })
		repeat(12) { arena.step() }
		assertEquals(-90.0f, assertIs<MobOrder.Avert>(arena.order).pitch)
		assertTrue(arena.angleTo(5.0, 101.0, 6.0) >= ShyTactic.SAFE_DEGREES)
		assertTrue(arena.angleTo(0.0, 101.0, 0.0) >= ShyTactic.SAFE_DEGREES)
	}

	@Test
	fun `without a line it turns in time all the same, and back after 4 seconds`() {
		val shy = Shy(shows = false)
		val arena = fight(shy)
		assertTrue(arena.run { order is MobOrder.Avert })
		val since = arena.tick
		assertTrue(arena.run { order == MobOrder.Hit })
		assertEquals(ShyTactic.UNSEEN_TICKS, arena.tick - since)
		assertTrue(arena.run { shy.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `one that had its phase before is simply finished`() {
		val arena = fight(Shy(health = 60.0))
		assertTrue(arena.run { mob.health <= 0.0 })
		assertTrue(arena.orders.all { it == MobOrder.Hit })
	}

	@Test
	fun `one somebody else brought to its phase is not looked at`() {
		val tactic = ShyTactic()
		fun view(tick: Long, vararg names: String) =
			MobView(tick, 0.0, 100.0, 3.0, 101.62, 180.0f, 0.0f, 0.0, 100.0, 0.0, 60.0, names = names.map { NameAt(1, it, 0.0, 102.0, 0.0) })
		assertEquals(MobOrder.Hit, tactic.order(view(1)))
		assertIs<MobOrder.Avert>(tactic.order(view(2, "Don't look at me!")))
		assertIs<MobOrder.Avert>(tactic.order(view(6)))
		assertEquals(MobOrder.Hit, tactic.order(view(8)))
	}

	@Test
	fun `one that dies in its phase is no reason to wait`() {
		val arena = fight(Shy(shown = 100_000, shows = false))
		assertTrue(arena.run { order is MobOrder.Avert })
		arena.mob.health = 0.0
		assertTrue(arena.run(30) { order == MobOrder.Hit })
	}

	@Test
	fun `the four lines are exact names`() {
		assertTrue(listOf("Don't look at me!", "Look away!", "Eek!", "I'm ugly! :(").all(ShyTactic::isLine))
		assertFalse(ShyTactic.isLine("Steve: Look away! now"))
		assertFalse(ShyTactic.isLine("Armor Stand"))
		assertFalse(ShyTactic.isLine("[Lv1] Shy 110/110❤"))
	}

	@Test
	fun `the look keeps its side when both are alike`() {
		val first = Bearings.away(0.0, 0.0, listOf(0.0 to 5.0, 0.0 to -5.0), 80.0f)
		assertEquals(90.0f, first[0], 0.1f)
		assertEquals(90.0f, Bearings.away(0.0, 0.0, listOf(0.2 to 5.0, 0.0 to -5.0), first[0])[0])
		assertTrue(abs(Bearings.away(0.0, 0.0, listOf(0.0 to 5.0, 0.0 to -5.0), -70.0f)[0] + 90.0f) < 0.1f)
	}
}

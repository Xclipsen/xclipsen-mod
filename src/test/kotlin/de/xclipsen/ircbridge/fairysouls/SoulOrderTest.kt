package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import net.minecraft.core.BlockPos
import java.util.Locale
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SoulOrderTest {
	private fun soul(x: Int, z: Int = 0, y: Int = 70, since: String? = null) =
		FairySoul("safari_${x}_${y}_$z", IslandType.SAFARI, BlockPos(x, y, z), BlockPos(x, y, z), emptySet(), since)

	private fun status(missing: List<FairySoul> = emptyList(), unsure: List<FairySoul> = emptyList(), left: Int?) = IslandSouls(emptyList(), missing, unsure, left)

	private fun plan(status: IslandSouls, leftOut: Set<String> = emptySet(), x: Double = 0.0) = SoulOrder().plan(status, leftOut, x, 70.0, 0.0)

	private fun length(order: List<FairySoul>): Double {
		var at = BlockPos(0, 70, 0)
		return order.sumOf { soul -> Math.sqrt(at.distSqr(soul.at)).also { at = soul.at } }
	}

	@Test
	fun `missing souls come on a round, without the ones left out`() {
		val souls = listOf(soul(90), soul(30), soul(60))
		assertEquals(listOf(30, 60, 90), plan(status(missing = souls, left = 3)).map { it.at.x })
		assertEquals(listOf(30, 90), plan(status(missing = souls, left = 3), setOf(souls[2].id)).map { it.at.x })
		assertEquals(listOf(90, 60, 30), plan(status(missing = souls, left = 3), x = 100.0).map { it.at.x })
	}

	@Test
	fun `nothing left is no round, whatever is unsure`() {
		assertTrue(plan(status(unsure = listOf(soul(10)), left = 0)).isEmpty())
		assertTrue(plan(status(missing = listOf(soul(10)), left = 1), setOf(soul(10).id)).isEmpty())
		assertTrue(plan(status(left = null)).isEmpty())
	}

	@Test
	fun `one missing among many unsure ones is most likely the newest`() {
		val unsure = listOf(soul(10), soul(400, since = "0.28"), soul(300, since = "0.9"), soul(20))
		assertEquals(400, plan(status(unsure = unsure, left = 1)).first().at.x)
		assertEquals(300, plan(status(unsure = unsure, left = 1), setOf(unsure[1].id)).first().at.x)
		assertEquals(listOf(10, 20), plan(status(unsure = unsure, left = 1), setOf(unsure[1].id, unsure[2].id)).map { it.at.x })
	}

	@Test
	fun `without a count, or with most of them missing, the short round counts`() {
		val unsure = listOf(soul(400, since = "0.28"), soul(10), soul(20))
		assertEquals(listOf(10, 20, 400), plan(status(unsure = unsure, left = null)).map { it.at.x })
		assertEquals(listOf(10, 20, 400), plan(status(unsure = unsure, left = 2)).map { it.at.x })
	}

	@Test
	fun `versions are compared number by number`() {
		assertTrue(SoulOrder.compareVersions("0.28", "0.9") > 0)
		assertTrue(SoulOrder.compareVersions("", "0.1") < 0)
		assertEquals(0, SoulOrder.compareVersions("1.2", "1.2.0"))
	}

	@Test
	fun `the round has no crossings and visits each soul once`() {
		// Always the nearest next goes to the near ones on one side first and has to come all the way back.
		val souls = listOf(soul(10), soul(-12), soul(35), soul(-60), soul(90))
		val order = SoulOrder().round(souls, 0.0, 70.0, 0.0)
		assertEquals(souls.toSet(), order.toSet())
		assertEquals(souls.size, order.size)
		assertTrue(length(order) <= 211.0, "${order.map { it.at.x }}")
	}

	@Test
	fun `the round is close to the shortest one`() {
		val random = Random(5)
		var round = 0.0
		var shortest = 0.0
		repeat(40) {
			val souls = List(6) { index -> soul(random.nextInt(-150, 150), random.nextInt(-150, 150), 70 + index) }
			round += length(SoulOrder().round(souls, 0.0, 70.0, 0.0))
			shortest += orders(souls).minOf(::length)
		}
		assertTrue(round <= shortest * 1.05, "$round blocks instead of $shortest")
	}

	private fun orders(souls: List<FairySoul>): List<List<FairySoul>> =
		if (souls.size < 2) listOf(souls) else souls.flatMap { first -> orders(souls - first).map { listOf(first) + it } }

	/** Runs in a client tick: the times are for reading, a slow machine must not turn this red. */
	@Test
	fun `the whole Hub is planned at once`() {
		val hub = FairySouls.on(IslandType.HUB)
		val random = Random(1)
		val planner = SoulOrder()
		val times = (1..200).map {
			val began = System.nanoTime()
			val order = planner.round(hub, random.nextDouble(-200.0, 200.0), 70.0, random.nextDouble(-200.0, 200.0))
			(System.nanoTime() - began) / 1.0E6.also { assertEquals(hub.size, order.toSet().size) }
		}
		val warm = times.drop(100).sorted()
		println("SoulOrder ${hub.size} souls: first %.1f ms, 2nd to 10th at most %.1f ms, later %.2f ms, at most %.2f ms".format(Locale.ROOT, times[0], times.subList(1, 10).max(), warm[50], warm.last()))
	}
}

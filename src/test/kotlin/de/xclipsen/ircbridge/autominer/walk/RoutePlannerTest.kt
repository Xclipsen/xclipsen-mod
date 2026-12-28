package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.autominer.VeinRegrowth
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [RoutePlanner]: rounds on small made-up lists and on the bundled one. */
class RoutePlannerTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	@Test
	fun `a round takes the near spots in order and leaves the far one`() {
		// Six Umber spots on a ring, 20 blocks apart, and one 300 blocks away.
		val spots = (0 until 6).joinToString(",") { "[$it,130,300,50]" }
		val ring = (0 until 6).joinToString(",") { "[$it,${(it + 1) % 6},20]" }
		val list = GlaciteSpots.parse("""{"spots":{"umber":[$spots,[100,130,300,50]]},"ways":[$ring,[0,6,300]]}""")
		val route = assertNotNull(RoutePlanner.plan(list, listOf(ore("umber", regrowTicks = 1_200.0)), 1.0))
		val order = route.stops.map { it.spot.index }
		assertEquals((0 until 6).toSet(), order.toSet())
		assertTrue(order.indices.all { abs(order[it] - order[(it + 1) % 6]) in listOf(1, 5) }, "not once round the ring: $order")
	}

	@Test
	fun `every ticked ore of the list has a stop and about the same time`() {
		// Glacite spots are five times as big as the Umber ones.
		val glacite = (0 until 4).joinToString(",") { "[$it,130,300,200]" }
		val umber = (0 until 12).joinToString(",") { "[$it,130,320,40]" }
		val ways = (0 until 15).joinToString(",") { "[$it,${it + 1},15]" }
		val list = GlaciteSpots.parse("""{"spots":{"glacite":[$glacite],"umber":[$umber]},"ways":[$ways]}""")
		val ores = listOf(ore("umber"), ore("glacite"), ore("tungsten"))
		val route = assertNotNull(RoutePlanner.plan(list, ores, 1.0))
		val time = times(route, ores)
		assertEquals(setOf("umber", "glacite"), time.keys)
		assertTrue(time.values.max() < 1.5 * time.values.min(), "$time")
	}

	@Test
	fun `one ore is mined out, several share the round`() {
		assertEquals(Double.POSITIVE_INFINITY, RoutePlanner.longestStayTicks(listOf(2_400.0)))
		val two = RoutePlanner.longestStayTicks(listOf(2_400.0, 2_400.0))
		val thirteen = RoutePlanner.longestStayTicks(List(13) { 2_400.0 })
		assertTrue(two in 1.0..600.0, "$two")
		assertTrue(thirteen < two, "$thirteen")
	}

	@Test
	fun `no ticked ore in the list means no round`() {
		assertNull(RoutePlanner.plan(GlaciteSpots.list(), emptyList(), 1.0))
		assertNull(RoutePlanner.plan(GlaciteSpots.list(), listOf(ore("mithril")), 1.0))
	}

	@Test
	fun `one ore of the bundled list fills a round longer than its regrowth`() {
		val list = GlaciteSpots.list()
		for (family in list.spots.keys) {
			val ore = ore(family)
			val route = assertNotNull(RoutePlanner.plan(list, listOf(ore), 0.85))
			assertEquals(route.stops.size, route.stops.distinctBy { it.spot.cell }.size)
			assertTrue(route.stops.all { it.family == family })
			val full = route.ticks >= RoutePlanner.ROUND_REGROWTHS * ore.regrowTicks
			assertTrue(full || route.stops.size == list.spots.getValue(family).size, "$family: ${route.stops.size} stops, ${route.ticks} ticks")
			assertTrue(route.ticks < 2 * ore.regrowTicks, "$family: ${route.ticks} ticks")
		}
	}

	@Test
	fun `many ores of the bundled list share one round that stays short`() {
		val list = GlaciteSpots.list()
		val metals = listOf("glacite", "umber", "tungsten")
		val gemstones = list.spots.keys - metals
		for (families in listOf(metals.drop(1), metals, gemstones.take(4), gemstones.toList(), metals + gemstones)) {
			val ores = families.map(::ore)
			val route = assertNotNull(RoutePlanner.plan(list, ores, 0.85))
			val time = times(route, ores)
			assertEquals(families.toSet(), time.keys)
			// Ruby has no spot for more than 15 s.
			assertTrue(time.values.min() > 0.4 * time.values.average(), "$families: $time")
			assertTrue(route.ticks < 6 * 60 * 20, "$families: ${route.ticks} ticks")
			assertTrue(route.stayTicks in 15.0 * 20..RoutePlanner.LONGEST_STAY_TICKS, "$families: ${route.stayTicks}")
		}
	}

	private fun ore(family: String, regrowTicks: Double = VeinRegrowth.regrowthMs(IslandType.DWARVEN_MINES, true, family)!! / 50.0) =
		RoutePlanner.Ore(family, 20.0, if (family.startsWith("gemstone:")) 0.136 else 3.13, regrowTicks)

	/** Mining ticks per ore in one round of [route]. */
	private fun times(route: RoutePlanner.Route, ores: List<RoutePlanner.Ore>): Map<String, Double> =
		route.stops.groupBy { it.family }.mapValues { (family, stops) ->
			val ore = ores.first { it.family == family }
			stops.sumOf { (it.spot.blocks * ore.ticksPerBlock).coerceAtMost(route.stayTicks) }
		}
}

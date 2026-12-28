package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.AutoMinerScoring
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.WaypointFeature
import de.xclipsen.ircbridge.XclipsenWaypoint
import de.xclipsen.ircbridge.XclipsenWaypointGroup
import de.xclipsen.ircbridge.autominer.MiningRoute.Check
import de.xclipsen.ircbridge.autominer.walk.GlaciteSpots
import de.xclipsen.ircbridge.autominer.walk.RoutePlanner
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MiningRouteTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val ores = listOf(RouteOre.UMBER, RouteOre.RUBY)

	private fun planned(ores: List<RouteOre> = this.ores): RoutePlanner.Route =
		assertNotNull(RoutePlanner.plan(GlaciteSpots.list(), ores.map { RoutePlanner.Ore(it.family, 20.0, 1.0, 2_400.0) }, 0.85))

	private fun group(ores: List<RouteOre> = this.ores) = MiningRoute.groupOf(planned(ores))

	@Test
	fun `the listed ores are the ones of the settings`() {
		assertEquals(GlaciteSpots.list().spots.keys, RouteOre.entries.mapTo(HashSet()) { it.family })
		for (ore in RouteOre.entries.filter { HypixelOres.isGemstone(it.family) }) assertEquals(HypixelOres.GEMSTONE_PREFIX + AutoMinerScoring.GEMSTONE_COLORS[ore.id], ore.family)
		RouteOre.entries.forEach { MiningRoute.regrowMs(it.family) }
	}

	@Test
	fun `a planned route comes back from its waypoint group as it was`() {
		val route = planned()
		val stored = WaypointFeature.normalizeGroups(mutableListOf(XclipsenWaypointGroup(), MiningRoute.groupOf(route)))
		val spots = MiningRoute.spots(assertNotNull(MiningRoute.find(stored)), ores)
		assertEquals(route.stops.map { it.spot.cell }, spots.map { it.cell })
		assertEquals(route.stops.map { setOf(it.family) }, spots.map { it.families })
		assertEquals(route.stops.indices.toList(), spots.map { it.waypoint })
	}

	@Test
	fun `a new route keeps how the player has the group shown`() {
		val groups = mutableListOf(XclipsenWaypointGroup(), group(listOf(RouteOre.UMBER)).apply { showNames = false })
		val stored = MiningRoute.store(planned(), groups)
		assertEquals(2, groups.size)
		assertEquals(groups[1], stored)
		assertEquals(false, stored.showNames)
		assertEquals(group().waypoints.map { it.name }, stored.waypoints.map { it.name })
		assertEquals(groups[1], MiningRoute.store(planned(), groups))
		val empty = mutableListOf<XclipsenWaypointGroup>()
		assertEquals(MiningRoute.store(planned(), empty), empty.single())
	}

	@Test
	fun `a waypoint counts with the ore of its name, one without for all ticked ores, a switched-off one not at all`() {
		val group = XclipsenWaypointGroup().apply {
			waypoints = mutableListOf(waypoint("ruby corner"), waypoint("Umber").apply { enabled = false }, waypoint("Waypoint"))
		}
		val spots = MiningRoute.spots(group, ores)
		assertEquals(listOf(0, 2), spots.map { it.waypoint })
		assertEquals(listOf(setOf("gemstone:red"), setOf("umber", "gemstone:red")), spots.map { it.families })
		assertEquals(listOf("Ruby", "Waypoint"), spots.map { it.label })
		assertEquals(180_000L, spots[1].regrowMs)
	}

	private fun waypoint(name: String) = XclipsenWaypoint().also { it.name = name }

	private fun pace(ticks: Double, spread: Double) = MiningRoute.pace(ores.map { RoutePlanner.Ore(it.family, ticks, spread, 2_400.0) })

	@Test
	fun `only the planner's own route is built anew`() {
		val group = group()
		val pace = pace(ticks = 20.0, spread = 3.0)
		val stamp = MiningRoute.stamp(group, ores, pace)
		assertEquals(Check.BUILD, MiningRoute.check(null, stamp, ores, pace))
		assertEquals(Check.KEEP, MiningRoute.check(group, stamp, ores, pace))
		assertEquals(Check.KEEP, MiningRoute.check(group, stamp, ores, pace(ticks = 24.0, spread = 3.0)))
		assertEquals(Check.KEEP, MiningRoute.check(group, stamp, ores, 0), "the pace is not known now")
		assertEquals(Check.BUILD, MiningRoute.check(group, stamp, ores, pace(ticks = 55.0, spread = 3.0)), "far less Mining Speed")
		assertEquals(Check.BUILD, MiningRoute.check(group, stamp, ores, pace(ticks = 20.0, spread = 1.0)), "far less Mining Spread")
		assertEquals(Check.BUILD, MiningRoute.check(group, MiningRoute.stamp(group, ores, 0), ores, pace), "built before the pace was known")
		assertEquals(Check.BUILD, MiningRoute.check(group, stamp, listOf(RouteOre.UMBER), pace))
	}

	@Test
	fun `an edited route is kept, whatever is ticked`() {
		val group = group()
		val stamp = MiningRoute.stamp(group, ores, 400)
		group.waypoints[0].x++
		assertEquals(Check.KEEP, MiningRoute.check(group, stamp, ores, 1_200))
		assertEquals(Check.EDITED, MiningRoute.check(group, stamp, listOf(RouteOre.TOPAZ), 400))
		assertEquals(Check.EDITED, MiningRoute.check(group, "", listOf(RouteOre.TOPAZ), 400))
		group.waypoints.forEach { it.enabled = false }
		assertEquals(Check.BUILD, MiningRoute.check(group, stamp, ores, 400), "an emptied route is none")
	}

	@Test
	fun `only a group on the Dwarven Mines is the route`() {
		val elsewhere = group().apply { island = IslandType.HUB.name }
		assertNull(MiningRoute.find(listOf(elsewhere)))
		assertNotNull(MiningRoute.find(listOf(elsewhere, group())))
	}
}

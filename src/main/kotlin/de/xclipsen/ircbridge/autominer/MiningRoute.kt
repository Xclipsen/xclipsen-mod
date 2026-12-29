package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.XclipsenWaypoint
import de.xclipsen.ircbridge.XclipsenWaypointGroup
import de.xclipsen.ircbridge.autominer.walk.GlaciteSpots
import de.xclipsen.ircbridge.autominer.walk.RoutePlanner
import net.minecraft.core.BlockPos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A spot of the route: its place among the group's waypoints, the cell the feet go to, and what is mined there. */
internal class RouteSpot(val waypoint: Int, val cell: Long, val families: Set<String>, val label: String, val regrowMs: Long)

/**
 * The Route Miner's route as what it is stored as: the ordered waypoint group [GROUP] on the Dwarven Mines, each waypoint
 * the block to stand on, named after the ore mined there. The group is the route: whatever is changed in it counts from
 * the next start. [stamp] keeps what the planner built and for what, so that only its own work is built anew ([check]).
 * Pure, unit-tested.
 */
internal object MiningRoute {
	const val GROUP = "Route Miner"

	/** What a start does about the stored route: [BUILD] a new one, or walk it as it is: the planner's ([KEEP]), the player's own ([EDITED]) or their own that is not for the ticked ores ([OTHER_ORES]). */
	enum class Check { BUILD, KEEP, EDITED, OTHER_ORES }

	fun find(groups: List<XclipsenWaypointGroup>): XclipsenWaypointGroup? =
		groups.firstOrNull { it.island == IslandType.DWARVEN_MINES.name && it.name.equals(GROUP, ignoreCase = true) }

	fun groupOf(route: RoutePlanner.Route): XclipsenWaypointGroup = XclipsenWaypointGroup().also { group ->
		group.name = GROUP
		group.island = IslandType.DWARVEN_MINES.name
		group.ordered = true
		group.waypoints = route.stops.mapTo(ArrayList()) { stop ->
			val ore = RouteOre.entries.first { it.family == stop.family }
			XclipsenWaypoint().also {
				it.x = BlockPos.getX(stop.spot.cell)
				it.y = BlockPos.getY(stop.spot.cell) - 1
				it.z = BlockPos.getZ(stop.spot.cell)
				it.name = ore.label
				it.colorHex = ore.color
			}
		}
	}

	/** Puts [route] into the route's group among [groups], a new one if there is none; how the player has it shown stays. */
	fun store(route: RoutePlanner.Route, groups: MutableList<XclipsenWaypointGroup>): XclipsenWaypointGroup {
		val planned = groupOf(route)
		val group = find(groups) ?: return planned.also(groups::add)
		group.waypoints = planned.waypoints
		group.ordered = true
		return group
	}

	/** The route is given up, the player's edits with it: the next start plans a new one. How the group is shown stays. */
	fun clear(groups: List<XclipsenWaypointGroup>) {
		find(groups)?.waypoints?.clear()
	}

	/** Whether [waypoint] is a spot of the route: switched on, and not somewhere without any ore. */
	fun isSpot(waypoint: XclipsenWaypoint): Boolean = waypoint.enabled && GlaciteSpots.list().isNear(cellOf(waypoint), ORE_RADIUS)

	/** The feet cell on the waypoint's block. */
	private fun cellOf(waypoint: XclipsenWaypoint): Long = BlockPos.asLong(waypoint.x, waypoint.y + 1, waypoint.z)

	/** The spots of [group] in order ([isSpot]); one whose name says no ore is mined for all [ticked] ones. */
	fun spots(group: XclipsenWaypointGroup, ticked: List<RouteOre>): List<RouteSpot> = group.waypoints.withIndex().filter { isSpot(it.value) }.map { (index, waypoint) ->
		val ores = RouteOre.named(waypoint.name)?.let(::listOf) ?: ticked
		RouteSpot(
			index, cellOf(waypoint), ores.mapTo(LinkedHashSet()) { it.family },
			if (ores.size == 1) ores.single().label else waypoint.name, ores.maxOfOrNull { regrowMs(it.family) } ?: 0L,
		)
	}

	fun regrowMs(family: String): Long = checkNotNull(VeinRegrowth.regrowthMs(IslandType.DWARVEN_MINES, glacite = true, family))

	/** How fast [ores] are mined, for the stamp: hundredths of a tick per block with the player's Mining Speed and Mining Spread. */
	fun pace(ores: List<RoutePlanner.Ore>): Int = (ores.sumOf { it.ticksPerBlock } / ores.size * 100).roundToInt()

	/** For the config: [group] was built for [ores] at this [pace] (0: not known). */
	fun stamp(group: XclipsenWaypointGroup, ores: List<RouteOre>, pace: Int): String =
		"${ores.joinToString(",") { it.id }}@$pace#${mark(group)}"

	/**
	 * A missing or empty route is built; so is one still as it was built ([stamp]) for other ores than the ticked ones or at a
	 * very different [pace], which decides how long a stay lasts. An edited one is never touched.
	 */
	fun check(group: XclipsenWaypointGroup?, stamp: String, ores: List<RouteOre>, pace: Int): Check {
		if (group == null || group.waypoints.isEmpty()) return Check.BUILD
		val builtFor = stamp.substringBefore('@')
		val sameOres = builtFor == ores.joinToString(",") { it.id }
		if (stamp.substringAfter('#', "") != mark(group)) {
			val wanted = ores.mapTo(HashSet()) { it.family }
			return if (spots(group, ores).flatMapTo(HashSet()) { it.families } == wanted) Check.EDITED else Check.OTHER_ORES
		}
		val builtAt = stamp.substringAfter('@').substringBefore('#').toIntOrNull() ?: 0
		val samePace = pace == 0 || max(pace, builtAt) <= min(pace, builtAt) * SAME_PACE
		return if (sameOres && samePace) Check.KEEP else Check.BUILD
	}

	/** Changes with every edit that counts for the route. */
	private fun mark(group: XclipsenWaypointGroup): String =
		Integer.toHexString(group.waypoints.joinToString(";") { "${it.x},${it.y},${it.z},${it.name},${it.enabled}" }.hashCode())

	/** A waypoint further (blocks) from every listed spot has no ore of the tunnels around it. */
	private const val ORE_RADIUS = 32.0

	/** Paces this close (times) make about the same route. */
	private const val SAME_PACE = 1.5

	/** A longer text is no stamp (config load). */
	const val MAX_STAMP_LENGTH = 200
}

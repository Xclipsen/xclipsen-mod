package de.xclipsen.ircbridge

import java.util.Collections
import java.util.IdentityHashMap

/**
 * The waypoint groups at one moment, for undo. [restore] writes the values back into the same group and waypoint objects,
 * so the editor's selection, its rows and its expanded groups survive. Groups that did not change since [previous] share
 * its copies.
 */
internal class WaypointState private constructor(private val groups: List<Entry>) {
	private class Entry(val live: XclipsenWaypointGroup, val values: XclipsenWaypointGroup, val points: List<XclipsenWaypoint>) {
		fun holds(group: XclipsenWaypointGroup): Boolean =
			live === group && points.size == group.waypoints.size && points.indices.all { points[it] === group.waypoints[it] } && sameGroup(values, group)
	}

	/** True while [current] has the same content, whatever objects hold it. */
	fun matches(current: List<XclipsenWaypointGroup>): Boolean =
		groups.size == current.size && groups.indices.all { sameGroup(groups[it].values, current[it]) }

	fun restore(into: MutableList<XclipsenWaypointGroup>) {
		into.clear()
		for (entry in groups) {
			entry.live.assign(entry.values)
			entry.points.forEachIndexed { index, point -> point.assign(entry.values.waypoints[index]) }
			entry.live.waypoints = entry.points.toMutableList()
			into += entry.live
		}
	}

	companion object {
		fun of(groups: List<XclipsenWaypointGroup>, previous: WaypointState? = null): WaypointState = WaypointState(
			groups.mapIndexed { index, group ->
				val known = previous?.groups?.getOrNull(index)?.takeIf { it.live === group } ?: previous?.groups?.firstOrNull { it.live === group }
				known?.takeIf { it.holds(group) } ?: Entry(group, group.copy(), group.waypoints.toList())
			},
		)

		private fun sameGroup(left: XclipsenWaypointGroup, right: XclipsenWaypointGroup): Boolean =
			left.name == right.name &&
				left.island == right.island &&
				left.ordered == right.ordered &&
				left.renderThroughWalls == right.renderThroughWalls &&
				left.waypointType == right.waypointType &&
				left.hideWithinBlocks == right.hideWithinBlocks &&
				left.showNames == right.showNames &&
				left.showFullRoute == right.showFullRoute &&
				left.routeLineThroughAll == right.routeLineThroughAll &&
				left.requireBlock == right.requireBlock &&
				left.waypoints.size == right.waypoints.size &&
				left.waypoints.indices.all { samePoint(left.waypoints[it], right.waypoints[it]) }

		private fun samePoint(left: XclipsenWaypoint, right: XclipsenWaypoint): Boolean =
			left.x == right.x &&
				left.y == right.y &&
				left.z == right.z &&
				left.name == right.name &&
				left.colorHex == right.colorHex &&
				left.alpha == right.alpha &&
				left.enabled == right.enabled &&
				left.etherwarp == right.etherwarp &&
				left.etherwarpChain == right.etherwarpChain
	}
}

/** Moving and copying several waypoints at once, also between groups; points are told apart by identity. */
internal object WaypointMoves {
	/**
	 * Takes [points] out of their groups and puts them into [target] before [before] (null: at its end), in the given
	 * order. False when [target] has no room for the ones that come from other groups; nothing changes then.
	 */
	fun move(groups: List<XclipsenWaypointGroup>, points: List<XclipsenWaypoint>, target: XclipsenWaypointGroup, before: XclipsenWaypoint?): Boolean {
		val moved = identitySet(points)
		val rest = target.waypoints.filterNot(moved::contains)
		if (rest.size + points.size > WaypointFeature.MAX_WAYPOINTS_PER_GROUP && points.size > target.waypoints.size - rest.size) return false
		val at = insertionIndex(target, rest, moved, before)
		for (group in groups) if (group !== target) group.waypoints.removeAll(moved::contains)
		target.waypoints = (rest.subList(0, at) + points + rest.subList(at, rest.size)).toMutableList()
		return true
	}

	/** Puts copies of [points] into [target] before [before] (null: at its end) and returns them; the caller checks the limits. */
	fun copy(points: List<XclipsenWaypoint>, target: XclipsenWaypointGroup, before: XclipsenWaypoint?): List<XclipsenWaypoint> {
		val copies = points.map(XclipsenWaypoint::copy)
		val at = target.waypoints.indexOfFirst { it === before }
		target.waypoints.addAll(if (at < 0) target.waypoints.size else at, copies)
		return copies
	}

	/** Moves [points] of [group] one place up or down as a block that closes up; false when they are at the end already. */
	fun step(group: XclipsenWaypointGroup, points: List<XclipsenWaypoint>, direction: Int): Boolean {
		val moved = identitySet(points)
		val rest = group.waypoints.filterNot(moved::contains)
		val edge = if (direction < 0) group.waypoints.indexOfFirst(moved::contains) else group.waypoints.indexOfLast(moved::contains)
		if (edge < 0) return false
		val restBefore = (0 until edge).count { group.waypoints[it] !in moved }
		val at = if (direction < 0) restBefore - 1 else restBefore + 1
		if (at !in 0..rest.size) return false
		group.waypoints = (rest.subList(0, at) + group.waypoints.filter(moved::contains) + rest.subList(at, rest.size)).toMutableList()
		return true
	}

	/** Where the block goes among the points that stay: before the next one from [before] on that is not moved itself. */
	private fun insertionIndex(target: XclipsenWaypointGroup, rest: List<XclipsenWaypoint>, moved: Set<XclipsenWaypoint>, before: XclipsenWaypoint?): Int {
		val from = target.waypoints.indexOfFirst { it === before }
		if (from < 0) return rest.size
		val next = target.waypoints.subList(from, target.waypoints.size).firstOrNull { it !in moved } ?: return rest.size
		return rest.indexOfFirst { it === next }
	}

	private fun identitySet(points: List<XclipsenWaypoint>): Set<XclipsenWaypoint> =
		Collections.newSetFromMap<XclipsenWaypoint>(IdentityHashMap()).also { it += points }
}

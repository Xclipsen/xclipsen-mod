package de.xclipsen.ircbridge

/**
 * Which point an ordered waypoint route moves on to from where the player stands. Pure logic, no Minecraft access.
 *
 * A point counts once per visit: after the route was on it, it counts again only once the player has left its reach.
 * So standing within reach of two points does not make the route jump between them, and a route moved by hand (command,
 * editor, etherwarp) stays where it was put.
 */
internal class RouteProgress(val size: Int) {
	/** Distance to each waypoint the player is within reach of (any number >= 0), negative for all others. */
	val distances = DoubleArray(size) { OUT_OF_REACH }
	/** Whether the route may move to the waypoint at all (its block is there). */
	val available = BooleanArray(size) { true }
	private val visited = BooleanArray(size)
	private var held = false

	/** The route was moved by hand: what is in reach now counts only after the player left it or the new current point. */
	fun hold() {
		held = true
	}

	/**
	 * The waypoint the route moves to, or -1 to stay on [current]. [route] holds the waypoint indices in route order.
	 * The next waypoint (after the last one: the first again) always counts, and so does [nextEtherwarp] even with walk
	 * points before it. [allowSkipping] allows later waypoints, [allowBackwards] the previous one, both any earlier one.
	 */
	fun advance(route: IntArray, current: Int, nextEtherwarp: Int, allowSkipping: Boolean, allowBackwards: Boolean): Int {
		val count = route.size
		val currentPosition = route.indexOf(current)
		if (currentPosition < 0 || count < 2) return -1
		val next = route[(currentPosition + 1) % count]
		val previous = route[(currentPosition - 1 + count) % count]
		if (held) {
			held = false
			for (index in 0 until size) if (distances[index] >= 0.0) visited[index] = true
		}
		val leftCurrent = visited[current] && distances[current] < 0.0
		for (index in 0 until size) if (distances[index] < 0.0) visited[index] = false
		if (distances[current] >= 0.0) visited[current] = true
		if (leftCurrent) {
			// Points so close together that the player never leaves their reach in between.
			visited[next] = false
			visited[previous] = false
		}
		var selected = -1
		var selectedDistance = Double.MAX_VALUE
		for (position in 0 until count) {
			val index = route[position]
			if (position == currentPosition || visited[index] || !available[index] || distances[index] < 0.0) continue
			val allowed = when {
				index == next || index == nextEtherwarp -> true
				index == previous -> allowBackwards
				position > currentPosition -> allowSkipping
				else -> allowBackwards && allowSkipping
			}
			if (!allowed) continue
			// Within reach of several: the next waypoint wins, otherwise the closest one.
			val distance = if (index == next) -1.0 else distances[index]
			if (distance < selectedDistance) {
				selected = index
				selectedDistance = distance
			}
		}
		if (selected >= 0) {
			visited[selected] = true
			if (selected == nextEtherwarp || route.indexOf(selected) > currentPosition) pass(route, current, selected)
		}
		return selected
	}

	/** The route went from [from] straight to [to]: the points between count as visited, so it does not go back to one. */
	fun pass(route: IntArray, from: Int, to: Int) {
		for (index in route) if (isBetween(route, from, index, to)) visited[index] = true
	}

	companion object {
		const val OUT_OF_REACH = -1.0

		/** Whether [index] comes after [from] and before [to] when walking [route] forward from [from]. */
		fun isBetween(route: IntArray, from: Int, index: Int, to: Int): Boolean {
			val start = route.indexOf(from)
			val position = route.indexOf(index)
			val end = route.indexOf(to)
			if (start < 0 || position < 0 || end < 0) return false
			val steps = Math.floorMod(position - start, route.size)
			return steps > 0 && steps < Math.floorMod(end - start, route.size)
		}
	}
}

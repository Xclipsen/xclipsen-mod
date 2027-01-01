package de.xclipsen.ircbridge

import kotlin.math.hypot

/** Distances on the waypoint map, in screen pixels. */
internal object MapSegments {
	/** How far ([px], [py]) is from the line between ([ax], [ay]) and ([bx], [by]), its ends included. */
	fun distance(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
		val t = along(px, py, ax, ay, bx, by)
		return hypot(ax + (bx - ax) * t - px, ay + (by - ay) * t - py)
	}

	/** Where on that line (0 at its start, 1 at its end) the point nearest to ([px], [py]) lies. */
	fun along(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
		val dx = bx - ax
		val dy = by - ay
		val square = dx * dx + dy * dy
		return if (square == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / square).coerceIn(0.0, 1.0)
	}
}

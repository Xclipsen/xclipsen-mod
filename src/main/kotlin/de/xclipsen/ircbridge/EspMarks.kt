package de.xclipsen.ircbridge

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.roundToInt

/** Which targets of a Custom ESP scan are marked, and what their label says. Pure. */
internal object EspMarks {
	/** [targets] (nearest first per rule) without those a rule with [EspRule.nearestOnly] does not mark. */
	fun <T> marked(targets: List<T>, rule: (T) -> EspRule): List<T> {
		if (targets.none { rule(it).nearestOnly }) return targets
		val shown = HashSet<String>()
		return targets.filter { target -> rule(target).let { !it.nearestOnly || shown.add(it.id) } }
	}

	/** [name] without the level and the health of a nametag, which [label] and a title say better or not at all. */
	fun plainName(name: String): String = MobNametag.parse(name)?.name ?: name

	/** The label with its details, e.g. `Crypt Ghoul 1.5K/2.0K HP 12m`; without [health] only the distance. */
	fun label(name: String, distance: Double, health: Double?, maxHealth: Double?): String = buildString {
		append(plainName(name))
		if (health != null) {
			append(' ').append(TrackerFormat.compact(health))
			if (maxHealth != null) append('/').append(TrackerFormat.compact(maxHealth))
			append(" HP")
		}
		append(' ').append(distance.roundToInt()).append('m')
	}
}

/**
 * Where the arrow to a target outside the view sits: on the edge of the screen, in the direction to turn to. One object is
 * placed again and again, so a frame allocates nothing. Pure.
 */
internal class EspEdgeArrow {
	var x = 0f
		private set
	var y = 0f
		private set
	/** Radians, clockwise on the screen: 0 points right, a quarter turn points down. */
	var angle = 0f
		private set

	/**
	 * Places the arrow for a target [right], [up] and [forward] of the camera (negative: left, below, behind), [margin] away
	 * from the edge of a [width] x [height] screen. [tanX] and [tanY] are the tangents of half the field of view. False when
	 * the target is in view and needs no arrow.
	 */
	fun place(right: Double, up: Double, forward: Double, tanX: Double, tanY: Double, width: Int, height: Int, margin: Int): Boolean {
		if (forward > 0.0 && abs(right) <= forward * tanX && abs(up) <= forward * tanY) return false
		var dx = right
		var dy = -up
		// Exactly behind: any way round is right, and the bottom is where one expects it.
		if (abs(dx) < EPSILON && abs(dy) < EPSILON) {
			dx = 0.0
			dy = 1.0
		}
		val halfWidth = width / 2.0
		val halfHeight = height / 2.0
		val scale = min(
			if (abs(dx) < EPSILON) Double.MAX_VALUE else (halfWidth - margin).coerceAtLeast(0.0) / abs(dx),
			if (abs(dy) < EPSILON) Double.MAX_VALUE else (halfHeight - margin).coerceAtLeast(0.0) / abs(dy),
		)
		x = (halfWidth + dx * scale).toFloat()
		y = (halfHeight + dy * scale).toFloat()
		angle = atan2(dy, dx).toFloat()
		return true
	}

	private companion object {
		const val EPSILON = 1.0e-6
	}
}

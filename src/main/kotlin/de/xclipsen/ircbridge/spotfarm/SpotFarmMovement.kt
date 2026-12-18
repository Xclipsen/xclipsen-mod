package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.automation.travel.SteerKeys
import de.xclipsen.ircbridge.automation.travel.WalkModel
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * How the farm bot moves: when it may use the AOTV teleports of the travel layer, and when it chases a close target
 * directly instead of asking the planner (and with which keys). Following a moving target is the travel layer's job
 * (`TravelTrip.goTo` every tick keeps the route and throttles the replans). Pure.
 */
object SpotFarmMovement {
	/** A target this close (blocks from the eyes) and in a straight line is chased with the movement keys, no plan. */
	const val DIRECT_CHASE_DISTANCE = 5.0
	/**
	 * Hysteresis of the choice between the direct chase and a planned trip: a running chase goes on up to this much
	 * farther, a running trip hands over to the chase only this much closer, so the two do not flip every few ticks.
	 */
	const val CHASE_HYSTERESIS = 1.0
	/** A target this much higher or lower than the player stands on another level. */
	const val OTHER_LEVEL_HEIGHT = 2.0
	/** The direct chase sprints when the target is farther than this (horizontal blocks) and straight ahead. */
	const val SPRINT_DISTANCE = 3.0
	/**
	 * In range after a trip or a chase, forward stays down only while the run's coast with it still ends at least this
	 * far (feet to feet, horizontal) from the target; then it is let go and the run coasts into the fight.
	 */
	const val STAND_DISTANCE = 1.5
	/** The trip toward a target ends this much inside the attack range (see [tripRadius]). */
	const val TRIP_RANGE_MARGIN = 0.2
	/** The reaction after a kill: at least this long, plus up to [REACTION_SPREAD_MS] scaled by the variation. */
	const val REACTION_MIN_MS = 150L
	const val REACTION_SPREAD_MS = 150.0

	enum class Approach {
		/** Close and in a straight line: the bot holds the movement keys toward it. */
		DIRECT,
		/** Anything else: a plan of the travel layer. */
		PLAN,
	}

	/** Movement keys for one tick of the direct chase; an allocation-free bit set. */
	@JvmInline
	value class ChaseKeys(val bits: Int) {
		val forward: Boolean get() = bits and FORWARD != 0
		val left: Boolean get() = bits and LEFT != 0
		val right: Boolean get() = bits and RIGHT != 0
		val sprint: Boolean get() = bits and SPRINT != 0
		val jump: Boolean get() = bits and JUMP != 0
		val back: Boolean get() = bits and BACK != 0
		val sneak: Boolean get() = bits and SNEAK != 0
		val none: Boolean get() = bits == 0

		override fun toString(): String = buildString {
			if (forward) append("forward ")
			if (left) append("left ")
			if (right) append("right ")
			if (sprint) append("sprint ")
			if (jump) append("jump ")
			if (back) append("back ")
			if (sneak) append("sneak ")
		}.trim().ifEmpty { "none" }

		companion object {
			const val FORWARD = 1
			const val LEFT = 2
			const val RIGHT = 4
			const val SPRINT = 8
			const val JUMP = 16
			/** The multi-hit fight's spacing ([SpotFarmSpacing]): back off sneaking. */
			const val BACK = SpotFarmSpacing.BACK
			const val SNEAK = SpotFarmSpacing.SNEAK
			val NONE = ChaseKeys(0)
		}
	}

	/** Teleport edges on the way to the spot: Teleport Shortcuts on and an AOTV/AOTE in the hotbar. */
	fun teleportsToSpot(option: Boolean, hasAotv: Boolean): Boolean = option && hasAotv

	/**
	 * Teleport edges for a target inside the area: as [teleportsToSpot], and the target is at least [minDistance] blocks
	 * away, on another level or behind an obstacle. The planner still decides by time whether a teleport pays off.
	 */
	fun teleportsInArea(option: Boolean, hasAotv: Boolean, distance: Double, minDistance: Int, otherLevel: Boolean, obstructed: Boolean): Boolean =
		teleportsToSpot(option, hasAotv) && (distance >= minDistance || otherLevel || obstructed)

	fun otherLevel(playerY: Double, targetY: Double): Boolean = abs(targetY - playerY) >= OTHER_LEVEL_HEIGHT

	/**
	 * Direct chase for a close target in a straight line, else a plan, with hysteresis: a running chase ([chasing])
	 * keeps going up to [CHASE_HYSTERESIS] farther, a running trip ([tripRunning]) gives way to the chase only that much
	 * closer.
	 */
	fun approach(distance: Double, straightLine: Boolean, chasing: Boolean = false, tripRunning: Boolean = false): Approach {
		val limit = when {
			chasing -> DIRECT_CHASE_DISTANCE + CHASE_HYSTERESIS
			tripRunning -> DIRECT_CHASE_DISTANCE - CHASE_HYSTERESIS
			else -> DIRECT_CHASE_DISTANCE
		}
		return if (distance <= limit && straightLine) Approach.DIRECT else Approach.PLAN
	}

	/**
	 * The direct chase's keys for a target [dx], [dz] blocks away (horizontal) seen with view yaw [yawDegrees]
	 * (Minecraft's: 0 = +Z, 90 = -X), the travel layer's steering ([SteerKeys]): forward while it lies within a wide
	 * angle, with a strafe toward its side while it lies off to the side, the strafe alone farther round, nothing while
	 * the camera still turns toward it from behind; sprint when it is far and straight ahead; jump when walking forward
	 * is [blocked] on the ground, unless the step height in force walks up the step ([stepsUp], the Autostep Talisman).
	 */
	fun chaseKeys(yawDegrees: Float, dx: Double, dz: Double, blocked: Boolean, onGround: Boolean, stepsUp: Boolean = false): ChaseKeys {
		val horizontal = sqrt(dx * dx + dz * dz)
		if (horizontal < 1e-3) return ChaseKeys.NONE
		val delta = wrapDegrees(Math.toDegrees(atan2(-dx, dz)) - yawDegrees)
		var bits = SteerKeys.keys(delta)
		if (bits == 0) return ChaseKeys.NONE
		if (bits == SteerKeys.FORWARD && horizontal > SPRINT_DISTANCE) bits = bits or ChaseKeys.SPRINT
		if (blocked && onGround && !stepsUp && bits and ChaseKeys.FORWARD != 0) bits = bits or ChaseKeys.JUMP
		return ChaseKeys(bits)
	}

	/**
	 * The radius of a trip toward a target the bot attacks within [range] (blocks from its eyes to the target's box):
	 * on the same level the eyes reach the box about a box half-width before the feet are [range] apart, so the fight
	 * takes over before the trip would end, and a trip that does end is always in range.
	 */
	fun tripRadius(range: Double): Double = (range - TRIP_RANGE_MARGIN).coerceAtLeast(1.0)

	/**
	 * In range, whether forward stays down: the run [distance] blocks (feet, horizontal) from the target, closing at
	 * [closing] blocks per tick, with one more tick of [push], still coasts to rest at least [STAND_DISTANCE] away.
	 */
	fun keepsClosing(distance: Double, closing: Double, push: Double): Boolean =
		distance - (closing + push) * WalkModel.COAST_FACTOR >= STAND_DISTANCE

	/** The reaction after a kill (ms): [REACTION_MIN_MS] plus a jitter that grows with the macro [variation] (0..1). */
	fun reactionMs(variation: Double, random: java.util.Random): Long =
		REACTION_MIN_MS + (random.nextDouble() * REACTION_SPREAD_MS * (0.25 + 0.75 * variation.coerceIn(0.0, 1.0))).toLong()

	private fun wrapDegrees(degrees: Double): Double {
		var wrapped = degrees % 360.0
		if (wrapped >= 180.0) wrapped -= 360.0
		if (wrapped < -180.0) wrapped += 360.0
		return wrapped
	}
}

package de.xclipsen.ircbridge.spotfarm

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * How the farm bot moves: when it may use the AOTV/AOTE teleport edges of the travel layer, when it chases a close
 * target directly instead of asking the planner (and with which keys), and when a new plan request is due (never one
 * per tick). Pure.
 */
object SpotFarmMovement {
	/** A target this close (blocks from the eyes) and in a straight line is chased with the movement keys, no plan. */
	const val DIRECT_CHASE_DISTANCE = 5.0
	/** A running plan is replaced once the target stands this far from the plan's goal. */
	const val REPLAN_DISTANCE = 3.0
	/** At most one plan request per this many milliseconds. */
	const val REPLAN_INTERVAL_MS = 1_000L
	/** A target this much higher or lower than the player stands on another level. */
	const val OTHER_LEVEL_HEIGHT = 2.0
	/** The direct chase walks straight on within this angle between the view and the target. */
	const val STRAIGHT_DEGREES = 25.0
	/** Beyond [STRAIGHT_DEGREES] up to this angle it walks on and strafes toward the target; beyond, it turns first. */
	const val STRAFE_DEGREES = 70.0
	/** The direct chase sprints when the target is farther than this (horizontal blocks) and straight ahead. */
	const val SPRINT_DISTANCE = 3.0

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
		val none: Boolean get() = bits == 0

		override fun toString(): String = buildString {
			if (forward) append("forward ")
			if (left) append("left ")
			if (right) append("right ")
			if (sprint) append("sprint ")
			if (jump) append("jump ")
		}.trim().ifEmpty { "none" }

		companion object {
			const val FORWARD = 1
			const val LEFT = 2
			const val RIGHT = 4
			const val SPRINT = 8
			const val JUMP = 16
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

	/** Direct chase for a close target in a straight line, else a plan. */
	fun approach(distance: Double, straightLine: Boolean): Approach =
		if (distance <= DIRECT_CHASE_DISTANCE && straightLine) Approach.DIRECT else Approach.PLAN

	/**
	 * Whether to request a plan now: never within [REPLAN_INTERVAL_MS] of the last request; otherwise when no plan runs,
	 * or when the target stands more than [REPLAN_DISTANCE] from the running plan's goal.
	 */
	fun replanDue(planActive: Boolean, goalToTarget: Double, sinceLastRequestMs: Long): Boolean =
		sinceLastRequestMs >= REPLAN_INTERVAL_MS && (!planActive || goalToTarget > REPLAN_DISTANCE)

	/**
	 * The direct chase's keys for a target [dx], [dz] blocks away (horizontal) seen with view yaw [yawDegrees]
	 * (Minecraft's: 0 = +Z, 90 = -X): forward when it lies ahead, plus a strafe toward its side when it lies off to
	 * the side, nothing while the camera still turns toward it; sprint when it is far and straight ahead; jump when
	 * walking forward is [blocked] on the ground (a step).
	 */
	fun chaseKeys(yawDegrees: Float, dx: Double, dz: Double, blocked: Boolean, onGround: Boolean): ChaseKeys {
		val horizontal = sqrt(dx * dx + dz * dz)
		if (horizontal < 1e-3) return ChaseKeys.NONE
		val delta = wrapDegrees(Math.toDegrees(atan2(-dx, dz)) - yawDegrees)
		val off = abs(delta)
		if (off > STRAFE_DEGREES) return ChaseKeys.NONE
		var bits = ChaseKeys.FORWARD
		// Yaw grows clockwise seen from above: a target at a larger yaw lies to the right.
		if (off > STRAIGHT_DEGREES) bits = bits or if (delta > 0.0) ChaseKeys.RIGHT else ChaseKeys.LEFT
		else if (horizontal > SPRINT_DISTANCE) bits = bits or ChaseKeys.SPRINT
		if (blocked && onGround) bits = bits or ChaseKeys.JUMP
		return ChaseKeys(bits)
	}

	private fun wrapDegrees(degrees: Double): Double {
		var wrapped = degrees % 360.0
		if (wrapped >= 180.0) wrapped -= 360.0
		if (wrapped < -180.0) wrapped += 360.0
		return wrapped
	}
}

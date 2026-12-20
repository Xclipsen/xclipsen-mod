package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.hideonleaf.HideonleafAutostep
import de.xclipsen.ircbridge.hideonleaf.HideonleafWalkModel
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Steering along a [WalkPath] (pure, unit-tested; the client side is [CommissionWalker]). Each tick, from the feet and
 * the horizontal speed, it moves on past every reached waypoint and returns a [Steer]:
 * - where the feet should head: a pursuit point [lookahead] blocks along the polyline (more at speed), cut back to the
 *   next waypoint when the straight body line there is not clear ground ([WalkCells.lineClear]), and never past the
 *   start of a jump or drop or the end;
 * - where the camera looks: the ground [LOOK_AHEAD] blocks along the path;
 * - [Steer.jump] in front of a rise the step height in force does not walk up ([jumpsRise]: a planned jump, or a step
 *   the Autostep talisman planned while a sneak or its removal has taken it away), [Steer.sprint] on long straight
 *   stretches of normal ground, [Steer.brake]
 *   when the coast of a released run ([coastFactor]: speed · [HideonleafWalkModel.COAST_FACTOR] on normal ground, about
 *   four times that on ice) already reaches the end while the feet move towards it, and on slippery ground above
 *   [SLIPPERY_MAX_SPEED] (Glacite is packed ice: a run there builds up speed and coasts for blocks);
 * - [Steer.progress]: how far along the polyline the feet are (arc length), for stall detection, and [Steer.offPath]:
 *   how far they are from it.
 */
internal class WalkFollower(private val cells: WarpCells, val path: WalkPath) {
	class Steer {
		var targetX = 0.0
		var targetZ = 0.0
		var lookX = 0.0
		var lookY = 0.0
		var lookZ = 0.0
		var jump = false
		var sprint = false
		var brake = false
		var arrived = false
		var progress = 0.0
		var offPath = 0.0
		var remaining = 0.0
		var segment = 0
	}

	/** Index of the waypoint the feet head for (the segment from waypoint - 1 to it). */
	var segment = 1
		private set

	private val steer = Steer()
	private val last = path.waypoints.size - 1
	private val cumulative = DoubleArray(path.waypoints.size).also {
		for (i in 1 until it.size) it[i] = it[i - 1] + segmentLength(i)
	}

	/**
	 * One tick: feet at ([x], [y], [z]) moving at ([vx], [vz]) blocks per tick on ground of [friction] (the block under
	 * the feet, [NORMAL_FRICTION] for most blocks, 0.98 for ice and packed ice), with the step height in force
	 * ([stepHeight], the live attribute) and the sneak the server has ([sneak]: the Autostep talisman is off while it).
	 */
	fun update(
		x: Double, y: Double, z: Double, vx: Double, vz: Double, onGround: Boolean, friction: Double = NORMAL_FRICTION,
		stepHeight: Double = WalkPhysics.VANILLA_STEP_HEIGHT, sneak: Boolean = false,
	): Steer {
		val speed = sqrt(vx * vx + vz * vz)
		val slippery = friction > NORMAL_FRICTION + 0.01
		val result = steer
		result.jump = false
		result.sprint = false
		result.brake = false
		result.arrived = false
		if (last == 0) {
			result.arrived = true
			fillTarget(result, path.pointX(0), path.pointZ(0))
			return result
		}
		while (segment <= last && reached(segment, x, y, z, speed, onGround)) segment++
		if (segment > last) {
			result.arrived = true
			segment = last
			fillTarget(result, path.pointX(last), path.pointZ(last))
			result.progress = cumulative[last]
			result.remaining = 0.0
			result.offPath = 0.0
			look(result, cumulative[last])
			return result
		}
		val ax = path.pointX(segment - 1)
		val az = path.pointZ(segment - 1)
		val bx = path.pointX(segment)
		val bz = path.pointZ(segment)
		val length = segmentLength(segment)
		val t = if (length < 1.0E-9) 1.0 else (((x - ax) * (bx - ax) + (z - az) * (bz - az)) / (length * length)).coerceIn(0.0, 1.0)
		val px = ax + (bx - ax) * t
		val pz = az + (bz - az) * t
		result.offPath = sqrt((x - px) * (x - px) + (z - pz) * (z - pz))
		result.progress = cumulative[segment - 1] + t * length
		result.remaining = cumulative[last] - result.progress
		result.segment = segment
		val kind = path.segmentKind(segment)
		if (kind != WalkCells.WALK) {
			// A jump or drop heads straight for its landing cell.
			fillTarget(result, bx, bz)
			result.jump = kind == WalkCells.JUMP && onGround && jumpsRise(path.pointFeet(segment) - y, stepHeight, sneak) &&
				horizontal(x, z, bx, bz) < JUMP_DISTANCE
		} else {
			val ahead = lookahead(speed)
			val stop = stopIndex(segment)
			pursue(result, result.progress + ahead, stop)
			// The chord from the feet must stay on clear ground; else head for the next waypoint itself.
			val y0 = BlockPos.getY(path.cells[path.waypoints[segment - 1]])
			if (!WalkCells.lineClear(cells, x, z, result.targetX, result.targetZ, y0, path.pointFeet(segment - 1))) {
				fillTarget(result, bx, bz)
			}
			result.sprint = !slippery && straightAhead(segment, result.progress) > SPRINT_STRAIGHT && speed > SPRINT_MIN_SPEED
			// A step planned with a higher step height than the one in force now (the talisman off while sneaking): jump it.
			result.jump = onGround && jumpsRise(path.pointFeet(segment) - y, stepHeight, sneak, planned = false) &&
				horizontal(x, z, bx, bz) < JUMP_DISTANCE
		}
		// Coasting in: a released run still slides speed · coast factor blocks; brake only while the feet move towards the
		// end (past it or drifting off, the keys steer back).
		if (kind == WalkCells.WALK && isLastWalk(segment)) {
			val ex = path.pointX(last) - x
			val ez = path.pointZ(last) - z
			val toEnd = sqrt(ex * ex + ez * ez)
			val approaching = vx * ex + vz * ez > 0.0
			if (approaching && toEnd < speed * coastFactor(friction) + BRAKE_MARGIN) result.brake = true
		}
		// On ice the run is held at a walking pace: released above it, it glides on.
		if (slippery && kind == WalkCells.WALK && speed > SLIPPERY_MAX_SPEED) result.brake = true
		look(result, result.progress + LOOK_AHEAD)
		return result
	}

	private fun horizontal(x: Double, z: Double, bx: Double, bz: Double): Double = sqrt((bx - x) * (bx - x) + (bz - z) * (bz - z))

	/** Every segment from [index] to the end is a walk (the end can be coasted into). */
	private fun isLastWalk(index: Int): Boolean {
		for (i in index..last) if (path.segmentKind(i) != WalkCells.WALK) return false
		return true
	}

	private fun reached(index: Int, x: Double, y: Double, z: Double, speed: Double, onGround: Boolean): Boolean {
		val bx = path.pointX(index)
		val bz = path.pointZ(index)
		val feet = path.pointFeet(index)
		val dx = bx - x
		val dz = bz - z
		val distance = sqrt(dx * dx + dz * dz)
		val kind = path.segmentKind(index)
		if (index == last) {
			// A drop onto the spot keeps the run's momentum through the fall: landed near it is there (the ore is in reach).
			if (kind == WalkCells.DROP) return abs(y - feet) < 0.3 && onGround && distance < DROP_END_RADIUS
			if (abs(y - feet) > LEVEL_TOLERANCE) return false
			return distance < END_RADIUS || (distance < END_STANDING_RADIUS && speed < STANDING_SPEED && onGround)
		}
		return when (kind) {
			// Landed on the higher or lower cell, near its centre line.
			WalkCells.JUMP -> y >= feet - 0.05 && onGround && distance < LANDED_RADIUS
			WalkCells.DROP -> abs(y - feet) < 0.3 && onGround && distance < LANDED_RADIUS
			else -> {
				if (abs(y - feet) > LEVEL_TOLERANCE) return false
				// Passed the waypoint's perpendicular, or close to it.
				val ax = path.pointX(index - 1)
				val az = path.pointZ(index - 1)
				val length = segmentLength(index)
				val along = if (length < 1.0E-9) 1.0 else ((x - ax) * (bx - ax) + (z - az) * (bz - az)) / (length * length)
				distance < max(PASS_RADIUS, speed * 1.5) || (along >= 1.0 && distance < PASS_RADIUS * 2.5)
			}
		}
	}

	/** The pursuit point at arc length [at], not past waypoint [stop]. */
	private fun pursue(result: Steer, at: Double, stop: Int) {
		val target = minOf(at, cumulative[stop])
		var index = segment
		while (index < stop && cumulative[index] < target) index++
		val from = cumulative[index - 1]
		val length = segmentLength(index)
		val t = if (length < 1.0E-9) 1.0 else ((target - from) / length).coerceIn(0.0, 1.0)
		fillTarget(
			result,
			path.pointX(index - 1) + (path.pointX(index) - path.pointX(index - 1)) * t,
			path.pointZ(index - 1) + (path.pointZ(index) - path.pointZ(index - 1)) * t,
		)
	}

	/** The last waypoint the pursuit may reach from [index]: the start of the next jump or drop, or the end. */
	private fun stopIndex(index: Int): Int {
		for (i in index..last) if (path.segmentKind(i) != WalkCells.WALK) return i - 1
		return last
	}

	/** Straight walking distance ahead of arc length [progress]: up to the next sharp turn, jump, drop or the end. */
	private fun straightAhead(index: Int, progress: Double): Double {
		var i = index
		while (i < last) {
			if (path.segmentKind(i + 1) != WalkCells.WALK || turnAngle(i) > SHARP_TURN) break
			i++
		}
		return cumulative[i] - progress
	}

	/** Turn (degrees) at waypoint [index] between the segment into it and the one out of it. */
	fun turnAngle(index: Int): Double {
		if (index <= 0 || index >= last) return 0.0
		val ax = path.pointX(index) - path.pointX(index - 1)
		val az = path.pointZ(index) - path.pointZ(index - 1)
		val bx = path.pointX(index + 1) - path.pointX(index)
		val bz = path.pointZ(index + 1) - path.pointZ(index)
		val a = sqrt(ax * ax + az * az)
		val b = sqrt(bx * bx + bz * bz)
		if (a < 1.0E-9 || b < 1.0E-9) return 0.0
		return Math.toDegrees(acos(((ax * bx + az * bz) / (a * b)).coerceIn(-1.0, 1.0)))
	}

	private fun look(result: Steer, at: Double) {
		val target = at.coerceAtMost(cumulative[last])
		var index = 1
		while (index < last && cumulative[index] < target) index++
		val from = cumulative[index - 1]
		val length = segmentLength(index)
		val t = if (length < 1.0E-9) 1.0 else ((target - from) / length).coerceIn(0.0, 1.0)
		result.lookX = path.pointX(index - 1) + (path.pointX(index) - path.pointX(index - 1)) * t
		result.lookZ = path.pointZ(index - 1) + (path.pointZ(index) - path.pointZ(index - 1)) * t
		result.lookY = path.pointFeet(index - 1) + (path.pointFeet(index) - path.pointFeet(index - 1)) * t
	}

	private fun fillTarget(result: Steer, x: Double, z: Double) {
		result.targetX = x
		result.targetZ = z
	}

	private fun segmentLength(index: Int): Double {
		val dx = path.pointX(index) - path.pointX(index - 1)
		val dz = path.pointZ(index) - path.pointZ(index - 1)
		return sqrt(dx * dx + dz * dz)
	}

	companion object {
		/** Camera look point: this far along the path. */
		const val LOOK_AHEAD = 3.5

		/** Pursuit distance: [MIN_LOOKAHEAD] standing, plus [LOOKAHEAD_PER_SPEED] per block/tick, at most [MAX_LOOKAHEAD]. */
		const val MIN_LOOKAHEAD = 1.0
		const val MAX_LOOKAHEAD = 2.6
		const val LOOKAHEAD_PER_SPEED = 3.0

		fun lookahead(speed: Double): Double = (MIN_LOOKAHEAD + LOOKAHEAD_PER_SPEED * speed).coerceIn(MIN_LOOKAHEAD, MAX_LOOKAHEAD)

		/** Friction of normal ground (vanilla's default block friction). */
		const val NORMAL_FRICTION = 0.6

		/** Above this speed (blocks per tick) on slippery ground the keys are released. */
		const val SLIPPERY_MAX_SPEED = 0.14

		/**
		 * Coast of a released run per unit of speed on ground of [friction]: vanilla keeps friction · 0.91 of the motion
		 * per tick on the ground, so a run of speed v still slides v / (1 - friction · 0.91): [HideonleafWalkModel.COAST_FACTOR]
		 * (2.2) on normal ground, 9.2 on ice and packed ice.
		 */
		fun coastFactor(friction: Double): Double = 1.0 / (1.0 - (friction * GROUND_KEEP).coerceIn(0.0, 0.99))

		/** Share of the horizontal motion that stays per tick on the ground, per unit of friction (vanilla). */
		private const val GROUND_KEEP = 0.91

		/** A walk waypoint counts as passed this close (blocks), or past its perpendicular within 2.5 times that. */
		const val PASS_RADIUS = 0.45

		/** The end counts as reached this close, or this close at rest. */
		const val END_RADIUS = 0.3
		const val END_STANDING_RADIUS = 0.6
		const val STANDING_SPEED = 0.06

		/** A jump or drop has landed this close to its cell's centre. */
		const val LANDED_RADIUS = 0.75

		/**
		 * A drop onto the end has arrived once landed this close: the run carries 1 to 1.4 blocks on through the fall
		 * (walking back to the centre made such trips 1.5 to 1.7 times their length in the sim).
		 */
		const val DROP_END_RADIUS = 1.5

		/** Feet more than this off a waypoint's floor have not reached it (still in the air, or below). */
		const val LEVEL_TOLERANCE = 0.65

		/** The jump key goes down this close (horizontal, to the higher cell's centre) to the step. */
		const val JUMP_DISTANCE = 1.3

		/** A planned jump takes the key from this rise on (vanilla's step less a margin for the feet's float error). */
		private const val PLANNED_JUMP_RISE = WalkPhysics.VANILLA_STEP_HEIGHT - 0.1

		/** A planned walk jumps only a rise above vanilla's step (one the Autostep talisman was to walk up). */
		private const val WALKED_JUMP_RISE = WalkPhysics.VANILLA_STEP_HEIGHT + 0.01

		/**
		 * A rise of [rise] blocks ahead needs the jump key: a [planned] jump or a planned walk up a higher step that the
		 * step height in force does not walk up ([HideonleafAutostep.stepsUpNow]: the Autostep talisman, unsneaked).
		 */
		fun jumpsRise(rise: Double, stepHeight: Double, sneak: Boolean, planned: Boolean = true): Boolean =
			rise > (if (planned) PLANNED_JUMP_RISE else WALKED_JUMP_RISE) && !HideonleafAutostep.stepsUpNow(stepHeight, rise, sneak)

		/** Sprinting only with more straight path than this ahead, and once moving. */
		const val SPRINT_STRAIGHT = 4.0
		const val SPRINT_MIN_SPEED = 0.08

		/** Turns sharper than this (degrees) end a straight stretch. */
		const val SHARP_TURN = 40.0

		/** Forward is released when the coast reaches within this of the end. */
		const val BRAKE_MARGIN = 0.15
	}
}

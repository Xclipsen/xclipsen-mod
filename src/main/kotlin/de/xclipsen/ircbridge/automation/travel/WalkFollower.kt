package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Steering along a [WalkPath] (pure, unit-tested). Each tick, from the feet and
 * the horizontal speed, it moves on past every reached waypoint and returns a [Steer]:
 * - where the feet should head: the furthest point up to [ahead] blocks along the polyline that the body reaches in a
 *   straight line on ground it walks by itself ([WalkCells.lineWalkable]), never past the start of a jump or drop or the
 *   end. It moves on smoothly ([REACH_GROWTH]), so corners come out round and never cut over an edge;
 * - where the camera looks: that way, at least [MIN_LOOK] blocks ahead, and [ahead] blocks along the path for the height;
 * - [Steer.jump] in front of a rise the step height in force does not walk up ([jumpsRise]: a planned jump, or a step
 *   the Autostep talisman planned while a sneak or its removal has taken it away), [Steer.sprint] while the way ahead is
 *   clear on normal ground, [Steer.brake] when the coast of a released run ([coastFactor]: 2.2
 *   blocks per block/tick of speed on normal ground, about four times that on ice) already reaches the end while the
 *   feet move towards it, before a drop the run would fly too far off ([WalkEdges.landsSafely]), and on slippery ground
 *   above the speed that still coasts to a stop on clear ground ([iceSpeed]; Glacite is packed ice), already when the run
 *   comes onto it ([slippery]);
 * - [Steer.progress]: how far along the polyline the feet are (arc length), for stall detection, and [Steer.offPath]:
 *   how far they are from it.
 */
internal class WalkFollower(
	private val cells: WarpCells,
	val path: WalkPath,
	/** Pursuit and look distance along the path (blocks). */
	private val ahead: Double = LOOK_AHEAD,
	/** Whether the floor under a standing cell is slippery (ice), to slow down before it; null when unknown. */
	private val slippery: ((Long) -> Boolean)? = null,
	private val physics: WalkPhysics = WalkPhysics.VANILLA,
) {
	class Steer {
		var targetX = 0.0
		var targetZ = 0.0
		var lookX = 0.0
		var lookZ = 0.0
		/** Floor height [WalkFollower.ahead] blocks along the path, and that distance. */
		var lookY = 0.0
		var lookDistance = 0.0
		var jump = false
		var sprint = false
		var brake = false
		var arrived = false
		var progress = 0.0
		var offPath = 0.0
		var remaining = 0.0
		var segment = 0
		/** The feet have a straight walkable line to the target: off the path (a cut corner) is no trouble then. */
		var clear = false
		/** The path drops off an edge here: leaving the ground is planned. */
		var drop = false
	}

	/** Index of the waypoint the feet head for (the segment from waypoint - 1 to it). */
	var segment = 1
		private set

	/**
	 * The follower of [path] that goes on where this one is, without a new start for the feet or the view. With [shared] the
	 * two ways begin with the same cells beyond the feet ([WalkPath.joined]) and it stays on its segment; else it begins with
	 * the first one and finds its place itself ([skipAhead]).
	 */
	fun goOn(cells: WarpCells, path: WalkPath, physics: WalkPhysics, shared: Boolean): WalkFollower {
		val next = WalkFollower(cells, path, ahead, slippery, physics)
		if (shared) {
			val from = this.path.waypoints[segment - 1]
			next.segment = (1 until path.waypoints.size).firstOrNull { path.waypoints[it] > from } ?: (path.waypoints.size - 1).coerceAtLeast(1)
		}
		next.reach = reach
		next.lookReach = lookReach
		return next
	}

	private val steer = Steer()
	private val last = path.waypoints.size - 1
	/** Pursuit distance of the last tick; it grows back slowly after a corner cut it. */
	private var reach = MIN_LOOK
	private var lookReach = MIN_LOOK
	private val point = DoubleArray(3)
	/** Safe speeds off the drops of this path by waypoint, computed once each ([dropSpeed]); NaN before. */
	private val dropSpeeds = DoubleArray(path.waypoints.size) { Double.NaN }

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
		val ice = friction > NORMAL_FRICTION + 0.01
		val result = steer
		result.jump = false
		result.sprint = false
		result.brake = false
		result.arrived = false
		result.drop = false
		result.clear = false
		if (last == 0) {
			result.arrived = true
			fillTarget(result, path.pointX(0), path.pointZ(0))
			return result
		}
		while (segment <= last && reached(segment, x, y, z, speed, onGround) && (segment < last || rests(x, y, z, vx, vz, friction))) segment++
		if (onGround) skipAhead(x, y, z, stepHeight)
		if (segment > last) {
			result.arrived = true
			segment = last
			fillTarget(result, path.pointX(last), path.pointZ(last))
			result.progress = path.length
			result.remaining = 0.0
			result.offPath = 0.0
			look(result, path.length)
			return result
		}
		val bx = path.pointX(segment)
		val bz = path.pointZ(segment)
		val t = along(segment, x, z)
		result.offPath = distanceTo(segment, t, x, z)
		result.progress = path.arcs[segment - 1] + t * segmentLength(segment)
		result.remaining = path.length - result.progress
		result.segment = segment
		val kind = path.segmentKind(segment)
		if (kind != WalkCells.WALK) {
			// A jump or drop heads straight for its landing cell, from its start on: beside that the edge may be another one.
			val beside = onGround && abs(y - path.pointFeet(segment - 1)) < 0.3 && t < 0.5 && axisOffset(segment, x, z) > AXIS_TOLERANCE
			if (beside) fillTarget(result, path.pointX(segment - 1), path.pointZ(segment - 1)) else fillTarget(result, bx, bz)
			result.drop = kind == WalkCells.DROP && !beside && y > path.pointFeet(segment) + 0.5
			reach = MIN_LOOK
			result.jump = kind == WalkCells.JUMP && onGround && jumpsRise(path.pointFeet(segment) - y, stepHeight, sneak) &&
				horizontal(x, z, bx, bz) < JUMP_DISTANCE
		} else {
			val stop = stopIndex(segment)
			val room = path.arcs[stop] - result.progress
			val clear = if (onGround && !WalkEdges.centred(cells, x, y, z)) {
				// Hanging over an edge (a step while mining goes right up to it): back onto its ground first.
				reach = MIN_REACH
				val cell = WalkCells.standingCell(cells, x, y, z) ?: path.cells[path.waypoints[segment - 1]]
				fillTarget(result, BlockPos.getX(cell) + 0.5, BlockPos.getZ(cell) + 0.5)
				false
			} else {
				pursue(result, x, y, z, minOf(ahead, room), onGround, stepHeight)
			}
			result.clear = clear
			result.sprint = !ice && speed > SPRINT_MIN_SPEED && clear && (reach >= SPRINT_REACH || straightAhead(segment, result.progress) > SPRINT_STRAIGHT)
			// A step planned with a higher step height than the one in force now (the talisman off while sneaking): jump it.
			val step = path.waypoints[segment] - path.waypoints[segment - 1] == 1
			result.jump = step && onGround && jumpsRise(path.pointFeet(segment) - y, stepHeight, sneak, planned = false) &&
				horizontal(x, z, bx, bz) < JUMP_DISTANCE
			// Coasting in: a released run still slides speed · coast factor blocks; brake only while the feet move towards the
			// end (past it or drifting off, the keys steer back).
			if (stop == last) {
				val ex = path.pointX(last) - x
				val ez = path.pointZ(last) - z
				val approaching = vx * ex + vz * ez > 0.0
				if (approaching && sqrt(ex * ex + ez * ez) < speed * coastFactor(friction) + BRAKE_MARGIN) result.brake = true
			} else if (path.segmentKind(stop + 1) == WalkCells.DROP) {
				result.drop = room < DROP_AHEAD
				if (room < speed * coastFactor(friction) + DROP_BRAKE_MARGIN && speed > dropSpeed(stop + 1)) result.brake = true
			}
			if (ice) {
				if (speed > SLIPPERY_MAX_SPEED && speed > iceSpeed(minOf(room, clearCoast(x, y, z, vx, vz, speed, stepHeight)), friction)) result.brake = true
			} else if (speed > ICE_ENTRY_SPEED && slippery != null) {
				val ahead = path.cellAt(result.progress + speed * coastFactor(friction))
				if (slippery.invoke(path.cells[ahead])) result.brake = true
			}
		}
		look(result, result.progress + ahead)
		return result
	}

	/**
	 * The furthest point up to [most] blocks ahead the feet reach in a straight line, into the target; without one back
	 * onto the path and on along this segment (false): the line to its end may cross a hole from beside it.
	 */
	private fun pursue(result: Steer, x: Double, y: Double, z: Double, most: Double, onGround: Boolean, stepHeight: Double): Boolean {
		val height = if (onGround) y else path.pointFeet(segment - 1)
		val cellY = if (onGround) floor(y + FEET_EPSILON).toInt() else BlockPos.getY(path.cells[path.waypoints[segment - 1]])
		var candidate = minOf(most, reach + REACH_GROWTH)
		while (candidate > MIN_REACH || candidate == most) {
			path.pointAt(result.progress + candidate, point)
			if (WalkCells.lineWalkable(cells, x, z, point[0], point[2], cellY, height, stepUp = stepHeight, moving = true)) {
				reach = candidate
				fillTarget(result, point[0], point[2])
				return true
			}
			candidate -= REACH_STEP
		}
		reach = MIN_REACH
		path.pointAt(minOf(result.progress + if (result.offPath > BESIDE_PATH) BESIDE_PATH else 1.0, path.arcs[segment]), point)
		fillTarget(result, point[0], point[2])
		return false
	}

	/** Clear ground (blocks, up to [ICE_LOOK]) a run coasts over in the direction it moves now. */
	private fun clearCoast(x: Double, y: Double, z: Double, vx: Double, vz: Double, speed: Double, stepHeight: Double): Double {
		var clear = 0.0
		while (clear < ICE_LOOK) {
			val next = clear + 1.0
			if (!WalkCells.lineWalkable(
					cells, x, z, x + vx / speed * next, z + vz / speed * next, floor(y + FEET_EPSILON).toInt(), y, stepUp = stepHeight, moving = true,
				)
			) {
				break
			}
			clear = next
		}
		return clear
	}

	/** The highest of [DROP_SPEEDS] a run may leave the edge of drop segment [index] with. */
	private fun dropSpeed(index: Int): Double {
		if (!dropSpeeds[index].isNaN()) return dropSpeeds[index]
		val from = path.cells[path.waypoints[index - 1]]
		val to = path.cells[path.waypoints[index]]
		val dirX = BlockPos.getX(to) - BlockPos.getX(from)
		val dirZ = BlockPos.getZ(to) - BlockPos.getZ(from)
		val best = DROP_SPEEDS.firstOrNull {
			WalkEdges.landsSafely(
				cells, path.pointX(index - 1) + dirX * EDGE, path.pointFeet(index - 1), path.pointZ(index - 1) + dirZ * EDGE,
				dirX * it * DROP_SPEED_MARGIN, dirZ * it * DROP_SPEED_MARGIN, 0.0, 0.0, NORMAL_FRICTION * GROUND_KEEP, physics.gravity, physics.maxDrop.toDouble(),
			)
		} ?: DROP_SPEEDS.last()
		dropSpeeds[index] = best
		return best
	}

	/**
	 * The feet cut a corner or landed further along: goes on from the segment ahead they are closer to than to the current
	 * one, on its ground and in a clear line from it.
	 */
	private fun skipAhead(x: Double, y: Double, z: Double, stepHeight: Double) {
		if (segment >= last) return
		var best = segment
		var bestDistance = distanceTo(segment, along(segment, x, z), x, z)
		if (path.segmentKind(segment) != WalkCells.WALK || abs(path.pointFeet(segment) - y) > LEVEL_TOLERANCE) bestDistance = SKIP_DISTANCE
		for (index in segment + 1..minOf(last, segment + SKIP_SEGMENTS)) {
			if (path.segmentKind(index) != WalkCells.WALK) {
				// Flew past a stair or two: landed at a later drop's foot.
				if (abs(path.pointFeet(index) - y) < 0.3 && horizontal(x, z, path.pointX(index), path.pointZ(index)) < LANDED_RADIUS) best = index
				continue
			}
			val t = along(index, x, z)
			val distance = distanceTo(index, t, x, z)
			if (t <= 0.0 || distance >= bestDistance) continue
			path.pointAt(path.arcs[index - 1] + t * segmentLength(index), point)
			if (abs(point[1] - y) > LEVEL_TOLERANCE) continue
			if (!WalkCells.lineWalkable(cells, x, z, point[0], point[2], floor(y + FEET_EPSILON).toInt(), y, stepUp = stepHeight, moving = true)) continue
			best = index
			bestDistance = distance
		}
		segment = best
	}

	/** Share (0..1) of segment [index] at its point nearest ([x], [z]), and the distance to that point. */
	private fun along(index: Int, x: Double, z: Double): Double {
		val length = segmentLength(index)
		if (length < 1.0E-9) return 1.0
		val ax = path.pointX(index - 1)
		val az = path.pointZ(index - 1)
		return (((x - ax) * (path.pointX(index) - ax) + (z - az) * (path.pointZ(index) - az)) / (length * length)).coerceIn(0.0, 1.0)
	}

	/** Distance of ([x], [z]) from the line segment [index] lies on. */
	private fun axisOffset(index: Int, x: Double, z: Double): Double {
		val length = segmentLength(index)
		if (length < 1.0E-9) return 0.0
		val dx = (path.pointX(index) - path.pointX(index - 1)) / length
		val dz = (path.pointZ(index) - path.pointZ(index - 1)) / length
		return abs((x - path.pointX(index - 1)) * dz - (z - path.pointZ(index - 1)) * dx)
	}

	private fun distanceTo(index: Int, t: Double, x: Double, z: Double): Double {
		val ax = path.pointX(index - 1)
		val az = path.pointZ(index - 1)
		return horizontal(x, z, ax + (path.pointX(index) - ax) * t, az + (path.pointZ(index) - az) * t)
	}

	private fun horizontal(x: Double, z: Double, bx: Double, bz: Double): Double = sqrt((bx - x) * (bx - x) + (bz - z) * (bz - z))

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

	/** With the keys released here the body slides to a stop on the ground: an arrival never coasts off an edge. */
	private fun rests(x: Double, y: Double, z: Double, vx: Double, vz: Double, friction: Double): Boolean {
		val coast = coastFactor(friction)
		return WalkEdges.staysOn(cells, x, y, z, vx * coast, vz * coast)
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
		return path.arcs[i] - progress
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

	/** The look direction towards the pursuit (never closer than [MIN_LOOK]), and the floor height at arc length [at]. */
	private fun look(result: Steer, at: Double) {
		val room = path.length - result.progress
		// Along the path up to where the pursuit reaches; past a jump or drop on, it looks further.
		val wanted = if (result.segment in 1..last && path.segmentKind(result.segment) != WalkCells.WALK) ahead else reach.coerceAtLeast(MIN_LOOK)
		lookReach = if (wanted > lookReach) minOf(wanted, lookReach + REACH_GROWTH) else maxOf(wanted, lookReach - LOOK_SHRINK)
		path.pointAt(result.progress + lookReach.coerceAtMost(room), point)
		result.lookX = point[0]
		result.lookZ = point[2]
		path.pointAt(at, point)
		result.lookY = point[1]
		result.lookDistance = ahead
	}

	private fun fillTarget(result: Steer, x: Double, z: Double) {
		result.targetX = x
		result.targetZ = z
	}

	private fun segmentLength(index: Int): Double = path.arcs[index] - path.arcs[index - 1]

	companion object {
		/** Pursuit and look distance along the path by default; the walker draws one of [MIN_AHEAD]..[MAX_AHEAD] per walk. */
		const val LOOK_AHEAD = 5.0
		const val MIN_AHEAD = 4.0
		const val MAX_AHEAD = 6.0

		/** The pursuit is tried in steps of [REACH_STEP] down to [MIN_REACH], and grows by [REACH_GROWTH] per tick at most. */
		private const val REACH_STEP = 0.5
		private const val MIN_REACH = 0.8
		private const val REACH_GROWTH = 0.6
		/** The camera never looks closer than this along the path; it draws closer by at most [LOOK_SHRINK] per tick. */
		private const val MIN_LOOK = 2.5
		private const val LOOK_SHRINK = 0.8
		private const val FEET_EPSILON = 0.01

		/** Friction of normal ground (vanilla's default block friction). */
		const val NORMAL_FRICTION = 0.6

		/** Up to this speed (blocks per tick) slippery ground is always walked; above it [iceSpeed] decides. */
		const val SLIPPERY_MAX_SPEED = 0.14
		private const val ICE_TOP_SPEED = 0.45
		/** Clear ground looked for in front of a run on ice (blocks). */
		private const val ICE_LOOK = 5.0
		/** A run onto ice slows down to this first. */
		private const val ICE_ENTRY_SPEED = 0.4

		/** The speed on ground of [friction] from which a released run still stops within [clear] blocks of clear ground. */
		fun iceSpeed(clear: Double, friction: Double): Double = (clear / coastFactor(friction)).coerceIn(SLIPPERY_MAX_SPEED, ICE_TOP_SPEED)

		/** Speeds off an edge tried from the fastest ([dropSpeed]), with a margin for the push of the last tick. */
		private val DROP_SPEEDS = doubleArrayOf(1.2, 0.8, 0.55, 0.35, 0.2)
		private const val DROP_SPEED_MARGIN = 1.3
		private const val DROP_BRAKE_MARGIN = 1.0
		/** The body's middle just before it leaves a cell, from the cell's middle. */
		private const val EDGE = 0.75
		/** A drop or jump starts this close to its axis; beside it the feet go to its start first. */
		private const val AXIS_TOLERANCE = 0.35
		private const val DROP_AHEAD = 1.5
		/** Feet this far off the path without a clear line ahead go back onto it first. */
		private const val BESIDE_PATH = 0.3

		/** [skipAhead] looks at this many segments ahead, and from a jump or drop at ones this close to the feet. */
		private const val SKIP_SEGMENTS = 6
		private const val SKIP_DISTANCE = 1.5

		/**
		 * Coast of a released run per unit of speed on ground of [friction]: vanilla keeps friction · 0.91 of the motion
		 * per tick on the ground, so a run of speed v still slides v / (1 - friction · 0.91): 2.2 v
		 * on normal ground, 9.2 on ice and packed ice.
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
		 * step height in force does not walk up ([Autostep.stepsUpNow]: the Autostep talisman, unsneaked).
		 */
		fun jumpsRise(rise: Double, stepHeight: Double, sneak: Boolean, planned: Boolean = true): Boolean =
			rise > (if (planned) PLANNED_JUMP_RISE else WALKED_JUMP_RISE) && !Autostep.stepsUpNow(stepHeight, rise, sneak)

		/** Sprinting only with more clear way than this ahead (the pursuit's, or straight path), and once moving. */
		private const val SPRINT_REACH = 3.0
		const val SPRINT_STRAIGHT = 4.0
		const val SPRINT_MIN_SPEED = 0.08

		/** Turns sharper than this (degrees) end a straight stretch. */
		const val SHARP_TURN = 40.0

		/** Forward is released when the coast reaches within this of the end. */
		const val BRAKE_MARGIN = 0.15
	}
}

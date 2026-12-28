package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Steering along a [WalkPath] (pure, unit-tested). Each tick, from the feet and
 * the horizontal speed, it moves on past every reached waypoint and returns a [Steer]:
 * - where the feet should head: the furthest point up to [ahead] blocks along the polyline that the body reaches in a
 *   straight line on ground it walks by itself ([WalkCells.lineWalkable], stairs and slopes included; in the air on its way
 *   down one simply [ahead]), never past the start of a jump or drop or the end. It moves on smoothly ([REACH_GROWTH]), so
 *   corners come out round and never cut over an edge;
 * - where the camera looks: that way, at least [MIN_LOOK] blocks ahead, and [ahead] blocks along the path for the height, on
 *   a slope along the slope and not from step to step ([WalkPath.slopeAt]);
 * - [Steer.jump] in front of a planned jump, [Steer.sprint] while the way ahead is clear on normal ground, [Steer.brake] when
 *   the coast of a released run ([coastFactor]: 2.2 blocks per block/tick of speed on normal ground, about four times that on
 *   ice) already reaches the end while the feet move towards it, and on slippery ground above the speed that still coasts to
 *   a stop on clear ground ([iceSpeed]; Glacite is packed ice), already when the run comes onto it. Slopes and
 *   drops are left to [WalkSteering], which knows from [onWay] whether a fall ends on the path;
 * - [Steer.progress]: how far along the polyline the feet are (arc length), for stall detection, and [Steer.offPath]:
 *   how far they are from it.
 */
internal class WalkFollower(
	private val cells: WarpCells,
	val path: WalkPath,
	/** Pursuit and look distance along the path (blocks). */
	private val ahead: Double = LOOK_AHEAD,
	/** The body the way was planned for. */
	val physics: WalkPhysics = WalkPhysics.VANILLA,
) {
	class Steer {
		var targetX = 0.0
		var targetZ = 0.0
		var lookX = 0.0
		var lookZ = 0.0
		/** The way [VIEW_AHEAD] blocks on from the feet: what they are about to run into, and the view has to show by then ([WalkSteering]). */
		var viewX = 0.0
		var viewZ = 0.0
		/** Height of the slope [WalkFollower.ahead] blocks along the path, that distance, and the slope's height under the feet. */
		var lookY = 0.0
		var lookDistance = 0.0
		var groundY = 0.0
		var jump = false
		/** The way jumps within the next few blocks: a run may take off for it before the feet are there ([WalkPace.leap]). */
		var leaps = false
		var sprint = false
		var brake = false
		var arrived = false
		/** The keys towards the target would have missed the way in the last tick ([WalkSteering]). */
		var held = false
		var progress = 0.0
		var offPath = 0.0
		var remaining = 0.0
		var segment = 0
		/** The feet have a straight walkable line to the target: off the path (a cut corner) is no trouble then. */
		var clear = false
		/** Blocks of the way that are left in the water the feet are in or enter next, 0 on land ([WaterSteering]). */
		var water = 0.0
		/** From the body to the side of the block it climbs out onto there, or to the end of a way that ends in the water; and that block's top. */
		var bank = 0.0
		var bankTop = 0.0
		/** The way goes over a gap in the floor here or right ahead: held keys take the feet over it, let go half way they fall. */
		var crosses = false
		/** The direction (x or z, 1 or -1) of that step. */
		var crossX = 0
		var crossZ = 0
		/** The way ends close by on dry ground, down from the ground under the feet: [WalkSteering] looks for the step that comes down there. */
		var endsBelow = false
		/** The walk this steers along; null for keys without one. */
		var way: WalkFollower? = null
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
		val next = WalkFollower(cells, path, ahead, physics)
		if (shared) {
			fun same(segment: Int): Int {
				val from = this.path.waypoints[segment - 1]
				return (1 until path.waypoints.size).firstOrNull { path.waypoints[it] > from } ?: (path.waypoints.size - 1).coerceAtLeast(1)
			}
			next.segment = same(segment)
			next.takeoff = same(takeoff)
			next.steer.progress = steer.progress
		}
		next.reach = reach
		next.lookReach = lookReach
		next.view.resume(view)
		next.groundY = groundY
		next.returns = returns
		next.steer.held = steer.held
		return next
	}

	private val steer = Steer().also { it.way = this }
	private val last = path.waypoints.size - 1
	/** Pursuit distance of the last tick; it grows back slowly after a corner cut it. */
	private var reach = MIN_LOOK
	private var lookReach = MIN_LOOK
	private val view = WalkView(cells, path)
	private val point = DoubleArray(3)
	/** From this speed on the feet run and go off a drop from where they are instead of back to its start, below that one they stand. */
	private val running = physics.runSpeed * RUN_SHARE
	private val standing = physics.runSpeed * STAND_SHARE
	/** So far (blocks) the run carries the body with nothing under it, and the steps of the way that are gaps no longer than that. */
	private val leap = physics.runSpeed * LEAP_SHARE
	private val leaps = BooleanArray(path.waypoints.size) {
		it > 0 && overGap(it) && walkable(path.pointX(it - 1), path.pointFeet(it - 1), path.pointZ(it - 1), path.pointX(it), path.pointZ(it))
	}
	/** The feet hang over an edge and go back onto its ground, until their middle is over it. */
	private var returns = false
	/** The target is a short step back onto the way, not where it goes: the camera does not follow it. */
	private var corrects = false
	/** The way comes down right to its end: the run carries on past it, over the last steps or off a drop. */
	private val endsLower = path.groundAt(path.length - DROP_END_RADIUS) > path.pointFeet(last) + WalkCells.STEP_HEIGHT
	/** The segment the feet were on when they last stood on the ground. */
	private var takeoff = 1
	/** The [landing] looked for from there last (none with -1 as its segment). */
	private val aimed = DoubleArray(3)
	private var aimedDrop = -1
	/** The drop [landing] found last. */
	private var nextDrop = 1
	/** Height of the last ground under the feet, and whether they landed on it just now from more than a step higher. */
	private var groundY = Double.NaN
	private var landed = false

	/** A second one on the same way, reading [cells], for a look ahead ([WalkPace]); [resume] takes it to where [other] is. */
	fun copy(cells: WarpCells) = WalkFollower(cells, path, ahead, physics)

	fun resume(other: WalkFollower) {
		segment = other.segment
		takeoff = other.takeoff
		reach = other.reach
		lookReach = other.lookReach
		view.resume(other.view)
		groundY = other.groundY
		landed = other.landed
		returns = other.returns
		steer.held = other.steer.held
	}

	/**
	 * One tick: feet at ([x], [y], [z]) moving at ([vx], [vz]) blocks per tick on ground of [friction] (the block under
	 * the feet, [NORMAL_FRICTION] for most blocks, 0.98 for ice and packed ice).
	 */
	fun update(x: Double, y: Double, z: Double, vx: Double, vz: Double, onGround: Boolean, friction: Double = NORMAL_FRICTION): Steer {
		val speed = sqrt(vx * vx + vz * vz)
		val ice = friction > NORMAL_FRICTION + 0.01
		val result = steer
		result.jump = false
		result.leaps = false
		result.sprint = false
		result.brake = false
		result.arrived = false
		result.clear = false
		result.water = 0.0
		result.crosses = false
		result.endsBelow = false
		corrects = false
		landed = onGround && groundY - y > WalkCells.STEP_HEIGHT
		if (onGround) {
			groundY = y
			// In the air the feet passed a drop and came down on the ground before it after all.
			if ((takeoff until segment).any { path.segmentKind(it) == WalkCells.DROP && path.pointFeet(it) < y - WalkCells.STEP_HEIGHT }) segment = takeoff
		}
		if (last == 0) {
			result.arrived = true
			fillTarget(result, path.pointX(0), path.pointZ(0))
			return result
		}
		while (segment <= last && reached(segment, x, y, z, speed, onGround) && (segment < last || rests(x, y, z, vx, vz, friction))) segment++
		// Beside the foot of a drop and lower already: the way goes on down the next one.
		if (segment < last && path.segmentKind(segment) == WalkCells.DROP && y < path.pointFeet(segment) - WalkCells.STEP_HEIGHT) {
			(segment + 1..last).takeWhile { path.arcs[it - 1] - path.arcs[segment] < DROP_AHEAD }
				.firstOrNull { path.segmentKind(it) == WalkCells.DROP && path.pointFeet(it) < y + WalkCells.STEP_HEIGHT }?.let { segment = it }
		}
		if (onGround) {
			skipAhead(x, y, z)
			takeoff = segment
		} else if (segment < last && (wet(segment - 1) || wet(segment))) {
			swimAhead(x, y, z)
		}
		if (segment > last) {
			result.arrived = true
			segment = last
			fillTarget(result, path.pointX(last), path.pointZ(last))
			result.progress = path.length
			result.remaining = 0.0
			result.offPath = 0.0
			look(result, x, z, speed, path.length)
			return result
		}
		val bx = path.pointX(segment)
		val bz = path.pointZ(segment)
		val t = along(segment, x, z)
		result.offPath = distanceTo(segment, t, x, z)
		result.progress = path.arcs[segment - 1] + t * path.segmentLength(segment)
		result.remaining = path.length - result.progress
		result.segment = segment
		result.endsBelow = segment == last && onGround && isAbove(y) && horizontal(x, z, bx, bz) < END_NEAR && !wet(last)
		val kind = path.segmentKind(segment)
		if (!walks(segment)) returns = false
		var step = segment
		while (step < last && path.segmentKind(step) == WalkCells.WALK) step++
		result.crosses = path.arcs[step - 1] - result.progress < CROSS_LOOK && overGap(step)
		if (result.crosses) {
			result.crossX = (path.pointX(step) - path.pointX(step - 1)).toInt()
			result.crossZ = (path.pointZ(step) - path.pointZ(step - 1)).toInt()
		}
		if (kind == LiquidCells.SWIM || leavesWater() && y > path.pointFeet(segment - 1) - OVER_EDGE) {
			swim(result, x, z)
		} else if (!walks(segment)) {
			// A jump or drop heads straight for its landing cell, from its start on: beside that the edge may be another one. A run
			// goes off a drop from there too, [WalkSteering] knows whether it lands on the way.
			// Over a gap they go straight on from where they are, as long as there is a floor on the other side.
			val straight = result.crosses && WalkEdges.supported(cells, x + result.crossX, y, z + result.crossZ)
			val corrected = !straight && onGround && (kind != WalkCells.DROP || speed < running) && t < 0.5
			val beside = corrected && abs(y - path.pointFeet(segment - 1)) < 0.3 && axisOffset(segment, x, z) > AXIS_TOLERANCE
			// Right in front of a drop a block beside its landing holds feet that are only a little beside: across to its middle.
			val held = corrected && !beside && kind == WalkCells.DROP && !fits(segment, x, y, z)
			// Only feet over the middle of a hole go down it: slow ones aim there and do not fly.
			val hole = kind == WalkCells.DROP && onGround && speed < running && hole(segment)
			corrects = beside || held
			when {
				beside -> fillTarget(result, path.pointX(segment - 1), path.pointZ(segment - 1))
				held -> {
					val on = along(segment, x, z).coerceIn(0.0, 1.0)
					val ax = path.pointX(segment - 1)
					val az = path.pointZ(segment - 1)
					fillTarget(result, ax + (bx - ax) * on, az + (bz - az) * on)
				}
				straight -> fillTarget(result, if (result.crossX != 0) bx else x, if (result.crossZ != 0) bz else z)
				kind != WalkCells.DROP || segment == last || hole || (onGround && (past(segment, x, y, z) || against(segment, x, y, z))) -> fillTarget(result, bx, bz)
				// The run goes off a drop straight over its landing and turns after the way in the air ([WalkSteering] looks where it lands),
				// once all of the body is past the edge: before that the way behind the landing may lead back under it.
				onGround || maxOf(abs(x - path.pointX(segment - 1)), abs(z - path.pointZ(segment - 1))) < 0.5 + WalkCells.BODY_HALF_WIDTH -> fillTarget(result, bx + (bx - path.pointX(segment - 1)) * FLY_OVER, bz + (bz - path.pointZ(segment - 1)) * FLY_OVER)
				else -> {
					path.pointAt(result.progress + minOf(ahead, path.arcs[stopIndex(segment + 1)] - result.progress), point)
					fillTarget(result, point[0], point[2])
				}
			}
			reach = MIN_LOOK
			result.sprint = result.crosses && !beside
			result.leaps = kind == WalkCells.JUMP && onGround && !beside
			result.jump = kind == WalkCells.JUMP && onGround && !beside && path.pointFeet(segment) - y > JUMP_RISE && horizontal(x, z, bx, bz) < JUMP_DISTANCE &&
				axisOffset(segment, path.pointX(segment) + vx, path.pointZ(segment) + vz) < JUMP_SIDEWAYS
		} else {
			val stop = stopIndex(segment)
			val room = path.arcs[stop] - result.progress
			result.leaps = onGround && stop < last && path.segmentKind(stop + 1) == WalkCells.JUMP && room < LEAP_LOOK
			val over = onGround && !WalkEdges.centred(cells, x, y, z)
			// Vines lift a body whose keys push it against their wall: from there it goes on as from the ground under it.
			val hangs = !onGround && cells.flags(floor(x).toInt(), floor(y - VINES_UNDER).toInt(), floor(z).toInt()) and WarpBlocks.CLIMB != 0
			// Over the way itself, further down: the run takes off over the steps of a slope.
			val flying = !onGround && !hangs || (over && result.offPath < OVER_WAY && path.groundAt(result.progress) < y - WalkCells.STEP_HEIGHT)
			// Hanging over an edge at rest, or where the keys miss the way: back onto its ground first.
			// Beside the step over a gap there is nothing under the feet either: they go on where they go, there is ground on both sides.
			val between = onGround && result.crosses && speed > 0.0 && !WalkEdges.supported(cells, x, y, z)
			returns = over && !flying && !between && (returns || result.held || speed < standing)
			val clear = if (between) {
				reach = MIN_REACH
				fillTarget(result, x + vx / speed, z + vz / speed)
				true
			} else if (returns) {
				reach = MIN_REACH
				corrects = true
				val cell = WalkCells.standingCell(cells, x, y, z) ?: path.cells[path.waypoints[segment - 1]]
				fillTarget(result, BlockPos.getX(cell) + 0.5, BlockPos.getZ(cell) + 0.5)
				false
			} else {
				pursue(result, x, if (hangs && groundY < y) groundY else y, z, minOf(ahead, room), flying, over)
			}
			result.clear = clear
			result.sprint = between || !ice && speed > SPRINT_MIN_SPEED && clear && (result.crosses || reach >= SPRINT_REACH || straightAhead(segment, result.progress) > SPRINT_STRAIGHT)
			// Coasting in: a released run still slides speed · coast factor blocks; brake only while the feet move towards the
			// end (past it or drifting off, the keys steer back).
			if (stop == last) {
				val ex = path.pointX(last) - x
				val ez = path.pointZ(last) - z
				val approaching = vx * ex + vz * ez > 0.0
				val coast = coastFactor(friction)
				val distance = sqrt(ex * ex + ez * ez)
				if (approaching && (distance < speed * coast + BRAKE_MARGIN || (abs(y - path.pointFeet(last)) < LEVEL_TOLERANCE && horizontal(vx * coast, vz * coast, ex, ez) < COAST_RADIUS))) result.brake = true
				// Coming down over the end: nothing left to steer.
				if (!onGround && distance < LANDED_RADIUS) result.brake = true
			}
			if (ice) {
				if (speed > SLIPPERY_MAX_SPEED && speed > iceSpeed(minOf(room, clearCoast(x, y, z, vx, vz, speed)), friction)) result.brake = true
			} else if (speed > ICE_ENTRY_SPEED) {
				val ahead = path.cells[path.cellAt(result.progress + speed * coastFactor(friction))]
				val floor = cells.info(BlockPos.getX(ahead), BlockPos.getY(ahead) - 1, BlockPos.getZ(ahead))
				if (floor.friction > NORMAL_FRICTION + 0.01) result.brake = true
			}
		}
		look(result, x, z, speed, result.progress + ahead)
		return result
	}

	/** Segment [index] is a step over a gap in the floor: straight, and not over a corner. */
	private fun overGap(index: Int): Boolean = path.segmentKind(index) == WalkCells.CORNER &&
		(path.pointX(index) == path.pointX(index - 1) || path.pointZ(index) == path.pointZ(index - 1))

	/** The body runs on over segment [index] by itself: ground to walk on, or a gap a tick of its run is much longer than ([leaps]). */
	private fun walks(index: Int): Boolean = path.segmentKind(index) == WalkCells.WALK || leaps[index]

	/** Through the water, or from its bank into it, straight to where the body climbs out or goes off its edge, or as far as [ahead]. */
	private fun swim(result: Steer, x: Double, z: Double) {
		var bank = segment
		while (bank < last && wet(bank) && path.segmentKind(bank) != WalkCells.DROP) bank++
		val ends = bank == last && wet(bank)
		val room = path.arcs[bank] - result.progress
		val surface = BlockPos.getY(path.cells[path.waypoints[if (wet(segment) && !leavesWater()) segment else segment - 1]])
		var candidate = minOf(ahead, room, reach + REACH_GROWTH)
		while (candidate > MIN_REACH) {
			path.pointAt(result.progress + candidate, point)
			result.clear = WalkCells.lineOver(x, z, point[0], point[2]) { cx, cz ->
				LiquidCells.swims(cells, cx, surface, cz) || LiquidCells.swims(cells, cx, surface - 1, cz) ||
					WalkCells.standable(cells, cx, surface + 1, cz) || WalkCells.standable(cells, cx, surface, cz)
			}
			if (result.clear) break
			candidate -= REACH_STEP
		}
		reach = max(candidate, MIN_REACH)
		path.pointAt(result.progress + minOf(reach, room), point)
		fillTarget(result, point[0], point[2])
		result.water = room
		result.bankTop = path.pointFeet(bank)
		result.bank = if (ends) room else max(abs(path.pointX(bank) - x), abs(path.pointZ(bank) - z)) - 0.5 - WalkCells.BODY_HALF_WIDTH
		result.brake = ends && horizontal(x, z, path.pointX(bank), path.pointZ(bank)) < END_STANDING_RADIUS
	}

	/** The feet are in water at waypoint [index]. */
	private fun wet(index: Int): Boolean = LiquidCells.wet(cells, path.cells[path.waypoints[index]])

	/** The way leads into water within the next few waypoints. */
	val wetAhead: Boolean get() = (segment..minOf(last, segment + SKIP_SEGMENTS)).any(::wet)

	/** The segment goes down off the edge of water; a way of one cell has none. */
	private fun leavesWater(): Boolean = segment <= last && path.segmentKind(segment) == WalkCells.DROP && wet(segment - 1)

	/** A body that comes into water at ([x], [y], [z]) goes on from there: the way leads through that water close by, or off its edge. */
	fun throughWater(x: Double, y: Double, z: Double): Boolean {
		val cell = LiquidCells.standingCell(cells, x, y, z) ?: return false
		if (!LiquidCells.wet(cells, cell)) return false
		fun level(index: Int) = wet(index) && abs(BlockPos.getY(path.cells[path.waypoints[index]]) - BlockPos.getY(cell)) <= 1
		return leavesWater() && level(segment - 1) && horizontal(x, z, path.pointX(segment - 1), path.pointZ(segment - 1)) < WAY_RADIUS ||
			(segment..minOf(last, segment + SKIP_SEGMENTS)).any { level(it) && distanceTo(it, along(it, x, z), x, z) < WAY_RADIUS }
	}

	/**
	 * The furthest point up to [most] blocks ahead the feet reach in a straight line, into the target; without one back
	 * onto the path and on along this segment (false): the line to its end may cross a hole from beside it. In a flight there is
	 * no ground to look at. [over] an edge no line starts at the feet: it starts on the ground they stand on, and without one the
	 * feet go on where they go ([WalkSteering] looks where that ends).
	 */
	private fun pursue(result: Steer, x: Double, y: Double, z: Double, most: Double, flying: Boolean, over: Boolean): Boolean {
		val furthest = minOf(most, reach + REACH_GROWTH)
		val ground = if (over && !flying) WalkCells.standingCell(cells, x, y, z) else null
		val fromX = if (ground == null) x else BlockPos.getX(ground) + 0.5
		val fromZ = if (ground == null) z else BlockPos.getZ(ground) + 0.5
		var candidate = furthest
		while (candidate > MIN_REACH || candidate == most) {
			path.pointAt(result.progress + candidate, point)
			// Up only as much as the way itself: a straight line over a step beside it is none.
			val climb = maxOf(path.climb(result.progress, result.progress + candidate), point[1] - y) + WalkPath.LEVEL
			if (flying || walkable(fromX, y, fromZ, point[0], point[2], climb = climb)) {
				reach = candidate
				fillTarget(result, point[0], point[2])
				return true
			}
			candidate -= REACH_STEP
		}
		reach = MIN_REACH
		val on = if (over) furthest else minOf(if (result.offPath > BESIDE_PATH) BESIDE_PATH else 1.0, path.arcs[segment] - result.progress)
		path.pointAt(result.progress + on, point)
		fillTarget(result, point[0], point[2])
		return false
	}

	/** Feet at ([x], [y], [z]) under way walk straight to ([toX], [toZ]), over stairs and slopes too. */
	private fun walkable(x: Double, y: Double, z: Double, toX: Double, toZ: Double, endY: Int = Int.MIN_VALUE, climb: Double = Double.MAX_VALUE): Boolean =
		WalkCells.lineWalkable(
			cells, x, z, toX, toZ, floor(y + FEET_EPSILON).toInt(), y, endY, stepUp = physics.stepHeight, moving = true, stepDown = WalkCells.SLOPE_STEP, climb = climb, leap = leap,
		)

	/**
	 * Feet that come to rest at ([x], [y], [z]) after a fall are still on the way: on the ground of the path a little further
	 * on (or just behind them, down from ground at [above] beside it) or a straight walk beside it ([WAY_RADIUS]), at the end no
	 * further past it than an arrival may be.
	 */
	fun onWay(x: Double, y: Double, z: Double, above: Double): Boolean {
		val from = steer.progress
		path.pointAt(from, point)
		val furthest = minOf(path.length, from + horizontal(x, z, point[0], point[2]) * WAY_WINDING + WAY_AHEAD)
		var nearest = Double.MAX_VALUE
		var nearestArc = from
		var arc = if (y < above - WalkCells.STEP_HEIGHT) maxOf(0.0, from - WAY_BACK) else from
		while (true) {
			path.pointAt(arc, point)
			val distance = horizontal(x, z, point[0], point[2])
			if (y - point[1] in -LEVEL_TOLERANCE..HIGHER_BESIDE && distance < nearest) {
				nearest = distance
				nearestArc = arc
			}
			if (arc >= furthest) break
			arc = minOf(furthest, arc + REACH_STEP)
		}
		if (nearest > if (nearestArc < path.length) WAY_RADIUS else DROP_END_RADIUS) return false
		path.pointAt(nearestArc, point)
		if (nearest < ON_LINE && abs(point[1] - y) <= LEVEL_TOLERANCE) return true
		val cell = path.cells[path.cellAt(nearestArc)]
		val end = if (y - point[1] <= LEVEL_TOLERANCE) Int.MIN_VALUE else BlockPos.getY(cell)
		return walkable(x, y, z, point[0], point[2], end) || walkable(x, y, z, BlockPos.getX(cell) + 0.5, BlockPos.getZ(cell) + 0.5, end)
	}

	/**
	 * Where on the way [body] is to land from the planned drop right ahead of its feet or below them: x, height and z into
	 * [out], the point of the way behind the drop on the landing's height with nothing over it that is nearest to where it would
	 * come down by itself. It stays the same through the fall. False without such a drop.
	 */
	fun landing(body: WalkSteering.Body, out: DoubleArray): Boolean {
		val drop = (takeoff..minOf(last, maxOf(segment, takeoff) + SKIP_SEGMENTS)).firstOrNull {
			path.segmentKind(it) == WalkCells.DROP && path.pointFeet(it) < body.y - WalkCells.STEP_HEIGHT
		} ?: return false
		nextDrop = drop
		if (body.onGround) {
			aimedDrop = -1
		} else if (aimedDrop == drop) {
			aimed.copyInto(out)
			return true
		}
		if (path.arcs[drop - 1] - steer.progress > DROP_AHEAD) return false
		val floor = path.pointFeet(drop)
		val reach = WalkEdges.fallReach(body.y, body.vy, body.physics.gravity, floor, body.onGround)
		val x = body.x + body.vx * reach
		val z = body.z + body.vz * reach
		var nearest = Double.MAX_VALUE
		var arc = path.arcs[drop]
		// Not on a step over a corner: only its two cells hold a body that comes down a little beside the point.
		val corner = (drop + 1..last).asSequence().takeWhile { path.arcs[it - 1] < arc + LANDING_ROOM }.firstOrNull { path.segmentKind(it) == WalkCells.CORNER }
		val furthest = if (corner != null) path.arcs[corner - 1] else minOf(path.length, arc + LANDING_ROOM)
		var blocked = Double.MAX_VALUE
		var aimedArc = arc
		while (true) {
			path.pointAt(arc, point)
			if (abs(point[1] - floor) > LEVEL_TOLERANCE) break
			// Under a ledge or a roof: the fall gets no further, and right in front of it a little too much speed ends up there.
			if (!open(point[0], point[2], floor, body.y)) {
				if (aimedDrop == drop) {
					blocked = arc
					break
				}
			} else {
				val distance = horizontal(x, z, point[0], point[2])
				if (distance < nearest && (aimedDrop != drop || !ledges(point[0], point[2], floor, body.y))) {
					nearest = distance
					point.copyInto(aimed)
					aimedDrop = drop
					aimedArc = arc
				}
			}
			if (arc >= furthest) break
			arc = minOf(furthest, arc + REACH_STEP)
		}
		if (aimedDrop == drop && aimedArc > blocked - LEDGE_ROOM) {
			path.pointAt(maxOf(path.arcs[drop], blocked - LEDGE_ROOM), aimed)
		}
		aimed.copyInto(out)
		return aimedDrop == drop
	}

	/** A run that comes to rest as [ahead] carries [body] over the drop [landing] found, onto ground behind it. */
	fun overruns(ahead: WalkMotion, body: WalkSteering.Body): Boolean =
		past(nextDrop, ahead.x, ahead.y, ahead.z) && !past(nextDrop, body.x, body.y, body.z)

	/** Feet that stand at ([x], [y], [z]) have run over the drop [index] and are still up there, on the far edge of its column or behind it. */
	private fun past(index: Int, x: Double, y: Double, z: Double): Boolean =
		y > path.pointFeet(index) + WalkCells.STEP_HEIGHT && beyond(index, x, z) > 0.5 - WalkCells.BODY_HALF_WIDTH

	/** They are up there as far as that and a wall right behind its column holds them. */
	private fun against(index: Int, x: Double, y: Double, z: Double): Boolean {
		if (y <= path.pointFeet(index) + WalkCells.STEP_HEIGHT || beyond(index, x, z) < 0.5 - WalkCells.BODY_HALF_WIDTH - FEET_EPSILON) return false
		val touch = 2.0 * FEET_EPSILON / path.segmentLength(index)
		return !Transmission.noCollision(cells, x + (path.pointX(index) - path.pointX(index - 1)) * touch, y, z + (path.pointZ(index) - path.pointZ(index - 1)) * touch)
	}

	/** How far ([x], [z]) is behind the end of segment [index], along it. */
	private fun beyond(index: Int, x: Double, z: Double): Double {
		val ax = path.pointX(index - 1)
		val az = path.pointZ(index - 1)
		val length = path.segmentLength(index)
		return ((x - ax) * (path.pointX(index) - ax) + (z - az) * (path.pointZ(index) - az)) / length - length
	}

	/** The drop [landing] found goes down a [hole]. */
	fun sinks(): Boolean = hole(nextDrop)

	/** Drop [index] is one block wide: right below its edge there is a block on both sides of its column. */
	private fun hole(index: Int): Boolean {
		val length = path.segmentLength(index)
		val sideX = (path.pointZ(index) - path.pointZ(index - 1)) / length * WalkCells.BODY_HALF_WIDTH
		val sideZ = (path.pointX(index) - path.pointX(index - 1)) / length * WalkCells.BODY_HALF_WIDTH
		val y = path.pointFeet(index - 1) - WalkCells.STEP_HEIGHT
		return !Transmission.noCollision(cells, path.pointX(index) + sideX, y, path.pointZ(index) - sideZ) &&
			!Transmission.noCollision(cells, path.pointX(index) - sideX, y, path.pointZ(index) + sideZ)
	}

	/** Feet at ([x], [y], [z]) that go on straight along segment [index] come past its sides to over its end; from ground more than a step over its start they do not go that way. */
	private fun fits(index: Int, x: Double, y: Double, z: Double): Boolean {
		if (y - path.pointFeet(index - 1) !in -0.3..WalkCells.SLOPE_STEP) return true
		val on = along(index, x, z)
		val ax = path.pointX(index - 1)
		val az = path.pointZ(index - 1)
		val dx = path.pointX(index) - ax
		val dz = path.pointZ(index) - az
		return Transmission.noCollision(cells, x + dx * (1.0 - on), y, z + dz * (1.0 - on))
	}

	/** Around ([x], [z]) a ledge sticks out between height [from] and the floor at [to]: a body a little beside comes down on that. */
	private fun ledges(x: Double, z: Double, to: Double, from: Double): Boolean {
		val room = WalkCells.BODY_HALF_WIDTH + LEDGE_ROOM
		for (cx in floor(x - room).toInt()..floor(x + room).toInt()) for (cz in floor(z - room).toInt()..floor(z + room).toInt()) {
			val top = floor(from + FEET_EPSILON).toInt()
			// A wall next to the whole fall holds nobody.
			if (WalkCells.passable(cells.flags(cx, top, cz)) && (floor(to).toInt() + 2 until top).any { !WalkCells.passable(cells.flags(cx, it, cz)) }) return true
		}
		return false
	}

	/** A body falls straight down at ([x], [z]) from height [from] to the floor at [to], past nothing it lands on or gets hurt in. */
	private fun open(x: Double, z: Double, to: Double, from: Double): Boolean {
		for (cx in floor(x - WalkCells.BODY_HALF_WIDTH).toInt()..floor(x + WalkCells.BODY_HALF_WIDTH).toInt()) {
			for (cz in floor(z - WalkCells.BODY_HALF_WIDTH).toInt()..floor(z + WalkCells.BODY_HALF_WIDTH).toInt()) {
				for (y in floor(to + LEVEL_TOLERANCE + FEET_EPSILON).toInt()..floor(from + FEET_EPSILON).toInt()) {
					val flags = cells.flags(cx, y, cz)
					if (!WalkCells.passable(flags) || flags and WarpBlocks.HARMFUL != 0) return false
				}
			}
		}
		return true
	}

	/** The next [blocks] of the way are good for sprint jumps: ground to walk on without an edge or harm beside it, no bend worth a turn, and not its end. */
	fun roomToJump(blocks: Double): Boolean {
		val to = steer.progress + blocks
		if (view.room(steer.progress, to) > WalkView.Room.WALLED) return false
		return (segment..last).takeWhile { path.arcs[it - 1] < to }.all { path.segmentKind(it) == WalkCells.WALK && (path.arcs[it] >= to || turnAngle(it) <= JUMP_TURN) }
	}

	/** Feet at height [y] are more than a step over the end of the way. */
	private fun isAbove(y: Double): Boolean = y - path.pointFeet(last) > WalkCells.STEP_HEIGHT

	val endX: Double get() = path.pointX(last)
	val endZ: Double get() = path.pointZ(last)

	/** Feet at rest at ([x], [y], [z]) are down at the end of the way. */
	fun isDown(x: Double, y: Double, z: Double): Boolean =
		abs(y - path.pointFeet(last)) < 0.3 && horizontal(x, z, path.pointX(last), path.pointZ(last)) < DROP_END_RADIUS

	/** Feet at height [y], [blocks] further along than now, stand on something higher than the way from there on. */
	fun above(y: Double, blocks: Double): Boolean {
		val at = minOf(path.length, steer.progress + blocks)
		return y > path.highestGround(at, minOf(path.length, at + CLIMB_LOOK)) + LIFT
	}

	/** Clear ground (blocks, up to [ICE_LOOK]) a run coasts over in the direction it moves now. */
	private fun clearCoast(x: Double, y: Double, z: Double, vx: Double, vz: Double, speed: Double): Double {
		var clear = 0.0
		while (clear < ICE_LOOK) {
			val next = clear + 1.0
			if (!WalkCells.lineWalkable(
					cells, x, z, x + vx / speed * next, z + vz / speed * next, floor(y + FEET_EPSILON).toInt(), y, stepUp = physics.stepHeight, moving = true,
				)
			) {
				break
			}
			clear = next
		}
		return clear
	}

	/**
	 * The feet cut a corner or landed further along: goes on from the segment ahead they are closer to than to the current
	 * one, on its ground and in a clear line from it. A way that comes back over the ground under them ([SAME_GROUND]) goes on
	 * there: the part before leads nowhere, and with the target past its turn the feet would stand still half way.
	 */
	private fun skipAhead(x: Double, y: Double, z: Double) {
		if (segment >= last) return
		var best = segment
		val here = along(segment, x, z)
		var bestDistance = distanceTo(segment, here, x, z)
		if (!walks(segment) || !levelWith(segment, here, y)) bestDistance = maxOf(SKIP_DISTANCE, bestDistance)
		for (index in segment + 1..minOf(last, segment + SKIP_SEGMENTS)) {
			if (!walks(index)) {
				// Flew past a stair or two: landed at a later drop's foot.
				if (abs(path.pointFeet(index) - y) < 0.3 && horizontal(x, z, path.pointX(index), path.pointZ(index)) < LANDED_RADIUS) best = index
				continue
			}
			val t = along(index, x, z)
			val distance = distanceTo(index, t, x, z)
			if (t <= 0.0 || distance >= maxOf(bestDistance, SAME_GROUND)) continue
			if (!levelWith(index, t, y)) continue
			path.pointAt(path.arcs[index - 1] + t * path.segmentLength(index), point)
			if (!walkable(x, y, z, point[0], point[2])) continue
			best = index
			bestDistance = distance
		}
		segment = best
	}

	/** The body swam past or under what the way goes over (a lily pad), or fell in past where the way does: on from the water cell of the way it is in. Water carries it like ground. */
	private fun swimAhead(x: Double, y: Double, z: Double) {
		val cell = LiquidCells.standingCell(cells, x, y, z)?.takeIf { LiquidCells.wet(cells, it) } ?: return
		segment = (segment + 1..minOf(last, segment + SKIP_SEGMENTS)).lastOrNull { path.cells[path.waypoints[it]] == cell } ?: segment
		takeoff = segment
	}

	/** The ground at share [t] of segment [index] is the one feet at height [y] stand on. */
	private fun levelWith(index: Int, t: Double, y: Double): Boolean =
		abs(path.groundAt(path.arcs[index - 1] + t * path.segmentLength(index)) - y) <= LEVEL_TOLERANCE

	/** Share (0..1) of segment [index] at its point nearest ([x], [z]), and the distance to that point. */
	private fun along(index: Int, x: Double, z: Double): Double {
		val length = path.segmentLength(index)
		if (length < 1.0E-9) return 1.0
		val ax = path.pointX(index - 1)
		val az = path.pointZ(index - 1)
		return (((x - ax) * (path.pointX(index) - ax) + (z - az) * (path.pointZ(index) - az)) / (length * length)).coerceIn(0.0, 1.0)
	}

	/** Distance of ([x], [z]) from the line segment [index] lies on. */
	private fun axisOffset(index: Int, x: Double, z: Double): Double {
		val length = path.segmentLength(index)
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
		val kind = if (walks(index)) WalkCells.WALK else path.segmentKind(index)
		if (wet(index)) {
			// Flown over or swum past, whatever the height; off a drop once the body is in the water.
			if (index == last) return y < feet + LEVEL_TOLERANCE && distance < END_STANDING_RADIUS
			return distance < max(PASS_RADIUS, speed * 1.5) || distance < WAY_RADIUS && (along(index, x, z) >= 1.0 || kind == WalkCells.DROP && y < feet)
		}
		if (index == last) {
			// Down to the spot the run keeps its momentum through the fall: landed near it is there (the ore is in reach).
			if (endsLower || landed) return onGround && isDown(x, y, z)
			if (abs(y - feet) > LEVEL_TOLERANCE) return false
			return distance < END_RADIUS || (distance < END_STANDING_RADIUS && speed < STANDING_SPEED && onGround)
		}
		return when (kind) {
			// Landed on the higher or lower cell, near its centre line; a run flies on over the lower one.
			WalkCells.JUMP -> if (onGround) y >= feet - 0.05 && (distance < LANDED_RADIUS || distance < WAY_RADIUS && along(index, x, z) >= 1.0) else y > feet && along(index, x, z) >= 1.0 && axisOffset(index, x, z) < LANDED_RADIUS
			LiquidCells.SWIM -> y - feet in -0.05..LEVEL_TOLERANCE && onGround && distance < LANDED_RADIUS
			WalkCells.DROP -> if (onGround) landedBelow(index, y) && (distance < LANDED_RADIUS || distance < WAY_RADIUS && along(index, x, z) >= 1.0) else y > feet && along(index, x, z) >= 1.0 && axisOffset(index, x, z) < LANDED_RADIUS
			// In front of a gap the feet are as near, but not over it yet.
			WalkCells.CORNER -> if (onGround) abs(y - feet) < 0.3 && (distance < LANDED_RADIUS && (!overGap(index) || along(index, x, z) > 0.5) || distance < WAY_RADIUS && along(index, x, z) >= 1.0) else y > feet && along(index, x, z) >= 1.0 && axisOffset(index, x, z) < LANDED_RADIUS
			else -> {
				// In the air over it the feet pass it as well: they come down a slope behind it. Far over a turn they are not there yet.
				if (y < feet - LEVEL_TOLERANCE || (onGround && y > feet + SLOPE_TOLERANCE)) return false
				if (y > feet + TURN_TOLERANCE && turnAngle(index) > SHARP_TURN) return false
				// Passed the waypoint's perpendicular, or close to it.
				val ax = path.pointX(index - 1)
				val az = path.pointZ(index - 1)
				val length = path.segmentLength(index)
				val along = if (length < 1.0E-9) 1.0 else ((x - ax) * (bx - ax) + (z - az) * (bz - az)) / (length * length)
				distance < max(PASS_RADIUS, speed * 1.5) || (along >= 1.0 && distance < PASS_RADIUS * 2.5)
			}
		}
	}

	/** Feet on the ground at height [y] are down the drop [index]: at its foot, or on a step beside it. */
	private fun landedBelow(index: Int, y: Double): Boolean =
		y - path.pointFeet(index) in -0.3..(if (y < path.pointFeet(index - 1) - WalkCells.STEP_HEIGHT) SLOPE_TOLERANCE else 0.3)

	/** With the keys released here the body slides to a stop on the ground: an arrival never coasts off an edge. */
	private fun rests(x: Double, y: Double, z: Double, vx: Double, vz: Double, friction: Double): Boolean {
		if (wet(last)) return true
		val coast = coastFactor(friction)
		return WalkEdges.staysOn(cells, x, y, z, vx * coast, vz * coast)
	}

	/** The last waypoint the pursuit may reach from [index]: the start of the next jump or drop, or the end. */
	private fun stopIndex(index: Int): Int {
		for (i in index..last) if (!walks(i)) return i - 1
		return last
	}

	/** Straight walking distance ahead of arc length [progress]: up to the next sharp turn, jump, drop or the end. */
	private fun straightAhead(index: Int, progress: Double): Double {
		var i = index
		while (i < last) {
			if (!walks(i + 1) || turnAngle(i) > SHARP_TURN) break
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

	/** The look direction along the path (never closer than [MIN_LOOK]), and the floor height at arc length [at]. */
	private fun look(result: Steer, x: Double, z: Double, speed: Double, at: Double) {
		val room = path.length - result.progress
		val heading = EtherwarpRays.yawOf(result.targetX - x, result.targetZ - z)
		// Past a jump or drop on, it looks further.
		val flies = result.segment in 1..last && !walks(result.segment)
		val wanted = lookAround(result, x, z, heading, if (flies) ahead else speed * LOOK_LEAD)
		lookReach = if (wanted > lookReach) minOf(wanted, lookReach + REACH_GROWTH) else maxOf(wanted, lookReach - LOOK_SHRINK)
		path.pointAt(result.progress + lookReach.coerceAtMost(room), point)
		result.lookX = point[0]
		result.lookZ = point[2]
		if (result.water > 0.0) {
			view.follow(Float.NaN)
			// A swimmer goes where the camera looks.
			val distance = horizontal(x, z, result.targetX, result.targetZ)
			if (distance > 1.0E-3) {
				result.lookX = x + (result.targetX - x) * max(1.0, MIN_LOOK / distance)
				result.lookZ = z + (result.targetZ - z) * max(1.0, MIN_LOOK / distance)
			}
		} else {
			val distance = horizontal(x, z, point[0], point[2])
			if (distance > MIN_LOOK_DISTANCE) {
				val along = ahead(result, x, z, heading, EtherwarpRays.yawOf(point[0] - x, point[2] - z))
				val wanted = when (view.room(result.progress, result.progress + physics.runSpeed * ROOM_LEAD)) {
					WalkView.Room.WIDE -> view.rest(x, z, result.progress, speed * LOOK_LEAD)
					WalkView.Room.WALLED, WalkView.Room.TIGHT -> view.follow(along, LOOK_CALM)
					WalkView.Room.NONE -> view.follow(along)
				}
				val yaw = Math.toRadians(ahead(result, x, z, heading, wanted).toDouble())
				result.lookX = x - sin(yaw) * distance
				result.lookZ = z + cos(yaw) * distance
			}
		}
		path.pointAt(minOf(path.length, result.progress + VIEW_AHEAD), point)
		result.viewX = point[0]
		result.viewZ = point[2]
		result.lookY = path.slopeAt(at)
		result.lookDistance = ahead
		result.groundY = path.slopeAt(result.progress)
	}

	/**
	 * How far along the path the view goes: up to where the pursuit reaches, and before a corner that holds the feet to its own
	 * side on around it, [far] at most and no further aside from their [heading] than [LOOK_ASIDE].
	 */
	private fun lookAround(result: Steer, x: Double, z: Double, heading: Float, far: Double): Double {
		val near = reach.coerceAtLeast(MIN_LOOK)
		var distance = far
		while (distance > near) {
			path.pointAt(result.progress + distance, point)
			if (abs(aside(x, z, heading)) <= LOOK_ASIDE) return distance
			distance -= REACH_STEP
		}
		return near
	}

	/** [yaw], but no further aside from the feet's [heading] than [LOOK_ASIDE] where they go along the way. */
	private fun ahead(result: Steer, x: Double, z: Double, heading: Float, yaw: Float): Float =
		if (corrects || horizontal(x, z, result.targetX, result.targetZ) <= MIN_HEADING) yaw else heading + Mth.wrapDegrees(yaw - heading).coerceIn(-LOOK_ASIDE, LOOK_ASIDE)

	/** How far [point] lies aside from [heading], seen from the feet. */
	private fun aside(x: Double, z: Double, heading: Float): Float = Mth.wrapDegrees(EtherwarpRays.yawOf(point[0] - x, point[2] - z) - heading)

	private fun fillTarget(result: Steer, x: Double, z: Double) {
		result.targetX = x
		result.targetZ = z
	}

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
		/** Closer to the end than this the direction to it means nothing. */
		const val MIN_LOOK_DISTANCE = 1.2
		private const val LOOK_SHRINK = 0.8
		/**
		 * A run looks this many blocks per block/tick of its motion ahead (what it covers in about five ticks: 0.546 of the way of
		 * a tick is kept as motion), at most [LOOK_ASIDE] degrees off its heading; a target closer than [MIN_HEADING] is none, nor is a
		 * step back ([corrects]).
		 */
		private const val LOOK_LEAD = 9.0
		const val LOOK_ASIDE = 35.0f
		/** From so many ticks of a full run before a place without room for it on, the view no longer rests ([WalkView.room]). */
		private const val ROOM_LEAD = 9.0
		/** In a tight place it is left alone up to so many degrees off the way. */
		private const val LOOK_CALM = 4.0f
		private const val VIEW_AHEAD = 2.5
		const val MIN_HEADING = 0.6
		private const val FEET_EPSILON = 0.01

		/** Feet further than this beside the path (blocks) without a clear line onto it have left it: the traveler plans anew. */
		const val OFF_PATH = 1.6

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

		/** A drop or jump starts this close to its axis; beside it the feet go to its start first. */
		private const val AXIS_TOLERANCE = 0.35
		/** Feet this far off the path without a clear line ahead go back onto it first. */
		private const val BESIDE_PATH = 0.3
		/** Feet this close to the path over its lower ground take off along it, not over an edge beside it. */
		private const val OVER_WAY = 0.5
		/** A gap this short against a tick of the run (share) is run over in any direction that keeps it so short: also the slower run in a bend gets over it. */
		private const val LEAP_SHARE = 0.6
		/** A gap this close along the way (blocks): a tick of a run and its coast reach it. */
		private const val CROSS_LOOK = 3.0
		/** How far over its landing (in lengths of the drop) the run heads off a drop. */
		private const val FLY_OVER = 3.0

		/** A drop this far ahead of the feet is one they are about to run off; its landing may lie this far along the way behind it. */
		private const val DROP_AHEAD = 3.0
		private const val LANDING_ROOM = 6.0
		/** So far (blocks) in front of a ledge over the way a fall is aimed: it lands within a block of that. */
		private const val LEDGE_ROOM = 1.0

		/** [skipAhead] looks at this many segments ahead, and from a jump or drop at ones this close to the feet. */
		private const val SKIP_SEGMENTS = 6
		private const val SKIP_DISTANCE = 1.5
		private const val SAME_GROUND = 0.3

		/**
		 * Coast of a released run per unit of speed on ground of [friction]: vanilla keeps friction · 0.91 of the motion
		 * per tick on the ground, so a run of speed v still slides v / (1 - friction · 0.91): 2.2 v
		 * on normal ground, 9.2 on ice and packed ice.
		 */
		fun coastFactor(friction: Double): Double = 1.0 / (1.0 - (friction * GROUND_KEEP).coerceIn(0.0, 0.99))

		/** Share of the horizontal motion that stays per tick on the ground, per unit of friction (vanilla). */
		const val GROUND_KEEP = 0.91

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

		/** So close to an end further down ([Steer.endsBelow]) a single step gets there. */
		private const val END_NEAR = 1.2

		/** Feet more than this off a waypoint's floor have not reached it (still in the air, or below). */
		const val LEVEL_TOLERANCE = 0.65

		/** A run passes a waypoint one step further down as well: the next tick takes it down there. */
		private const val SLOPE_TOLERANCE = WalkCells.SLOPE_STEP + 0.05
		/** Up to this high over a turn a run comes down at it; higher up it still is over the next flight of the same stairs. */
		private const val TURN_TOLERANCE = 4.0

		/** Off the edge of water a body still is on its way over it until it is this far (blocks) below. */
		private const val OVER_EDGE = 1.0

		/** At the top of its vines a body bobs up and down by less than this. */
		private const val VINES_UNDER = 0.1

		/** So far (blocks) before the cell in front of a jump a run may take off for it. */
		private const val LEAP_LOOK = 4.0

		/** The jump key goes down this close (horizontal, to the higher cell's centre) to the step. */
		const val JUMP_DISTANCE = 1.3

		/** Moving sideways faster than this (blocks per tick) a jump would land beside its cell: the ground takes the speed off first. */
		private const val JUMP_SIDEWAYS = 0.15

		/** A jump takes the key while its rise is still ahead (vanilla's step less a margin for the feet's float error). */
		private const val JUMP_RISE = WalkPhysics.VANILLA_STEP_HEIGHT - 0.1

		/**
		 * [onWay]: how far beside the path a fall may end, and how far along it, per block flown and in all: never on a lower
		 * turn of the same stairs.
		 */
		private const val WAY_RADIUS = 2.0
		/** This close to the line of the path the body still stands on its cell, if only with its edge, whatever lies beside it. */
		private const val ON_LINE = 0.5 + WalkCells.BODY_HALF_WIDTH
		/** Ground beside the path this much higher than it is one step or two up its slope. */
		private const val HIGHER_BESIDE = 2.0
		private const val WAY_WINDING = 1.3
		private const val WAY_AHEAD = 1.5
		private const val WAY_BACK = 2.0

		/** Sprinting only with more clear way than this ahead (the pursuit's, or straight path), and once moving. */
		private const val SPRINT_REACH = 3.0
		const val SPRINT_STRAIGHT = 4.0
		const val SPRINT_MIN_SPEED = 0.08

		/** Turns sharper than this (degrees) end a straight stretch. */
		const val SHARP_TURN = 40.0

		/** Sprint jumps go on over a turn of up to so many degrees ([roomToJump]). */
		private const val JUMP_TURN = 20.0

		/** Shares of the body's run: from the first on the feet run (it is half of what a run keeps from tick to tick), below the second they stand. */
		private const val RUN_SHARE = 0.267
		private const val STAND_SHARE = 0.1

		/** A coast that ends this close to the end needs no more keys (within [END_STANDING_RADIUS] it has arrived). */
		private const val COAST_RADIUS = 0.5

		/** What the feet may step up onto lies this close ahead on the way ([above]). */
		private const val CLIMB_LOOK = 1.0
		/** Higher than the way by less than this is no step beside it: every half block is. */
		private const val LIFT = 0.4

		/** Forward is released when the coast reaches within this of the end. */
		const val BRAKE_MARGIN = 0.15
	}
}

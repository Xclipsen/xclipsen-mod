package de.xclipsen.ircbridge.automation.travel

import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How the bot's walk run moves on the ground and when it must stop pressing forward (pure, safe on any thread): shared
 * by [TravelExecutor]'s walk and the planner benchmark's coast replay, so the replay checks the bot's own rules.
 *
 * Ground physics per tick: forward adds its acceleration along the facing, the feet move by the velocity, then the
 * velocity keeps [GROUND_DRAG] of itself. Released, a run of speed v therefore coasts v · [COAST_FACTOR] (about 2.2 v)
 * further, and one more tick of forward moves that end point by the acceleration · [COAST_FACTOR] (about a block at
 * Speed 400). Forward is pressed only while the coast after one more tick of it stays where the planner checked the
 * ground ([forward]): within [LEG_ALLOWANCE] of the leg the run is on, within [TURN_OVERSHOOT] of a turn's next leg on
 * the side of the old direction (the planner checks the cell a turn overshoots into, not the cells beside the next
 * leg), and within [END_OVERSHOOT] past the last cell's centre. Air time (jumps, drops) is not modelled: the run coasts
 * further while it is off the ground. A press sprints with the sprint key, while the run sprints, and on vanilla's double
 * tap ([doubleTap]): a fresh press within the sprint window of the previous fresh one sprints without the key. A crouched
 * press (the walk's end sneak) moves at the sneaking speed and starts no sprint.
 */
internal object WalkModel {
	/** Ground drag per tick: block friction 0.6 times the air drag 0.91. */
	const val GROUND_DRAG = 0.6 * 0.91

	/** Coast of a released run per block per tick of speed: 1 / (1 - [GROUND_DRAG]). */
	const val COAST_FACTOR = 1.0 / (1.0 - GROUND_DRAG)

	/** Acceleration per tick of forward per movement-speed point (the 0.98 forward input), times 1.3 when sprinting. */
	const val INPUT_ACCELERATION = 0.98
	const val SPRINT_FACTOR = 1.3

	/** A turn cell is reached within this distance before its centre line (below half a block: no inside corner). */
	const val TURN_LEAD = 0.4

	/** How far the coast may carry the feet off the leg the run is on, to either side. */
	const val LEG_ALLOWANCE = 0.4

	/** How far the coast may carry the feet off a turn's next leg, towards the old direction. */
	const val TURN_OVERSHOOT = 0.4

	/** How far a standing run's single walking step may carry its coast past a turn cell's centre line (still inside it). */
	const val TURN_STEP_LIMIT = 0.4

	/** How far the coast may carry the feet past the last cell's centre. */
	const val END_OVERSHOOT = 0.45

	/** How far a standing run's single walking step may carry them there: the planner checked the cell beyond. */
	const val END_STEP_LIMIT = 1.0

	/** Below this speed (blocks per tick) a run counts as standing: it may take a walking step ([STEP_ON]). */
	const val STANDING_SPEED = 0.05

	/** Sprinting only while more than this many blocks of the walk are left. */
	const val SPRINT_REMAINING = 3.0

	/** [forward] results: press it, keep it released, keep it released for the walk's end, or take one walking step. */
	const val FREE = 0
	const val HOLD = 1
	const val HOLD_END = 2
	const val STEP_ON = 3

	private const val LINE_SAMPLES = 40

	/** Radius within which a walk cell counts as reached: scaled with the speed (about a block per tick at Speed 400). */
	fun arriveRadius(last: Boolean, velocity: Double, blocksPerTick: Double): Double =
		if (last) max(0.4, velocity * 0.6) else max(0.55, blocksPerTick * 0.9)

	/**
	 * A standing run ([velocity] below [STANDING_SPEED]) with the feet in [cell]'s column: the walk's last cell counts as
	 * reached there, whatever [arriveRadius] says. From beside the centre a standing step coasts across the leg's centre
	 * line by the side offset times (step coast / distance - 1) (a walking step coasts about a block at Speed 500), so
	 * the step may be held for the leg allowance and the radius never reached.
	 */
	fun standingIn(cell: Long, x: Double, z: Double, velocity: Double): Boolean =
		velocity < STANDING_SPEED && floor(x).toInt() == BlockPos.getX(cell) && floor(z).toInt() == BlockPos.getZ(cell)

	/** Acceleration of one tick of forward for the base movement speed [speed] (the attribute without the sprint bonus). */
	fun acceleration(speed: Double, sprint: Boolean): Double = speed * INPUT_ACCELERATION * if (sprint) SPRINT_FACTOR else 1.0

	/**
	 * Whether a fresh forward press next tick sprints without the sprint key: vanilla's double tap (LocalPlayer.aiStep).
	 * Every fresh press (forward up the tick before) arms the sprint trigger for the sprint window (an option, 7 ticks by
	 * default) unless the trigger still runs; then the press sprints, sprint key or not. [trigger] is the trigger now
	 * (counted down once at the start of the next tick), [forwardDown] and [shiftDown] the keys of this tick (a pressed
	 * shift clears the trigger), [sprinting] whether the run sprints now (then no sprint starts, and none needs to).
	 */
	fun doubleTap(trigger: Int, forwardDown: Boolean, shiftDown: Boolean, sprinting: Boolean): Boolean =
		!forwardDown && !shiftDown && !sprinting && trigger > 1

	/**
	 * The turn a walk makes on [cell], coming from [from] and going on to [next]: writes the unit normal of the next leg
	 * that points to the side of the old direction into [out] (for a reversal, the old direction itself). False where
	 * the walk goes straight on (or a step has no direction).
	 */
	fun turnNormal(from: Long, cell: Long, next: Long, out: DoubleArray): Boolean {
		val inX = Integer.signum(BlockPos.getX(cell) - BlockPos.getX(from)).toDouble()
		val inZ = Integer.signum(BlockPos.getZ(cell) - BlockPos.getZ(from)).toDouble()
		val outX = Integer.signum(BlockPos.getX(next) - BlockPos.getX(cell)).toDouble()
		val outZ = Integer.signum(BlockPos.getZ(next) - BlockPos.getZ(cell)).toDouble()
		if ((inX == 0.0 && inZ == 0.0) || (outX == 0.0 && outZ == 0.0) || (inX == outX && inZ == outZ)) return false
		val inLength = sqrt(inX * inX + inZ * inZ)
		val outLength = sqrt(outX * outX + outZ * outZ)
		val dx = inX / inLength
		val dz = inZ / inLength
		val ux = outX / outLength
		val uz = outZ / outLength
		val dot = dx * ux + dz * uz
		val nx = dx - dot * ux
		val nz = dz - dot * uz
		val length = sqrt(nx * nx + nz * nz)
		if (length < 1.0E-6) {
			out[0] = dx
			out[1] = dz
		} else {
			out[0] = nx / length
			out[1] = nz / length
		}
		return true
	}

	/**
	 * Signed distance of the feet at ([x], [z]) past the centre line of [cell] along the direction from [from] (negative
	 * before it); NaN when the step has no direction.
	 */
	fun along(from: Long, cell: Long, x: Double, z: Double): Double {
		val inX = Integer.signum(BlockPos.getX(cell) - BlockPos.getX(from))
		val inZ = Integer.signum(BlockPos.getZ(cell) - BlockPos.getZ(from))
		if (inX == 0 && inZ == 0) return Double.NaN
		val length = sqrt((inX * inX + inZ * inZ).toDouble())
		return ((x - BlockPos.getX(cell) - 0.5) * inX + (z - BlockPos.getZ(cell) - 0.5) * inZ) / length
	}

	/**
	 * Whether forward must stay released for the line through the centre of [cell] with the unit normal ([nx], [nz]):
	 * the feet at ([x], [z]), moving at ([vx], [vz]) blocks per tick and facing ([facingX], [facingZ]), would after one
	 * more tick of [acceleration] coast more than [allowance] off that line towards the normal. Forward that pulls back
	 * towards the line is never held, so a run that has drifted can always steer back.
	 */
	fun holdsForward(
		x: Double, z: Double, vx: Double, vz: Double, facingX: Double, facingZ: Double, acceleration: Double, cell: Long, nx: Double, nz: Double,
		allowance: Double,
	): Boolean {
		val push = (facingX * nx + facingZ * nz) * acceleration
		if (push <= 0.0) return false
		val offset = (x - BlockPos.getX(cell) - 0.5) * nx + (z - BlockPos.getZ(cell) - 0.5) * nz
		return offset + (vx * nx + vz * nz + push) * COAST_FACTOR > allowance
	}

	/** The side normal ([turnNormal]) of the walk's turn on [path] cell [index] (from [start] into the first) into [out]; false without one. */
	fun turnNormalAt(path: List<Long>, index: Int, start: Long, out: DoubleArray): Boolean {
		if (index < 0 || index + 1 >= path.size) return false
		return turnNormal(if (index == 0) start else path[index - 1], path[index], path[index + 1], out)
	}

	/** [along] into [path] cell [index] where the walk turns there; NaN where it goes straight on and at the last cell. */
	fun turnAlongAt(path: List<Long>, index: Int, start: Long, x: Double, z: Double, scratch: DoubleArray): Double {
		if (!turnNormalAt(path, index, start, scratch)) return Double.NaN
		return along(if (index == 0) start else path[index - 1], path[index], x, z)
	}

	/**
	 * Whether the turn on [path] cell [index] counts as reached for the feet at ([x], [z]) (within the arrival radius):
	 * within [TURN_LEAD] of its centre line, or standing ([velocity] below [STANDING_SPEED]) where the straight way to
	 * the next cell passes no column but the feet's, the turn cell, the next cell and a diagonal step's corners. True
	 * where the walk does not turn on that cell.
	 */
	fun turnReached(path: List<Long>, index: Int, start: Long, x: Double, z: Double, velocity: Double, scratch: DoubleArray): Boolean {
		val along = turnAlongAt(path, index, start, x, z, scratch)
		if (along.isNaN() || along >= -TURN_LEAD) return true
		return velocity < STANDING_SPEED && directLineClear(path[index], path[index + 1], x, z)
	}

	/** The straight line from the feet at ([x], [z]) to the centre of [next] stays in the columns of the feet, [cell] and [next] (and a diagonal's corners). */
	private fun directLineClear(cell: Long, next: Long, x: Double, z: Double): Boolean {
		val feetX = floor(x).toInt()
		val feetZ = floor(z).toInt()
		val cellX = BlockPos.getX(cell)
		val cellZ = BlockPos.getZ(cell)
		val nextX = BlockPos.getX(next)
		val nextZ = BlockPos.getZ(next)
		val diagonal = nextX != cellX && nextZ != cellZ
		for (sample in 0..LINE_SAMPLES) {
			val t = sample.toDouble() / LINE_SAMPLES
			val columnX = floor(x + (nextX + 0.5 - x) * t).toInt()
			val columnZ = floor(z + (nextZ + 0.5 - z) * t).toInt()
			val allowed = (columnX == feetX && columnZ == feetZ) || (columnX == cellX && columnZ == cellZ) ||
				(columnX == nextX && columnZ == nextZ) || (diagonal && ((columnX == nextX && columnZ == cellZ) || (columnX == cellX && columnZ == nextZ)))
			if (!allowed) return false
		}
		return true
	}

	/**
	 * Forward on a walk heading for [path] cell [index] (from [start]): [FREE]; [HOLD] while one more tick of it would
	 * carry the coast more than [LEG_ALLOWANCE] off the leg into that cell (either side) or, where the walk turns on that
	 * cell, more than [TURN_OVERSHOOT] off the next leg towards the old direction; [HOLD_END] while it would carry it
	 * more than [END_OVERSHOOT] past the last cell's centre (along a straight remainder of the walk); [STEP_ON] when a
	 * standing run that is held may still take one step without the sprint key whose coast stays within the leg, inside
	 * the turn cell ([TURN_STEP_LIMIT]) and short of [END_STEP_LIMIT] past the end. The feet at ([x], [z]) move at ([vx],
	 * [vz]) blocks per tick and face [yaw]; [speed] is the movement speed without the sprint bonus. A press sprints with
	 * [sprintKey], while the run is [sprinting] and on a [doubleTap]; the step only on the last two. [crouch] is the input
	 * factor when the next tick moves crouched (vanilla crouches on the shift key of the tick before; the sneaking speed,
	 * 0.3 by default), else 1: a crouched press and step scale by it, and the sprint key starts no sprint then.
	 */
	fun forward(
		path: List<Long>, index: Int, start: Long, x: Double, z: Double, vx: Double, vz: Double, yaw: Float, speed: Double, sprintKey: Boolean,
		sprinting: Boolean, doubleTap: Boolean, crouch: Double, scratch: DoubleArray,
	): Int {
		val radians = Math.toRadians(yaw.toDouble())
		val facingX = -sin(radians)
		val facingZ = cos(radians)
		val crouched = crouch < 1.0
		val press = acceleration(speed, sprinting || !crouched && (sprintKey || doubleTap)) * crouch
		val held = holds(path, index, start, x, z, vx, vz, facingX, facingZ, press, TURN_OVERSHOOT, END_OVERSHOOT, scratch)
		if (held == FREE || vx * vx + vz * vz >= STANDING_SPEED * STANDING_SPEED) return held
		val step = acceleration(speed, sprinting || !crouched && doubleTap) * crouch
		return if (holds(path, index, start, x, z, vx, vz, facingX, facingZ, step, TURN_STEP_LIMIT, END_STEP_LIMIT, scratch) == FREE) STEP_ON else held
	}

	private fun holds(
		path: List<Long>, index: Int, start: Long, x: Double, z: Double, vx: Double, vz: Double, facingX: Double, facingZ: Double,
		acceleration: Double, turnAllowance: Double, endAllowance: Double, scratch: DoubleArray,
	): Int {
		val cell = path[index]
		if (stepDirection(path, index, start, scratch)) {
			val sideX = -scratch[1]
			val sideZ = scratch[0]
			if (holdsForward(x, z, vx, vz, facingX, facingZ, acceleration, cell, sideX, sideZ, LEG_ALLOWANCE) ||
				holdsForward(x, z, vx, vz, facingX, facingZ, acceleration, cell, -sideX, -sideZ, LEG_ALLOWANCE)
			) {
				return HOLD
			}
		}
		if (turnNormalAt(path, index, start, scratch) &&
			holdsForward(x, z, vx, vz, facingX, facingZ, acceleration, cell, scratch[0], scratch[1], turnAllowance)
		) {
			return HOLD
		}
		if (straightToEnd(path, index, start, scratch) &&
			holdsForward(x, z, vx, vz, facingX, facingZ, acceleration, path[path.size - 1], scratch[0], scratch[1], endAllowance)
		) {
			return HOLD_END
		}
		return FREE
	}

	/** The unit direction of the step into [path] cell [index] (from [start] into the first) into [out]; false without one. */
	private fun stepDirection(path: List<Long>, index: Int, start: Long, out: DoubleArray): Boolean {
		val from = if (index == 0) start else path[index - 1]
		val cell = path[index]
		val dx = Integer.signum(BlockPos.getX(cell) - BlockPos.getX(from))
		val dz = Integer.signum(BlockPos.getZ(cell) - BlockPos.getZ(from))
		if (dx == 0 && dz == 0) return false
		val length = sqrt((dx * dx + dz * dz).toDouble())
		out[0] = dx / length
		out[1] = dz / length
		return true
	}

	/**
	 * The columns the planner checks for a walk over [path] from [start] (RouteSearch): the start and the
	 * walk cells, the corners a diagonal step passes (cornerHolds), the cell a turn overshoots into (turnHolds) and
	 * the end's coast cells (comesToRest).
	 */
	fun checkedColumns(path: List<Long>, start: Long): LongOpenHashSet {
		val checked = LongOpenHashSet()
		checked.add(column(BlockPos.getX(start), BlockPos.getZ(start)))
		var from = start
		for ((index, cell) in path.withIndex()) {
			val x = BlockPos.getX(cell)
			val z = BlockPos.getZ(cell)
			checked.add(column(x, z))
			val dx = Integer.signum(x - BlockPos.getX(from))
			val dz = Integer.signum(z - BlockPos.getZ(from))
			if (dx != 0 && dz != 0) {
				checked.add(column(BlockPos.getX(from) + dx, BlockPos.getZ(from)))
				checked.add(column(BlockPos.getX(from), BlockPos.getZ(from) + dz))
			}
			val next = path.getOrNull(index + 1)
			if (next == null) {
				checked.add(column(x + dx, z + dz))
				if (dx != 0 && dz != 0) {
					checked.add(column(x + dx, z))
					checked.add(column(x, z + dz))
				}
			} else if (Integer.signum(BlockPos.getX(next) - x) != dx || Integer.signum(BlockPos.getZ(next) - z) != dz) {
				checked.add(column(x + dx, z + dz))
			}
			from = cell
		}
		return checked
	}

	/**
	 * Follow walk: whether the run at ([x], [z]) with the velocity ([vx], [vz]) after this tick's push coasts (straight on,
	 * [COAST_FACTOR] times it) only through columns [legs] lets it coast into ([FollowWalk.coasts]).
	 */
	fun coastStays(legs: FollowWalk, x: Double, z: Double, vx: Double, vz: Double): Boolean {
		val ex = vx * COAST_FACTOR
		val ez = vz * COAST_FACTOR
		val samples = max(1, Math.ceil(sqrt(ex * ex + ez * ez) / FollowWalks.SAMPLE).toInt())
		for (i in 1..samples) {
			val t = i.toDouble() / samples
			if (!legs.coasts(x + ex * t, z + ez * t)) return false
		}
		return true
	}

	/**
	 * Follow walk, descent guard: whether a run [speed] blocks per tick fast at arc [progress] along the legs (feet at
	 * [y], vertical motion [vy], on the ground or [fallen] blocks into a fall), pushed by [push] this tick and released
	 * after, lands every flight off the steps ahead within [SAFE_FALL], or within the largest single drop the plan itself
	 * makes between the take-off and the landing cell (at most [PLANNED_FALL_MAX], still without damage). On the ground the run keeps [GROUND_DRAG] of its
	 * speed per tick, in the air [AIR_DRAG] while gravity pulls the feet down; a tick keeps the drag of where it started
	 * (the tick that walks off an edge, the ground's). The ground at an arc is the feet height [cellY] of the walk cell
	 * whose stretch of the legs holds it (from [cellArc], the cells' positions along the legs; before the first cell's,
	 * [startY]); the scan starts at cell [from]. Followed until the run stands (a standing run flies off nothing), reaches
	 * the legs' end [length] on the ground, or [FLIGHT_TICKS] ticks; a flight still in the air half a block past the end
	 * would land on ground no plan checked. [safeFall] replaces [SAFE_FALL] (a standing run's start, which has no slower
	 * one, may fly over a planned chain of drops as far as [PLANNED_FALL_MAX]). Pure.
	 */
	fun descentSafe(
		cellArc: DoubleArray, cellY: DoubleArray, startY: Double, from: Int, length: Double, progress: Double,
		y: Double, vy: Double, speed: Double, grounded: Boolean, fallen: Double, push: Double, safeFall: Double = SAFE_FALL,
	): Boolean {
		var arc = progress
		var feet = y
		var vertical = vy
		var horizontal = speed
		var onGround = grounded
		var top = if (grounded) y else y + fallen
		var index = from.coerceIn(0, max(0, cellArc.size - 1))
		var takeoff = index
		for (tick in 0 until FLIGHT_TICKS) {
			val move = horizontal + if (tick == 0) push else 0.0
			if (onGround && move < FLIGHT_STOP) return true
			val drag = if (onGround) GROUND_DRAG else AIR_DRAG
			arc += move
			if (cellArc.isEmpty() || cellY.size < cellArc.size || (onGround && arc >= length)) return true
			if (arc > length + END_MARGIN) return false
			while (index < cellArc.size - 1 && arc > (cellArc[index] + cellArc[index + 1]) * 0.5) index++
			val ground = if (index == 0 && arc < cellArc[0] - 0.5) startY else cellY[index]
			if (onGround) {
				if (ground < feet - STEP_EPSILON) {
					onGround = false
					top = feet
					takeoff = index
					vertical = -GRAVITY * VERTICAL_DRAG
				} else {
					feet = max(feet, ground)
				}
			}
			if (!onGround) {
				feet += vertical
				if (feet <= ground) {
					var planned = 0.0
					for (k in takeoff..index) planned = max(planned, (if (k == 0) startY else cellY[k - 1]) - cellY[k])
					if (top - ground > max(safeFall, kotlin.math.min(planned + PLANNED_FALL_TOLERANCE, PLANNED_FALL_MAX))) return false
					onGround = true
					feet = ground
					vertical = 0.0
				} else {
					vertical = (vertical - GRAVITY) * VERTICAL_DRAG
				}
			}
			horizontal = move * drag
			if (onGround && horizontal < FLIGHT_STOP) return true
		}
		return true
	}

	/** Descent guard: the longest fall a flight over several steps may end in (fall damage starts above 3 blocks). */
	const val SAFE_FALL = 2.5

	/** Descent guard: a planned drop of up to 3 blocks lands without damage; a flight may match it this closely. */
	const val PLANNED_FALL_MAX = 3.0
	private const val PLANNED_FALL_TOLERANCE = 0.1

	/** Descent guard: a flight may land this far past the end of the legs (the last cell's half). */
	private const val END_MARGIN = 0.5

	/** Descent guard: ticks of a run (and its flights) followed ahead. */
	private const val FLIGHT_TICKS = 40

	/** Descent guard: below this speed (blocks per tick) on the ground the run stands. */
	private const val FLIGHT_STOP = 0.03

	/** Descent guard: ground lower than the feet by more than this is a step down the run flies off. */
	private const val STEP_EPSILON = 0.05

	/** Vanilla free fall per tick: gravity, then the vertical drag; horizontally the air keeps [AIR_DRAG] per tick. */
	private const val GRAVITY = 0.08
	private const val VERTICAL_DRAG = 0.98
	const val AIR_DRAG = 0.91

	/** A column key for (x, z): the block position at y 0. */
	fun column(x: Int, z: Int): Long = BlockPos.asLong(x, 0, z)

	/** Whether the walk runs straight from the step into [path] cell [index] to its end: that direction into [out]. */
	private fun straightToEnd(path: List<Long>, index: Int, start: Long, out: DoubleArray): Boolean {
		val last = path.size - 1
		val from = if (last == 0) start else path[last - 1]
		val dx = Integer.signum(BlockPos.getX(path[last]) - BlockPos.getX(from))
		val dz = Integer.signum(BlockPos.getZ(path[last]) - BlockPos.getZ(from))
		if (dx == 0 && dz == 0) return false
		for (i in index until last) {
			val previous = if (i == 0) start else path[i - 1]
			if (Integer.signum(BlockPos.getX(path[i]) - BlockPos.getX(previous)) != dx || Integer.signum(BlockPos.getZ(path[i]) - BlockPos.getZ(previous)) != dz) {
				return false
			}
		}
		val length = sqrt((dx * dx + dz * dz).toDouble())
		out[0] = dx / length
		out[1] = dz / length
		return true
	}
}

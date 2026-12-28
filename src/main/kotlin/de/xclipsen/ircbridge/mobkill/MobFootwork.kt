package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkFollower
import de.xclipsen.ircbridge.automation.travel.WalkMotion
import de.xclipsen.ircbridge.automation.travel.WalkSteering
import it.unimi.dsi.fastutil.doubles.DoubleArrayList
import net.minecraft.core.BlockPos
import java.util.Random
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The feet in a fight: up to the mob, and one that takes several hits is kept at the edge of the reach, where most mobs cannot hit
 * back: closer the body backs off, farther it follows, in between it steps sideways. No step leads over an edge, into a wall, water or
 * anything harmful, wherever the run still in the body takes it ([WalkCells.lineWalkable]); a run that would, ends in a sneak. With a
 * Wither Impact the feet never stop ([onward]). Pure.
 */
internal class MobFootwork(private val random: Random = Random()) {
	class Body(
		val x: Double, val y: Double, val z: Double, val vx: Double, val vz: Double, val yaw: Float,
		/** `minecraft:movement_speed` without the sprint. */
		val speed: Double,
		val stepHeight: Double,
		val friction: Double = WalkFollower.NORMAL_FRICTION,
	)

	private var toRight = false
	private var sideUntil = 0L

	/** The body crouches a tick after the sneak key: until then it still pushes in full. */
	private var crouched = false

	/**
	 * The keys for a mob at ([mobX], [mobZ]) whose body is [distance] blocks from the eyes. [reach]: how far a hit goes; [through]: one
	 * hit will do, so the run goes on right up to it.
	 */
	fun keys(cells: WarpCells, body: Body, mobX: Double, mobZ: Double, distance: Double, reach: Double, through: Boolean, tick: Long): Int {
		val keys = choose(cells, body, mobX - body.x, mobZ - body.z, distance, reach, through, tick)
		crouched = keys and SNEAK != 0
		return keys
	}

	private fun choose(cells: WarpCells, body: Body, dx: Double, dz: Double, distance: Double, reach: Double, through: Boolean, tick: Long): Int {
		val cell = WalkCells.standingCell(cells, body.x, body.y, body.z) ?: return NONE

		/** Blocks to the mob's body where it comes to rest then; less than none once it is past the mob. */
		fun restAfter(keys: Int): Double {
			val (x, z) = run(body, keys)
			val away = hypot(dx, dz)
			val left = hypot(dx - x, dz - z)
			return distance - away + if (x * dx + z * dz > away * away) -left else left
		}
		fun safe(keys: Int): Boolean = isSafe(cells, body, cell, keys)
		val halt = halt(cells, body, cell)
		if (abs(turnTo(body.yaw, dx, dz)) > FACING_DEGREES) return halt
		val rest = restAfter(NONE)
		if (through) {
			if (rest <= THROUGH_DISTANCE) return halt
			return intArrayOf(FORWARD or SPRINT, FORWARD).firstOrNull { restAfter(it) >= THROUGH_LEAST && safe(it) } ?: halt
		}
		chooseSide(tick)
		val side = if (toRight) RIGHT else LEFT
		val other = if (toRight) LEFT else RIGHT
		val back = if (body.speed > FAST) BACK or SNEAK else BACK
		val choices = when {
			rest > reach - FAR_MARGIN + SPRINT_FROM -> intArrayOf(FORWARD or SPRINT, FORWARD, side or SNEAK, other or SNEAK)
			rest > reach - FAR_MARGIN -> intArrayOf(FORWARD, side or SNEAK, other or SNEAK)
			rest < reach - NEAR_MARGIN -> intArrayOf(back, back or side, back or other, side or SNEAK, other or SNEAK)
			else -> intArrayOf(side or SNEAK, other or SNEAK)
		}
		return choices.firstOrNull(::safe) ?: halt
	}

	/** The keys that push the body most nearly towards ([dx], [dz]), whatever way it looks, and at most a right angle off that, sprinting straight ahead; none when every step there ends badly. */
	fun toward(cells: WarpCells, body: Body, dx: Double, dz: Double): Int {
		val cell = WalkCells.standingCell(cells, body.x, body.y, body.z) ?: return NONE
		val best = ALL_WAYS.map { keys -> keys to direction(keys, body.yaw)!!.let { it[0] * dx + it[1] * dz } / hypot(dx, dz).coerceAtLeast(1.0E-6) }
			.filter { it.second > AT_LEAST_ALONG }.sortedByDescending { it.second }.firstOrNull { isSafe(cells, body, cell, it.first) }?.first ?: halt(cells, body, cell)
		val keys = if (best == FORWARD && isSafe(cells, body, cell, FORWARD or SPRINT)) FORWARD or SPRINT else best
		crouched = keys and SNEAK != 0
		return keys
	}

	/**
	 * The keys of feet that run on whatever the hands and the camera do: towards ([dx], [dz]), and within [ROUND] blocks of that around
	 * it, on a side that changes now and then.
	 */
	fun onward(cells: WarpCells, body: Body, dx: Double, dz: Double, tick: Long): Int {
		val away = hypot(dx, dz)
		if (away > ROUND) return toward(cells, body, dx, dz)
		chooseSide(tick)
		// In the outer half of the circle a little inwards, in the inner one outwards.
		val inwards = away / ROUND - 0.5
		val length = away.coerceAtLeast(1.0E-6)
		// With the mob under the feet any way out will do: the one they run, or where they look.
		val x = if (away > 0.1) dx / length else -body.vz
		val z = if (away > 0.1) dz / length else body.vx
		val turn = if (toRight) 1.0 else -1.0
		val keys = toward(cells, body, x * inwards - z * turn, z * inwards + x * turn)
		return if (keys and MOVES != 0) keys else toward(cells, body, x * inwards + z * turn, z * inwards - x * turn)
	}

	private fun chooseSide(tick: Long) {
		if (tick < sideUntil) return
		sideUntil = tick + SIDE_TICKS + random.nextInt(SIDE_TICKS)
		toRight = random.nextBoolean()
	}

	/** The cell the body can run to straight on, up to [blocks] towards ([dx], [dz]) or a little off that way; null when it cannot get [AHEAD_LEAST] blocks far. */
	fun ahead(cells: WarpCells, body: Body, dx: Double, dz: Double, blocks: Double): Long? {
		val cell = WalkCells.standingCell(cells, body.x, body.y, body.z) ?: return null
		val away = hypot(dx, dz)
		if (away < AHEAD_LEAST) return null
		val ground = DoubleArrayList()
		for (share in doubleArrayOf(1.0, 0.5)) {
			val far = blocks.coerceAtMost(away) * share
			if (far < AHEAD_LEAST) return null
			for (turn in AHEAD_TURNS) {
				val x = body.x + (dx * cos(turn) - dz * sin(turn)) / away * far
				val z = body.z + (dz * cos(turn) + dx * sin(turn)) / away * far
				ground.clear()
				if (!WalkCells.lineWalkable(cells, body.x, body.z, x, z, BlockPos.getY(cell), body.y, stepUp = body.stepHeight, moving = true, stepDown = WalkCells.STEP_HEIGHT, ground = ground)) continue
				WalkCells.standingCell(cells, x, if (ground.isEmpty) body.y else ground.getDouble(ground.size - 1), z)?.let { return it }
			}
		}
		return null
	}

	/** How far the body still comes once it has pressed [keys] for this tick and lets go of them. */
	private fun run(body: Body, keys: Int): DoubleArray {
		val coast = WalkFollower.coastFactor(body.friction)
		val along = direction(keys, body.yaw) ?: return doubleArrayOf(body.vx * coast, body.vz * coast)
		val push = body.speed * WalkMotion.groundPush(body.friction)
		val share = push * if (keys and SPRINT != 0) WalkSteering.SPRINT_FACTOR else if (keys and SNEAK != 0 && crouched) SNEAK_SHARE else 1.0
		return doubleArrayOf((body.vx + along[0] * share) * coast, (body.vz + along[1] * share) * coast)
	}

	private fun walkable(cells: WarpCells, body: Body, cell: Long, x: Double, z: Double): Boolean = WalkCells.lineWalkable(
		cells, body.x, body.z, body.x + x, body.z + z, BlockPos.getY(cell), body.y, stepUp = body.stepHeight, moving = true, stepDown = WalkCells.STEP_HEIGHT,
	)

	private fun isSafe(cells: WarpCells, body: Body, cell: Long, keys: Int): Boolean {
		val (x, z) = run(body, keys)
		if (!walkable(cells, body, cell, x, z)) return false
		val along = direction(keys, body.yaw) ?: return true
		return hypot(x, z) >= LEAST_LOOK || walkable(cells, body, cell, along[0] * LEAST_LOOK, along[1] * LEAST_LOOK)
	}

	/** No step at all: the sneak key holds the body at an edge the run would take it over. */
	private fun halt(cells: WarpCells, body: Body, cell: Long): Int = if (isSafe(cells, body, cell, NONE)) NONE else SNEAK

	companion object {
		const val NONE = 0
		const val FORWARD = 1
		const val BACK = 2
		const val LEFT = 4
		const val RIGHT = 8
		const val SPRINT = 16
		const val SNEAK = 32
		private const val MOVES = FORWARD or BACK or LEFT or RIGHT
		private val ALL_WAYS = intArrayOf(FORWARD, BACK, LEFT, RIGHT, FORWARD or LEFT, FORWARD or RIGHT, BACK or LEFT, BACK or RIGHT)
		private const val AT_LEAST_ALONG = 0.05

		/** The band the body is kept in, below the reach. */
		const val FAR_MARGIN = 0.45
		const val NEAR_MARGIN = 0.95
		private const val SPRINT_FROM = 0.8
		private const val THROUGH_DISTANCE = 1.0

		/** A run up to a mob is not to end nearer than this. */
		private const val THROUGH_LEAST = 0.2
		private const val LEAST_LOOK = 0.7

		/** This near to a mob the feet that run on go around it. */
		private const val ROUND = 3.0
		private const val AHEAD_LEAST = 1.0
		private val AHEAD_TURNS = doubleArrayOf(0.0, 0.6, -0.6)

		/** Farther off the view (degrees) the keys would not lead to the mob: the camera first. */
		private const val FACING_DEGREES = 40.0
		private const val SIDE_TICKS = 10

		/** Faster than this the way back is sneaked. */
		private const val FAST = 0.15
		private const val SNEAK_SHARE = 0.3

		/** Degrees from the view along [yaw] to ([dx], [dz]). */
		fun turnTo(yaw: Float, dx: Double, dz: Double): Double {
			val turn = (Math.toDegrees(atan2(-dx, dz)) - yaw) % 360.0
			return if (turn >= 180.0) turn - 360.0 else if (turn < -180.0) turn + 360.0 else turn
		}

		/** The way (x, z; length 1) the [keys] push a body looking along [yaw], or null. */
		fun direction(keys: Int, yaw: Float): DoubleArray? {
			val ahead = (if (keys and FORWARD != 0) 1.0 else 0.0) - (if (keys and BACK != 0) 1.0 else 0.0)
			val left = (if (keys and LEFT != 0) 1.0 else 0.0) - (if (keys and RIGHT != 0) 1.0 else 0.0)
			if (ahead == 0.0 && left == 0.0) return null
			val radians = Math.toRadians(yaw.toDouble())
			val x = -sin(radians) * ahead + cos(radians) * left
			val z = cos(radians) * ahead + sin(radians) * left
			val length = hypot(x, z)
			return doubleArrayOf(x / length, z / length)
		}
	}
}

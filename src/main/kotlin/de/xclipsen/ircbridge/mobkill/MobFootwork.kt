package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkFollower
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
 * anything harmful ([WalkCells.lineWalkable]). Pure.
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

	/**
	 * The keys for a mob at ([mobX], [mobZ]) whose body is [distance] blocks from the eyes. [reach]: how far a hit goes; [through]: one
	 * hit will do, so the run goes on right up to it.
	 */
	fun keys(cells: WarpCells, body: Body, mobX: Double, mobZ: Double, distance: Double, reach: Double, through: Boolean, tick: Long): Int {
		val cell = WalkCells.standingCell(cells, body.x, body.y, body.z) ?: return NONE
		val coast = WalkFollower.coastFactor(body.friction)
		fun safe(keys: Int): Boolean = leads(cells, body, cell, coast, keys)
		val dx = mobX - body.x
		val dz = mobZ - body.z
		// Where the run comes to rest if the keys are let go now.
		val rest = distance + hypot(dx - body.vx * coast, dz - body.vz * coast) - hypot(dx, dz)
		val off = abs(turnTo(body.yaw, dx, dz))
		if (off > FACING_DEGREES) return NONE
		if (through) {
			if (rest <= THROUGH_DISTANCE) return NONE
			return intArrayOf(FORWARD or SPRINT, FORWARD).firstOrNull(::safe) ?: NONE
		}
		if (tick >= sideUntil) {
			sideUntil = tick + SIDE_TICKS + random.nextInt(SIDE_TICKS)
			toRight = random.nextBoolean()
		}
		val side = if (toRight) RIGHT else LEFT
		val other = if (toRight) LEFT else RIGHT
		val back = if (body.speed > FAST) BACK or SNEAK else BACK
		val choices = when {
			rest > reach - FAR_MARGIN + SPRINT_FROM -> intArrayOf(FORWARD or SPRINT, FORWARD, side or SNEAK, other or SNEAK)
			rest > reach - FAR_MARGIN -> intArrayOf(FORWARD, side or SNEAK, other or SNEAK)
			rest < reach - NEAR_MARGIN -> intArrayOf(back, back or side, back or other, side or SNEAK, other or SNEAK)
			else -> intArrayOf(side or SNEAK, other or SNEAK)
		}
		return choices.firstOrNull(::safe) ?: NONE
	}

	/** The keys that push the body most nearly towards ([dx], [dz]), whatever way it looks, and at most a right angle off that; [NONE] when every step there ends badly. */
	fun toward(cells: WarpCells, body: Body, dx: Double, dz: Double): Int {
		val cell = WalkCells.standingCell(cells, body.x, body.y, body.z) ?: return NONE
		val coast = WalkFollower.coastFactor(body.friction)
		return ALL_WAYS.map { keys -> keys to direction(keys, body.yaw)!!.let { it[0] * dx + it[1] * dz } / hypot(dx, dz).coerceAtLeast(1.0E-6) }
			.filter { it.second > AT_LEAST_ALONG }.sortedByDescending { it.second }.firstOrNull { leads(cells, body, cell, coast, it.first) }?.first ?: NONE
	}

	/** The step the [keys] make, with the slide after it, ends on ground. */
	private fun leads(cells: WarpCells, body: Body, cell: Long, coast: Double, keys: Int): Boolean {
		val along = direction(keys, body.yaw) ?: return true
		val length = maxOf(LEAST_LOOK, (hypot(body.vx, body.vz) + body.speed * if (keys and SNEAK != 0) SNEAK_SHARE else 1.0) * coast)
		return WalkCells.lineWalkable(
			cells, body.x, body.z, body.x + along[0] * length, body.z + along[1] * length, BlockPos.getY(cell), body.y,
			stepUp = body.stepHeight, moving = true, stepDown = WalkCells.STEP_HEIGHT,
		)
	}

	companion object {
		const val NONE = 0
		const val FORWARD = 1
		const val BACK = 2
		const val LEFT = 4
		const val RIGHT = 8
		const val SPRINT = 16
		const val SNEAK = 32
		private val ALL_WAYS = intArrayOf(FORWARD, BACK, LEFT, RIGHT, FORWARD or LEFT, FORWARD or RIGHT, BACK or LEFT, BACK or RIGHT)
		private const val AT_LEAST_ALONG = 0.05

		/** The band the body is kept in, below the reach. */
		const val FAR_MARGIN = 0.45
		const val NEAR_MARGIN = 0.95
		private const val SPRINT_FROM = 0.8
		private const val THROUGH_DISTANCE = 1.0
		private const val LEAST_LOOK = 0.7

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

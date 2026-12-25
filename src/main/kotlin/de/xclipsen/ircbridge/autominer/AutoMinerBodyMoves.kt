package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkFollower
import java.util.Random
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The miner's small body moves while it mines: every 8 to 15 seconds a short step (a 0.1 to 0.3 s tap of a movement
 * key: forward, back or sideways; sneaked for a fast player, [stepPlan]) or a sneak tap, now and then a double sneak tap. Pure timing and geometry on its own
 * [random]; [AutoMinerBot] applies them through the vanilla keys ([de.xclipsen.ircbridge.automation.travel.WalkKeys], the
 * sneak key) and holds them off while the player walks or sneaks themselves.
 *
 * Steps keep to the spot: once the feet wandered more than [RETURN_DISTANCE] from where the steps began, the next one
 * mostly heads back, and none ends farther than [MAX_DRIFT] from there. A step goes only over level ground with
 * nothing to fall off, into or burn on next to its line ([stepClear]).
 */
internal class AutoMinerBodyMoves(private val random: Random = Random()) {
	private var nextTick = Long.MIN_VALUE

	/** A new run at [tick]: the first move comes a full gap later. */
	fun reset(tick: Long) {
		nextTick = tick + gap(MIN_GAP_TICKS, MAX_GAP_TICKS)
	}

	/** A move is due at [tick]. */
	fun due(tick: Long): Boolean = tick >= nextTick

	/** A move started at [tick]: the next one comes a full gap later. */
	fun moved(tick: Long) {
		nextTick = tick + gap(MIN_GAP_TICKS, MAX_GAP_TICKS)
	}

	/** The player acts at [tick]: the due move waits a moment. */
	fun postpone(tick: Long) {
		nextTick = tick + gap(RETRY_MIN_TICKS, RETRY_MAX_TICKS)
	}

	/** Ticks one sneak tap holds the key (about 0.15 to 0.4 s). */
	fun tapTicks(): Int = TAP_MIN_TICKS + random.nextInt(TAP_MAX_TICKS - TAP_MIN_TICKS + 1)

	/** Whether the tap is a double tap. */
	fun doubleTap(): Boolean = random.nextDouble() < DOUBLE_TAP_CHANCE

	/** Ticks between the two taps of a double tap. */
	fun tapGapTicks(): Int = TAP_GAP_MIN_TICKS + random.nextInt(TAP_GAP_MAX_TICKS - TAP_GAP_MIN_TICKS + 1)

	/** Whether a due move tries a step first (else a sneak tap first). */
	fun prefersStep(): Boolean = random.nextDouble() < STEP_SHARE

	/** Ticks a step holds its key: 0.1 to 0.3 s; on slippery ground (ice) only 1 or 2 ticks, the run glides on for blocks. */
	fun stepTicks(slippery: Boolean): Int =
		if (slippery) SLIPPERY_STEP_MIN_TICKS + random.nextInt(SLIPPERY_STEP_MAX_TICKS - SLIPPERY_STEP_MIN_TICKS + 1)
		else STEP_MIN_TICKS + random.nextInt(STEP_MAX_TICKS - STEP_MIN_TICKS + 1)

	/**
	 * The next step at the movement-speed attribute [speed] on ground of [friction]: a tap of [stepTicks]. Would it carry
	 * a fast player (Speed above 100) farther than [MAX_STEP_DISTANCE], they sneak while stepping (the input scaled by the
	 * sneaking-speed attribute [sneakSpeed], vanilla 0.3), with the tap only shortened if even sneaked it would go too far.
	 * [longest] takes the longest tap instead of a random one (a step that has to get somewhere, out from under a block).
	 */
	fun stepPlan(slippery: Boolean, speed: Double, sneakSpeed: Double, friction: Double, longest: Boolean = false): StepPlan {
		var ticks = if (!longest) stepTicks(slippery) else if (slippery) SLIPPERY_STEP_MAX_TICKS else STEP_MAX_TICKS
		val walked = stepDistance(ticks, speed, friction)
		if (walked <= MAX_STEP_DISTANCE) return StepPlan(ticks, sneak = false, distance = walked)
		val sneaked = speed * sneakSpeed
		while (ticks > 1 && stepDistance(ticks, sneaked, friction) > MAX_STEP_DISTANCE) ticks--
		return StepPlan(ticks, sneak = true, distance = stepDistance(ticks, sneaked, friction))
	}

	/** Ticks a sneaked step holds sneak on after its movement key lets go. */
	fun sneakHoldTicks(): Int = SNEAK_HOLD_MIN_TICKS + random.nextInt(SNEAK_HOLD_MAX_TICKS - SNEAK_HOLD_MIN_TICKS + 1)

	/** A step: key ticks, whether sneak is held for it, and its predicted travel (blocks, coast included). */
	class StepPlan(val ticks: Int, val sneak: Boolean, val distance: Double)

	/**
	 * The step keys to try, best first, for a step of [distance] blocks with the camera at [yaw]: feet ([offsetX],
	 * [offsetZ]) from where the steps began more than [RETURN_DISTANCE] away, mostly the key that heads back first;
	 * otherwise a random order. Keys whose step would end farther than [MAX_DRIFT] from there are left out.
	 */
	fun stepOrder(offsetX: Double, offsetZ: Double, yaw: Float, distance: Double): IntArray {
		val keys = intArrayOf(FORWARD, BACK, LEFT, RIGHT)
		for (index in keys.size - 1 downTo 1) {
			val other = random.nextInt(index + 1)
			val swap = keys[index]
			keys[index] = keys[other]
			keys[other] = swap
		}
		val vector = DoubleArray(2)
		if (sqrt(offsetX * offsetX + offsetZ * offsetZ) > RETURN_DISTANCE && random.nextDouble() < RETURN_CHANCE) {
			var best = 0
			var bestDot = Double.MAX_VALUE
			for (index in keys.indices) {
				stepVector(keys[index], yaw, vector)
				val dot = vector[0] * offsetX + vector[1] * offsetZ
				if (dot < bestDot) {
					bestDot = dot
					best = index
				}
			}
			val back = keys[best]
			for (index in best downTo 1) keys[index] = keys[index - 1]
			keys[0] = back
		}
		return keys.filter { key ->
			stepVector(key, yaw, vector)
			val endX = offsetX + vector[0] * distance
			val endZ = offsetZ + vector[1] * distance
			endX * endX + endZ * endZ <= MAX_DRIFT * MAX_DRIFT
		}.toIntArray()
	}

	private fun gap(min: Long, max: Long): Long = min + (random.nextDouble() * (max - min)).toLong()

	companion object {
		/** A move every 8 to 15 seconds (ticks). */
		const val MIN_GAP_TICKS = 160L
		const val MAX_GAP_TICKS = 300L
		const val RETRY_MIN_TICKS = 20L
		const val RETRY_MAX_TICKS = 40L
		const val TAP_MIN_TICKS = 3
		const val TAP_MAX_TICKS = 8
		const val DOUBLE_TAP_CHANCE = 0.3
		const val TAP_GAP_MIN_TICKS = 2
		const val TAP_GAP_MAX_TICKS = 4

		/** Share of the due moves that try a step first (the rest a sneak tap first; either falls back to the other). */
		const val STEP_SHARE = 0.6
		const val STEP_MIN_TICKS = 2
		const val STEP_MAX_TICKS = 6
		const val SLIPPERY_STEP_MIN_TICKS = 1
		const val SLIPPERY_STEP_MAX_TICKS = 2
		const val SNEAK_HOLD_MIN_TICKS = 2
		const val SNEAK_HOLD_MAX_TICKS = 6

		/** Feet this far (blocks) from where the steps began: the next step mostly heads back ([RETURN_CHANCE]). */
		const val RETURN_DISTANCE = 0.6
		const val RETURN_CHANCE = 0.85

		/** No step ends farther (blocks) from where the steps began. */
		const val MAX_DRIFT = 2.0

		/** Longest step (blocks, coast included): a 6-tick tap of a vanilla-speed player; past it the step is sneaked. */
		const val MAX_STEP_DISTANCE = 1.3

		/** Most the direction to the aim point may turn (degrees) over a step: the camera's tracking keeps it on the face. */
		const val MAX_AIM_TURN = 12.0

		/** The line a step must find clear runs this far (blocks) past its predicted stop: the prediction is not exact. */
		const val STEP_MARGIN = 0.4

		/** Spacing (blocks) of the columns along a step's line checked for edges and level ground. */
		private const val SAMPLE_STEP = 0.25

		/** Feet heights within this (blocks) count as the same level: a step never goes up or down a slab. */
		private const val LEVEL_EPSILON = 0.01

		const val FORWARD = 0
		const val BACK = 1
		const val LEFT = 2
		const val RIGHT = 3

		fun keyName(key: Int): String = when (key) {
			FORWARD -> "forward"
			BACK -> "back"
			LEFT -> "left"
			else -> "right"
		}

		/** The world direction (x, z; unit length) [key] moves the player with the camera at [yaw] (vanilla's input rotation). */
		fun stepVector(key: Int, yaw: Float, out: DoubleArray = DoubleArray(2)): DoubleArray {
			val radians = Math.toRadians(yaw.toDouble())
			val sin = sin(radians)
			val cos = cos(radians)
			when (key) {
				FORWARD -> { out[0] = -sin; out[1] = cos }
				BACK -> { out[0] = sin; out[1] = -cos }
				LEFT -> { out[0] = cos; out[1] = sin }
				else -> { out[0] = -cos; out[1] = -sin }
			}
			return out
		}

		/**
		 * Blocks a step of [ticks] key ticks travels on the ground, coast included, at the movement-speed attribute [speed]
		 * on ground of block [friction]: vanilla adds speed · 0.98 · (0.216 / friction³) per tick and keeps friction · 0.91
		 * of the motion ([WalkFollower.coastFactor]); normal ground 0.43 blocks for 2 ticks, 1.3 for 6.
		 */
		fun stepDistance(ticks: Int, speed: Double, friction: Double): Double {
			val coast = WalkFollower.coastFactor(friction)
			val keep = 1.0 - 1.0 / coast
			val acceleration = speed * INPUT_SCALE * (FRICTION_ACCELERATION / (friction * friction * friction))
			var velocity = 0.0
			var travel = 0.0
			repeat(ticks) {
				velocity += acceleration
				travel += velocity
				velocity *= keep
			}
			return travel + velocity * coast
		}

		/**
		 * Degrees the direction from the eye ([eyeX], [eyeY], [eyeZ]) to the point ([pointX], [pointY], [pointZ]) turns
		 * when the eye moves by ([moveX], 0, [moveZ]).
		 */
		fun aimTurn(eyeX: Double, eyeY: Double, eyeZ: Double, pointX: Double, pointY: Double, pointZ: Double, moveX: Double, moveZ: Double): Double {
			val ax = pointX - eyeX
			val ay = pointY - eyeY
			val az = pointZ - eyeZ
			val bx = ax - moveX
			val bz = az - moveZ
			val lengths = sqrt(ax * ax + ay * ay + az * az) * sqrt(bx * bx + ay * ay + bz * bz)
			if (lengths < 1.0E-9) return 180.0
			val cosine = ((ax * bx + ay * ay + az * bz) / lengths).coerceIn(-1.0, 1.0)
			return Math.toDegrees(kotlin.math.acos(cosine))
		}

		/** Vanilla scales the movement input by this, and divides the ground acceleration by friction³ against this. */
		private const val INPUT_SCALE = 0.98
		private const val FRICTION_ACCELERATION = 0.216

		/**
		 * A step from feet ([x], [z]) on standing cell height [y] (feet height [feet]) along ([dx], [dz]) for [distance]
		 * blocks plus [STEP_MARGIN] stays on safe, level ground: the body's line is clear ([WalkCells.lineClear]: every
		 * column it covers is standable, no hole, water, lava or other harm), and each column along it past the start lies
		 * at the same height with no edge and nothing harmful next to it ([WalkCells.penalty]: walls only).
		 */
		fun stepClear(cells: WarpCells, x: Double, z: Double, y: Int, feet: Double, dx: Double, dz: Double, distance: Double): Boolean {
			val length = distance + STEP_MARGIN
			if (!WalkCells.lineClear(cells, x, z, x + dx * length, z + dz * length, y, feet)) return false
			val startX = floor(x).toInt()
			val startZ = floor(z).toInt()
			val samples = ceil(length / SAMPLE_STEP).toInt()
			var lastX = startX
			var lastZ = startZ
			for (sample in 1..samples) {
				val along = length * sample / samples
				val cx = floor(x + dx * along).toInt()
				val cz = floor(z + dz * along).toInt()
				if ((cx == lastX && cz == lastZ) || (cx == startX && cz == startZ)) continue
				lastX = cx
				lastZ = cz
				if (abs(WalkCells.feetY(cells, cx, y, cz) - feet) > LEVEL_EPSILON) return false
				if (WalkCells.penalty(cells, cx, y, cz) >= WalkCells.EDGE_PENALTY) return false
			}
			return true
		}
	}
}

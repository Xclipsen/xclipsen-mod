package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Where a cast ends (pure): vanilla's `FishingHook` (26.3) tick by tick, with the middle of its small chances. It leaves the eyes
 * towards the look, and in a liquid it does not sink but comes up to the surface. Lava is taken for water, as Hypixel's lava rods
 * have it.
 */
internal object Bobber {
	/**
	 * The look with which a cast stays nearest: from about 79 degrees down to straight down the game throws it the same way, [NEAREST]
	 * blocks out from a player whose eyes are under water. None comes to rest at the feet.
	 */
	const val DOWN = 80.0f
	const val NEAREST = 1.27

	/** Where the bobber comes to rest in a liquid, as x, y and z, for a cast from the eyes at ([x], [y], [z]); null when it does not. */
	fun cast(cells: WarpCells, x: Double, y: Double, z: Double, yaw: Float, pitch: Float): DoubleArray? {
		val dirX = -sin(Math.toRadians(yaw.toDouble()))
		val dirZ = cos(Math.toRadians(yaw.toDouble()))
		val rise = if (pitch >= STEEP) -MAX_RISE else (-tan(Math.toRadians(pitch.toDouble()))).coerceIn(-MAX_RISE, MAX_RISE)
		val throwing = 0.6 / sqrt(1.0 + rise * rise) + 0.5
		val at = doubleArrayOf(x + dirX * 0.3, y, z + dirZ * 0.3)
		var vx = dirX * throwing
		var vy = rise * throwing
		var vz = dirZ * throwing
		var floats = false
		var hits = 0
		repeat(MAX_TICKS) {
			val top = surface(cells, at)
			if (!floats && top > 0.0) {
				floats = true
				vx *= 0.3
				vy *= 0.2
				vz *= 0.3
				return@repeat
			}
			if (floats) {
				if (top > 0.0 && hypot(vx, vz) < STILL && abs(vy) < STILL && abs(at[1] - floor(at[1]) - top) < NEAR_TOP) return at
				vx *= 0.9
				vz *= 0.9
				vy -= (at[1] + vy - floor(at[1]) - top) * 0.1
			}
			if (top <= 0.0) vy -= GRAVITY
			if (move(cells, at, vx, vy, vz)) {
				if (++hits > MAX_HITS && !floats) return null
				vx = 0.0
				vy = 0.0
				vz = 0.0
			}
			vx *= 0.92
			vy *= 0.92
			vz *= 0.92
		}
		return null
	}

	/** Height of the liquid in the block at [at] over the bottom of that block, 0 without any. */
	private fun surface(cells: WarpCells, at: DoubleArray): Double {
		val x = floor(at[0]).toInt()
		val y = floor(at[1]).toInt()
		val z = floor(at[2]).toInt()
		val info = cells.info(x, y, z)
		if (info.flags and LIQUID == 0) return 0.0
		return if (cells.flags(x, y + 1, z) and LIQUID != 0) 1.0 else info.fluidHeight
	}

	/** Moves [at] on until a block is in the way; true when one is. */
	private fun move(cells: WarpCells, at: DoubleArray, vx: Double, vy: Double, vz: Double): Boolean {
		val steps = (sqrt(vx * vx + vy * vy + vz * vz) / STEP).toInt() + 1
		repeat(steps) {
			val x = at[0] + vx / steps
			val y = at[1] + vy / steps
			val z = at[2] + vz / steps
			if (blocked(cells, x, y, z)) return true
			at[0] = x
			at[1] = y
			at[2] = z
		}
		return false
	}

	private fun blocked(cells: WarpCells, x: Double, y: Double, z: Double): Boolean {
		for (cx in floor(x - RADIUS).toInt()..floor(x + RADIUS).toInt()) for (cz in floor(z - RADIUS).toInt()..floor(z + RADIUS).toInt()) {
			for (cy in floor(y).toInt()..floor(y + 2 * RADIUS).toInt()) if (cells.flags(cx, cy, cz) and (WarpBlocks.PASSABLE or WarpBlocks.LAVA) == 0) return true
		}
		return false
	}

	private const val LIQUID = WarpBlocks.WATER or WarpBlocks.LAVA
	private const val STEEP = 89.0f
	/** The game's bound for how steep it throws. */
	private const val MAX_RISE = 5.0
	private const val GRAVITY = 0.03
	/** Half the width of a bobber. */
	private const val RADIUS = 0.125
	private const val STEP = 0.1
	private const val STILL = 0.004
	private const val NEAR_TOP = 0.2
	/** It bumps against something and falls into the water all the same, or lies on dry ground after so many times. */
	private const val MAX_HITS = 4
	private const val MAX_TICKS = 300
}

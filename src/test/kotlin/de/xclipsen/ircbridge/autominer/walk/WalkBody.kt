package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.hideonleaf.HideonleafIntercept
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sign

/**
 * A player body with vanilla's movement (26.x) on a [WarpCells] world, driven by key states: push and friction on the
 * ground and in the air, gravity, jumps, steps up to [stepHeight], walls, and the sneak that keeps the body on an edge.
 * Its camera turns after a target with a limited speed, like the walker's.
 */
internal class WalkBody(private val cells: WarpCells, var x: Double, var y: Double, var z: Double, private val speedAttribute: Double) {
	var vx = 0.0
	var vy = 0.0
	var vz = 0.0
	var onGround = true
	var friction = 0.6
	var yaw = 0.0f
	/** Degrees per second. */
	var yawSpeed = 0.0
	var sprinting = false
		private set
	/** Highest feet since the last ground, and the deepest fall that ended (or still runs). */
	private var top = y
	var deepestFall = 0.0
		private set

	/** The movement-speed attribute as the walker reads it, sprint included. */
	val speed: Double get() = speedAttribute * if (sprinting) CommissionWalker.SPRINT_FACTOR else 1.0

	/** One tick of the camera towards [target]: a critically damped spring of [stiffness] (1/s), capped at 900 degrees per second. */
	fun turn(target: Float, stiffness: Double) {
		if (target.isNaN()) return
		repeat(TURN_STEPS) {
			val error = Mth.wrapDegrees(target - yaw).toDouble()
			yawSpeed += (stiffness * stiffness * error - 2.0 * stiffness * yawSpeed) * TURN_SECONDS
			yawSpeed = yawSpeed.coerceIn(-900.0, 900.0)
			yaw += (yawSpeed * TURN_SECONDS).toFloat()
		}
	}

	fun tick(forward: Int, left: Int, jump: Boolean, sprint: Boolean, sneak: Boolean) {
		sprinting = sprint && forward > 0 && !sneak
		val scale = HideonleafIntercept.keyInputScale(forward, left, sneak, 0.3)
		if (jump && onGround) {
			vy = 0.42
			onGround = false
		}
		val push = if (onGround) speed * 0.21600002 / (friction * friction * friction) else if (sprinting) 0.026 else 0.02
		val keys = HideonleafIntercept.keyPush(yaw, forward, left, push * scale)
		vx += keys[0]
		vz += keys[1]
		val keep = (if (onGround) friction else 1.0) * 0.91
		var dx = vx
		var dz = vz
		if (sneak && onGround && vy <= 0.0) {
			while (dx != 0.0 && !held(x + dx, z)) dx = shorter(dx)
			while (dz != 0.0 && !held(x, z + dz)) dz = shorter(dz)
			while (dx != 0.0 && dz != 0.0 && !held(x + dx, z + dz)) {
				dx = shorter(dx)
				dz = shorter(dz)
			}
		}
		moveAlong(dx, 0.0)
		moveAlong(0.0, dz)
		moveDown()
		vy = (vy - 0.08) * 0.98
		vx *= keep
		vz *= keep
	}

	private fun shorter(value: Double): Double = if (abs(value) <= 0.05) 0.0 else value - 0.05 * sign(value)

	/** Something within a step below the feet holds the body at ([px], [pz]). */
	private fun held(px: Double, pz: Double): Boolean = floorBelow(px, pz, y) >= y - STEP - EPS

	private fun moveAlong(dx: Double, dz: Double) {
		val nx = x + dx
		val nz = z + dz
		var rise = y
		if (!columns(nx, nz) { cx, cz ->
				for (cy in floor(y + EPS).toInt()..floor(y + HEIGHT).toInt()) {
					val top = cy + cells.info(cx, cy, cz).top
					if (top > y + EPS && cells.info(cx, cy, cz).top > 0.0) rise = maxOf(rise, top)
				}
				true
			}
		) {
			return
		}
		if (rise > y + STEP + EPS || (rise > y && !onGround)) {
			if (dx != 0.0) vx = 0.0
			if (dz != 0.0) vz = 0.0
			return
		}
		x = nx
		z = nz
		y = rise
	}

	private fun moveDown() {
		val floor = floorBelow(x, z, y)
		val next = y + vy
		if (vy <= 0.0 && floor >= next - EPS) {
			y = maxOf(floor, next)
			deepestFall = maxOf(deepestFall, top - y)
			top = y
			vy = 0.0
			onGround = true
			return
		}
		y = next
		onGround = false
		top = maxOf(top, y)
		deepestFall = maxOf(deepestFall, top - y)
	}

	/** The highest collision top at or below [feet] under the body. */
	private fun floorBelow(px: Double, pz: Double, feet: Double): Double {
		var best = Double.NEGATIVE_INFINITY
		columns(px, pz) { cx, cz ->
			for (cy in floor(feet + EPS).toInt() downTo floor(feet).toInt() - 24) {
				val block = cells.info(cx, cy, cz).top
				if (block > 0.0 && cy + block <= feet + EPS) {
					best = maxOf(best, cy + block)
					break
				}
			}
			true
		}
		return best
	}

	private inline fun columns(px: Double, pz: Double, each: (Int, Int) -> Boolean): Boolean {
		for (cx in floor(px - HALF).toInt()..floor(px + HALF).toInt()) for (cz in floor(pz - HALF).toInt()..floor(pz + HALF).toInt()) {
			if (!each(cx, cz)) return false
		}
		return true
	}

	private companion object {
		const val HALF = 0.3 - 1.0E-7
		const val HEIGHT = 1.79
		const val STEP = 0.6
		const val EPS = 1.0E-6
		const val TURN_STEPS = 10
		const val TURN_SECONDS = 0.005
	}
}

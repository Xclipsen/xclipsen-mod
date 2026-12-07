package de.xclipsen.ircbridge.hideonleaf

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A bullet of our shulker flying to another player (the shulker shoots at the nearest player) and where to walk to
 * deflect it. The bullet's target is not synced to the client, so both work from its motion: the position delta of the
 * last tick, extrapolated in a straight line (Hypixel bullets curve, so the caller re-plans every tick). Also which
 * tracked bullets are throws of the shulker ([Throws]) and when the walk to a stand point stops ([keepWalking],
 * [nextRestDistance]).
 */
internal object HideonleafIntercept {
	/** Below this speed (blocks per tick) a bullet's motion says nothing about its target. */
	private const val MIN_SPEED = 0.02

	/**
	 * True when a bullet at ([bx], [by], [bz]) moving ([dx], [dy], [dz]) per tick flies away from the shulker centre
	 * ([cx], [cy], [cz]), closes in on our eyes ([ex], [ey], [ez]) by at most [closingEpsilon] blocks per tick, and its
	 * motion points more towards the other player's body ([ox], [oy], [oz]) than towards us.
	 */
	fun foreignMotion(
		bx: Double, by: Double, bz: Double,
		dx: Double, dy: Double, dz: Double,
		cx: Double, cy: Double, cz: Double,
		ex: Double, ey: Double, ez: Double,
		ox: Double, oy: Double, oz: Double,
		closingEpsilon: Double,
	): Boolean {
		if (dx * dx + dy * dy + dz * dz < MIN_SPEED * MIN_SPEED) return false
		if ((bx - cx) * dx + (by - cy) * dy + (bz - cz) * dz <= 0.0) return false
		val closingUs = closing(bx, by, bz, dx, dy, dz, ex, ey, ez)
		if (closingUs > closingEpsilon) return false
		val closingOther = closing(bx, by, bz, dx, dy, dz, ox, oy, oz)
		return closingOther > 0.0 && closingOther > closingUs
	}

	/** Blocks per tick the motion ([dx], [dy], [dz]) of a bullet at ([bx], [by], [bz]) closes in on ([tx], [ty], [tz]). */
	fun closing(bx: Double, by: Double, bz: Double, dx: Double, dy: Double, dz: Double, tx: Double, ty: Double, tz: Double): Double {
		val rx = tx - bx
		val ry = ty - by
		val rz = tz - bz
		val distance = sqrt(rx * rx + ry * ry + rz * rz)
		if (distance < 1.0E-6) return 0.0
		return (dx * rx + dy * ry + dz * rz) / distance
	}

	/**
	 * True when a bullet at ([bx], [by], [bz]) moving ([dx], [dy], [dz]) per tick flies back to the shulker centre
	 * ([cx], [cy], [cz]): its motion closes in on the centre by more than [epsilon] blocks per tick and faster than on
	 * ([tx], [ty], [tz]), the player it would otherwise fly to (NaN [tx]: unknown, the centre alone counts). A deflected
	 * bullet; a standing one flies nowhere.
	 */
	fun returning(
		bx: Double, by: Double, bz: Double,
		dx: Double, dy: Double, dz: Double,
		cx: Double, cy: Double, cz: Double,
		tx: Double, ty: Double, tz: Double,
		epsilon: Double,
	): Boolean {
		if (dx * dx + dy * dy + dz * dz < MIN_SPEED * MIN_SPEED) return false
		val back = closing(bx, by, bz, dx, dy, dz, cx, cy, cz)
		if (back <= epsilon) return false
		return tx.isNaN() || back > closing(bx, by, bz, dx, dy, dz, tx, ty, tz)
	}

	/** What a chased bullet's own motion says about its flight to the other player ([chaseCourse]). */
	enum class Course {
		/** Still flying to the other player (or too slow to tell). */
		ON_COURSE,
		/** Flying back to the shulker: the other player deflected it. */
		BACK_TO_SHULKER,
		/** No longer closing in on the other player: it passed them or turned away. */
		OFF_COURSE,
	}

	/**
	 * Course of a chased bullet at ([bx], [by], [bz]) moving ([dx], [dy], [dz]) per tick that flew from the shulker
	 * centre ([cx], [cy], [cz]) to the other player's body ([ox], [oy], [oz]; NaN [ox]: unknown, only a return to the
	 * shulker counts). [epsilon] as in [returning].
	 */
	fun chaseCourse(
		bx: Double, by: Double, bz: Double,
		dx: Double, dy: Double, dz: Double,
		cx: Double, cy: Double, cz: Double,
		ox: Double, oy: Double, oz: Double,
		epsilon: Double,
	): Course {
		if (dx * dx + dy * dy + dz * dz < MIN_SPEED * MIN_SPEED) return Course.ON_COURSE
		if (returning(bx, by, bz, dx, dy, dz, cx, cy, cz, ox, oy, oz, epsilon)) return Course.BACK_TO_SHULKER
		if (!ox.isNaN() && closing(bx, by, bz, dx, dy, dz, ox, oy, oz) <= 0.0) return Course.OFF_COURSE
		return Course.ON_COURSE
	}

	/**
	 * True when a bullet at ([bx], [by], [bz]) moving ([dx], [dy], [dz]) per tick flies at another player rather than at
	 * us: it closes in on their body ([ox], [oy], [oz]) and by more than [margin] blocks per tick faster than on ours
	 * ([ux], [uy], [uz]). A homing bullet closes in on its target at about its full speed and on anyone else slower
	 * the farther they are off its line; within [margin] it counts as ours. A standing bullet flies at nobody.
	 */
	fun fliesAtOther(
		bx: Double, by: Double, bz: Double,
		dx: Double, dy: Double, dz: Double,
		ux: Double, uy: Double, uz: Double,
		ox: Double, oy: Double, oz: Double,
		margin: Double,
	): Boolean {
		if (dx * dx + dy * dy + dz * dz < MIN_SPEED * MIN_SPEED) return false
		val other = closing(bx, by, bz, dx, dy, dz, ox, oy, oz)
		return other > 0.0 && other > closing(bx, by, bz, dx, dy, dz, ux, uy, uz) + margin
	}

	/**
	 * Movement keys towards ([dx], [dz]) for a camera at [yaw] degrees: [0] forward (+1) / back (-1), [1] left (+1) /
	 * right (-1), each axis pressed only past [deadzone] (so a walk presses one of 8 directions, not the exact one).
	 */
	fun keyAxes(yaw: Float, dx: Double, dz: Double, deadzone: Double): IntArray {
		val radians = Math.toRadians(yaw.toDouble())
		val along = dx * -sin(radians) + dz * cos(radians)
		// Minecraft's left strafe moves along (cos yaw, sin yaw).
		val side = dx * cos(radians) + dz * sin(radians)
		return intArrayOf(axis(along, deadzone), axis(side, deadzone))
	}

	private fun axis(value: Double, deadzone: Double): Int = if (value > deadzone) 1 else if (value < -deadzone) -1 else 0

	/**
	 * Horizontal push (x, z) of one tick of the keys [forward] / [left] ([keyAxes]) for a camera at [yaw] degrees:
	 * [push] blocks per tick along the pressed direction (Minecraft normalises a diagonal), (0, 0) without a key.
	 */
	fun keyPush(yaw: Float, forward: Int, left: Int, push: Double): DoubleArray {
		val radians = Math.toRadians(yaw.toDouble())
		val x = forward * -sin(radians) + left * cos(radians)
		val z = forward * cos(radians) + left * sin(radians)
		val length = sqrt(x * x + z * z)
		if (length < 1.0E-9) return doubleArrayOf(0.0, 0.0)
		return doubleArrayOf(x / length * push, z / length * push)
	}

	/**
	 * Horizontal distance from ([cx], [cz]) to where a walk at ([x], [z]) moving ([vx], [vz]) (blocks per tick after
	 * friction, as Minecraft keeps it) comes to rest when its keys push ([px], [pz]) for one more tick and then let go:
	 * that tick moves it by the motion plus the push, and it coasts on with what friction leaves, [coastFactor] times
	 * that move in all. Less [slack] times the push's share of it: the keys are relative to the camera, which may turn
	 * before the tick. Deciding from the coast of the current motion alone stops a tick late.
	 */
	fun nextRestDistance(
		x: Double, z: Double,
		vx: Double, vz: Double,
		px: Double, pz: Double,
		coastFactor: Double,
		slack: Double,
		cx: Double, cz: Double,
	): Double {
		val rx = x + (vx + px) * coastFactor - cx
		val rz = z + (vz + pz) * coastFactor - cz
		return sqrt(rx * rx + rz * rz) - slack * sqrt(px * px + pz * pz) * coastFactor
	}

	/**
	 * True when a walk to a stand point [remaining] blocks away keeps its keys this tick. [along] is the motion towards
	 * it (blocks per tick after friction), [alongPush] what one more tick of the keys adds towards it. Letting go now
	 * the player coasts [coastFactor] × [along]; one more tick with the keys and it comes to rest [coastFactor] ×
	 * ([along] + [alongPush]) on ([nextRestDistance]). A walk ([walking]) goes on while that one tick more ends nearer
	 * the stand point, so it stops at most about half a tick's walk from it instead of up to a tick's walk past it. A
	 * walk not moving its keys starts only for a stand point more than [startRadius] away after its coast.
	 */
	fun keepWalking(
		remaining: Double,
		along: Double,
		alongPush: Double,
		coastFactor: Double,
		walking: Boolean,
		startRadius: Double,
	): Boolean {
		val restNow = remaining - along * coastFactor
		if (!walking) return restNow > startRadius
		return abs(remaining - (along + alongPush) * coastFactor) < abs(restNow)
	}

	/**
	 * Which tracked bullets are throws of the fight's shulker, and which of those a chase already took on or lost.
	 * Hypixel reuses one bullet entity for a whole rally, so each time a bullet comes within [originRadius] of the
	 * shulker centre (first seen there, back after a return, or one already in flight at the fight start passing the
	 * shell) it is a new throw: chased and clicked afresh.
	 */
	class Throws(private val originRadius: Double) {
		private val fromShulker = HashSet<Int>()
		private val atShulker = HashSet<Int>()
		private val chased = HashSet<Int>()
		private val lost = HashSet<Int>()

		/** Bullet [id] is [shulkerDistance] from the shulker centre this tick; true when that starts a new throw. */
		fun observe(id: Int, shulkerDistance: Double): Boolean {
			if (shulkerDistance > originRadius) {
				atShulker -= id
				return false
			}
			if (!atShulker.add(id)) return false
			fromShulker += id
			chased -= id
			lost -= id
			return true
		}

		/** Bullet [id] was seen at the shulker (one of its throws). */
		fun fromShulker(id: Int): Boolean = id in fromShulker

		/** Any tracked bullet is a throw of the shulker. */
		fun any(): Boolean = fromShulker.isNotEmpty()

		/** A chase may take on [id]: a throw of the shulker, not chased yet in this throw and not lost. */
		fun mayChase(id: Int): Boolean = id in fromShulker && id !in chased && id !in lost

		/** A chase of [id] started: it is not chased again until its next throw. */
		fun markChased(id: Int) {
			chased += id
		}

		/** A chase lost [id] (the other player deflected it, or it passed them), until its next throw. */
		fun markLost(id: Int) {
			lost += id
		}

		fun isLost(id: Int): Boolean = id in lost

		/** Forgets every bullet not in [ids] (no longer tracked). */
		fun retainAll(ids: Set<Int>) {
			fromShulker.retainAll(ids)
			atShulker.retainAll(ids)
			chased.retainAll(ids)
			lost.retainAll(ids)
		}

		fun clear() {
			fromShulker.clear()
			atShulker.clear()
			chased.clear()
			lost.clear()
		}
	}

	/**
	 * Limits of [plan]: deflect within [reach] of the eyes, at a bullet more than [minBulletShulker] from the shulker
	 * centre; stand (and walk) no closer than [minStandShulker] horizontally to it; the walk covers ground only after
	 * [startupTicks]; look at most [maxTicks] ahead and give up a point less than [hitMargin] from the other player.
	 */
	class Limits(
		val reach: Double,
		val minBulletShulker: Double,
		val minStandShulker: Double,
		val startupTicks: Int,
		val maxTicks: Int,
		val hitMargin: Double,
	)

	/**
	 * [problem] null when the bullet can be met: stand at ([x], [z]) (the feet themselves when no walk is needed) and it
	 * comes within reach in [ticks] ticks.
	 */
	class Plan(val problem: String?, val x: Double, val z: Double, val ticks: Int)

	/**
	 * The earliest point on the bullet's extrapolated path that the player can reach: the feet at ([feetX], [feetZ])
	 * with the eyes at [eyeY] walk straight towards the point until it lies within reach, at [walkSpeed] blocks per tick.
	 * Points before the bullet passes [Limits.minBulletShulker] from the shulker ([cx], [cy], [cz]) and after it reaches
	 * the other player at ([ox], [oy], [oz]) (NaN [ox]: unknown, only [Limits.maxTicks] counts) are skipped, as are walks
	 * that end, or pass, closer than [Limits.minStandShulker] to the shulker.
	 */
	fun plan(
		feetX: Double, feetZ: Double, eyeY: Double,
		bx: Double, by: Double, bz: Double,
		dx: Double, dy: Double, dz: Double,
		cx: Double, cy: Double, cz: Double,
		ox: Double, oy: Double, oz: Double,
		walkSpeed: Double,
		limits: Limits,
	): Plan {
		val speed = sqrt(dx * dx + dy * dy + dz * dz)
		if (speed < MIN_SPEED) return Plan("bullet not moving", Double.NaN, Double.NaN, -1)
		var horizon = limits.maxTicks
		if (!ox.isNaN()) {
			val toOther = sqrt((ox - bx) * (ox - bx) + (oy - by) * (oy - by) + (oz - bz) * (oz - bz))
			horizon = minOf(horizon, ((toOther - limits.hitMargin) / speed).toInt())
			if (horizon < 0) return Plan("about to hit the other player", Double.NaN, Double.NaN, -1)
		}
		val minBullet = limits.minBulletShulker * limits.minBulletShulker
		for (k in 0..horizon) {
			val px = bx + dx * k
			val py = by + dy * k
			val pz = bz + dz * k
			if ((px - cx) * (px - cx) + (py - cy) * (py - cy) + (pz - cz) * (pz - cz) <= minBullet) continue
			val vertical = abs(py - eyeY)
			if (vertical >= limits.reach) continue
			val reachHorizontal = sqrt(limits.reach * limits.reach - vertical * vertical)
			val hx = px - feetX
			val hz = pz - feetZ
			val h = sqrt(hx * hx + hz * hz)
			val need = h - reachHorizontal
			if (need <= 0.0) return Plan(null, feetX, feetZ, k)
			if (need > walkSpeed * (k - limits.startupTicks)) continue
			val sx = feetX + hx / h * need
			val sz = feetZ + hz / h * need
			if (segmentDistance(feetX, feetZ, sx, sz, cx, cz) < limits.minStandShulker) continue
			return Plan(null, sx, sz, k)
		}
		return Plan("no reachable point within $horizon ticks", Double.NaN, Double.NaN, -1)
	}

	/** Horizontal distance from ([px], [pz]) to the segment ([ax], [az])–([bx], [bz]). */
	fun segmentDistance(ax: Double, az: Double, bx: Double, bz: Double, px: Double, pz: Double): Double {
		val sx = bx - ax
		val sz = bz - az
		val lengthSqr = sx * sx + sz * sz
		val t = if (lengthSqr < 1.0E-12) 0.0 else (((px - ax) * sx + (pz - az) * sz) / lengthSqr).coerceIn(0.0, 1.0)
		val qx = ax + sx * t - px
		val qz = az + sz * t - pz
		return sqrt(qx * qx + qz * qz)
	}
}

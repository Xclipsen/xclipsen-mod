package de.xclipsen.ircbridge.hideonleaf

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A bullet of our shulker flying to another player (the shulker shoots at the nearest player) and where to walk to
 * deflect it. The bullet's target is not synced to the client, so both work from its motion: the position delta of the
 * last tick, extrapolated in a straight line (Hypixel bullets curve, so the caller re-plans every tick).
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

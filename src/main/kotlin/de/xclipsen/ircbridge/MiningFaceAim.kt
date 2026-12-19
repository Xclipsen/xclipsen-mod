package de.xclipsen.ircbridge

import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Geometry of an aim at one face of a block, for the Auto Miner's human-like look: the point of a face nearest to where
 * the camera looks (a lazy aim, [nearestPoint]) and the yaw/pitch box around an aim in which the crosshair stays on that
 * face ([box]). Pure math; the ray checks against the world are [BlockSight]'s.
 *
 * A face is an index into [MiningSearchCore.FACES] of the block centred at `center`. Points on it have in-plane
 * coordinates (u, v): the offsets from the face centre along its two other axes in x, y, z order, as [BlockSight] uses
 * them. Aim points lie [FACE_POINT_OFFSET] from the centre, just inside the block, so a ray to one ends in the block.
 */
internal object MiningFaceAim {
	/** How far aim points lie from the block centre along the face normal: just inside the face. */
	const val FACE_POINT_OFFSET = 0.49
	/** Lazy aim and lean points stay at least 0.1 blocks inside a face's edges: |u|, |v| ≤ this. */
	const val AIM_LIMIT = 0.4
	/** The crosshair box of an aim stays at least 0.07 blocks inside the face's edges (a little wider than [AIM_LIMIT]). */
	const val BOX_LIMIT = 0.43

	/** The axis (0 x, 1 y, 2 z) and the sign of [face]'s normal. */
	fun axis(face: Int): Int = face / 2

	fun sign(face: Int): Int = if (face % 2 == 0) 1 else -1

	/** The face of the block centred at [center] that [point] lies on (the axis it is farthest out along). */
	fun faceOf(center: Vec3, point: Vec3): Int {
		val dx = point.x - center.x
		val dy = point.y - center.y
		val dz = point.z - center.z
		val axis = when {
			abs(dx) >= abs(dy) && abs(dx) >= abs(dz) -> 0
			abs(dy) >= abs(dz) -> 1
			else -> 2
		}
		val offset = component(axis, dx, dy, dz)
		return axis * 2 + if (offset >= 0.0) 0 else 1
	}

	/** The point on [face] at in-plane coordinates ([u], [v]), [FACE_POINT_OFFSET] from the centre along the normal. */
	fun facePoint(center: Vec3, face: Int, u: Double, v: Double): Vec3 {
		val normal = sign(face) * FACE_POINT_OFFSET
		return when (axis(face)) {
			0 -> Vec3(center.x + normal, center.y + u, center.z + v)
			1 -> Vec3(center.x + u, center.y + normal, center.z + v)
			else -> Vec3(center.x + u, center.y + v, center.z + normal)
		}
	}

	/**
	 * In-plane coordinates of the point of [face] nearest to the ray from [eye] along [look] (a unit vector), within the
	 * square |u|, |v| ≤ [limit]: where the ray meets the face plane, clamped into the square. When the ray runs parallel
	 * to the plane or away from it, the point the ray passes at the block's distance, projected onto the face. Writes
	 * u and v into [out].
	 */
	fun nearestUv(center: Vec3, face: Int, eye: Vec3, look: Vec3, limit: Double, out: DoubleArray) {
		val axis = axis(face)
		val plane = component(axis, center.x, center.y, center.z) + sign(face) * 0.5
		val eyeAxis = component(axis, eye.x, eye.y, eye.z)
		val lookAxis = component(axis, look.x, look.y, look.z)
		var t = if (abs(lookAxis) > 1.0E-6) (plane - eyeAxis) / lookAxis else -1.0
		if (t <= 0.0) t = eye.distanceTo(center)
		val px = eye.x + look.x * t - center.x
		val py = eye.y + look.y * t - center.y
		val pz = eye.z + look.z * t - center.z
		out[0] = (if (axis == 0) py else px).coerceIn(-limit, limit)
		out[1] = (if (axis == 2) py else pz).coerceIn(-limit, limit)
	}

	/** [nearestUv] as a point on the face. */
	fun nearestPoint(center: Vec3, face: Int, eye: Vec3, look: Vec3, limit: Double): Vec3 {
		val uv = DoubleArray(2)
		nearestUv(center, face, eye, look, limit, uv)
		return facePoint(center, face, uv[0], uv[1])
	}

	/** The look direction of [yaw]/[pitch] (degrees), Minecraft's view vector; written into [out] (x, y, z). */
	fun direction(yaw: Double, pitch: Double, out: DoubleArray) {
		val yawRad = Math.toRadians(yaw)
		val pitchRad = Math.toRadians(pitch)
		val horizontal = cos(pitchRad)
		out[0] = -sin(yawRad) * horizontal
		out[1] = -sin(pitchRad)
		out[2] = cos(yawRad) * horizontal
	}

	/** Whether the ray from [eye] along ([dx], [dy], [dz]) meets [face]'s plane inside |u|, |v| ≤ [limit]. */
	fun hitsFace(center: Vec3, face: Int, eye: Vec3, dx: Double, dy: Double, dz: Double, limit: Double): Boolean {
		val axis = axis(face)
		val plane = component(axis, center.x, center.y, center.z) + sign(face) * 0.5
		val lookAxis = component(axis, dx, dy, dz)
		if (abs(lookAxis) < 1.0E-9) return false
		val t = (plane - component(axis, eye.x, eye.y, eye.z)) / lookAxis
		if (t <= 0.0) return false
		val px = eye.x + dx * t - center.x
		val py = eye.y + dy * t - center.y
		val pz = eye.z + dz * t - center.z
		val u = if (axis == 0) py else px
		val v = if (axis == 2) py else pz
		return abs(u) <= limit && abs(v) <= limit
	}

	/**
	 * A yaw/pitch box around the aim [aimYaw]/[aimPitch] (degrees) in which every look from [eye] meets [face] within
	 * |u|, |v| ≤ [limit]: the inner box of the face's projected corners (each bound the second of the four corners from
	 * its side), widened to hold the aim and shrunk towards it until its corners and edge midpoints all hit the face.
	 * Writes the offsets from the aim (yaw min, yaw max, pitch min, pitch max) into [out]; all zero when no box holds.
	 */
	fun box(center: Vec3, face: Int, eye: Vec3, aimYaw: Double, aimPitch: Double, limit: Double, out: DoubleArray) {
		val yaws = DoubleArray(4)
		val pitches = DoubleArray(4)
		var index = 0
		for (su in CORNER_SIGNS) for (sv in CORNER_SIGNS) {
			val corner = facePlanePoint(center, face, su * limit, sv * limit)
			val dx = corner.x - eye.x
			val dy = corner.y - eye.y
			val dz = corner.z - eye.z
			yaws[index] = Mth.wrapDegrees(Math.toDegrees(kotlin.math.atan2(-dx, dz)) - aimYaw)
			pitches[index] = Math.toDegrees(kotlin.math.atan2(-dy, sqrt(dx * dx + dz * dz))) - aimPitch
			index++
		}
		yaws.sort()
		pitches.sort()
		out[0] = minOf(yaws[1], 0.0)
		out[1] = maxOf(yaws[2], 0.0)
		out[2] = minOf(pitches[1], 0.0)
		out[3] = maxOf(pitches[2], 0.0)
		val direction = DoubleArray(3)
		repeat(MAX_SHRINKS) {
			if (boxHits(center, face, eye, aimYaw, aimPitch, limit, out, direction)) return
			for (i in 0..3) out[i] *= SHRINK
		}
		out.fill(0.0)
	}

	/** Whether the corners and edge midpoints of the box [bounds] around the aim all meet the face. */
	private fun boxHits(
		center: Vec3,
		face: Int,
		eye: Vec3,
		aimYaw: Double,
		aimPitch: Double,
		limit: Double,
		bounds: DoubleArray,
		direction: DoubleArray,
	): Boolean {
		for (yawStep in 0..2) for (pitchStep in 0..2) {
			if (yawStep == 1 && pitchStep == 1) continue
			val yaw = aimYaw + bounds[0] + (bounds[1] - bounds[0]) * yawStep / 2.0
			val pitch = aimPitch + bounds[2] + (bounds[3] - bounds[2]) * pitchStep / 2.0
			direction(yaw, pitch, direction)
			if (!hitsFace(center, face, eye, direction[0], direction[1], direction[2], limit)) return false
		}
		return true
	}

	/**
	 * Where the ray from [eye] along ([dx], [dy], [dz]) meets [face] [FACE_POINT_OFFSET] from the centre (just inside the
	 * block, a point a ray check ends in); null when it runs parallel to the face or away from it.
	 */
	fun rayPoint(center: Vec3, face: Int, eye: Vec3, dx: Double, dy: Double, dz: Double): Vec3? {
		val axis = axis(face)
		val plane = component(axis, center.x, center.y, center.z) + sign(face) * FACE_POINT_OFFSET
		val lookAxis = component(axis, dx, dy, dz)
		if (abs(lookAxis) < 1.0E-9) return null
		val t = (plane - component(axis, eye.x, eye.y, eye.z)) / lookAxis
		if (t <= 0.0) return null
		return Vec3(eye.x + dx * t, eye.y + dy * t, eye.z + dz * t)
	}

	/** The point on [face]'s plane itself (half a block out) at in-plane coordinates ([u], [v]). */
	private fun facePlanePoint(center: Vec3, face: Int, u: Double, v: Double): Vec3 {
		val normal = sign(face) * 0.5
		return when (axis(face)) {
			0 -> Vec3(center.x + normal, center.y + u, center.z + v)
			1 -> Vec3(center.x + u, center.y + normal, center.z + v)
			else -> Vec3(center.x + u, center.y + v, center.z + normal)
		}
	}

	private fun component(axis: Int, x: Double, y: Double, z: Double): Double = when (axis) {
		0 -> x
		1 -> y
		else -> z
	}

	private val CORNER_SIGNS = doubleArrayOf(-1.0, 1.0)
	/** The box shrinks towards the aim by this factor per failed check, at most [MAX_SHRINKS] times. */
	private const val SHRINK = 0.75
	private const val MAX_SHRINKS = 10
}

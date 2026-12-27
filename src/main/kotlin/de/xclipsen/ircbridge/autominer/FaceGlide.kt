package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.MiningFaceAim
import net.minecraft.world.phys.Vec3
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Where the camera looks on the face of the block being mined (pure, a step per tick): it comes in at one point
 * ([enter]), glides over the face towards the next block in the time the dig takes ([head]) and, when the break is late or
 * no next block is known, wanders slowly on. So the camera never parks on a block, and the turn to the next one starts on
 * its side of the face, already moving.
 */
internal class FaceGlide(private val random: Random = Random()) {
	private var center = Vec3.ZERO
	private var face = 0
	/** The point now and the one it heads for, in the face's plane ([MiningFaceAim]). */
	private var u = 0.0
	private var v = 0.0
	private var toU = 0.0
	private var toV = 0.0
	/** Blocks per tick. */
	private var pace = 0.0
	private val edge = DoubleArray(2)

	/** The point the camera looks at; null while no block has one. */
	var point: Vec3? = null
		private set

	/** The camera comes in at [entry] on the block centred at [center] and stays there until [head]. */
	fun enter(center: Vec3, entry: Vec3) {
		this.center = center
		face = MiningFaceAim.faceOf(center, entry)
		val along = entry.subtract(center)
		val axis = MiningFaceAim.axis(face)
		u = if (axis == 0) along.y else along.x
		v = if (axis == 2) along.y else along.z
		toU = u
		toV = v
		pace = 0.0
		point = entry
	}

	fun clear() {
		point = null
	}

	/**
	 * Glides to the side of the face that looks at [next] (a point in the world, null: anywhere) within about [ticks] ticks,
	 * seen from [eye]: most of the way to the edge there. Where the camera already is on that side, it takes a short way
	 * over the face instead. Called again when the next block changes: the way bends, the point never jumps.
	 */
	fun head(eye: Vec3, next: Vec3?, ticks: Int) {
		if (point == null) return
		if (next == null) return wander(MIN_WAY, MAX_WANDER, ticks)
		MiningFaceAim.nearestUv(center, face, eye, next.subtract(eye).normalize(), MiningFaceAim.AIM_LIMIT, edge)
		val share = MIN_SHARE + random.nextDouble() * (1.0 - MIN_SHARE)
		toU = u + (edge[0] - u) * share
		toV = v + (edge[1] - v) * share
		if (hypot(toU - u, toV - v) < MIN_WAY) wander(MIN_WAY, MAX_WANDER, ticks) else setPace(ticks)
	}

	/** One tick on; the new [point]. At the end of its way it wanders on, slowly. */
	fun advance(): Vec3? {
		if (point == null) return null
		val left = hypot(toU - u, toV - v)
		if (left <= pace || left < 1.0E-6) {
			u = toU
			v = toV
			wander(MIN_WAY, MAX_WANDER, LATE_TICKS)
		} else {
			u += (toU - u) / left * pace
			v += (toV - v) / left * pace
		}
		return MiningFaceAim.facePoint(center, face, u, v).also { point = it }
	}

	/** Heads for a random place on the face [min] to [max] blocks away; the farthest corner of a few tries when none fits. */
	private fun wander(min: Double, max: Double, ticks: Int) {
		var best = -1.0
		repeat(WANDER_TRIES) {
			val angle = random.nextDouble() * 2.0 * PI
			val way = min + random.nextDouble() * (max - min)
			val nextU = (u + cos(angle) * way).coerceIn(-MiningFaceAim.AIM_LIMIT, MiningFaceAim.AIM_LIMIT)
			val nextV = (v + sin(angle) * way).coerceIn(-MiningFaceAim.AIM_LIMIT, MiningFaceAim.AIM_LIMIT)
			val left = hypot(nextU - u, nextV - v)
			if (left <= best) return@repeat
			best = left
			toU = nextU
			toV = nextV
			if (left >= min) return setPace(ticks)
		}
		setPace(ticks)
	}

	private fun setPace(ticks: Int) {
		pace = (hypot(toU - u, toV - v) / ticks.coerceAtLeast(MIN_TICKS)).coerceIn(MIN_PACE, MAX_PACE)
	}

	private companion object {
		/** The glide ends this share of the way to the edge at least, at most on it. */
		const val MIN_SHARE = 0.55
		/** A shorter glide (blocks) would look like a stop: the way goes over the face instead. */
		const val MIN_WAY = 0.2
		const val MAX_WANDER = 0.4
		const val WANDER_TRIES = 6
		const val MIN_TICKS = 3
		/** Blocks per tick: slower would stand still (3 blocks away about 6 degrees per second), faster would flick. */
		const val MIN_PACE = 0.016
		const val MAX_PACE = 0.2
		/** Ticks for a way over the face while a break is late. */
		const val LATE_TICKS = 9
	}
}

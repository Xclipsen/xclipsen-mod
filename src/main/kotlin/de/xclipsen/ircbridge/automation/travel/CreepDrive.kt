package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * The keys and the camera of a body that creeps onto the spot ([toX], [toZ]) of the cell it stands in (pure): a walk ends up to a quarter of a
 * block beside it, and some aims hold nowhere but there. Sneak stays down, and the keys are tapped from a stand, each tap worked out before with
 * [WalkMotion]. At a high speed the shortest one goes farther than the spot is away: then the feet get there by two, around a corner.
 */
internal class CreepDrive(
	private val cells: WarpCells,
	private val toX: Double,
	private val toZ: Double,
	override val pitch: Float,
	private val physics: WalkPhysics,
	private val sneakSpeed: Double,
	/** What it creeps for can be done from here already. */
	private val isEnough: (x: Double, y: Double, z: Double) -> Boolean,
) : MoveDrive {
	/** [ticks] of the keys [forward] and [left] with the camera at [yaw] end [rest] blocks from the spot, which the feet get to by it in [price] ticks. */
	private class Tap(val yaw: Float, val forward: Int, val left: Int, val ticks: Int, val rest: Double, val price: Double)

	override var forward = 0
		private set
	override var left = 0
		private set
	override val sprint get() = false
	override val jump get() = false
	override var sneak = false
		private set
	override var yaw = Float.NaN
		private set
	override var isDone = false
		private set
	override val hasFailed get() = failure.isNotEmpty()
	override var failure = ""
		private set

	private val motion = WalkMotion(cells)
	private var tap: Tap? = null
	/** Ticks the keys of the [tap] still stay down. */
	private var held = 0
	private var crouched = false
	private var ticks = 0
	private var taps = 0

	override fun press(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, onGround: Boolean, friction: Double) {
		forward = 0
		left = 0
		if (yaw.isNaN()) yaw = bodyYaw
		if (isDone || hasFailed) {
			sneak = false
			return
		}
		sneak = true
		if (++ticks > MAX_TICKS) return fail("it takes too long")
		if (held > 0) return hold()
		// Sneak slows the keys from the tick after it went down on.
		if (!crouched || !onGround || hypot(vx, vz) > STILL) {
			crouched = true
			return
		}
		val next = tap ?: run {
			val off = hypot(toX - x, toZ - z)
			if (isEnough(x, y, z) || off <= CLOSE) {
				isDone = true
				return
			}
			if (++taps > MOST_TAPS) return fail("${Traveler.fmt(off)} beside the spot after ${taps - 1} steps")
			best(x, y, z, bodyYaw, friction)?.also { tap = it } ?: return fail("no step leads nearer than ${Traveler.fmt(off)} to the spot")
		}
		yaw = next.yaw
		if (abs(Mth.wrapDegrees(next.yaw - bodyYaw)) > MAX_OFF) return
		held = next.ticks
		hold()
	}

	private fun hold() {
		val tap = tap ?: return
		forward = tap.forward
		left = tap.left
		if (--held == 0) this.tap = null
	}

	/** The quickest tap from ([x], [y], [z]) that ends on the spot, or as far from it as another one goes. */
	private fun best(x: Double, y: Double, z: Double, bodyYaw: Float, friction: Double): Tap? {
		val off = hypot(toX - x, toZ - z)
		val towards = EtherwarpRays.yawOf(toX - x, toZ - z)
		val found = ArrayList<Tap>()
		val single = step(1, 0, friction)
		for (forward in -1..1) for (left in -1..1) {
			if (forward == 0 && left == 0) continue
			val step = step(forward, left, friction)
			for (ticks in 1..ceil(off / step).toInt()) {
				val length = step * ticks
				fun add(heading: Float, rest: Double) {
					// The keys go aside from where the camera looks.
					val yaw = heading - TravelKeys.keyDirection(0.0f, forward, left)
					found += Tap(yaw, forward, left, ticks, rest, abs(Mth.wrapDegrees(yaw - bodyYaw)) / TURN + ticks + if (rest > 0.0) TAP_TICKS else 0.0)
				}
				if (abs(off - length) <= CLOSE / 2) {
					add(towards, 0.0)
					continue
				}
				// A corner from where the shortest tap leads on to the spot.
				val aside = (off * off + length * length - single * single) / (2 * off * length)
				if (abs(aside) <= 1.0) Math.toDegrees(acos(aside)).toFloat().let {
					add(towards + it, single)
					add(towards - it, single)
				}
			}
		}
		return found.sortedBy { it.price }.firstOrNull { leads(it, x, y, z, friction) } ?:
			// Walls stand where that corner would be: against one of them the feet may stop as far from the spot as a tap goes.
			(0 until 16).map { Tap(it * 22.5f, 1, 0, 1, single, 0.0) }.firstOrNull { leads(it, x, y, z, friction) }
	}

	/** Blocks a tick of the keys moves a sneaking body from a stand, until it stands again. */
	private fun step(forward: Int, left: Int, friction: Double): Double =
		TravelKeys.keyInputScale(forward, left, sneaking = true, sneakSpeed) * physics.speed * WalkMotion.groundPush(friction) / (1.0 - friction * WalkMotion.AIR_KEEP)

	/** After [tap] the body stands as far from the spot as it is to, at the height it was. */
	private fun leads(tap: Tap, x: Double, y: Double, z: Double, friction: Double): Boolean {
		motion.place(x, y, z)
		motion.vx = 0.0
		// What gravity left a body that stands.
		motion.vy = -physics.gravity * WalkMotion.FALL_KEEP
		motion.vz = 0.0
		motion.onGround = true
		motion.fallen = 0.0
		motion.friction = friction
		motion.stepHeight = WalkPhysics.VANILLA_STEP_HEIGHT
		motion.gravity = physics.gravity
		motion.speed = physics.speed
		motion.sprinting = false
		motion.holds = true
		val push = TravelKeys.keyPush(tap.yaw, tap.forward, tap.left, TravelKeys.keyInputScale(tap.forward, tap.left, sneaking = true, sneakSpeed))
		for (tick in 0 until tap.ticks + SLIDE_TICKS) {
			if (tick < tap.ticks) motion.tick(push[0], push[1]) else motion.tick(0.0, 0.0)
			if (abs(motion.y - y) > SAME_HEIGHT) return false
			if (tick >= tap.ticks && hypot(motion.vx, motion.vz) < STILL) break
		}
		return abs(hypot(toX - motion.x, toZ - motion.z) - tap.rest) <= CLOSE
	}

	private fun fail(reason: String) {
		failure = reason
		sneak = false
	}

	companion object {
		/** This near to the spot (blocks) is on it. */
		const val CLOSE = 0.06
		/** From this speed on the body moves by less than a hair before it stands. */
		private const val STILL = 0.006
		private const val SLIDE_TICKS = 40
		private const val SAME_HEIGHT = 0.01
		/** The camera is this near to its direction (degrees) before the keys go down. */
		private const val MAX_OFF = 3.0f
		/** Degrees the camera turns in a tick, and ticks another tap takes. */
		private const val TURN = 20.0
		private const val TAP_TICKS = 10.0
		private const val MOST_TAPS = 6
		private const val MAX_TICKS = 100
	}
}

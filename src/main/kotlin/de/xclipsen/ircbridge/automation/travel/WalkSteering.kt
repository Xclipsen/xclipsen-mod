package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The keys of a walk for the next tick (pure, unit-tested): from the [WalkFollower.Steer], the body and the camera the
 * nearest of the eight WASD directions, sprint and jump. Before they go down it looks ahead with the body itself
 * ([WalkEdges.slide]): with one more tick of the keys and then none the feet must still come to rest on the ground or, after
 * a fall, on the way ([WalkFollower.onWay]). So stairs, slopes and drops are run down at full speed as long as the flight ends
 * on them, and a run slows down just in time where it would leave the way. Then
 * - the keys go up: the run slides on, off the edge of a drop too if that lands well; in the air over a planned drop they push
 *   the feet back or aside to its landing instead where they would miss it ([WalkEdges.fallKeys]);
 * - [sneak] goes down where even that leaves the ground, or where the feet have to get closer to a narrow drop: vanilla stops
 *   a sneaking body at the edge by itself.
 *
 * The camera comes first, as with a player: feet that stand wait until it has turned onto their way ([startAngle]), set off
 * with the forward key alone and sprint once they see where they go ([sprintAngle]); a run never goes sideways or backwards
 * in place of a turn, it slides on until the camera is round. A camera at rest holds up nothing: the few steps back onto an
 * edge or to a block's middle are taken with whatever keys lead there.
 */
internal object X {
	fun int(name: String, default: Int) = System.getProperty("x.$name")?.toInt() ?: default
	val debug = int("debug", 0) == 1
	val pocket = int("pocket", 3000)
	val oneWay = int("oneway", 0)
	val ground = int("ground", 1)
	val yaws = int("yaws", 0)
}

internal class WalkSteering(private val cells: WarpCells, private val random: java.util.Random = java.util.Random()) {
	/** The body at the end of a tick: feet, the motion kept for the next tick, and what moves it. */
	class Body {
		var x = 0.0
		var y = 0.0
		var z = 0.0
		var vx = 0.0
		var vy = 0.0
		var vz = 0.0
		var onGround = true
		/** Blocks the feet are below the last ground they stood on, in the air ([WalkFalls.depth]). */
		var fallen = 0.0
		var sprinting = false
		var friction = WalkFollower.NORMAL_FRICTION
		/** The step height in force now: the Autostep talisman's is gone for a sneak and a few ticks after it. */
		var stepHeight = WalkPhysics.VANILLA_STEP_HEIGHT
		var physics = WalkPhysics.VANILLA
		/** Camera yaw now, its speed (degrees per second) and where it turns to. */
		var yaw = 0.0f
		var yawSpeed = 0.0
		var targetYaw = Float.NaN

		/** The [player] now, planned for as [physics], on ground of [friction]. */
		fun read(player: LocalPlayer, physics: WalkPhysics, friction: Double, fallen: Double, yawSpeed: Double, targetYaw: Float) {
			val motion = player.deltaMovement
			x = player.x
			y = player.y
			z = player.z
			vx = motion.x
			vy = motion.y
			vz = motion.z
			onGround = player.onGround()
			sprinting = player.isSprinting
			stepHeight = player.maxUpStep().toDouble()
			yaw = player.yRot
			this.physics = physics
			this.friction = friction
			this.fallen = fallen
			this.yawSpeed = yawSpeed
			this.targetYaw = targetYaw
		}

		/** The Autostep talisman takes the steps ahead, but only once the server gives its height back after a sneak. */
		val waitsForAutostep: Boolean get() = stepHeight < physics.stepHeight
	}

	/** Forward (+1) / back (-1), left (+1) / right (-1). */
	var forward = 0
		private set
	var left = 0
		private set
	var sprint = false
		private set
	var jump = false
		private set
	var sneak = false
		private set

	/** No keys: the camera has to come round first. */
	var waits = false
		private set

	/** The feet are falling to where the path does not go. */
	var lost = false
		private set

	private val ahead = WalkMotion(cells)

	/** How far (degrees) the way may be off the camera for the first step and for the sprint; drawn for every start. */
	private var startAngle = 0.0
	private var sprintAngle = 0.0
	/** The feet stand and wait for the camera, or take their first steps while it still turns. */
	private var starts = false
	/** How far (degrees) the way is off the camera when the keys are read. */
	var aside = 0.0
		private set

	init {
		drawStart()
	}

	/**
	 * With the keys of the last [rest] the body steps up onto something higher than the way goes: a tick moves it along one axis
	 * after the other, so it catches a stair or block beside a corner that a straight line there misses.
	 */
	private var climbs = false
	/** How far the target is away after them. */
	private var away = 0.0

	/** Where the planned drop at the feet or below them is to land ([WalkFollower.landing]), if there is one. */
	private val landing = DoubleArray(3)
	private var drops = false
	/** The body of the last [rest] only lands there with the keys through the fall. */
	private var steered = false

	/**
	 * The keys along [steer] ([release]: none of them, the body only slides on); [aims]: the camera is on a warp's target, not on
	 * its turn along the way.
	 */
	fun update(steer: WalkFollower.Steer, body: Body, release: Boolean = false, aims: Boolean = false) {
		forward = 0
		left = 0
		sprint = false
		sneak = false
		lost = false
		jump = steer.jump && !release
		drops = !release && steer.way?.landing(body, landing) == true
		val slippery = body.friction > WalkFollower.NORMAL_FRICTION + 0.01
		// On ice the feet slide on: the keys push towards the target from where the slide takes them.
		val lead = if (slippery) ICE_LEAD_TICKS else 0.0
		val dx = steer.targetX - body.x - body.vx * lead
		val dz = steer.targetZ - body.z - body.vz * lead
		val distance = hypot(dx, dz)
		val keyYaw = TravelKeys.keyYaw(body.yaw, body.yawSpeed, body.targetYaw)
		val speed = hypot(body.vx, body.vz)
		val slow = speed < CREEP_SPEED
		aside = abs(Mth.wrapDegrees(EtherwarpRays.yawOf(dx, dz) - keyYaw)).toDouble()
		val wanted = !release && !steer.brake && distance > MIN_DISTANCE
		waits = wanted && looksFirst(steer, body, speed, slippery, aims)
		if (waits) jump = false
		val moves = wanted && !waits
		var ending = if (moves) set(steer, body, keyYaw, dx, dz) else if (jump) rest(steer, body, keyYaw) else WalkEdges.Rest.STAYS
		if (moves && !(jump && slow) && (climbs || ending == WalkEdges.Rest.HARMS)) {
			// Up beside the way or into harm: of the directions beside (out of harm sideways too) that are neither the one that gets nearest.
			val others = if (ending == WalkEdges.Rest.HARMS) ASIDE.size else 2
			var best = 0.0f
			var nearest = Double.MAX_VALUE
			for (index in 0 until others) {
				val turn = ASIDE[index]
				if (!holds(press(steer, body, keyYaw, dx, dz, turn)) || climbs || away >= nearest) continue
				best = turn
				nearest = away
			}
			ending = press(steer, body, keyYaw, dx, dz, best)
		}
		val pressed = jump || forward != 0 || left != 0
		if (jump && slow) return
		// The camera turns on until the keys are read: both the direction it has now and the one expected then count.
		if (pressed && holds(ending) && keyYaw != body.yaw) ending = rest(steer, body, body.yaw)
		val pressedY = ahead.y
		val coasting = rest(steer, body, null)
		if (drops && !body.onGround && !(pressed && holds(ending)) && (steered || !holds(coasting))) return steerFall(body, keyYaw)
		// Creeping off an edge the keys would carry it past the ground right below, onto the way far further down.
		val past = pressed && speed < 2.0 * CREEP_SPEED && coasting != WalkEdges.Rest.STAYS && coasting != WalkEdges.Rest.HARMS &&
			ahead.y > pressedY + PAST_LEDGE
		if (pressed && holds(ending) && !past) return
		when {
			past -> Unit
			// Over the edge already no sneak holds it any more.
			!holds(coasting) && (!body.onGround || !WalkEdges.supported(cells, body.x, body.y, body.z)) -> {
				lost = true
				return
			}
			!holds(coasting) || (pressed && slow && coasting == WalkEdges.Rest.STAYS) -> {
				sneak = true
				jump = false
				// It holds at an edge, but not in front of a cactus. Feet that touch harm already must go on.
				if (ending != WalkEdges.Rest.HARMS || (slow && coasting == WalkEdges.Rest.HARMS)) {
					sprint = false
					return
				}
			}
		}
		forward = 0
		left = 0
		sprint = false
		jump = false
	}

	/** In the air over a planned drop: the keys that bring the feet to its landing. */
	private fun steerFall(body: Body, yaw: Float) {
		val keys = WalkEdges.fallKeys(body.x, body.y, body.z, body.vx, body.vy, body.vz, body.physics.gravity, landing, yaw)
		forward = keys?.get(0) ?: 0
		left = keys?.get(1) ?: 0
		sprint = false
		jump = false
	}

	/**
	 * The camera has to turn first: feet at rest wait until they see their way, a run only slides on while nothing but the side
	 * and back keys would keep it there. Not without a way (backing off), in a flight, on ice or in harm, where the feet need
	 * them, and never for a camera that is about where it wants to be, unless that is where it [aims].
	 */
	private fun looksFirst(steer: WalkFollower.Steer, body: Body, speed: Double, slippery: Boolean, aims: Boolean): Boolean {
		// A warp sets the feet down from a hair above the ground; on the way up a jump needs its keys, stopped by a block's side or not.
		val free = steer.way != null && (body.onGround || (speed < STANDS && body.fallen < STEP_UP && body.vy <= 0.0))
		val turns = free && !body.targetYaw.isNaN() && abs(Mth.wrapDegrees(body.targetYaw - body.yaw)) > TURN_LEFT
		val stands = speed < STANDS && !aims
		if (turns && stands && aside > startAngle) starts = true
		if (starts && (!turns || aims || aside <= sprintAngle)) {
			starts = false
			drawStart()
		}
		if (!free || !(turns || aims) || aside <= (if (stands) startAngle else BESIDE) || (slippery && speed >= STANDS)) return false
		return rest(steer, body, null) != WalkEdges.Rest.HARMS
	}

	private fun drawStart() {
		startAngle = START_ANGLE + (random.nextDouble() * 2.0 - 1.0) * START_SPREAD
		sprintAngle = SPRINT_ANGLE + (random.nextDouble() * 2.0 - 1.0) * SPRINT_SPREAD
	}

	/** The keys towards ([dx], [dz]): the forward key alone for the first steps, if the ground bears them, else the nearest direction. */
	private fun set(steer: WalkFollower.Steer, body: Body, yaw: Float, dx: Double, dz: Double): WalkEdges.Rest {
		if (starts) {
			forward = 1
			left = 0
			sprint = false
			val ending = rest(steer, body, yaw)
			if (holds(ending) && !climbs) return ending
		}
		return press(steer, body, yaw, dx, dz)
	}

	/** Takes the keys towards ([dx], [dz]), [turn] degrees aside, and looks where one tick of them ends ([rest]). */
	private fun press(steer: WalkFollower.Steer, body: Body, yaw: Float, dx: Double, dz: Double, turn: Float = 0.0f): WalkEdges.Rest {
		val keys = TravelKeys.keyAxes(yaw + turn, dx, dz, hypot(dx, dz) * TravelKeys.KEY_DEADZONE)
		forward = keys[0]
		left = keys[1]
		sprint = steer.sprint && forward > 0 && !starts
		return rest(steer, body, yaw)
	}

	private fun holds(rest: WalkEdges.Rest): Boolean = rest == WalkEdges.Rest.STAYS || rest == WalkEdges.Rest.LANDS

	/**
	 * Where the body comes to rest with one more tick of the keys read at [yaw] (null: without it) and none after it; off a
	 * planned drop also with the keys that steer its fall, but no key in the air that only such ones make good again.
	 */
	private fun rest(steer: WalkFollower.Steer, body: Body, yaw: Float?): WalkEdges.Rest {
		val r = rest0(steer, body, yaw)
		if (X.debug) println("D\t%.2f\t%.2f\t%.2f\t%s ground=%s keys=%d/%d yaw=%s drops=%s landing=%.2f,%.1f,%.2f -> %s steered=%s at %.2f,%.2f,%.2f target %.2f,%.2f".format(body.x, body.y, body.z, if (yaw == null) "coast" else "press", body.onGround, forward, left, yaw, drops, landing[0], landing[1], landing[2], r, steered, ahead.x, ahead.y, ahead.z, steer.targetX, steer.targetZ))
		return r
	}

	private fun rest0(steer: WalkFollower.Steer, body: Body, yaw: Float?): WalkEdges.Rest {
		val from = if (body.onGround) body.y else body.y + body.fallen
		steered = false
		move(steer, body, yaw)
		val free = WalkEdges.slide(cells, ahead, from, steer.way)
		if (!drops || holds(free) || (yaw != null && !body.onGround) || (X.ground == 0 && body.onGround)) return free
		move(steer, body, yaw)
		steered = holds(WalkEdges.slide(cells, ahead, from, steer.way, landing, yaw ?: body.yaw))
		if (steered && X.yaws == 1 && !body.targetYaw.isNaN()) {
			move(steer, body, yaw)
			steered = holds(WalkEdges.slide(cells, ahead, from, steer.way, landing, body.targetYaw))
		}
		return if (steered) WalkEdges.Rest.LANDS else free
	}

	/** [ahead] is the body after one more tick of the keys read at [yaw], or as it is now (null). */
	private fun move(steer: WalkFollower.Steer, body: Body, yaw: Float?) {
		ahead.x = body.x
		ahead.y = body.y
		ahead.z = body.z
		ahead.vx = body.vx
		ahead.vy = body.vy
		ahead.vz = body.vz
		ahead.onGround = body.onGround
		ahead.friction = body.friction
		ahead.stepHeight = body.stepHeight
		ahead.gravity = body.physics.gravity
		ahead.jumpStrength = body.physics.jumpStrength
		ahead.speed = body.physics.speed
		if (yaw != null) {
			val input = TravelKeys.keyPush(yaw, forward, left, TravelKeys.keyInputScale(forward, left, sneaking = false, 1.0))
			// Vanilla keeps sprinting as long as the forward key is down.
			ahead.sprinting = forward > 0 && (sprint || body.sprinting)
			ahead.tick(input[0], input[1], jump, yaw)
			away = hypot(steer.targetX - ahead.x, steer.targetZ - ahead.z)
			climbs = !jump && body.vy <= 0.0 && ahead.y > maxOf(body.y, steer.highest) + STEP_UP
		}
		ahead.sprinting = false
	}

	companion object {
		const val SPRINT_FACTOR = 1.3
		private const val MIN_DISTANCE = 0.05
		private const val ICE_LEAD_TICKS = 3.0
		/** Slower than this the feet stand or creep: a step too risky from here is taken sneaking. */
		private const val CREEP_SPEED = 0.15
		/** Slower than this (blocks per tick, the motion kept for the next one) the feet stand. */
		private const val STANDS = 0.05
		/** [startAngle] and [sprintAngle]: their middle and how far around it they are drawn (degrees). */
		private const val START_ANGLE = 35.0
		private const val START_SPREAD = 7.0
		private const val SPRINT_ANGLE = 18.0
		private const val SPRINT_SPREAD = 4.0
		/** A camera with less than this left to turn (degrees) holds nothing up. */
		private const val TURN_LEFT = 20.0
		/** A way further off the camera than this (degrees) takes the side or back keys alone. */
		const val BESIDE = 67.5
		/** The other directions of the keys (degrees) where one steps up beside the way, and a rise that is one. */
		private val ASIDE = floatArrayOf(45.0f, -45.0f, 90.0f, -90.0f)
		private const val STEP_UP = 0.1
		/** Keys that take a falling body this much deeper (blocks) than none miss the ground it is to land on. */
		private const val PAST_LEDGE = 2.5
	}
}

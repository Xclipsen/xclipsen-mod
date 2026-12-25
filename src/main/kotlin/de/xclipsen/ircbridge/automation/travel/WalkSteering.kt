package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.client.player.LocalPlayer
import kotlin.math.hypot

/**
 * The keys of a walk for the next tick (pure, unit-tested): from the [WalkFollower.Steer], the body and the camera the
 * nearest of the eight WASD directions, sprint and jump. Before they go down it looks ahead with the body itself
 * ([WalkEdges.slide]): with one more tick of the keys and then none the feet must still come to rest on the ground or, after
 * a fall, on the way ([WalkFollower.onWay]). So stairs, slopes and drops are run down at full speed as long as the flight ends
 * on them, and a run slows down just in time where it would leave the way. Then
 * - the keys go up: the run slides on, off the edge of a drop too if that lands well;
 * - [sneak] goes down where even that leaves the ground, or where the feet have to get closer to a narrow drop: vanilla stops
 *   a sneaking body at the edge by itself.
 */
internal class WalkSteering(private val cells: WarpCells) {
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

	/** The feet are falling to where the path does not go. */
	var lost = false
		private set

	private val ahead = WalkMotion(cells)

	/** The keys along [steer] ([release]: none of them, the body only slides on). */
	fun update(steer: WalkFollower.Steer, body: Body, release: Boolean = false) {
		forward = 0
		left = 0
		sprint = false
		sneak = false
		lost = false
		jump = steer.jump && !release
		val slippery = body.friction > WalkFollower.NORMAL_FRICTION + 0.01
		// On ice the feet slide on: the keys push towards the target from where the slide takes them.
		val lead = if (slippery) ICE_LEAD_TICKS else 0.0
		val dx = steer.targetX - body.x - body.vx * lead
		val dz = steer.targetZ - body.z - body.vz * lead
		val distance = hypot(dx, dz)
		val keyYaw = TravelKeys.keyYaw(body.yaw, body.yawSpeed, body.targetYaw)
		if (!release && !steer.brake && distance > MIN_DISTANCE) {
			val keys = TravelKeys.keyAxes(keyYaw, dx, dz, distance * TravelKeys.KEY_DEADZONE)
			forward = keys[0]
			left = keys[1]
			sprint = steer.sprint && forward > 0
		}
		val pressed = jump || forward != 0 || left != 0
		val slow = hypot(body.vx, body.vz) < CREEP_SPEED
		// The camera turns on until the keys are read: both the direction it has now and the one expected then count.
		if (pressed && (jump && slow || holds(rest(steer, body, keyYaw)) && (keyYaw == body.yaw || holds(rest(steer, body, body.yaw))))) return
		val coasting = rest(steer, body, null)
		when {
			!holds(coasting) && !body.onGround -> lost = true
			!holds(coasting) || (pressed && slow && coasting == WalkEdges.Rest.STAYS) -> {
				sneak = true
				sprint = false
				jump = false
			}
			else -> {
				forward = 0
				left = 0
				sprint = false
				jump = false
			}
		}
	}

	private fun holds(rest: WalkEdges.Rest): Boolean = rest != WalkEdges.Rest.FALLS

	/** Where the body comes to rest with one more tick of the keys read at [yaw] (null: without it) and none after it. */
	private fun rest(steer: WalkFollower.Steer, body: Body, yaw: Float?): WalkEdges.Rest {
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
		}
		ahead.sprinting = false
		return WalkEdges.slide(cells, ahead, if (body.onGround) body.y else body.y + body.fallen, steer.way)
	}

	companion object {
		const val SPRINT_FACTOR = 1.3
		private const val MIN_DISTANCE = 0.05
		private const val ICE_LEAD_TICKS = 3.0
		/** Slower than this the feet stand or creep: a step too risky from here is taken sneaking. */
		private const val CREEP_SPEED = 0.15
	}
}

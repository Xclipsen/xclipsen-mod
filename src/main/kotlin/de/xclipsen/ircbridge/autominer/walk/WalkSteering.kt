package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.hideonleaf.HideonleafIntercept
import de.xclipsen.ircbridge.hideonleaf.HideonleafWalkLook
import kotlin.math.sqrt

/**
 * The keys of a walk for the next tick (pure, unit-tested): from the [WalkFollower.Steer], the body and the camera the
 * nearest of the eight WASD directions, sprint and jump, and [sneak] where the next move would take the body off the
 * ground and the path does not drop there. Sneaking, vanilla stops the body at the edge by itself; the sneak ends as soon
 * as the way is clear. A planned drop is left at a speed that lands well ([WalkEdges.landsSafely]): too fast, the feet
 * sneak up to the edge and glide off it with the keys released.
 */
internal class WalkSteering {
	/** The body at the end of a tick: feet, the motion kept for the next tick, and what the keys add to it per tick. */
	class Body {
		var x = 0.0
		var y = 0.0
		var z = 0.0
		var vx = 0.0
		var vz = 0.0
		var onGround = true
		var friction = WalkFollower.NORMAL_FRICTION
		/** The movement-speed attribute as it is now, sprint included. */
		var speed = 0.1
		var gravity = WalkPhysics.VANILLA_GRAVITY
		var maxFall = WalkPhysics.VANILLA_SAFE_FALL_DISTANCE
		/** Camera yaw now, its speed (degrees per second) and where it turns to. */
		var yaw = 0.0f
		var yawSpeed = 0.0
		var targetYaw = Float.NaN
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

	/** The keys along [steer] ([release]: none of them, the body only slides on). */
	fun update(cells: WarpCells, steer: WalkFollower.Steer, body: Body, release: Boolean = false) {
		forward = 0
		left = 0
		sprint = false
		sneak = false
		jump = steer.jump && !release
		val slippery = body.friction > WalkFollower.NORMAL_FRICTION + 0.01
		// On ice the feet slide on: the keys push towards the target from where the slide takes them.
		val lead = if (slippery) ICE_LEAD_TICKS else 0.0
		val dx = steer.targetX - body.x - body.vx * lead
		val dz = steer.targetZ - body.z - body.vz * lead
		val distance = sqrt(dx * dx + dz * dz)
		val keyYaw = HideonleafWalkLook.keyYaw(body.yaw, body.yawSpeed, body.targetYaw)
		if (!release && !steer.brake && distance > MIN_DISTANCE) {
			val keys = HideonleafIntercept.keyAxes(keyYaw, dx, dz, distance * HideonleafWalkLook.KEY_DEADZONE)
			forward = keys[0]
			left = keys[1]
			sprint = steer.sprint && forward > 0
		}
		if (!body.onGround) return
		val push = groundPush(body.speed * (if (sprint) CommissionWalker.SPRINT_FACTOR else 1.0), body.friction)
		if (steer.drop && !release) {
			if (lands(cells, body, keyYaw, push)) return
			// Too fast with the keys down: off the edge on the last bit of motion alone, or up to it sneaking.
			if (!WalkEdges.staysOn(cells, body.x, body.y, body.z, body.vx, body.vz) && lands(cells, body, keyYaw, 0.0)) {
				forward = 0
				left = 0
				sprint = false
				return
			}
			sneak = true
		} else {
			// The camera turns on until the keys are read: both the direction it has now and the one expected then count.
			sneak = !WalkEdges.centred(cells, body.x, body.y, body.z) || !stays(cells, body, body.yaw, push) || !stays(cells, body, keyYaw, push)
		}
		if (sneak) sprint = false
	}

	private fun stays(cells: WarpCells, body: Body, yaw: Float, push: Double): Boolean {
		val keys = HideonleafIntercept.keyPush(yaw, forward, left, push)
		val keep = body.friction * GROUND_KEEP
		val nextX = body.vx + keys[0]
		val nextZ = body.vz + keys[1]
		// The next tick's move and half of the one after: the sneak is down before the body gets to the edge.
		return WalkEdges.staysOn(cells, body.x, body.y, body.z, nextX + (nextX * keep + keys[0]) * 0.5, nextZ + (nextZ * keep + keys[1]) * 0.5)
	}

	private fun lands(cells: WarpCells, body: Body, yaw: Float, push: Double): Boolean {
		val keys = HideonleafIntercept.keyPush(yaw, forward, left, push)
		return WalkEdges.landsSafely(
			cells, body.x, body.y, body.z, body.vx, body.vz, keys[0], keys[1], body.friction * GROUND_KEEP, body.gravity, body.maxFall,
		)
	}

	companion object {
		private const val MIN_DISTANCE = 0.05
		private const val ICE_LEAD_TICKS = 3.0
		private const val GROUND_KEEP = 0.91
		private const val INPUT_SCALE = 0.98
		private const val FRICTION_ACCELERATION = 0.21600002

		/** Blocks per tick the movement keys add to the run on ground of [friction] at movement speed [speed] (vanilla). */
		fun groundPush(speed: Double, friction: Double): Double = speed * INPUT_SCALE * FRICTION_ACCELERATION / (friction * friction * friction)
	}
}

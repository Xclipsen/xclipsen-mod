package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The simulated player of the walk tests: [WalkMotion] driven by key states with vanilla's sprint (it lasts as long as forward
 * is down and nothing stops the run) and jump delay, a camera that turns after a target with a limited speed like the
 * walker's, and a record of its falls.
 */
internal class WalkBody(cells: WarpCells, x: Double, y: Double, z: Double, speed: Double) : WalkMotion(cells) {
	var yaw = 0.0f
	/** Degrees per second. */
	var yawSpeed = 0.0
	private var jumpDelay = 0
	private var stopsSprint = false
	/** As in vanilla the body crouches a tick after the sneak key: until then a step is a full one, but the edge holds it at once. */
	var crouchesLate = false
	private var crouched = false
	/** Highest feet since the last ground, and the deepest fall that ended (or still runs). */
	private var top = y
	private var groundY = y
	var deepestFall = 0.0
		private set

	init {
		place(x, y, z)
		this.speed = speed
	}

	/** Where the walker's camera turns to: along the way, and close to its end as it did [before]. */
	fun aim(steer: WalkFollower.Steer, before: Float): Float =
		if (hypot(steer.lookX - x, steer.lookZ - z) > 1.2 || before.isNaN()) EtherwarpRays.yawOf(steer.lookX - x, steer.lookZ - z) else before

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
		if (sprint && forward > 0 && !sneak) sprinting = true
		if (forward <= 0 || stopsSprint) sprinting = false
		if (jumpDelay > 0) jumpDelay--
		if (!jump) jumpDelay = 0
		val jumps = jump && onGround && jumpDelay == 0
		if (jumps) jumpDelay = JUMP_DELAY
		val input = TravelKeys.keyPush(yaw, forward, left, TravelKeys.keyInputScale(forward, left, if (crouchesLate) crouched else sneak, 0.3))
		crouched = sneak
		val fromX = x
		val fromZ = z
		tick(input[0], input[1], jumps, yaw, sneak)
		// A run that only grazes something (vanilla's minor collision, under 8 degrees) sprints on.
		val moved = hypot(x - fromX, z - fromZ)
		val along = (x - fromX) * input[0] + (z - fromZ) * input[1]
		stopsSprint = collided && (moved < 0.0032 || along < moved * hypot(input[0], input[1]) * MINOR)
		top = maxOf(top, y)
		deepestFall = maxOf(deepestFall, top - y)
		if (onGround) {
			top = y
			groundY = y
		}
	}

	/** What the walker reads from its player. */
	fun read(input: WalkSteering.Body, targetYaw: Float, physics: WalkPhysics) {
		input.x = x
		input.y = y
		input.z = z
		input.vx = vx
		input.vy = vy
		input.vz = vz
		input.onGround = onGround
		input.fallen = (groundY - y).coerceAtLeast(0.0)
		input.sprinting = sprinting
		input.friction = friction
		input.stepHeight = stepHeight
		input.physics = physics
		input.yaw = yaw
		input.yawSpeed = yawSpeed
		input.targetYaw = targetYaw
	}

	private companion object {
		const val TURN_STEPS = 10
		const val TURN_SECONDS = 0.005
		const val JUMP_DELAY = 10
		const val MINOR = 0.9903
	}
}

/** What became of a walk of [WalkBody] ([walk]); [stalls]: how often [WalkRescue] would have stepped in. */
internal class WalkOutcome(
	val arrived: Boolean, val ticks: Int, val deepest: Double, val sneaked: Int, val jumps: Int, val at: String, val path: WalkPath, val stalls: Int = 0,
)

/**
 * The walk from the feet of [body] to [goal] as the walker does it, planned with [planned] and with the camera turning on
 * the way; null without a path. [from] plans it from another cell than the feet's. [each] sees every tick before the body moves.
 */
internal fun walk(
	grid: WalkGrid, body: WalkBody, goal: Long, maxTicks: Int = 600, planned: WalkPhysics = WalkPhysics(speed = body.speed), from: Long? = null,
	random: java.util.Random = java.util.Random(1L), each: (Int, WalkSteering) -> Unit = { _, _ -> },
): WalkOutcome? {
	val start = from ?: WalkCells.standingCell(grid, body.x, body.y, body.z) ?: return null
	val search = WalkSearch(grid, start, goal, physics = planned)
	if (search.runAll() != WalkSearch.Status.FOUND) return null
	val path = WalkPath.smooth(grid, search.partialPath() ?: return null)
	if (path.waypoints.size < 2) return null
	val follower = WalkFollower(grid, path, physics = planned)
	val steering = WalkSteering(grid, random)
	val net = WalkRescue()
	val input = WalkSteering.Body()
	var aim = Float.NaN
	var sneaked = 0
	var jumps = 0
	var stalls = 0
	for (tick in 1..maxTicks) {
		val steer = follower.update(body.x, body.y, body.z, body.vx, body.vz, body.onGround, body.friction)
		if (steer.arrived) {
			// The keys are let go here: the feet must come to rest on the ground.
			repeat(40) { body.tick(0, 0, jump = false, sprint = false, sneak = false) }
			return WalkOutcome(true, tick, body.deepestFall, sneaked, jumps, "end", path, stalls)
		}
		val turns = !aim.isNaN() && abs(Mth.wrapDegrees(aim - body.yaw)) > Traveler.TURNING || steering.waits
		if (tick > 1 && net.stands(steer.progress, body.y, keys = steering.forward != 0 || steering.left != 0, turns = turns, sneaks = steering.sneak)) {
			stalls++
			net.waits()
		}
		aim = body.aim(steer, aim)
		body.read(input, aim, planned)
		steering.update(steer, input)
		if (steering.sneak) sneaked++
		if (steering.jump) jumps++
		each(tick, steering)
		body.turn(aim, 12.0)
		body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
	}
	return WalkOutcome(false, maxTicks, body.deepestFall, sneaked, jumps, "%.2f,%.2f,%.2f segment %d".format(body.x, body.y, body.z, follower.segment), path, stalls)
}

package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/** Where the feet go next: their middle, and their height. */
internal class BodyStep(val x: Double, val y: Double, val z: Double)

/**
 * Short ways nobody searches, from one known point to the next (pure, unit-tested): under water, up and down a waterfall, and
 * down onto a ledge. The points are close to each other with nothing between them; the feet begin next to the first.
 *
 * On the ground it goes there sneaking ([SpotSteps]), so no edge lets the body fall. It leaves one only from where the fall,
 * tried out with the body itself before ([lands]), ends at the point: on ground not too far down, or in water. In water it goes
 * across at the height of the point before, and then up or down. The last point is held for as long as the steps are asked,
 * also in the middle of the water. Where a step does not work out it says so ([problem]) and presses nothing more.
 */
internal class BodySteps(private val points: List<BodyStep>) {
	enum class State { RUNS, THERE, FAILED }

	var state = State.RUNS
		private set
	var problem = ""
		private set

	/** For the next tick. */
	var keys = NONE
		private set

	/** Where the camera is to turn now; NaN: it stays. */
	var yaw = Float.NaN
		private set
	var pitch = Float.NaN
		private set

	/** The point it goes to, for how many ticks and from how far away, and the height it goes there at. */
	private var at = -1
	private val to: BodyStep get() = points[at]
	private var ticks = 0
	private var distance = 0.0
	private var level = 0.0

	/** The camera looked towards the point once. */
	private var isAimed = false
	private var spot = SpotSteps()

	/** The keys go down to leave an edge; the ticks since then. -1: they do not. */
	private var leaving = -1

	/** What the keys are for in fast swimming: the last turn asked for. */
	private var headingYaw = Float.NaN
	private var headingPitch = Float.NaN

	/** One tick of the [body], which moves in water by [water]; [isSettled]: its camera rests. */
	fun update(cells: WarpCells, body: WalkSteering.Body, water: LiquidPhysics, isSettled: Boolean): State {
		keys = NONE
		yaw = Float.NaN
		pitch = Float.NaN
		if (state == State.FAILED) return state
		if (at < 0) begin(0, body, body.y)
		while (isAt(body) && at < points.lastIndex) begin(at + 1, body, to.y)
		if (isAt(body)) state = State.THERE
		problem = trouble(cells, body)
		if (problem.isNotEmpty()) return State.FAILED.also { state = it }
		if (state == State.RUNS) ticks++
		when {
			body.water > 0.0 -> {
				land()
				swim(body, water)
			}
			!body.onGround -> {
				if (leaving >= 0) leaving = LEFT
				keys = drift(body.yaw, to.x - body.x, to.z - body.z, body.vx, body.vz, onGround = false)
			}
			leaving in 0 until LEFT -> leave(body)
			else -> {
				if (leaving == LEFT) land()
				walk(cells, body, isSettled)
			}
		}
		return state
	}

	/** It is over, for a [reason] that is not the steps' own. */
	fun stop(reason: String) {
		state = State.FAILED
		problem = reason
	}

	private fun begin(point: Int, body: WalkSteering.Body, height: Double) {
		at = point
		ticks = 0
		distance = max(hypot(to.x - body.x, to.z - body.z), abs(to.y - body.y))
		level = height
		isAimed = false
		land()
	}

	private fun land() {
		leaving = -1
		spot = SpotSteps()
	}

	private fun isAt(body: WalkSteering.Body): Boolean {
		val dx = abs(to.x - body.x)
		val dz = abs(to.z - body.z)
		val up = body.y - to.y
		return when {
			body.water <= 0.0 -> body.onGround && max(dx, dz) < 0.5 && abs(up) < WalkCells.STEP_HEIGHT
			at < points.lastIndex -> hypot(dx, dz) < (if (body.swimming) 1.0 else CLOSE) && abs(up) < (if (body.swimming) 1.0 else CLOSE)
			else -> hypot(dx, dz) < CLOSE && up > -CLOSE && up < FLOATS
		}
	}

	/** Why it cannot go on, or empty. */
	private fun trouble(cells: WarpCells, body: WalkSteering.Body): String = when {
		cells.flags(floor(body.x).toInt(), floor(body.y).toInt(), floor(body.z).toInt()) and WarpBlocks.HARMFUL != 0 -> "it got into something harmful"
		body.y < minOf(level, to.y) - TOO_DEEP -> "it fell past the place to land on"
		hypot(to.x - body.x, to.z - body.z) > distance + ASTRAY -> "it came off the way"
		body.eyesUnder && body.air < RESERVE -> "its breath ran low"
		ticks > TICKS + TICKS_PER_BLOCK * distance -> "it got no further on the way"
		else -> ""
	}

	/** On the ground: to the point itself, or to a place at the edge from where a fall leads there. */
	private fun walk(cells: WarpCells, body: WalkSteering.Body, isSettled: Boolean) {
		keys = SNEAK
		if (!isAimed) {
			isAimed = true
			if (hypot(to.x - body.x, to.z - body.z) > CLOSE) yaw = EtherwarpRays.yawOf(to.x - body.x, to.z - body.z)
			return
		}
		if (!body.sneaking || !isSettled) return
		keys = spot.keys(cells, body, to.x, to.z) { x, y, z -> max(abs(to.x - x), abs(to.z - z)) < 0.5 && abs(to.y - y) < WalkCells.STEP_HEIGHT || lands(cells, body, x, y, z) }
		if (spot.isStuck) yaw = body.yaw + spot.turn
		if (spot.isThere) {
			leaving = 0
			leave(body)
		}
	}

	private fun leave(body: WalkSteering.Body) {
		leaving++
		keys = drift(body.yaw, to.x - body.x, to.z - body.z, body.vx, body.vz, onGround = true)
	}

	/** The keys over an edge and in the air, to come down ([dx], [dz]) away: there they push little, and the body flies on for long. */
	private fun drift(yaw: Float, dx: Double, dz: Double, vx: Double, vz: Double, onGround: Boolean): PadKeys.Keys {
		val coast = if (onGround) 0.0 else AIR_COAST
		val x = dx - vx * coast
		val z = dz - vz * coast
		val axes = TravelKeys.keyAxes(yaw, x, z, max(if (onGround) 0.0 else AIR_CENTRED, hypot(x, z) * TravelKeys.KEY_DEADZONE))
		return PadKeys.Keys(axes[0], axes[1])
	}

	/** Off the edge with the keys of [drift] from rest at ([x], [y], [z]), the [body] comes down at the point and stays there. */
	private fun lands(cells: WarpCells, body: WalkSteering.Body, x: Double, y: Double, z: Double): Boolean {
		val motion = WalkMotion(cells)
		motion.place(body)
		motion.place(x, y, z)
		motion.vx = 0.0
		motion.vz = 0.0
		motion.holds = false
		for (tick in 0 until MAX_FALL_TICKS) {
			val keys = drift(body.yaw, to.x - motion.x, to.z - motion.z, motion.vx, motion.vz, motion.onGround)
			// It gets up from the sneak a tick after the key.
			val push = TravelKeys.keyPush(body.yaw, keys.forward, keys.left, TravelKeys.keyInputScale(keys.forward, keys.left, tick == 0, body.sneakSpeed))
			motion.tick(push[0], push[1])
			if (WalkEdges.touched(cells, motion, over = false) and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) return false
			if (isWater(cells, motion.x, motion.y, motion.z)) return hypot(to.x - motion.x - motion.vx * WATER_COAST, to.z - motion.z - motion.vz * WATER_COAST) < 0.5
			if (motion.y < to.y - WalkCells.STEP_HEIGHT || !motion.flew && tick >= LEFT) return false
			if (motion.flew && motion.onGround) break
		}
		repeat(REST_TICKS) { motion.tick(0.0, 0.0, sneak = true) }
		return motion.onGround && abs(motion.y - to.y) < WalkCells.STEP_HEIGHT && y - motion.y <= body.physics.maxDrop + WalkCells.STEP_HEIGHT &&
			max(abs(to.x - motion.x), abs(to.z - motion.z)) < 0.5 + WalkCells.BODY_HALF_WIDTH
	}

	private fun isWater(cells: WarpCells, x: Double, y: Double, z: Double) = cells.flags(floor(x).toInt(), floor(y).toInt(), floor(z).toInt()) and WarpBlocks.WATER != 0

	private fun swim(body: WalkSteering.Body, water: LiquidPhysics) {
		val dx = to.x - body.x
		val dz = to.z - body.z
		val off = hypot(dx, dz)
		val far = hypot(off, to.y - body.y)
		if (body.eyesUnder && far > if (body.swimming) 1.0 else FAR) return dash(body, dx, to.y - body.y, dz, off)
		val height = if (off > BESIDE) level else to.y
		val ahead = body.y + body.vy * SINKS_ON
		// Before a long way under water it breathes in.
		val breathes = !body.eyesUnder && body.air < RESTED && to.y < body.y - 1.0
		val x = dx - body.vx * water.coast
		val z = dz - body.vz * water.coast
		val axes = TravelKeys.keyAxes(body.yaw, x, z, maxOf(CENTRED, water.wade / 2.0, hypot(x, z) * TravelKeys.KEY_DEADZONE))
		keys = PadKeys.Keys(
			axes[0], axes[1],
			jump = (breathes || ahead < height) && !(body.onGround && body.water <= LiquidCells.JUMP_DEPTH),
			// On the ground it would hold the body at the rim of what it is to sink into. Where it stays the head is to go up and down no more than it must.
			sneak = !breathes && !body.onGround && ahead > height + if (at == points.lastIndex) FLOATS else CENTRED,
		)
	}

	/** Sprint swimming, straight to the point: what is farther than [FAR] is too far for one breath any other way. */
	private fun dash(body: WalkSteering.Body, dx: Double, dy: Double, dz: Double, off: Double) {
		val toYaw = if (off > BESIDE) EtherwarpRays.yawOf(dx, dz) else body.yaw
		val toPitch = -Math.toDegrees(atan2(dy, off)).toFloat()
		if (headingYaw.isNaN() || hypot(Mth.wrapDegrees(toYaw - headingYaw), toPitch - headingPitch) > TURN) {
			headingYaw = toYaw
			headingPitch = toPitch
			yaw = toYaw
			pitch = toPitch
		}
		val isAhead = abs(Mth.wrapDegrees(toYaw - body.yaw)) < TURN_AWAY
		// The sneak key pulls it down as well, and keeps the sprint without the other one.
		keys = PadKeys.Keys(if (isAhead && off > BESIDE || !body.swimming) 1 else 0, 0, sprint = true, sneak = -dy > off)
	}

	private companion object {
		val NONE = PadKeys.Keys(0, 0)
		val SNEAK = PadKeys.Keys(0, 0, sneak = true)

		/** So near to a point in water it is there; the last one is held a little above as well, where the body sinks to it by itself. */
		const val CLOSE = 0.3
		const val FLOATS = 0.5

		/** From so far off it still goes across before it goes up or down. */
		const val BESIDE = 0.6
		const val CENTRED = 0.08

		/** Blocks: a fall is over by then, and a way this wide is another one. */
		const val TOO_DEEP = 4.0
		const val ASTRAY = 2.0

		/** For each step: to find the place at an edge and turn there, and what the slowest way takes (up through falling water). */
		const val TICKS = 160
		const val TICKS_PER_BLOCK = 15.0

		/** Two bubbles of air: from then on it goes up. And what it breathes in before it dives. */
		const val RESERVE = 60.0
		const val RESTED = 280.0

		/** Farther than this under water it swims with a sprint. */
		const val FAR = 20.0
		const val TURN = 5.0f
		const val TURN_AWAY = 30.0f

		/** So many times its speed a body goes on without keys: in the air, in water across and up or down. */
		const val AIR_COAST = 1.0 / (1.0 - WalkMotion.AIR_KEEP)
		const val WATER_COAST = 1.0 / (1.0 - LiquidPhysics.WATER_KEEP)
		const val SINKS_ON = 4.0

		/** Half of what a tick of a key in the air adds to the way. */
		const val AIR_CENTRED = 0.11

		/** After so many ticks of keys the body is off the edge. */
		const val LEFT = 4
		const val MAX_FALL_TICKS = 60
		const val REST_TICKS = 20
	}
}

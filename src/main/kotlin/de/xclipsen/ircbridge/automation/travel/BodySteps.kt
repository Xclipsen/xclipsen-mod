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
 * across at the height of the point before, and then up or down. A point on a ladder is only gone down to: by the body's own weight,
 * and the sneak key holds it there. The last point is held for as long as the steps are asked, also in the middle of the water or on
 * the ladder. Where a step does not work out it says so ([problem]) and presses nothing more.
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

	/** The point it goes to, for how many ticks and from how far away, all in all and across, the height it goes there at, and whether there is water. */
	private var at = -1
	private val to: BodyStep get() = points[at]
	private var ticks = 0
	private var distance = 0.0
	private var across = 0.0
	private var level = 0.0
	private var isWet = false

	/** The point is on a ladder, and over no floor, so that it has to be held there; and the feet are on a ladder now. */
	private var isRung = false
	private var hangs = false
	private var climbs = false

	/** A stretch of the way is farther than [FAR]: from there on it swims with a sprint. */
	private var isLong = false

	/** The camera was turned for the point once. */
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
		climbs = isLadder(cells, body.x, body.y, body.z)
		if (at < 0) begin(0, cells, body, body.y)
		while (isAt(body) && at < points.lastIndex) begin(at + 1, cells, body, to.y)
		if (isAt(body)) state = State.THERE
		problem = trouble(cells, body, water)
		if (problem.isNotEmpty()) return State.FAILED.also { state = it }
		if (state == State.RUNS) ticks++
		if (!isAimed) aim(body)
		when {
			body.water > 0.0 -> {
				land()
				swim(body, water)
			}
			isRung && climbs && !body.onGround -> climb(body)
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

	private fun begin(point: Int, cells: WarpCells, body: WalkSteering.Body, height: Double) {
		at = point
		isWet = isWater(cells, to.x, to.y, to.z)
		isRung = isLadder(cells, to.x, to.y, to.z)
		hangs = isRung && Transmission.noCollision(cells, to.x, to.y - SLIDE, to.z)
		ticks = 0
		across = hypot(to.x - body.x, to.z - body.z)
		distance = max(across, abs(to.y - body.y))
		isLong = isLong || isWet && distance > FAR
		level = height
		isAimed = false
		land()
	}

	/** Along the blocks and roughly to the point: so each key leads along a wall or right away from it, and none into a corner for good. */
	private fun aim(body: WalkSteering.Body) {
		isAimed = true
		if (hypot(to.x - body.x, to.z - body.z) < CLOSE) return
		val along = Math.round(EtherwarpRays.yawOf(to.x - body.x, to.z - body.z) / 90.0f) * 90.0f
		if (abs(Mth.wrapDegrees(along - body.yaw)) > TURN) yaw = along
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
			hangs && climbs && !body.onGround -> max(dx, dz) < 0.5 && abs(up) < SLIDE
			body.water <= 0.0 -> body.onGround && max(dx, dz) < 0.5 && abs(up) < WalkCells.STEP_HEIGHT
			// It swims on while the camera turns to the next one, and does not turn back for the last.
			body.swimming && isLong -> hypot(body.x + body.vx * TURN_TICKS - to.x, body.z + body.vz * TURN_TICKS - to.z) < PASSED && abs(up + body.vy * TURN_TICKS) < PASSED
			at < points.lastIndex -> max(hypot(dx, dz), abs(up)) < CLOSE
			else -> hypot(dx, dz) < CLOSE && up > -CLOSE && up < FLOATS
		}
	}

	/** Why it cannot go on, or empty. */
	private fun trouble(cells: WarpCells, body: WalkSteering.Body, water: LiquidPhysics): String = when {
		cells.flags(floor(body.x).toInt(), floor(body.y).toInt(), floor(body.z).toInt()) and WarpBlocks.HARMFUL != 0 -> "it got into something harmful"
		body.y < minOf(level, to.y) - TOO_DEEP -> "it fell past the place to land on"
		body.onGround && !isWet && !isRung && body.y - to.y > body.physics.maxDrop + WalkCells.STEP_HEIGHT -> "the fall is too deep"
		isLong && water.swim > TOO_FAST -> "Depth Strider is too fast for that long swim"
		hypot(to.x - body.x, to.z - body.z) > across + ASTRAY -> "it came off the way"
		body.eyesUnder && body.air < RESERVE -> "its breath ran low"
		ticks > TICKS + TICKS_PER_BLOCK * distance -> "it got no further on the way"
		else -> ""
	}

	/** On the ground: to the point itself, or to a place at the edge from where a fall leads there. */
	private fun walk(cells: WarpCells, body: WalkSteering.Body, isSettled: Boolean) {
		keys = SNEAK
		if (!body.sneaking || !isSettled || !yaw.isNaN()) return
		keys = spot.keys(cells, body, to.x, to.z) { x, y, z -> max(abs(to.x - x), abs(to.z - z)) < 0.5 && abs(to.y - y) < WalkCells.STEP_HEIGHT || lands(cells, body, x, y, z) }
		if (spot.isStuck) yaw = body.yaw + spot.turn
		if (spot.isThere && state != State.THERE) {
			leaving = 0
			leave(body)
		}
	}

	/** On the ladder of the point, which is below: beside its plate, as pushing against that climbs up. */
	private fun climb(body: WalkSteering.Body) {
		land()
		val axes = drift(body.yaw, to.x - body.x, to.z - body.z, body.vx, body.vz, onGround = false)
		keys = PadKeys.Keys(axes.forward, axes.left, sneak = hangs && body.y <= to.y + SLIDE / 2.0)
	}

	private fun leave(body: WalkSteering.Body) {
		leaving++
		keys = drift(body.yaw, to.x - body.x, to.z - body.z, body.vx, body.vz, onGround = true)
	}

	/** The keys over an edge and in the air, to come down ([dx], [dz]) away: there they push little, and the body flies on for long. */
	private fun drift(yaw: Float, dx: Double, dz: Double, vx: Double, vz: Double, onGround: Boolean): PadKeys.Keys {
		// Slowly off the edge: the next key would be a full step.
		if (onGround && hypot(vx, vz) > SLIDES) return NONE
		// Water stops it sooner than the air.
		val coast = if (onGround) 0.0 else if (isWet) WATER_COAST else AIR_COAST
		val axes = TravelKeys.keyAxes(yaw, dx - vx * coast, dz - vz * coast, AIR_CENTRED)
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
		val lowest = to.y - if (isWet) TOO_DEEP else WalkCells.STEP_HEIGHT
		for (tick in 0 until MAX_FALL_TICKS) {
			val keys = drift(body.yaw, to.x - motion.x, to.z - motion.z, motion.vx, motion.vz, motion.onGround)
			// It gets up from the sneak a tick after the key.
			val push = TravelKeys.keyPush(body.yaw, keys.forward, keys.left, TravelKeys.keyInputScale(keys.forward, keys.left, tick == 0, body.sneakSpeed))
			motion.tick(push[0], push[1])
			if (WalkEdges.touched(cells, motion, over = false) and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) return false
			// From there on it only slides.
			if (isRung && isLadder(cells, motion.x, motion.y, motion.z)) return motion.y > to.y && y - motion.y <= body.physics.maxDrop && hypot(to.x - motion.x, to.z - motion.z) < 0.5
			if (isWater(cells, motion.x, motion.y, motion.z)) return hypot(to.x - motion.x - motion.vx * WATER_COAST, to.z - motion.z - motion.vz * WATER_COAST) < 0.5
			if (motion.y < lowest || !motion.flew && tick >= LEFT - 1) return false
			if (motion.flew && motion.onGround) break
		}
		repeat(REST_TICKS) { motion.tick(0.0, 0.0, sneak = true) }
		return motion.onGround && abs(motion.y - to.y) < WalkCells.STEP_HEIGHT && y - motion.y <= body.physics.maxDrop + WalkCells.STEP_HEIGHT &&
			max(abs(to.x - motion.x), abs(to.z - motion.z)) < 0.5 + WalkCells.BODY_HALF_WIDTH
	}

	private fun isWater(cells: WarpCells, x: Double, y: Double, z: Double) = cells.flags(floor(x).toInt(), floor(y).toInt(), floor(z).toInt()) and WarpBlocks.WATER != 0

	private fun isLadder(cells: WarpCells, x: Double, y: Double, z: Double) = cells.flags(floor(x).toInt(), floor(y).toInt(), floor(z).toInt()) and WarpBlocks.CLIMB != 0

	private fun swim(body: WalkSteering.Body, water: LiquidPhysics) {
		val dx = to.x - body.x
		val dz = to.z - body.z
		val off = hypot(dx, dz)
		val far = hypot(off, to.y - body.y)
		if (body.eyesUnder && isLong && far > PASSED) return dash(body, water, dx, to.y - body.y, dz, off)
		val height = if (off > BESIDE) level else to.y
		val ahead = if (body.onGround) body.y else body.y + body.vy * SINKS_ON
		// Before a long way under water it breathes in.
		val breathes = !body.eyesUnder && body.air < RESTED && to.y < body.y - 1.0
		// With Depth Strider a tick of a key goes too far, so it goes in slow ones: those right after the sneak key, which hold it at no rim. That key pulls it down, so on the way up they are few.
		val isCoarse = water.wade > CLOSE
		val step = water.wade * if (isCoarse) body.sneakSpeed else 1.0
		val goesX = dx - body.vx * water.coast
		val goesZ = dz - body.vz * water.coast
		// Over the rim of shallow water the ground ends a tick later than the water, and a key is a full step there: only one that still leads over it.
		val isRim = body.onGround && to.y < body.y - CENTRED
		val axes = if (isRim) TravelKeys.keyAxes(body.yaw, if (goesX * dx > 0.0) goesX else 0.0, if (goesZ * dz > 0.0) goesZ else 0.0, OVER_RIM)
		else TravelKeys.keyAxes(body.yaw, goesX, goesZ, max(CENTRED, step / 2.0))
		val rises = (breathes || ahead < height) && !(body.onGround && body.water <= LiquidCells.JUMP_DEPTH)
		if (isCoarse && rises && ticks % (UP_TICKS + 2) < UP_TICKS) axes.fill(0)
		if (isCoarse && !body.sneaking && (axes[0] != 0 || axes[1] != 0)) {
			keys = PadKeys.Keys(0, 0, jump = rises, sneak = true)
			return
		}
		keys = PadKeys.Keys(
			axes[0], axes[1],
			jump = rises,
			// On the ground it would hold the body at the rim of what it is to sink into. Where it stays the head is to go up and down no more than it must.
			sneak = !breathes && !body.onGround && ahead > height + if (at == points.lastIndex) FLOATS else CENTRED,
		)
	}

	/** Sprint swimming, straight to the point. */
	private fun dash(body: WalkSteering.Body, water: LiquidPhysics, dx: Double, dy: Double, dz: Double, off: Double) {
		val toYaw = if (off > BESIDE) EtherwarpRays.yawOf(dx, dz) else body.yaw
		val toPitch = -Math.toDegrees(atan2(dy, off)).toFloat()
		if (headingYaw.isNaN() || hypot(Mth.wrapDegrees(toYaw - headingYaw), toPitch - headingPitch) > TURN) {
			headingYaw = toYaw
			headingPitch = toPitch
			yaw = toYaw
			pitch = toPitch
		}
		// The sprint has half the drag.
		val coast = water.coast * 2.0
		val axes = when {
			!body.swimming -> FORWARD
			off <= BESIDE -> TravelKeys.keyAxes(body.yaw, dx - body.vx * coast, dz - body.vz * coast, water.swim / 2.0)
			abs(Mth.wrapDegrees(toYaw - body.yaw)) < TURN_AWAY -> FORWARD
			else -> NO_AXES
		}
		// The look alone turns it slowly: sneak and jump key pull it down and up. The sneak key also keeps the sprint while no other one is down.
		val above = body.vy * SINKS_ON - dy
		keys = PadKeys.Keys(axes[0], axes[1], sprint = true, sneak = !body.onGround && (axes[0] <= 0 || above > CENTRED), jump = above < 0.0)
	}

	private companion object {
		val NONE = PadKeys.Keys(0, 0)
		val SNEAK = PadKeys.Keys(0, 0, sneak = true)
		val FORWARD = intArrayOf(1, 0)
		val NO_AXES = intArrayOf(0, 0)

		/** So near to a point in water it is there; the last one is held a little above as well, where the body sinks to it by itself. */
		const val CLOSE = 0.3
		const val FLOATS = 0.5

		/** So near is near enough while it swims with a sprint. */
		const val PASSED = 0.7

		/** Blocks a tick: faster than any player swims without Depth Strider, and too fast for a tunnel. */
		const val TOO_FAST = 0.25
		const val TURN_TICKS = 5.0

		/** From so far off it still goes across before it goes up or down. */
		const val BESIDE = 0.6
		const val CENTRED = 0.08

		/** So near to the middle of a cell nothing holds the body up at its side. */
		const val OVER_RIM = 0.5 - WalkCells.BODY_HALF_WIDTH
		const val UP_TICKS = 6

		/** Blocks: a fall is over by then, and a way this wide is another one. */
		const val TOO_DEEP = 4.0
		const val ASTRAY = 2.0

		/** For each step: to find the place at an edge and turn there, and what the slowest way takes (up through falling water). */
		const val TICKS = 160
		const val TICKS_PER_BLOCK = 15.0

		/** Two bubbles of air: from then on it goes up. And what it breathes in before it dives. */
		const val RESERVE = 60.0
		const val RESTED = 280.0

		/** One breath does not last for farther than this and back up any other way. */
		const val FAR = 20.0
		const val TURN = 5.0f
		const val TURN_AWAY = 30.0f

		/** So many times its speed a body goes on without keys: in the air, in water across and up or down. */
		const val AIR_COAST = 1.0 / (1.0 - WalkMotion.AIR_KEEP)
		const val WATER_COAST = 1.0 / (1.0 - LiquidPhysics.WATER_KEEP)
		const val SINKS_ON = 4.0

		/** Half of what a tick of a key in the air adds to the way. */
		const val AIR_CENTRED = 0.11

		/** Down a ladder a body goes so far in a tick, and no faster. */
		const val SLIDE = 0.15

		/** After so many ticks of keys the body is off the edge. */
		const val LEFT = 3
		const val SLIDES = 0.05
		const val MAX_FALL_TICKS = 60
		const val REST_TICKS = 20
	}
}

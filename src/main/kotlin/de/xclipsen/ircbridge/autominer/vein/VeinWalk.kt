package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.TravelKeys
import de.xclipsen.ircbridge.automation.travel.WalkMotion
import de.xclipsen.ircbridge.automation.travel.WalkSteering
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import java.util.Random
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/**
 * The feet of a miner on a [VeinLine] (pure, a step per tick): sneaking all the time, they shift along the line in the bursts
 * of [SneakStride], turn where [VeinPass] says, and take the line's one-block steps. How a step ends is tried out with the
 * body's own physics first ([lands]): down, sneak is let go for a tick or two at the edge; up, a sneaked jump. A place the feet
 * do not get past is walked around, then the pass ends before it for a while. Off the line ([isOff]) the keys stay up.
 *
 * Sneaking holds the body at every edge, and no key goes down that would carry it into something harmful or a cell that is
 * closed in [ground] ([isSafe]). [cells] is the world the body moves in.
 */
internal class VeinWalk(
	cells: WarpCells,
	private val map: VeinMap,
	val line: VeinLine,
	private val random: Random = Random(),
	private val ground: WarpCells = cells,
) {
	val pass = VeinPass(map, line)
	val stride = SneakStride(random)

	/** The keys for the next tick; sneak is up only to let the body down a step. */
	val forward: Int get() = if (walks) stride.forward else 0
	val left: Int get() = if (walks) stride.left else 0
	var jump = false
		private set
	var sneak = true
		private set
	private var walks = false
	/** The yaw the feet want to go in while no key leads there from this look (they stand until the eyes turn), else NaN. */
	var wayBehind = Float.NaN
		private set

	/** Where the feet are along the line, NaN before the first tick. */
	var s = Double.NaN
		private set
	/** The feet stand beside or below the line, or have for [OFF_TICKS] ticks: walking back is not the stride's work. */
	var isOff = false
		private set
	private var offTicks = 0

	/** Live ore in reach where the feet are, and how much of it lies behind them. */
	var inReach = 0
		private set
	var behind = 0
		private set
	var turns = 0
		private set
	var stepsTaken = 0
		private set
	var sidesteps = 0
		private set
	var givenUp = 0
		private set

	private val motion = WalkMotion(cells)
	/** The steps the sneaking body cannot just walk over; they part the line into floors. */
	private val steps = line.steps.filter { abs(it.rise) > WALKED_RISE }
	/** The floor the feet are on: the number of [steps] before it, [NO_FLOOR] away from all of them. */
	private var floor = NO_FLOOR
	private var ticks = 0L
	/** Ticks sneak stays up yet; the step runs until the body stands again. */
	private var release = 0
	private var stepping = false
	private var rising = false
	/** The keys stay down through the whole drop, not up for the moment in which the sneaking body leaves the edge. */
	private var pushes = true
	private var landing = VeinLine.Place(0.0, 0.0, 0.0)
	private var stepTicks = 0
	private var stepYaw = 0.0f
	/** Ticks with the keys down at a step without a landing behind it. */
	private var stepTries = 0
	/** Ticks in a row in which the way led into something harmful. */
	private var unsafeTicks = 0

	private var stuckTicks = 0
	private var lastX = Double.NaN
	private var lastZ = 0.0
	private var sideTicks = 0
	private var side = 0
	/** Tries at one place, and that place. */
	private var tries = 0
	private var triedAt = 0.0
	private var openAt = Long.MAX_VALUE

	/**
	 * One tick with the [body] as it is now and the block under (or next under) the crosshair, null without one. [hold] keeps
	 * the feet where they are (Titanium being dug), [settle] too, for a throw, and for a moment after it. [blind]: the ore in
	 * reach cannot be seen from here, so the feet go on as if there were none.
	 */
	fun tick(body: WalkSteering.Body, target: BlockPos?, hold: Boolean, settle: Boolean = false, blind: Boolean = false) {
		ticks++
		val known = !s.isNaN()
		s = line.along(body.x, body.z, if (isOff) Double.NaN else s)
		if (!known && pass.behind(s) > pass.ahead(s)) pass.turn()
		count()
		judge(body)
		jump = false
		sneak = true
		walks = false
		wayBehind = Float.NaN
		if (release > 0) {
			release--
			sneak = false
		}
		if (stepping) {
			// On the way over an edge, straight to the place behind it, until the body stands.
			stepTicks++
			if (body.onGround && !rising && abs(Mth.wrapDegrees(body.yaw - stepYaw)) > TURNED_LOOK) {
				// The look jumped away while the feet are still on the edge: sneaking holds them there, and they try again.
				stepping = false
				release = 0
				sneak = true
				return
			}
			if (body.onGround && release == 0 && stepTicks > STEP_START_TICKS || stepTicks > STEP_MAX_TICKS) {
				stepping = false
			} else {
				stride.hold()
				// Down, the keys stay as they were when the landing was tried out.
				walks = if (rising) stride.steer(body.yaw, landing.x - body.x, landing.z - body.z, exact = true) else pushes || !sneak || !body.onGround
				return
			}
		}
		if (isOff) {
			stride.rest(0)
			return
		}
		if (!body.onGround) {
			// Down a snow layer or so: the keys are up for the moment, the burst goes on.
			stride.hold()
			return
		}
		if (ticks >= openAt) {
			pass.open()
			openAt = Long.MAX_VALUE
		}
		if (ticks % TURN_CHECK_TICKS == 0L && pass.shouldTurn(s, standing = !stride.going)) {
			pass.turn()
			turns++
			stride.rest(stride.turnTicks())
		}
		val ore = inReach > 0 || pass.ahead(s) > 0
		if (settle) stride.rest(SETTLE_TICKS)
		val going = stride.tick(target?.let(::aheadOf) ?: Double.NaN, if (blind) 0 else inReach, behind, if (hold || !ore) 0.0 else pass.room(s))
		// Sneak first: the keys go down once the body crouches.
		if (!going || !body.sneaking) {
			lastX = Double.NaN
			stuckTicks = 0
			return
		}
		val step = nextStep(body)
		val way = way(body, step)
		walks = stride.steer(body.yaw, way.x, way.z, exact = step != null)
		if (!walks) {
			wayBehind = EtherwarpRays.yawOf(way.x, way.z)
			return
		}
		if (step == null) stepTries = 0 else if (takeStep(body, step)) return
		if (strays(body)) {
			// The best keys lead out of the corridor: others that go on, else the burst ends.
			walks = stride.reroute(body.yaw, way.x, way.z) { !strays(body) }
			if (!walks) {
				wayBehind = EtherwarpRays.yawOf(way.x, way.z)
				return
			}
		}
		if (!isSafe(body)) {
			walks = false
			if (++unsafeTicks >= STUCK_TICKS) giveUp()
			return
		}
		unsafeTicks = 0
		if (step != null && ++stepTries >= MAX_STEP_TRIES) giveUp() else watchProgress(body, way)
	}

	/** The nearest standing ore ahead on the pass that is not [hidden], for the eyes while none is in reach; null when there is none. */
	fun nextOre(hidden: (BlockPos) -> Boolean = { false }): BlockPos? {
		var next = -1
		var nearest = Double.MAX_VALUE
		if (!s.isNaN()) for (block in 0 until line.blocks) {
			if (!map.isAlive(block)) continue
			val ahead = pass.direction * (line.along(block) - s)
			// A block without a place on the line is NaN and never nearer.
			if (ahead < 0.0 || !(ahead < nearest) || hidden(BlockPos.of(map.position(block)))) continue
			nearest = ahead
			next = block
		}
		return if (next < 0) null else BlockPos.of(map.position(next))
	}

	/** The feet were elsewhere meanwhile (a walk, the player's own keys): the next tick finds their place on the line anew. */
	fun resume() {
		s = Double.NaN
		isOff = false
		offTicks = 0
		stepping = false
		release = 0
		stride.rest(0)
	}

	/** How far along the pass the vein's block at [pos] lies before the feet, NaN before the first tick. */
	fun aheadOf(pos: BlockPos): Double {
		var along = line.along(map.indexOf(pos.asLong()))
		if (along.isNaN()) along = line.along(pos.x + 0.5, pos.z + 0.5, s)
		return pass.direction * (along - s)
	}

	private fun count() {
		inReach = 0
		behind = 0
		line.forEachInReach(s) { block ->
			if (map.isAlive(block)) {
				inReach++
				if (pass.direction * (line.along(block) - s) < BEHIND) behind++
			}
		}
	}

	/** Which floor of the line the feet are on, and whether they are off the line: too far beside it, or on none of its floors around here. */
	private fun judge(body: WalkSteering.Body) {
		if (body.onGround) {
			floor = NO_FLOOR
			var nearest = MAX_FLOOR_AWAY
			for (at in 0..steps.size) {
				val from = if (at == 0) 0.0 else steps[at - 1].s
				val to = if (at == steps.size) line.length else steps[at].s
				val start = if (at == 0) line.feetY(0.0) else steps[at - 1].after.feetY
				val end = if (at == steps.size) line.feetY(line.length) else steps[at].before.feetY
				if (body.y < minOf(start, end) - SAME_FLOOR || body.y > maxOf(start, end) + SAME_FLOOR) continue
				val away = maxOf(from - s, s - to, 0.0)
				if (away >= nearest) continue
				nearest = away
				floor = at
			}
		}
		val beside = hypot(line.x(s) - body.x, line.z(s) - body.z)
		offTicks = if (beside > MAX_BESIDE || body.onGround && floor == NO_FLOOR) offTicks + 1 else 0
		isOff = offTicks >= OFF_TICKS
	}

	/**
	 * The step at the end of the feet's floor, once they are near it or beside the line behind it. A step up in a corner of the
	 * way stops the body earlier than the line says: also once its place is next to the body.
	 */
	private fun nextStep(body: WalkSteering.Body): VeinLine.Step? {
		if (floor == NO_FLOOR) return null
		val step = steps.getOrNull(if (pass.direction > 0) floor else floor - 1) ?: return null
		if (pass.direction * (step.s - s) < STEP_AHEAD) return step
		val place = to(step)
		return step.takeIf { place.feetY > body.y + body.stepHeight && hypot(place.x - body.x, place.z - body.z) < STEP_BESIDE }
	}

	private fun from(step: VeinLine.Step): VeinLine.Place = if (pass.direction > 0) step.before else step.after
	private fun to(step: VeinLine.Step): VeinLine.Place = if (pass.direction > 0) step.after else step.before

	/**
	 * Along the line, a little ahead, and back towards it from outside the corridor; at a [step] straight to the place behind
	 * it, from further away to the one before it; around a block the feet hang on.
	 */
	private fun way(body: WalkSteering.Body, step: VeinLine.Step?): VeinLine.Direction {
		var dx: Double
		var dz: Double
		if (step != null) {
			val near = hypot(to(step).x - body.x, to(step).z - body.z) < STEP_NEAR
			val goal = if (near) to(step) else from(step)
			dx = goal.x - body.x
			dz = goal.z - body.z
		} else {
			val tangent = line.tangentAt(s + pass.direction * LOOK_AHEAD)
			dx = tangent.x * pass.direction
			dz = tangent.z * pass.direction
			val besideX = line.x(s) - body.x
			val besideZ = line.z(s) - body.z
			if (hypot(besideX, besideZ) > CORRIDOR) {
				dx += besideX * CORRECTION
				dz += besideZ * CORRECTION
			}
		}
		if (sideTicks > 0) {
			sideTicks--
			val turnedX = dx - side * dz
			dz += side * dx
			dx = turnedX
		}
		return VeinLine.Direction(dx, dz)
	}

	/** Goes down or up the [step] when the look is calm and the body, let go or jumping now, lands behind it; true when it does, or stops for a moment before it. */
	private fun takeStep(body: WalkSteering.Body, step: VeinLine.Step): Boolean {
		val rise = to(step).feetY - body.y
		if (abs(rise) <= body.stepHeight || abs(body.yawSpeed) > CALM_LOOK) return false
		landing = to(step)
		rising = rise > 0
		val released = if (rising) 0 else 1
		var ticks: Int? = null
		for (held in if (rising) RISING else FALLING) {
			pushes = held
			ticks = (released..released * MAX_RELEASE).firstOrNull { lands(body, it) } ?: continue
			break
		}
		if (ticks == null) return false
		if (stride.breathe()) {
			walks = false
			return true
		}
		if (rising) {
			jump = true
		} else {
			release = ticks - 1
			sneak = false
		}
		stepping = true
		stepTicks = 0
		stepYaw = body.yaw
		stepTries = 0
		stepsTaken++
		return true
	}

	/**
	 * The body with the keys as they are comes to stand on the [landing], sneak let go for [released] ticks or jumping (0), also
	 * when the look turns a little otherwise, or when the first tick takes it a little further or less far: then it leaves the
	 * edge a tick earlier or later, and sneaking may or may not hold it there.
	 */
	private fun lands(body: WalkSteering.Body, released: Int): Boolean =
		LOOK_ERRORS.all { lands(body, released, it, 1.0) } && FIRST_PUSHES.all { lands(body, released, 0.0f, it) }

	private fun lands(body: WalkSteering.Body, released: Int, lookError: Float, firstPush: Double): Boolean {
		motion.place(body)
		var stood = 0
		for (tick in 0 until LAND_TICKS) {
			// The slow input still comes from the tick before, the hold at the edge from this one; the look goes on turning a little.
			val slow = tick == 0 || tick > released
			val yaw = body.yaw + (body.yawSpeed * SECONDS_PER_TICK * minOf(tick, TURNING_TICKS)).toFloat() + if (tick == 0) 0.0f else lookError
			// Once it stands behind the edge the feet go on by their own rules: here it only has to come to rest.
			val keys = stood == 0 && (pushes || tick < released || !motion.onGround)
			val input = if (keys) TravelKeys.keyInputScale(stride.forward, stride.left, slow, body.sneakSpeed) else 0.0
			val push = TravelKeys.keyPush(yaw, stride.forward, stride.left, if (tick == 0) input * firstPush else input)
			motion.tick(push[0], push[1], jump = released == 0 && tick == 0, yaw = yaw, sneak = tick >= released)
			if (harmed()) return false
			// The first tick on the ground may still carry it over the next edge.
			stood = if (motion.onGround && tick >= released && abs(motion.y - landing.feetY) < SAME_FLOOR) stood + 1 else 0
			if (stood == STANDING_TICKS) return hypot(landing.x - motion.x, landing.z - motion.z) < LANDING_REACH && beside(motion.x, motion.z) < MAX_STRAY
		}
		return false
	}

	/**
	 * With the keys of this tick, and up again from the next on, the sneaking body comes to rest without touching anything
	 * harmful or closed. Where it touches some already, only a way back towards the line is safe.
	 */
	private fun isSafe(body: WalkSteering.Body): Boolean {
		motion.place(body)
		val touching = harmed()
		pushOnce(body)
		if (touching) return hypot(line.x(s) - motion.x, line.z(s) - motion.z) < hypot(line.x(s) - body.x, line.z(s) - body.z)
		if (harmed()) return false
		repeat(COAST_TICKS) {
			motion.tick(0.0, 0.0, sneak = true)
			if (harmed()) return false
		}
		return true
	}

	/** With the keys of this tick the body comes to rest too far beside the line, and further than it is. */
	private fun strays(body: WalkSteering.Body): Boolean {
		motion.place(body)
		pushOnce(body)
		repeat(COAST_TICKS) { motion.tick(0.0, 0.0, sneak = true) }
		val beside = beside(motion.x, motion.z)
		return beside > MAX_STRAY && beside > beside(body.x, body.z)
	}

	/** A sneaking tick of [motion] with the stride's keys. */
	private fun pushOnce(body: WalkSteering.Body) {
		val push = TravelKeys.keyPush(body.yaw, stride.forward, stride.left, TravelKeys.keyInputScale(stride.forward, stride.left, true, body.sneakSpeed))
		motion.tick(push[0], push[1], sneak = true)
	}

	/** How far [x], [z] is from the line around the feet. */
	private fun beside(x: Double, z: Double): Double {
		val along = line.along(x, z, s)
		return hypot(line.x(along) - x, line.z(along) - z)
	}

	/** The body of [motion] is in or on something harmful, or in a closed cell. */
	private fun harmed(): Boolean {
		for (corner in 0 until 4) {
			val x = floor(motion.x + if (corner and 1 == 0) -HARM_WIDTH else HARM_WIDTH).toInt()
			val z = floor(motion.z + if (corner and 2 == 0) -HARM_WIDTH else HARM_WIDTH).toInt()
			for (y in floor(motion.y - UNDERFOOT).toInt()..floor(motion.y + BODY_HEIGHT).toInt()) {
				if (ground.flags(x, y, z) and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) return true
			}
		}
		return false
	}

	/** Keys down without getting on along the [way], sliding along a wall is none: around it to one side, then the other, then the pass ends here. */
	private fun watchProgress(body: WalkSteering.Body, way: VeinLine.Direction) {
		if (lastX.isNaN() || (body.x - lastX) * way.x + (body.z - lastZ) * way.z > STILL * hypot(way.x, way.z)) {
			lastX = body.x
			lastZ = body.z
			stuckTicks = 0
			return
		}
		if (++stuckTicks < STUCK_TICKS) return
		stuckTicks = 0
		if (abs(triedAt - s) > SAME_PLACE) tries = 0
		triedAt = s
		if (tries++ < 2) {
			side = if (tries == 1) (if (random.nextBoolean()) 1 else -1) else -side
			sideTicks = MIN_SIDE_TICKS + random.nextInt(MAX_SIDE_TICKS - MIN_SIDE_TICKS + 1)
			sidesteps++
			return
		}
		giveUp()
	}

	/** The pass ends here for a while and turns. */
	private fun giveUp() {
		tries = 0
		stepTries = 0
		unsafeTicks = 0
		givenUp++
		pass.endBefore(s)
		openAt = ticks + OPEN_AGAIN_TICKS
		stride.rest(stride.turnTicks())
		walks = false
	}

	private companion object {
		/** Ore in reach this far ahead (blocks) or less is behind once the feet go on. */
		const val BEHIND = 0.2
		const val TURN_CHECK_TICKS = 5L
		/** A burst comes this long after a throw at the earliest. */
		const val SETTLE_TICKS = 3
		/** The way is read this far ahead, so a bend is taken early. */
		const val LOOK_AHEAD = 0.5
		/** No correction within this far beside the line; outside, this many times the way back is added. */
		const val CORRIDOR = 0.5
		const val CORRECTION = 2.0

		/** No keys and no step take the body further beside the line than this. */
		const val MAX_STRAY = 0.8
		const val MAX_BESIDE = 2.5
		const val OFF_TICKS = 10

		const val NO_FLOOR = -1
		/** A floor of the line counts for the feet when it ends no further along the line than this. */
		const val MAX_FLOOR_AWAY = 4.0
		const val SAME_FLOOR = 0.35
		/** Vanilla's step height, which a sneak keeps: a rise or drop of this is just walked. */
		const val WALKED_RISE = 0.61

		/** A step begins this far before it; within [STEP_NEAR] of the place behind it the way leads straight there. */
		const val STEP_AHEAD = 0.9
		const val STEP_NEAR = 1.7
		/** A step up is taken from this far off its place, wherever that is along the line. */
		const val STEP_BESIDE = 1.2
		const val MAX_STEP_TRIES = 40
		const val MAX_RELEASE = 2
		/** [pushes] in the order it is tried: a drop flies less far without the push at the edge. */
		val RISING = booleanArrayOf(true)
		val FALLING = booleanArrayOf(true, false)
		const val LAND_TICKS = 20
		const val STANDING_TICKS = 7
		const val LANDING_REACH = 1.3
		/** The look may turn this many degrees otherwise on the way over an edge. */
		val LOOK_ERRORS = floatArrayOf(0.0f, 20.0f, -20.0f)
		/** The first tick on the way over an edge may push this share of what is expected: 0.03 blocks more or less. */
		val FIRST_PUSHES = doubleArrayOf(1.25, 0.75)
		const val TURNING_TICKS = 3
		/** No step begins while the look turns faster than this (degrees per second), and one is called off once it turned this far on the edge. */
		const val CALM_LOOK = 240.0
		const val TURNED_LOOK = 30.0f
		const val SECONDS_PER_TICK = 0.05
		const val STEP_START_TICKS = 2
		const val STEP_MAX_TICKS = 24

		/** A sneaking body has come to rest this many ticks after the keys went up, on ice nearly. */
		const val COAST_TICKS = 8
		/** Half the body and a little more, its height, and what counts as under its feet. */
		const val HARM_WIDTH = 0.4
		const val BODY_HEIGHT = 1.5
		const val UNDERFOOT = 0.1

		const val STILL = 0.12
		const val STUCK_TICKS = 6
		const val SAME_PLACE = 0.5
		const val MIN_SIDE_TICKS = 6
		const val MAX_SIDE_TICKS = 10
		/** A stretch of the line that was given up is tried again after this. */
		const val OPEN_AGAIN_TICKS = 400L
	}
}

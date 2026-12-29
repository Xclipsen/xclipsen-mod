package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.hypot

/**
 * How a run takes a bend, a step behind a drop or a corner of stairs down (pure, unit-tested): before the keys go down it runs
 * the next [LOOK] ticks ahead, and a flight it is in then down to its landing, with the body itself ([WalkMotion]), the
 * steering of the walk (a second [WalkFollower] and the keys of [WalkSteering.head]) and a camera that turns after the way.
 * Where that run bumps into something, is lifted onto something beside the way, drops off it or lands beside it, a player lets
 * go of W for a moment or takes the bend wider; so does this: no keys for up to [MOST_FREE] ticks, or one key direction to a
 * side for up to [MOST_ASIDE]. What gets furthest along the way counts, bumps, drops and landings beside it taken off, when it
 * is worth [GAIN] and the next tick would be too late for it. Never backwards and never a stop. Beside something harmful the keys
 * of that run go up where the walk's do ([WalkSteering.holds]), so a rim it would have to brake at is slowed down for before the bend. In the
 * same way it finds the tick to take off in for a jump of the way ([leap]), and whether a slow run gets on faster in sprint jumps
 * ([jumps]).
 */
internal class WalkPace(cells: WarpCells, val way: WalkFollower) {
	private val seen = Seen(cells)
	private val ghost = way.copy(seen)
	private val keys = WalkSteering(seen)
	private val sim = WalkMotion(seen)
	private val body = WalkSteering.Body()
	/** For each cell of the way whether something harmful lies beside it, as far as it was looked at. */
	private val harms = ByteArray(way.path.cells.size)
	private var yaw = 0.0
	private var yawSpeed = 0.0
	/** How far the last [run] got, bumps and drops taken off, and the tick of its first one ([LOOK]: none). */
	private var worth = 0.0
	private var trouble = LOOK
	/** The way jumps or gets into water within the last [run]: both need the speed and the line it has, and [sim] knows no water. */
	private var leaves = false
	/** How far beside the way its first flight landed. */
	private var landing = Double.MAX_VALUE

	/** The side to turn the keys of [walk] to for this tick (degrees, 0: straight on), [LET_GO] for none of them. */
	fun turn(from: WalkSteering.Body, walk: WalkSteering): Float {
		val pace = from.physics.runSpeed
		if (!from.onGround || hypot(from.vx, from.vz) < MIN_SPEED * pace * KEEP) return 0.0f
		seen.forget()
		run(from, walk, 0.0f, 0, 0, looks = true)
		if (trouble > NEAR || leaves) return 0.0f
		var best = 0.0f
		var most = worth + GAIN * pace
		var ticks = 0
		for (count in 1..MOST_FREE) {
			run(from, walk, LET_GO, count, 0, beat = most + FREE * pace)
			if (worth - FREE * pace <= most) continue
			best = LET_GO
			most = worth - FREE * pace
			ticks = count
		}
		for (count in 1..MOST_ASIDE) for (side in SIDES) {
			run(from, walk, side, count, 0, beat = most + ASIDE * pace)
			if (worth - ASIDE * pace <= most) continue
			best = side
			most = worth - ASIDE * pace
			ticks = count
		}
		if (ticks == 0) return 0.0f
		val soon = most + (if (best.isNaN()) FREE else ASIDE) * pace - LATER * pace
		run(from, walk, best, ticks, 1, beat = soon)
		return if (worth >= soon) 0.0f else best
	}

	/**
	 * How the run of [walk] takes off right now for the next jump of the way, so that it is over the edge of the block before it gets
	 * there: 0 with the keys along the way, [LET_GO] without any where the block is too near for them; null: not now.
	 */
	fun leap(from: WalkSteering.Body, walk: WalkSteering): Float? {
		val pace = from.physics.runSpeed
		if (!from.onGround || hypot(from.vx, from.vz) < MIN_SPEED * pace * KEEP) return null
		seen.forget()
		run(from, walk, 0.0f, 0, 0)
		if (!leaves) return null
		var most = worth + GAIN * pace
		var best: Float? = null
		for (keys in LEAPS) {
			run(from, walk, keys, 1, 0, leap = 0)
			if (landing > LEAP_LANDING || worth <= most) continue
			most = worth
			best = keys
		}
		if (best == null) return null
		for (keys in LEAPS) {
			run(from, walk, keys, 1, 1, leap = 1)
			if (worth >= most - LATER * pace) return null
		}
		return best
	}

	/**
	 * The run of [walk] gets on faster in [count] sprint jumps from here ([WalkPhysics.sprintJumps]): it flies all of them ahead. Each one has
	 * to come down on the way, about on the same height, past nothing it touches, and only on ways with room for that and nothing harmful
	 * around, so the feet land well too when the keys go up in the air.
	 */
	fun jumps(from: WalkSteering.Body, walk: WalkSteering, count: Int): Boolean {
		val row = from.physics.sprintJumps ?: return false
		val blocks = count * row.length + AFTER_JUMPS
		if (!way.roomToJump(blocks)) return false
		seen.forget()
		var steer = begin(from, walk)
		val start = steer.progress
		if (harmAhead(start, start + blocks)) return false
		var ticks = 0
		repeat(count) {
			val level = sim.y
			val took = ticks
			do {
				look(head(steer, 0.0f))
				if (ticks == took && !keys.isStraight(steer, body)) return false
				push(jump = ticks == took)
				steer = ghost.update(sim.x, sim.y, sim.z, sim.vx, sim.vz, sim.onGround, sim.friction)
				if (sim.collided || steer.water > 0.0 || steer.brake || steer.arrived || ++ticks > took + LOOK + FLIGHT) return false
			} while (!sim.onGround)
			if (ticks - took < KEY_DELAY || steer.offPath > (if (took == 0) LEAP_LANDING else ROW_LANDING) || abs(sim.y - level) > WalkCells.SLOPE_STEP + RISE || sim.friction > WalkFollower.NORMAL_FRICTION + 0.01) return false
		}
		return steer.progress - start >= ticks * from.physics.runSpeed * WalkPhysics.JUMP_GAIN
	}

	/** Runs ahead from [from] with the keys turned by [turn] for [count] ticks after [delay] of them, and along the way before and after; in tick [leap] it jumps. It gives up once it cannot [beat] a run before it any more, one that only [looks] for trouble once there is none in time. */
	private fun run(
		from: WalkSteering.Body, walk: WalkSteering, turn: Float, count: Int, delay: Int, leap: Int = -1,
		beat: Double = Double.NEGATIVE_INFINITY, looks: Boolean = false,
	) {
		trouble = LOOK
		leaves = false
		landing = Double.MAX_VALUE
		val pace = from.physics.runSpeed
		val path = way.path
		var lost = 0.0
		var steer = begin(from, walk)
		val start = steer.progress
		val harm = harmAhead(start, start + LOOK * pace + HARM_BESIDE)
		worth = worth(steer, start)
		// Only the last tick's keys are known to have missed the way.
		steer.held = false
		var edge = 0
		var drops = false
		var leapt = false
		// Without the keys it only gets there later, so it looks as far along the way as with them.
		val until = if (harm && turn.isNaN()) LOOK + count else LOOK
		for (tick in 0 until until + FLIGHT) {
			// Off a planned drop the walk steers to its landing itself ([WalkSteering]).
			if (path.segmentKind(steer.segment) == WalkCells.DROP) drops = true else if (sim.onGround) drops = false
			if (steer.arrived || (tick >= until && (sim.onGround || drops))) break
			if (path.segmentKind(steer.segment) == WalkCells.JUMP || steer.water > 0.0) leaves = true
			if (looks && (leaves || tick > NEAR && trouble > NEAR && sim.onGround)) return
			val turned = tick >= delay && tick < delay + count
			val aim = head(steer, if (turned) turn else 0.0f)
			val held = harm && tick < until && sim.onGround && !drops && !steer.jump && tick != leap && !keys.holds(steer, body)
			look(aim)
			val fast = hypot(sim.vx, sim.vz) / KEEP
			val x = sim.x
			val y = sim.y
			val z = sim.z
			val flew = !sim.onGround
			if (!flew) edge = tick
			// Where the steering lets go of the keys they are up here too (for a planned drop it brakes itself); turned ones that lead off
			// the ground it does not take at all.
			if (held) {
				if (turned) {
					worth = Double.NEGATIVE_INFINITY
					return
				}
				if (ghost.wetAhead) leaves = true
				keys.takeOver(0)
				trouble = minOf(trouble, tick)
			}
			val jump = sim.onGround && (steer.jump || tick == leap)
			// Up in a jump is on the way.
			if (sim.onGround) leapt = jump
			push(jump)
			val moved = hypot(sim.x - x, sim.z - z)
			val back = (steer.progress - BESIDE).coerceAtLeast(0.0)
			val on = minOf(path.length, steer.progress + moved + BESIDE)
			val falls = sim.y < path.lowestGround(back, on) - WalkCells.STEP_HEIGHT
			val wet = falls && ghost.throughWater(sim.x, sim.y, sim.z)
			if (wet) leaves = true
			val price = when {
				// From there on only the landing counts.
				tick >= until -> 0.0
				falls && !wet -> DROP
				(sim.onGround || !leapt && sim.y > y + RISE) && sim.y > path.highestGround(back, on) + RISE -> LIFT
				sim.collided && sim.y < y + RISE && fast > MIN_SPEED * pace && minOf(moved, hypot(sim.vx, sim.vz) / KEEP) < SLOWED * fast -> BUMP
				else -> 0.0
			}
			if (price > 0.0) {
				lost += price * pace
				if (trouble == LOOK) trouble = tick
			}
			steer = ghost.update(sim.x, sim.y, sim.z, sim.vx, sim.vz, sim.onGround, sim.friction)
			// The flight is decided at the edge it began at.
			if (flew && sim.onGround) {
				if (landing == Double.MAX_VALUE) landing = steer.offPath
				if (!drops && steer.offPath > LANDING) {
					lost += WIDE * pace
					trouble = minOf(trouble, edge)
				}
			}
			if (tick < LOOK) worth = worth(steer, start)
			if (price == DROP) break
			val best = if (tick < LOOK - 1) steer.progress - start + (LOOK - 1 - tick + KEEP * SLIDE + CUT) * pace else worth
			if (best - lost < beat) {
				worth = Double.NEGATIVE_INFINITY
				return
			}
		}
		worth -= lost
	}

	/** [sim], [ghost], [keys] and the camera are where [from] and [walk] are now. */
	private fun begin(from: WalkSteering.Body, walk: WalkSteering): WalkFollower.Steer {
		ghost.resume(way)
		keys.resume(walk)
		sim.place(from)
		sim.sprinting = from.sprinting
		sim.fallen = from.fallen
		body.stepHeight = from.stepHeight
		body.physics = from.physics
		yaw = from.yaw.toDouble()
		yawSpeed = from.yawSpeed
		return ghost.update(sim.x, sim.y, sim.z, sim.vx, sim.vz, sim.onGround, sim.friction)
	}

	/** The [keys] of [sim] for its next tick along [steer], turned by [turn]; returns where its camera turns to. */
	private fun head(steer: WalkFollower.Steer, turn: Float): Float {
		val aim = EtherwarpRays.yawOf(steer.lookX - sim.x, steer.lookZ - sim.z)
		body.x = sim.x
		body.y = sim.y
		body.z = sim.z
		body.vx = sim.vx
		body.vy = sim.vy
		body.vz = sim.vz
		body.onGround = sim.onGround
		body.fallen = sim.fallen
		body.sprinting = sim.sprinting
		body.stopsSprint = sim.stopsSprint
		body.friction = sim.friction
		body.yaw = yaw.toFloat()
		body.yawSpeed = yawSpeed
		body.targetYaw = aim
		keys.head(steer, body, turn)
		return aim
	}

	/** One tick of [sim] with its [keys]. */
	private fun push(jump: Boolean) {
		val push = TravelKeys.keyPush(yaw.toFloat(), keys.forward, keys.left, TravelKeys.keyInputScale(keys.forward, keys.left, sneaking = false, 1.0))
		sim.sprinting = keys.forward > 0 && !sim.stopsSprint && (keys.sprint || sim.sprinting)
		sim.tick(push[0], push[1], jump, yaw.toFloat())
	}

	private fun harmAhead(from: Double, to: Double): Boolean = (way.path.cellAt(from)..way.path.cellAt(to)).any {
		if (harms[it] == UNSEEN) harms[it] = if (harmBeside(way.path.cells[it])) HARM else HARMLESS
		harms[it] == HARM
	}

	/** Not only right beside it: at speed the body gets this far off the way. */
	private fun harmBeside(cell: Long): Boolean {
		for (dx in -HARM_BESIDE..HARM_BESIDE) for (dz in -HARM_BESIDE..HARM_BESIDE) for (dy in -HARM_BESIDE..1) {
			if (seen.flags(BlockPos.getX(cell) + dx, BlockPos.getY(cell) + dy, BlockPos.getZ(cell) + dz) and WarpBlocks.HARMFUL != 0) return true
		}
		return false
	}

	private fun worth(steer: WalkFollower.Steer, start: Double) = steer.progress - start - steer.offPath * OFF + hypot(sim.vx, sim.vz) * SLIDE

	/** One tick of the camera towards [aim]. */
	private fun look(aim: Float) {
		repeat(TURNS) {
			yawSpeed += (STIFFNESS * STIFFNESS * Mth.wrapDegrees(aim - yaw) - 2.0 * STIFFNESS * yawSpeed) * TURN_SECONDS
			yaw += yawSpeed * TURN_SECONDS
		}
	}

	/** The blocks around the body, each one read once for all runs of a tick, and where feet stand on them. */
	private class Seen(private val cells: WarpCells) : WalkCells.Remembered {
		private val keys = LongArray(SIZE * SIZE * SIZE)
		private val infos = arrayOfNulls<WarpBlockInfo>(keys.size)
		private val floors = DoubleArray(keys.size)

		fun forget() = keys.fill(NOTHING)

		override fun info(x: Int, y: Int, z: Int): WarpBlockInfo {
			val key = BlockPos.asLong(x, y, z)
			val at = slot(x, y, z)
			if (keys[at] == key) infos[at]?.let { return it }
			return cells.info(x, y, z).also {
				keys[at] = key
				infos[at] = it
				floors[at] = UNSEEN
			}
		}

		override fun standing(x: Int, y: Int, z: Int): Double {
			val at = slot(x, y, z)
			if (keys[at] != BlockPos.asLong(x, y, z)) info(x, y, z)
			if (floors[at] == UNSEEN) floors[at] = WalkCells.standing(this, x, y, z)
			return floors[at]
		}

		private fun slot(x: Int, y: Int, z: Int): Int = ((x and SIZE - 1) * SIZE + (y and SIZE - 1)) * SIZE + (z and SIZE - 1)

		private companion object {
			const val SIZE = 16
			const val NOTHING = Long.MIN_VALUE
			const val UNSEEN = Double.NEGATIVE_INFINITY
		}
	}

	companion object {
		val LET_GO = Float.NaN
		private val SIDES = floatArrayOf(45.0f, -45.0f)
		private val LEAPS = floatArrayOf(0.0f, LET_GO)

		/** Ticks looked ahead, and up to which of them the first trouble has to come. */
		private const val LOOK = 8
		private const val NEAR = 6
		/** A flight is followed down to its landing, for so many ticks more. */
		private const val FLIGHT = 24
		private const val HARM_BESIDE = 3
		private const val UNSEEN: Byte = 0
		private const val HARMLESS: Byte = 1
		private const val HARM: Byte = 2
		private const val MOST_FREE = 3
		private const val MOST_ASIDE = 2
		/** Slower than this (share of the run speed) nothing is worth a detour. */
		private const val MIN_SPEED = 0.2
		/** The share of a tick's way kept as motion on normal ground, and how much further that slides (blocks per block/tick). */
		private const val KEEP = 0.546
		private const val SLIDE = 2.2

		/** What it costs in ticks of the run: a bump that leaves less than [SLOWED] of the speed, a step up beside the way, a drop off it. */
		private const val BUMP = 1.0
		private const val LIFT = 1.0
		private const val DROP = 4.0
		/** A flight that lands further than [LANDING] beside the way (blocks): it goes on along the way only by luck, or not at all. */
		private const val WIDE = 4.0
		private const val LANDING = WalkFollower.OFF_PATH - 0.3
		/** A jump taken early has to land this close to the way. */
		private const val LEAP_LANDING = 0.45
		/** The [jumps] after the next one closer: the further ahead, the less it is flown as it was looked at. */
		private const val ROW_LANDING = 0.35
		private const val SLOWED = 0.92
		/** Blocks of the way behind the last of the [jumps] that have to be as good as those before, for the slide. */
		private const val AFTER_JUMPS = 2.0
		/** A jump key held down jumps again only after so many ticks (vanilla): under a low ceiling the body is down before that, and nobody hammers the key there. */
		private const val KEY_DELAY = 10
		/** What a turn has to bring, letting go more than that, and what may be lost by waiting for the next tick (ticks of the run). */
		private const val GAIN = 0.3
		private const val FREE = 0.5
		private const val ASIDE = 0.2
		private const val LATER = 0.2
		/** What a corner cut short may bring on top of the run. */
		private const val CUT = 1.0
		/** Share of the distance from the way that counts against a run. */
		private const val OFF = 0.3
		/** Blocks before and after the body whose ground counts as the way under it, and what is no step. */
		private const val BESIDE = 1.0
		private const val RISE = 0.1

		/** A spring about as quick as the camera's (1/s), and its steps within a tick. */
		private const val STIFFNESS = 12.0
		private const val TURNS = 4
		private const val TURN_SECONDS = 0.05 / TURNS
	}
}

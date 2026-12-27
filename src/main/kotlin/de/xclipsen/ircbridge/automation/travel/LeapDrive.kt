package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The keys and the camera over one [WalkLeap.Leap] (pure, unit-tested on the game's own blocks), a [tick] at a time from the
 * run up to it until the feet stand on the other side:
 *
 * - [Phase.TURN]: the camera onto the landing, the feet stand. It begins while they still run up to the start ([aim]), and they go on
 *   as soon as the flight from here is good with the camera as it is; left out when the walk already runs that way;
 * - [Phase.RUN]: W and sprint along the leap. Every tick is flown ahead ([LeapFlight]): jumped off now, or after so many more
 *   ticks of a run that touches nothing harmful. It jumps on the tick that comes down nearest to the middle of the landing. Without
 *   a good one it stops, held at the edge by sneak, goes back to the start once, down a step where that lies lower, and tries it
 *   from a stand;
 * - [Phase.AIR]: the key towards where the flight would miss ([AirKeys]): mostly W until it is far enough.
 *
 * A body that comes down elsewhere, or finds no tick to jump off, is [Phase.FAILED]: the caller plans again, without this leap.
 */
internal class LeapDrive(private val cells: WarpCells, private val leap: WalkLeap.Leap, private val physics: WalkPhysics, random: Random = Random()) : MoveDrive {
	enum class Phase { TURN, RUN, AIR, DONE, FAILED }

	var phase = Phase.TURN
		private set

	override var forward = 0
		private set
	override var left = 0
		private set
	override var sprint = false
		private set
	override var jump = false
		private set
	override var sneak = false
		private set
	override var yaw = leap.yaw
		private set
	override var pitch = 0.0f
		private set
	override val isDone get() = phase == Phase.DONE
	override val hasFailed get() = phase == Phase.FAILED
	override var failure = ""
		private set

	private val flight = LeapFlight(cells, physics)
	private val keys = AirKeys()
	private val startX = BlockPos.getX(leap.from) + 0.5
	private val startZ = BlockPos.getZ(leap.from) + 0.5
	private val startFeet = WalkCells.feetY(cells, leap.from)
	private val endFeet = WalkCells.feetY(cells, leap.to)
	private val lookHeight = LOOK_HEIGHT + random.nextDouble() * LOOK_HEIGHTS
	private var ticks = 0
	private var airTicks = 0
	private var phaseTicks = 0
	/** It could not jump off out of the run: back to the start, and from a stand. */
	private var again = false
	private var stands = false
	/** From where it stood no tick was good: one more sneaking step to the middle of the start, and whether that is done. */
	private var closer = false
	private var stepped = false
	private var sprints = true
	/** The tick [bestWait] found is good for a body a little further back or aside as well ([holdsFor]). */
	private var isSure = false
	/** In the last tick this one was the good one. */
	private var isDue = false
	/** The step height in force now: without the Autostep talisman's for a few ticks after a sneak. */
	var stepHeight: Double
		get() = flight.stepHeight
		set(value) {
			flight.stepHeight = value
		}
	/** The last move ran into something: a sprint neither goes on nor begins in the next tick. */
	var isBlocked: Boolean
		get() = flight.isBlocked
		set(value) {
			flight.isBlocked = value
		}
	/** The camera's yaw in the tick before, and how far it came since. */
	private var lastYaw = Float.NaN
	private var swing = 0.0f
	/** On the way back: how far off the start the feet were in the last tick, and for how many ticks sneak has held them against the keys. */
	private var lastOff = 0.0
	private var held = 0
	/** Sneak was held in the last tick: only then keys read as a sneaking step. */
	private var crouched = false
	/** On the walk up to it the feet only slide on: nothing holds the camera to where they go any more. */
	private var slides = false
	/** It has the camera already. */
	var isAimed = false
		private set

	override fun press(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, onGround: Boolean, friction: Double) {
		tick(x, y, z, vx, vy, vz, bodyYaw, onGround, friction)
	}

	fun tick(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, onGround: Boolean, friction: Double): Phase {
		forward = 0
		left = 0
		sprint = false
		jump = false
		sneak = false
		if (phase == Phase.DONE || phase == Phase.FAILED) return phase
		phaseTicks++
		if (++ticks > MAX_TICKS) return fail("it takes too long")
		look(x, y, z)
		when (phase) {
			Phase.TURN -> {
				follow(bodyYaw)
				turn(x, y, z, vx, vy, vz, bodyYaw, onGround, friction)
			}
			Phase.RUN -> run(x, y, z, vx, vy, vz, bodyYaw, onGround, friction)
			Phase.AIR -> air(x, y, z, vx, vy, vz, bodyYaw, onGround, friction)
			else -> Unit
		}
		if (sneak && !crouched) {
			forward = 0
			left = 0
		}
		crouched = sneak
		return phase
	}

	/** The feet stand on the leap's last cell, or right beside it at its height. */
	private fun isThere(x: Double, y: Double, z: Double): Boolean = abs(y - endFeet) < WalkCells.STEP_HEIGHT && hypot(leap.toX - x, leap.toZ - z) < LANDED

	/** ([x], [z]) is where it starts: feet that head for that have no corner left before it. */
	fun startsAt(x: Double, z: Double): Boolean = hypot(startX - x, startZ - z) < AT_START

	/**
	 * The camera of a body at ([x], [y], [z]) that still walks up to the start: on the landing, but no further aside from where the
	 * feet go ([heading]) than a run looks, until they only slide on ([brakes]).
	 */
	fun aim(x: Double, y: Double, z: Double, heading: Float, brakes: Boolean) {
		isAimed = true
		if (brakes) slides = true
		look(x, y, z)
		if (!slides) yaw = heading + Mth.wrapDegrees(yaw - heading).coerceIn(-WalkFollower.LOOK_ASIDE, WalkFollower.LOOK_ASIDE)
	}

	/** The line from the feet to the landing, and that place itself from the eyes: a little over the floor. */
	private fun look(x: Double, y: Double, z: Double) {
		yaw = leap.look(x, z, phase == Phase.AIR, yaw)
		if (phase != Phase.AIR) {
			val across = hypot(leap.toX - x, leap.toZ - z).coerceAtLeast(WalkLeap.MIN_LOOK)
			pitch = Math.toDegrees(-kotlin.math.atan2(endFeet + lookHeight - y - WalkCells.EYE_HEIGHT, across)).toFloat().coerceIn(-MAX_PITCH, MAX_PITCH)
		}
	}

	/**
	 * A body still on the walk to the start can jump off from the run it is in, so the walk need not end there first: it runs
	 * along the leap, on its line, with the camera nearly there, and some tick from now is good. Then [tick] goes on from there.
	 */
	fun joins(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, onGround: Boolean, friction: Double): Boolean {
		follow(bodyYaw)
		return joinsNow(x, y, z, vx, vy, vz, bodyYaw, onGround, friction)
	}

	private fun follow(bodyYaw: Float) {
		swing = if (lastYaw.isNaN()) 0.0f else Mth.wrapDegrees(bodyYaw - lastYaw)
		lastYaw = bodyYaw
	}

	private fun joinsNow(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, onGround: Boolean, friction: Double): Boolean {
		if (!onGround || phase != Phase.TURN || abs(y - startFeet) > WalkCells.STEP_HEIGHT) return false
		val length = hypot(leap.dx.toDouble(), leap.dz.toDouble())
		val speed = hypot(vx, vz)
		if ((vx * leap.dx + vz * leap.dz) / length < maxOf(RUNNING, speed * STRAIGHT)) return false
		if (abs((x - startX) * leap.dz - (z - startZ) * leap.dx) / length > BESIDE) return false
		look(x, y, z)
		if (abs(Mth.wrapDegrees(yaw - bodyYaw)) > RUNNING_OFF || !isSureFrom(x, y, z, vx, vy, vz, bodyYaw, friction)) return false
		begin(Phase.RUN)
		return true
	}

	private fun turn(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, onGround: Boolean, friction: Double) {
		val off = abs(Mth.wrapDegrees(yaw - bodyYaw))
		if (onGround && (off <= MAX_OFF || off <= RUNNING_OFF && isSureFrom(x, y, z, vx, vy, vz, bodyYaw, friction)) || joinsNow(x, y, z, vx, vy, vz, bodyYaw, onGround, friction)) {
			begin(Phase.RUN)
			return run(x, y, z, vx, vy, vz, bodyYaw, onGround, friction)
		}
		if (phaseTicks > TURN_TICKS) {
			fail("the camera does not get there")
			return
		}
		stay(x, y, z, vx, vz)
	}

	private fun run(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, onGround: Boolean, friction: Double) {
		if (!onGround) {
			if (y < startFeet - WalkCells.STEP_HEIGHT) fail("off the edge")
			return
		}
		if (again) return back(x, y, z, vx, vz, bodyYaw)
		val best = bestWait(x, y, z, vx, vy, vz, bodyYaw, friction)
		// Over the edge already nothing stops the feet: the jump that was good a tick ago is nearer to one than the fall.
		val isLast = best < 0 && isDue && !WalkEdges.supported(cells, x, y, z)
		isDue = best == 1
		if (best < 0 && !isLast) {
			if (stands) {
				// From a stand in the middle of the start as well no tick is good.
				if (closer || hypot(startX - x, startZ - z) < NEAR_START) {
					fail("no place to jump off")
					return
				}
				closer = true
				stepped = false
				stands = false
			}
			again = true
			return back(x, y, z, vx, vz, bodyYaw)
		}
		forward = 1
		sprint = sprints
		if (best > 0) return
		jump = true
		begin(Phase.AIR)
	}

	/** Good from here while the camera still turns. One that swings away from the landing goes on that way for a tick or two, and nobody flies that ahead. */
	private fun isSureFrom(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, friction: Double): Boolean =
		(swing * Mth.wrapDegrees(yaw - bodyYaw) >= 0.0f || abs(swing) < MAX_OFF) && bestWait(x, y, z, vx, vy, vz, bodyYaw, friction) >= 0 && isSure

	/**
	 * Ticks to run on until the jump that comes down nearest to the middle of the landing, by sprint or (begun from a stand) without;
	 * -1 without a good one. One that only just clears an edge on its way is taken when there is no other.
	 */
	private fun bestWait(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, friction: Double): Int {
		var best = -1
		var nearest = Double.MAX_VALUE
		// A run begun without sprint is looked at without it until the jump.
		for (sprint in if (hypot(vx, vz) < STILL) LeapFlight.SPRINTS else booleanArrayOf(sprints)) {
			for (wait in 0..LeapFlight.MAX_WAIT) {
				if (wait * WAIT_PRICE >= nearest) break
				var off = 0.0
				var runs = true
				var good = true
				// While the camera turns nobody knows how far it is in every tick: the leap has to do with a slow turn and a quick one.
				for (turns in if (abs(Mth.wrapDegrees(yaw - bodyYaw)) <= MAX_OFF) STEADY else TURNING) {
					flight.begin(x, y, z, vx, vy, vz, friction, bodyYaw, yaw, turns)
					runs = flight.runs(leap, wait, sprint)
					good = runs && flight.lands(leap, sprint)
					if (!good) break
					off = maxOf(off, flight.miss)
				}
				if (!runs) break
				// A little off the middle is as good: sooner off, not to the edge every time.
				var miss = off + wait * WAIT_PRICE
				if (!good || miss >= nearest) continue
				val sure = holdsFor(wait, sprint, x, y, z, vx, vy, vz, bodyYaw, friction)
				if (!sure) miss += UNSURE
				if (miss >= nearest) continue
				nearest = miss
				best = wait
				isSure = sure
				sprints = sprint
			}
			if (best >= 0 && isSure) break
		}
		return best
	}

	/** The jump after [wait] ticks also gets a body there that is [SPREAD] further back or to either side: it never moves quite as it is flown ahead. */
	private fun holdsFor(wait: Int, sprint: Boolean, x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, friction: Double): Boolean {
		val share = SPREAD / hypot(leap.toX - x, leap.toZ - z).coerceAtLeast(SPREAD)
		val dx = (leap.toX - x) * share
		val dz = (leap.toZ - z) * share
		for (side in -1..1) {
			val atX = if (side == 0) x - dx else x - dz * side
			val atZ = if (side == 0) z - dz else z + dx * side
			// Nothing stands in a wall.
			if (!Transmission.noCollision(cells, atX, y, atZ)) continue
			flight.begin(atX, y, atZ, vx, vy, vz, friction, bodyYaw, yaw)
			if (!flight.runs(leap, wait, sprint) || !flight.lands(leap, sprint)) return false
		}
		return true
	}

	/** Stops, held at the edge, and back to where the leap begins; there it looks at it again from a stand. */
	private fun back(x: Double, y: Double, z: Double, vx: Double, vz: Double, bodyYaw: Float) {
		val dx = startX - x
		val dz = startZ - z
		val off = hypot(dx, dz)
		val speed = hypot(vx, vz)
		// An edge takes the step from the body, not its speed; along it the feet may creep on.
		val towards = (vx * dx + vz * dz) / off
		held = if (crouched && towards >= 0.0 && lastOff - off < maxOf(towards * HELD_SHARE, HELD_BLOCKS)) held + 1 else 0
		lastOff = off
		if (phaseTicks > BACK_TICKS) {
			fail("not back to the start")
			return
		}
		val isBack = off < AT_START && (!closer || stepped)
		if (isBack && speed < STILL) {
			if (crouched || stepHeight < physics.stepHeight || abs(Mth.wrapDegrees(yaw - bodyYaw)) > MAX_OFF) return
			again = false
			stands = true
			return
		}
		// The run-up may have been over what the feet are not to go back through.
		if (!isBack && WalkEdges.harmBetween(cells, x, y, z, startX, startZ)) {
			fail("harm on the way back to the start")
			return
		}
		sneak = true
		// A tap at a time: the body slides on for as much again.
		val slides = speed * COAST
		if (isBack || slides > 0.0 && off <= slides + TAP) return
		val axes = TravelKeys.keyAxes(bodyYaw, dx, dz, off * TravelKeys.KEY_DEADZONE)
		forward = axes[0]
		left = axes[1]
		if (crouched) stepped = true
		if (held < HELD_TICKS) return
		// Sneak holds the body over a step down as well. The first tick without it pushes as gently still, so the feet go down right behind the edge.
		if (y - startFeet > WalkCells.STEP_HEIGHT && leadsBack(x, y, z)) sneak = false else fail("no way back to the start")
	}

	/** Straight to the start the ground goes on, down steps too. */
	private fun leadsBack(x: Double, y: Double, z: Double): Boolean =
		WalkCells.lineWalkable(cells, x, z, startX, startZ, Mth.floor(y + FEET_EPSILON), y, BlockPos.getY(leap.from), stepDown = WalkCells.SLOPE_STEP)

	/** No key; sneak where the slide would take the body over the edge. */
	private fun stay(x: Double, y: Double, z: Double, vx: Double, vz: Double) {
		sneak = !WalkEdges.staysOn(cells, x, y, z, vx * COAST, vz * COAST)
	}

	private fun air(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, onGround: Boolean, friction: Double) {
		airTicks++
		if (airTicks > LeapFlight.MAX_TICKS) {
			fail("it hangs at ${Traveler.fmt(y)}")
			return
		}
		if (onGround && airTicks > 1) {
			flight.begin(x, y, z, vx, vy, vz, friction, bodyYaw)
			if (isThere(x, y, z) && flight.getsTo(leap)) {
				phase = Phase.DONE
			} else {
				fail("came down at ${Traveler.fmt(x)},${Traveler.fmt(y)},${Traveler.fmt(z)}")
			}
			return
		}
		keys.towards(x, y, z, vx, vy, vz, physics.gravity, leap.toX, endFeet, leap.toZ, bodyYaw)
		forward = keys.forward
		left = keys.left
		sprint = sprints && forward > 0
	}

	private fun begin(next: Phase) {
		phase = next
		phaseTicks = 0
	}

	private fun fail(reason: String): Phase {
		failure = reason
		phase = Phase.FAILED
		return phase
	}

	companion object {
		/** The camera is this near its direction (degrees) before the feet run, and jump from a stand. */
		private const val MAX_OFF = 2.5f
		/** On the run it may still turn this much. */
		private const val RUNNING_OFF = 25.0f
		private const val RUNNING = 0.15
		private const val STRAIGHT = 0.95
		/** It looks this high over the landing's floor. */
		private const val LOOK_HEIGHT = 0.3
		private const val LOOK_HEIGHTS = 0.9
		private const val MAX_PITCH = 55.0f

		/** Blocks beside the line of the leap at which it is still taken from the run. */
		private const val BESIDE = 0.5

		/** What a tick more of the run is worth in blocks beside the middle of the landing. */
		private const val WAIT_PRICE = 0.05
		/** Nine of ten flights stay this near to the one flown ahead (blocks); a tick that is not good for all of that costs more than any miss. */
		private const val SPREAD = 0.1
		private const val UNSURE = 2.0

		/** Shares of the rest of its turn the camera may do in a tick ([LeapFlight.begin]): nearly there, and on its way. */
		private val STEADY = floatArrayOf(LeapFlight.TURNS)
		private val TURNING = floatArrayOf(0.2f, 0.6f)

		private const val AT_START = 0.25
		/** Nearer to the middle than this a sneaking step at Speed 400 brings the feet no more. */
		private const val NEAR_START = 0.1
		private const val STILL = 0.03
		private const val COAST = 2.2
		private const val TAP = 0.1
		private const val LANDED = LeapFlight.MAX_MISS + 0.5

		/** Of the blocks its speed is good for the body gets less than this nearer to the start: an edge holds it. */
		private const val HELD_SHARE = 0.5
		private const val HELD_BLOCKS = 0.01
		private const val HELD_TICKS = 3
		private const val FEET_EPSILON = 1.0E-4

		private const val TURN_TICKS = 40
		private const val BACK_TICKS = 80
		private const val MAX_TICKS = 200
	}
}

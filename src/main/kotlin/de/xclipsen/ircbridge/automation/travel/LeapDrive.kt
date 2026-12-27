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
 *   ticks of the run. It jumps on the tick that comes down nearest to the middle of the landing. Without a good one it
 *   stops, held at the edge by sneak, goes back to the start once, down a step where that lies lower, and tries it from a stand;
 * - [Phase.AIR]: the key towards where the flight would miss ([AirKeys]): mostly W until it is far enough. Over the landing the
 *   camera turns on to where the way goes from there ([onward]), once the body comes down as well with that.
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
	private var sprints = true
	/** The tick [bestWait] found is good for a body a little [BEHIND] as well. */
	private var isSure = false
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

	/** Where the way goes on from the landing, yaw and pitch. */
	class Onward(val yaw: Float, val pitch: Float)

	/** Asked for once, in the air. */
	var onward: Onward? = null
	private var looksOn = false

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
			Phase.TURN -> turn(x, y, z, vx, vy, vz, bodyYaw, onGround, friction)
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

	/**
	 * The camera of a body at ([x], [y], [z]) that still walks up to the start: on the landing, but no further aside from where the
	 * feet go ([heading]) than a run looks, until they only slide on ([brakes]).
	 */
	fun aim(x: Double, y: Double, z: Double, heading: Float, brakes: Boolean) {
		isAimed = true
		if (brakes) slides = true
		look(x, y, z)
		if (!slides) yaw = aside(heading, yaw)
	}

	/** The line from the feet to the landing, and that place itself from the eyes: a little over the floor. */
	private fun look(x: Double, y: Double, z: Double) {
		if (looksOn) return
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
		if (onGround && (off <= MAX_OFF || off <= RUNNING_OFF && isSureFrom(x, y, z, vx, vy, vz, bodyYaw, friction)) || joins(x, y, z, vx, vy, vz, bodyYaw, onGround, friction)) {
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
		if (best < 0) {
			// From a stand right behind the edge as well no tick is good.
			if (stands) {
				fail("no place to jump off")
				return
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

	private fun isSureFrom(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, friction: Double): Boolean =
		bestWait(x, y, z, vx, vy, vz, bodyYaw, friction) >= 0 && isSure

	/**
	 * Ticks to run on until the jump that comes down nearest to the middle of the landing, by sprint or (begun from a stand) without;
	 * -1 without a good one. One that only just clears an edge on its way is taken when there is no other.
	 */
	private fun bestWait(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, friction: Double): Int {
		val behind = BEHIND / hypot(leap.toX - x, leap.toZ - z).coerceAtLeast(BEHIND)
		var best = -1
		var nearest = Double.MAX_VALUE
		// A run begun without sprint is looked at without it until the jump.
		for (sprint in if (hypot(vx, vz) < STILL) LeapFlight.SPRINTS else booleanArrayOf(sprints)) {
			for (wait in 0..LeapFlight.MAX_WAIT) {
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
				flight.begin(x - (leap.toX - x) * behind, y, z - (leap.toZ - z) * behind, vx, vy, vz, friction, bodyYaw, yaw)
				val sure = flight.runs(leap, wait, sprint) && flight.lands(leap, sprint)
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
		if (off < AT_START && speed < STILL) {
			if (crouched || abs(Mth.wrapDegrees(yaw - bodyYaw)) > MAX_OFF) return
			again = false
			stands = true
			return
		}
		sneak = true
		// A tap at a time: the body slides on for as much again.
		val slides = speed * COAST
		if (off < AT_START || slides > 0.0 && off <= slides + TAP) return
		val axes = TravelKeys.keyAxes(bodyYaw, dx, dz, off * TravelKeys.KEY_DEADZONE)
		forward = axes[0]
		left = axes[1]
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
		looksOn(x, y, z, vx, vy, vz, bodyYaw, friction)
		keys.towards(x, y, z, vx, vy, vz, physics.gravity, leap.toX, endFeet, leap.toZ, bodyYaw)
		forward = keys.forward
		left = keys.left
		sprint = sprints && forward > 0
	}

	/** Over the landing's floor the camera turns on along the way, when the body comes down as near to its middle with that. */
	private fun looksOn(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, friction: Double) {
		val next = onward ?: return
		if (!looksOn) {
			if (airTicks < STEADY_TICKS || y < endFeet) return
			flight.begin(x, y, z, vx, vy, vz, friction, bodyYaw, yaw, onGround = false)
			val straight = if (flight.glides(leap, sprints, looksOn = false)) flight.miss else return
			val behind = BEHIND / hypot(leap.toX - x, leap.toZ - z).coerceAtLeast(BEHIND)
			for (turns in TURNING) {
				flight.begin(x - (leap.toX - x) * behind, y, z - (leap.toZ - z) * behind, vx, vy, vz, friction, bodyYaw, next.yaw, turns, onGround = false)
				if (!flight.glides(leap, sprints, looksOn = true) || flight.miss > straight + LOOKS_ON_MISS) return
			}
			looksOn = true
		}
		yaw = next.yaw
		pitch = next.pitch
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
		/** [yaw], but no further aside from where the feet go ([heading]) than a run looks. */
		fun aside(heading: Float, yaw: Float): Float = heading + Mth.wrapDegrees(yaw - heading).coerceIn(-WalkFollower.LOOK_ASIDE, WalkFollower.LOOK_ASIDE)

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
		/** The body never moves quite as it is flown ahead: so many blocks further back it should come down as well, and more than any miss is what it costs when it does not. */
		private const val BEHIND = 0.1
		private const val UNSURE = 2.0

		/** Shares of the rest of its turn the camera may do in a tick ([LeapFlight.begin]): nearly there, and on its way. */
		private val STEADY = floatArrayOf(LeapFlight.TURNS)
		private val TURNING = floatArrayOf(0.2f, 0.6f)
		/** Ticks after the take-off before the camera turns on, and how much further beside the middle (blocks) the body may come down with that. */
		private const val STEADY_TICKS = 3
		private const val LOOKS_ON_MISS = 0.1

		private const val AT_START = 0.25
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

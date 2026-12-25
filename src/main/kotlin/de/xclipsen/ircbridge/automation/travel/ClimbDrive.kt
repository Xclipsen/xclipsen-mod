package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import java.util.Random
import kotlin.math.abs
import kotlin.math.floor

/**
 * The keys and the camera over one [WalkClimb.Climb] (pure, unit-tested on the game's own blocks), a [tick] at a time from the
 * standing cell it begins at until the feet stand in the one it ends at:
 *
 * - [Phase.TURN]: the camera to the wall (up) or over the edge (down), the feet stand;
 * - [Phase.ENTER]: into the column. Over a floor straight on; over a hole sneaking to the edge, then letting go of sneak for a
 *   tick at a time until nothing holds the feet: whoever walks off flies past the ladder and falls;
 * - [Phase.CLIMB]: up W against the wall, a side key against the drift. W and the camera stay until the feet stand over the
 *   upper edge: turned away earlier the body hangs there. Down no key but the ones that keep the body in the column;
 * - [Phase.EXIT]: off to a floor beside it, held at its height by the jump key.
 *
 * No sprint, and no sneak over the upper edge. A body that is pushed out of the column, or gets no higher after letting go
 * once, is [Phase.FAILED]: the caller plans again, without this climb.
 */
internal class ClimbDrive(private val cells: WarpCells, private val climb: WalkClimb.Climb, private val random: Random = Random()) {
	enum class Phase { TURN, ENTER, CLIMB, EXIT, DONE, FAILED }

	var phase = Phase.TURN
		private set

	/** Forward (+1) / back (-1), left (+1) / right (-1), as [WalkSteering] has them. */
	var forward = 0
		private set
	var left = 0
		private set
	var jump = false
		private set
	var sneak = false
		private set

	/** Where the camera is to look. */
	var yaw = 0.0f
		private set
	var pitch = 0.0f
		private set

	/** From the first cell into the column, 0 when the climb is over that cell itself. */
	private val intoX = Integer.signum(climb.x - BlockPos.getX(climb.from))
	private val intoZ = Integer.signum(climb.z - BlockPos.getZ(climb.from))
	private val wallX = WalkCells.DIRECTIONS_X[climb.wall]
	private val wallZ = WalkCells.DIRECTIONS_Z[climb.wall]
	private val outX = Integer.signum(BlockPos.getX(climb.to) - climb.x)
	private val outZ = Integer.signum(BlockPos.getZ(climb.to) - climb.z)
	/** The way the camera looks: at the wall, or down over the edge. */
	private val lookX = if (climb.isUp) wallX else intoX
	private val lookZ = if (climb.isUp) wallZ else intoZ
	private val middleX = climb.x + 0.5
	private val middleZ = climb.z + 0.5
	private val endFeet = WalkCells.feetY(cells, climb.to)
	/** Up over the edge of the wall it pushes against, not off to a side. */
	private val overWall = climb.isUp && outX == wallX && outZ == wallZ
	/** Nothing holds the feet in the column where they enter it, and no plate behind it stops them. */
	private val overHole = (intoX != 0 || intoZ != 0) && !WalkCells.holds(cells, climb.x, climb.fromY - 1, climb.z) &&
		!(climb.ladder && climb.highest >= climb.fromY && intoX == wallX && intoZ == wallZ)

	private var ticks = 0
	private var phaseTicks = 0
	private val base = EtherwarpRays.yawOf(lookX.toDouble(), lookZ.toDouble())
	private var aside = (if (random.nextBoolean()) 1 else -1) * (MIN_ASIDE + random.nextFloat() * (MAX_ASIDE - MIN_ASIDE))
	private var wanderTicks = 0

	private var lastX = Double.NaN
	private var lastY = Double.NaN
	private var lastZ = Double.NaN
	/** At the edge: ticks without moving, and the ticks sneak is still pressed (0: let go of it now). */
	private var still = 0
	private var sneakTicks = 0
	private var bestY = 0.0
	private var bestTick = 0
	private var letGoTicks = 0
	private var letGoOnce = false
	private var offTicks = 0

	init {
		wander()
		pitch = if (climb.isUp) -(MIN_UP + random.nextFloat() * (MAX_UP - MIN_UP)) else MIN_DOWN + random.nextFloat() * (MAX_DOWN - MIN_DOWN)
	}

	/** Why it [Phase.FAILED]. */
	var failure = ""
		private set

	/**
	 * The keys for the next tick, for a body at ([x], [y], [z]) that moves ([vx], [vz]) a tick with the camera at [bodyYaw].
	 * [sneakPush]: what a tick of a sneaking key pushes on the ground (blocks).
	 */
	fun tick(x: Double, y: Double, z: Double, vx: Double, vz: Double, bodyYaw: Float, onGround: Boolean): Phase {
		forward = 0
		left = 0
		jump = false
		sneak = false
		if (phase == Phase.DONE || phase == Phase.FAILED) return phase
		if (--wanderTicks <= 0) wander()
		if (++ticks > climb.ticks * 2 + SLACK_TICKS) return fail("it takes too long")
		phaseTicks++
		val inColumn = floor(x).toInt() == climb.x && floor(z).toInt() == climb.z
		when (phase) {
			Phase.TURN -> if (abs(Mth.wrapDegrees(bodyYaw - base)) <= MAX_OFF) begin(Phase.ENTER)
			Phase.ENTER -> if (overHole) overEdge(x, y, z, vx, vz, onGround) else enter(x, z, vx, vz, inColumn)
			Phase.CLIMB -> if (climb.isUp) up(x, y, z, vx, vz, onGround) else down(x, y, z, vx, vz, onGround)
			Phase.EXIT -> exit(x, y, z, vx, vz, onGround, inColumn)
			else -> Unit
		}
		lastX = x
		lastY = y
		lastZ = z
		return phase
	}

	private fun begin(next: Phase) {
		phase = next
		phaseTicks = 0
		bestTick = 0
		bestY = Double.NEGATIVE_INFINITY
	}

	private fun fail(reason: String): Phase {
		failure = reason
		phase = Phase.FAILED
		return phase
	}

	// ── Into the column ─────────────────────────────────────────────────

	/** Over a floor, or against a ladder's plate: to the middle of the column, sneaking where nothing in front stops the feet. */
	private fun enter(x: Double, z: Double, vx: Double, vz: Double, inColumn: Boolean) {
		val straight = intoX == wallX && intoZ == wallZ && climb.lowest <= climb.fromY
		val offX = x - middleX + vx * COAST
		val offZ = z - middleZ + vz * COAST
		if (straight) {
			val ahead = offX * intoX + offZ * intoZ
			// Against the wall; the last step off the floor's edge as well when the way leads down.
			if (inColumn && (climb.isUp || ahead > -PLATE_MIDDLE)) return begin(Phase.CLIMB)
			val aside = offX * intoZ - offZ * intoX
			if (abs(aside) > ALIGNED && !inColumn) {
				sneak = true
				return press(-aside * intoZ, aside * intoX)
			}
			return press(intoX.toDouble(), intoZ.toDouble())
		}
		if (inColumn && abs(offX) < ALIGNED && abs(offZ) < ALIGNED) return begin(Phase.CLIMB)
		sneak = true
		press(if (abs(offX) > SNEAK_STEP) -offX else 0.0, if (abs(offZ) > SNEAK_STEP) -offZ else 0.0)
	}

	/** Over the edge into the column: sneaking until the body stands still at it, then off it tick by tick. */
	private fun overEdge(x: Double, y: Double, z: Double, vx: Double, vz: Double, onGround: Boolean) {
		// Along the way in from the column's near side, and to the side of its middle.
		val far = (x - middleX) * intoX + (z - middleZ) * intoZ + 0.5
		val speed = vx * intoX + vz * intoZ
		val aside = (x - middleX + vx * COAST) * intoZ - (z - middleZ + vz * COAST) * intoX
		val held = !Transmission.noCollision(cells, x, y - EDGE_DEPTH, z)
		if (!held && !onGround || y < climb.fromY - 1.0) return begin(Phase.CLIMB).also { if (climb.isUp) up(x, y, z, vx, vz, false) else down(x, y, z, vx, vz, false) }
		if (!held) return
		if (still < STILL_TICKS) {
			sneak = far + speed * COAST > -1.0
			val stays = sneak && abs(x - lastX) + abs(z - lastZ) < 0.01
			val aligned = abs(aside) < SNEAK_STEP
			still = if (stays && aligned) still + 1 else 0
			val ahead = if (sneak && speed > RUNNING || !aligned && far > 0.0) 0 else 1
			return press(ahead * intoX - (if (aligned) 0.0 else aside) * intoZ, ahead * intoZ + (if (aligned) 0.0 else aside) * intoX)
		}
		if (sneakTicks > 0) {
			sneakTicks--
			sneak = true
		} else {
			sneakTicks = 1 + random.nextInt(MAX_SNEAK_TICKS)
		}
		if (phaseTicks > ENTER_TICKS) return fail("not off the edge").let { }
		press(intoX.toDouble(), intoZ.toDouble())
	}

	// ── On it ───────────────────────────────────────────────────────────

	private fun up(x: Double, y: Double, z: Double, vx: Double, vz: Double, onGround: Boolean) {
		val aside = (x - middleX + vx * DRIFT) * wallZ - (z - middleZ + vz * DRIFT) * wallX
		if (overWall) {
			val inside = (x - middleX) * wallX + (z - middleZ) * wallZ - 0.5
			if (onGround && inside >= INSIDE && y > endFeet - FEET) return done()
		} else if (y >= endFeet - 0.02) {
			return begin(Phase.EXIT).also { exit(x, y, z, vx, vz, onGround, true) }
		}
		if (letGoTicks > 0) {
			letGoTicks--
			return
		}
		val atEdge = y > climb.toY - 1.1
		if (!atEdge && offColumn(y, x, z, onGround)) return
		if (y > bestY + GAIN) {
			bestY = y
			bestTick = phaseTicks
		} else if (phaseTicks - bestTick > if (atEdge || y < climb.lowest) SLOW_STUCK_TICKS else STUCK_TICKS) {
			if (letGoOnce) return fail("no higher than ${Traveler.fmtHeight(y)}").let { }
			letGoOnce = true
			letGoTicks = LET_GO_TICKS
			bestY = Double.NEGATIVE_INFINITY
			bestTick = phaseTicks + LET_GO_TICKS
			return
		}
		jump = onGround && y < climb.lowest - 0.01
		val side = if (abs(aside) > SIDE) aside else 0.0
		// The keys keep their full weight each: W always, the side key only against the drift.
		forward = 1
		left = if (side > 0.0) 1 else if (side < 0.0) -1 else 0
	}

	private fun down(x: Double, y: Double, z: Double, vx: Double, vz: Double, onGround: Boolean) {
		if (outX == 0 && outZ == 0) {
			if (onGround && y < endFeet + FEET) return done()
		} else if (y <= endFeet + HOLD_HEIGHT) {
			return begin(Phase.EXIT).also { exit(x, y, z, vx, vz, onGround, true) }
		}
		if (y < climb.fromY - 0.5 && offColumn(y, x, z, onGround)) return
		if (phaseTicks > climb.ticks + SLACK_TICKS) return fail("no lower than ${Traveler.fmtHeight(y)}").let { }
		keepInColumn(x, z, vx, vz)
	}

	/** Correct only when the body would leave the room it has: clear of the floors around, and before a ladder's plate. */
	private fun keepInColumn(x: Double, z: Double, vx: Double, vz: Double) {
		val aheadX = x - middleX + vx * SLIDE
		val aheadZ = z - middleZ + vz * SLIDE
		press(correction(aheadX, wallX, vx), correction(aheadZ, wallZ, vz))
	}

	private fun correction(ahead: Double, wall: Int, speed: Double): Double {
		// Where the plate is there is only room up to 0.01 beyond the middle.
		val most = if (climb.ladder && wall > 0) 0.0 else ROOM
		val least = if (climb.ladder && wall < 0) 0.0 else -ROOM
		return if (ahead > most + 0.02 && speed > -0.02) -1.0 else if (ahead < least - 0.02 && speed < 0.02) 1.0 else 0.0
	}

	/** The feet are neither on a rung nor on anything else while they should climb: pushed out of the column, or a block is gone. */
	private fun offColumn(y: Double, x: Double, z: Double, onGround: Boolean): Boolean {
		val between = y > climb.lowest + 0.05 && y < climb.highest + 1.0
		val climbs = WalkClimb.climbs(cells, floor(x).toInt(), floor(y).toInt(), floor(z).toInt())
		offTicks = if (between && !onGround && !climbs) offTicks + 1 else 0
		if (offTicks < OFF_TICKS) return false
		fail("off the climb at ${Traveler.fmtHeight(y)}")
		return true
	}

	// ── Off it ──────────────────────────────────────────────────────────

	/** Onto the floor beside the column; the jump key holds the feet at its height until they are over it. */
	private fun exit(x: Double, y: Double, z: Double, vx: Double, vz: Double, onGround: Boolean, inColumn: Boolean) {
		val there = floor(x).toInt() == BlockPos.getX(climb.to) && floor(z).toInt() == BlockPos.getZ(climb.to)
		if (there && onGround && abs(y - endFeet) < FEET) return done()
		if (phaseTicks > EXIT_TICKS) return fail("not off to the side").let { }
		if (y < endFeet - 1.5) return fail("fell past the floor beside it").let { }
		jump = !onGround && inColumn && y < endFeet + HOLD_HEIGHT * 0.75
		val aside = (x - middleX + vx * DRIFT) * outZ - (z - middleZ + vz * DRIFT) * outX
		val side = if (abs(aside) > ROOM) aside else 0.0
		press(outX - side * outZ, outZ + side * outX)
	}

	private fun done() {
		phase = Phase.DONE
	}

	/** The keys towards ([dx], [dz]) in the world, for a camera that looks about the way it is to. */
	private fun press(dx: Double, dz: Double) {
		val along = dx * lookX + dz * lookZ
		val side = dx * lookZ - dz * lookX
		forward = if (along > PRESS) 1 else if (along < -PRESS) -1 else 0
		left = if (side > PRESS) 1 else if (side < -PRESS) -1 else 0
	}

	/** People hold the camera still on a ladder, but not dead still. */
	private fun wander() {
		if (wanderTicks < 0 || ticks > 0) {
			aside = (aside + (if (random.nextBoolean()) 1 else -1) * (1.0f + random.nextFloat() * 2.0f)).coerceIn(-MAX_ASIDE, MAX_ASIDE)
			pitch += (random.nextFloat() - 0.5f) * 3.0f
		}
		wanderTicks = WANDER_TICKS + random.nextInt(WANDER_TICKS)
		yaw = Mth.wrapDegrees(base + aside)
	}

	companion object {
		/** The camera is this near its direction (degrees) before a key is pressed. */
		const val MAX_OFF = 10.0f
		/** It looks this far beside the wall, and this far up or down it. */
		private const val MIN_ASIDE = 3.0f
		private const val MAX_ASIDE = 6.0f
		private const val MIN_UP = 20.0f
		private const val MAX_UP = 50.0f
		private const val MIN_DOWN = 40.0f
		private const val MAX_DOWN = 70.0f
		private const val WANDER_TICKS = 20

		/** Blocks a body slides on the ground per block a tick once the keys are up. */
		private const val COAST = 2.2
		/** On a ladder nine tenths of a drift stay and a key only pushes 0.02: the side key looks this many ticks ahead, the slide down fewer. */
		private const val DRIFT = 8.0
		private const val SLIDE = 3.0

		/** Half of what the shortest sneaking step at Speed 400 moves: nearer to the middle no key brings the body. */
		private const val SNEAK_STEP = 0.14
		private const val ALIGNED = 0.18
		private const val PLATE_MIDDLE = 0.14
		private const val SIDE = 0.1
		/** The body is 0.2 smaller than its cell to each side. */
		private const val ROOM = 0.15
		private const val PRESS = 1.0E-3

		private const val EDGE_DEPTH = 0.05
		private const val STILL_TICKS = 2
		private const val MAX_SNEAK_TICKS = 3
		private const val RUNNING = 0.15
		private const val ENTER_TICKS = 80

		/** The middle of the body this far over the upper cell before the way goes on. */
		const val INSIDE = 0.2
		private const val FEET = 0.1
		private const val HOLD_HEIGHT = 0.2

		private const val GAIN = 0.5
		private const val STUCK_TICKS = 10
		private const val SLOW_STUCK_TICKS = 24
		private const val LET_GO_TICKS = 4
		private const val OFF_TICKS = 2
		private const val EXIT_TICKS = 50
		private const val SLACK_TICKS = 80
	}
}

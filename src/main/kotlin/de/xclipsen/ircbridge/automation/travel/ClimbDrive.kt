package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import java.util.Random
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/**
 * The keys and the camera over one [WalkClimb.Climb] (pure, unit-tested on the game's own blocks), a [tick] at a time from the
 * standing cell it begins at until the feet stand in the one it ends at:
 *
 * - [Phase.TURN]: the camera to the wall (up) or over the edge (down), the feet stand;
 * - [Phase.ENTER]: into the column. Over a floor straight on; up a ladder that goes on below the feet from beside it, a side key;
 *   over any other hole sneaking to the edge, then letting go of sneak and W for a tick at a time until the feet slide off:
 *   whoever walks off flies past the ladder and falls;
 * - [Phase.CLIMB]: up W against the wall, a side key against the drift. W and the camera stay until the feet stand over the
 *   upper edge: turned away earlier the body hangs there. Down no key but the ones that keep the body in the column;
 * - [Phase.EXIT]: off to a floor beside it. The camera turns there a little before the feet are at its height, up with the jump
 *   key down, which climbs on without a wall in front, down with no key at all. Then W: below the floor its edge is a wall like
 *   any other, and what pushes against a wall climbs. Sneak only holds a body whose camera is late.
 *
 * No sprint, no sneak over the upper edge, and no hop. On the floor no key takes the body over an edge that does not lead into the
 * column ([runsOff]), and beside the column W is up. A body that is pushed out of it, or gets no higher after letting go once, is
 * [Phase.FAILED]: the caller plans again, without this climb.
 */
internal class ClimbDrive(
	private val cells: WarpCells, val climb: WalkClimb.Climb, private val physics: WalkPhysics, private val random: Random = Random(),
) : MoveDrive {
	enum class Phase { TURN, ENTER, CLIMB, EXIT, DONE, FAILED }

	var phase = Phase.TURN
		private set

	override var forward = 0
		private set
	override var left = 0
		private set
	/** Never: a run flies past the column. */
	override val sprint = false
	override var jump = false
		private set
	override var sneak = false
		private set
	override var yaw = 0.0f
		private set
	override var pitch = 0.0f
		get() = if (upright.isNaN()) field else upright
		private set
	override val isDone get() = phase == Phase.DONE
	override val hasFailed get() = phase == Phase.FAILED
	/** The feet are in the column and stay there: a transmission may take them along it. */
	val onColumn get() = phase == Phase.CLIMB
	/** The pitch of the transmission that is to come once the feet are in the column: the camera goes there in one turn. NaN: all by hand. */
	var upright = Float.NaN
	/** They still stand in front of it, with nothing pressed yet. */
	val isBefore get() = phase == Phase.TURN && climb.isUp
	/** They stand at the edge over it, without sneak, for a transmission down it ([upright]). */
	var isOver = false
		private set

	/** A transmission took the feet onto a rung: from there they climb anew. */
	fun warped() {
		if (phase != Phase.TURN && phase != Phase.ENTER && phase != Phase.CLIMB) return
		begin(Phase.CLIMB)
		letGoTicks = 0
		letGoOnce = false
		isOffWall = climb.isUp
	}

	/** From the first cell into the column, 0 when the climb is over that cell itself. */
	private val intoX = Integer.signum(climb.x - BlockPos.getX(climb.from))
	private val intoZ = Integer.signum(climb.z - BlockPos.getZ(climb.from))
	private val wallX = WalkCells.DIRECTIONS_X[climb.wall]
	private val wallZ = WalkCells.DIRECTIONS_Z[climb.wall]
	private val outX = Integer.signum(BlockPos.getX(climb.to) - climb.x)
	private val outZ = Integer.signum(BlockPos.getZ(climb.to) - climb.z)
	/** The way the camera looks: at the wall, or down over the edge; in the end off to the floor beside it. */
	private var lookX = if (climb.isUp) wallX else intoX
	private var lookZ = if (climb.isUp) wallZ else intoZ
	private val middleX = climb.x + 0.5
	private val middleZ = climb.z + 0.5
	private val endFeet = WalkCells.feetY(cells, climb.to)
	private val overWall = climb.endsOverWall
	/** Straight ahead, across the column, something as high as the body stops the feet: a ladder's plate or the wall behind vines (Autostep steps up onto one a block high). */
	private val stopsAhead = intoX == wallX && intoZ == wallZ && if (climb.ladder) climb.highest > climb.fromY else
		(0..1).all { !WalkCells.passable(cells.flags(climb.x + wallX, climb.fromY + it, climb.z + wallZ)) && WalkClimb.climbs(cells, climb.x, climb.fromY + it, climb.z) }
	/** Nothing holds the feet in the column where they enter it, and nothing behind it stops them. */
	private val overHole = (intoX != 0 || intoZ != 0) && !WalkCells.holds(cells, climb.x, climb.fromY - 1, climb.z) && !stopsAhead

	/** The ladder goes on below the feet and hangs to their side: a step aside and they are on it. */
	private val beside = overHole && climb.isUp && climb.ladder && WalkClimb.climbs(cells, climb.x, climb.fromY - 1, climb.z) && intoX * wallX + intoZ * wallZ == 0

	/** The column has a wall across from the ladder where the feet enter it. */
	private val shaft = climb.ladder && !WalkCells.passable(cells.flags(climb.x - wallX, if (overHole) climb.fromY - 1 else climb.fromY, climb.z - wallZ))
	/** The cell in front of the column has it too: the body slides along it into the column. */
	private val hall = climb.ladder && intoX * wallX + intoZ * wallZ == 0 && !WalkCells.passable(cells.flags(BlockPos.getX(climb.from) - wallX, climb.fromY, BlockPos.getZ(climb.from) - wallZ))
	/** What carries the feet in the column at the height they leave it at. */
	private val floorThere = WalkCells.holds(cells, climb.x, climb.toY - 1, climb.z)
	/** Down to a floor beside the lowest rung, with nothing under that. */
	private val endsOnRung = !climb.isUp && climb.endsBeside && !floorThere && !WalkClimb.climbs(cells, climb.x, climb.toY - 1, climb.z)
	/** The feet are this far from the height of the floor beside it when the camera turns there: it takes longer to look back than to the side. */
	private val turnsAt = (if (outX == -lookX && outZ == -lookZ) TURN_BACK_TICKS else TURN_ASIDE_TICKS).let { if (climb.isUp) HOLD_BELOW + it * UP_A_TICK else WALK_OFF + it * DOWN_A_TICK }

	private var ticks = 0
	private var phaseTicks = 0
	private var base = EtherwarpRays.yawOf(lookX.toDouble(), lookZ.toDouble())
	/** Between a ladder and the wall across from it there is no room to drift. */
	private val restless = if (shaft && !climb.isUp) 0.3f else 1.0f
	private var aside = restless * (if (random.nextBoolean()) 1 else -1) * (MIN_ASIDE + random.nextFloat() * (MAX_ASIDE - MIN_ASIDE))
	private var wanderTicks = 0

	private var lastX = Double.NaN
	private var lastY = Double.NaN
	private var lastZ = Double.NaN
	/** At the edge: ticks without moving, and the ticks sneak is still pressed (0: let go of it now). */
	private var still = 0
	private var sneakTicks = 0
	private var crouched = false
	/** The furthest it got (down: the height below zero) and when. */
	private var bestY = 0.0
	private var bestTick = 0
	private var letGoTicks = 0
	private var letGoOnce = false
	private var offTicks = 0
	private var sideKey = 0
	/** The body is in the middle of the column, by a transmission or over the edge of a hole: until W has it at the wall the jump key climbs, else it slides down. */
	private var isOffWall = false
	/** The height at which the camera began to turn away. */
	private var leftAt = 0.0
	private val ahead = WalkMotion(cells)

	init {
		wander()
		pitch = if (climb.isUp) -(MIN_UP + random.nextFloat() * (MAX_UP - MIN_UP)) else MIN_DOWN + random.nextFloat() * (MAX_DOWN - MIN_DOWN)
	}

	override var failure = ""
		private set

	override fun press(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, onGround: Boolean, friction: Double) {
		tick(x, y, z, vx, vy, vz, bodyYaw, onGround, friction)
	}

	/**
	 * The keys for the next tick, for a body at ([x], [y], [z]) that moves ([vx], [vy], [vz]) a tick with the camera at [bodyYaw].
	 */
	fun tick(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, onGround: Boolean, friction: Double): Phase {
		forward = 0
		left = 0
		jump = false
		sneak = false
		if (phase == Phase.DONE || phase == Phase.FAILED) return phase
		if (--wanderTicks <= 0) wander()
		if (++ticks > climb.ticks * 2 + SLACK_TICKS) fail("it takes too long")
		phaseTicks++
		val inColumn = isInColumn(x, z)
		when (phase) {
			Phase.TURN -> if (abs(Mth.wrapDegrees(bodyYaw - base)) <= MAX_OFF) begin(Phase.ENTER)
			Phase.ENTER -> if (beside) aside(x, y, z, vx, vz, bodyYaw, onGround, inColumn) else if (overHole) overEdge(x, y, z, vx, vz, bodyYaw, onGround) else enter(x, y, z, vx, vz, inColumn, onGround)
			Phase.CLIMB -> if (climb.isUp) up(x, y, z, vx, vz, bodyYaw, onGround, inColumn) else down(x, y, z, vx, vz, bodyYaw, onGround)
			Phase.EXIT -> exit(x, y, z, vx, vz, bodyYaw, onGround, inColumn)
			else -> Unit
		}
		val holds = onGround && !sneak && (forward != 0 || left != 0) && runsOff(x, y, z, vx, vy, vz, bodyYaw, friction)
		if (holds) sneak = true
		// The crouch comes a tick after the key: until then a fast body still takes a full step.
		if ((phase == Phase.ENTER || holds) && sneak && !crouched) {
			forward = 0
			left = 0
		}
		crouched = sneak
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
		still = 0
	}

	private fun fail(reason: String) {
		failure = reason
		phase = Phase.FAILED
	}

	/**
	 * A tick of these keys and then none take the body down by more than a step of a slope, elsewhere than into the column: there the
	 * rungs hold it, and on the way down it is to fall.
	 */
	private fun runsOff(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, bodyYaw: Float, friction: Double): Boolean {
		ahead.place(x, y, z)
		ahead.vx = vx
		ahead.vy = vy
		ahead.vz = vz
		ahead.onGround = true
		ahead.fallen = 0.0
		ahead.friction = friction
		ahead.speed = physics.speed
		ahead.stepHeight = physics.stepHeight
		ahead.gravity = physics.gravity
		ahead.jumpStrength = physics.jumpStrength
		val push = TravelKeys.keyPush(bodyYaw, forward, left, TravelKeys.keyInputScale(forward, left, crouched, SNEAK_SPEED))
		ahead.tick(push[0], push[1], jump)
		repeat(AHEAD_TICKS) {
			if (isInColumn(ahead.x, ahead.z) && (!climb.isUp || WalkClimb.climbs(cells, climb.x, floor(ahead.y).toInt(), climb.z))) return false
			if (y - ahead.y > WalkCells.SLOPE_STEP + EDGE_DEPTH) return true
			if (ahead.onGround && hypot(ahead.vx, ahead.vz) * COAST < WalkEdges.AT_REST) return false
			ahead.tick(0.0, 0.0)
		}
		return false
	}

	private fun isInColumn(x: Double, z: Double): Boolean = floor(x).toInt() == climb.x && floor(z).toInt() == climb.z

	// ── Into the column ─────────────────────────────────────────────────

	/** Over a floor, or against a ladder's plate: to the middle of the column, sneaking where nothing in front stops the feet. */
	private fun enter(x: Double, y: Double, z: Double, vx: Double, vz: Double, inColumn: Boolean, onGround: Boolean) {
		if (inColumn && !onGround && WalkClimb.climbs(cells, climb.x, floor(y).toInt(), climb.z)) return begin(Phase.CLIMB)
		if (phaseTicks > ENTER_TICKS || !inColumn && y < climb.fromY - 1.0) return fail("not into the column")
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
				// Beside a ladder its plate is in the way to it.
				val back = if (climb.ladder && ahead > -PLATE_MIDDLE) 1 else 0
				return press(-aside * intoZ - back * intoX, aside * intoX - back * intoZ)
			}
			return press(intoX.toDouble(), intoZ.toDouble())
		}
		val toX = align(offX, wallX)
		val toZ = align(offZ, wallZ)
		if (inColumn && toX == 0.0 && toZ == 0.0) return begin(Phase.CLIMB)
		sneak = true
		press(toX, toZ)
	}

	/** Onto the ladder from beside it, a side key until the feet are in the column: a rung there holds them, and W climbs at once. */
	private fun aside(x: Double, y: Double, z: Double, vx: Double, vz: Double, bodyYaw: Float, onGround: Boolean, inColumn: Boolean) {
		if (inColumn) {
			begin(Phase.CLIMB)
			return up(x, y, z, vx, vz, bodyYaw, onGround, true)
		}
		if (phaseTicks > ENTER_TICKS || y < climb.fromY - 1.0) return fail("not on it from the side")
		if (!onGround) return
		val far = (x - middleX) * intoX + (z - middleZ) * intoZ + 0.5
		val run = vx * intoX + vz * intoZ
		// A tick more of the key moves a fast body half a block.
		val ahead = if (far + run + run.coerceAtLeast(0.0) / GROUND_KEEP < BEYOND) 1 else 0
		press(
			ahead * intoX + if (intoX == 0) align(x - middleX + vx * COAST, wallX) else 0.0,
			ahead * intoZ + if (intoZ == 0) align(z - middleZ + vz * COAST, wallZ) else 0.0,
		)
	}

	/** Over the edge into the column: sneaking until the body stands still at it, then off it tick by tick. */
	private fun overEdge(x: Double, y: Double, z: Double, vx: Double, vz: Double, bodyYaw: Float, onGround: Boolean) {
		// Along the way in from the column's near side, and to the side of its middle.
		val far = (x - middleX) * intoX + (z - middleZ) * intoZ + 0.5
		val run = vx * intoX + vz * intoZ
		val backX = if (intoX == 0) align(x - middleX + vx * COAST, wallX) else 0.0
		val backZ = if (intoZ == 0) align(z - middleZ + vz * COAST, wallZ) else 0.0
		val held = !Transmission.noCollision(cells, x, y - EDGE_DEPTH, z)
		if (!held && !onGround || y < climb.fromY - 1.0) {
			begin(Phase.CLIMB)
			isOffWall = climb.isUp
			return if (climb.isUp) up(x, y, z, vx, vz, bodyYaw, false, isInColumn(x, z)) else down(x, y, z, vx, vz, bodyYaw, false)
		}
		if (!held) return
		val aligned = backX == 0.0 && backZ == 0.0
		// With the middle of the body over the column a click straight down goes along it: there the feet stand still.
		val over = !upright.isNaN() && aligned && far + run * COAST > OVER
		isOver = over && far > OVER && run < STANDS
		if (isOver) return
		// The camera is a little aside: W along the edge drifts.
		if (!aligned) still = 0
		if (over || still < STILL_TICKS) {
			sneak = far + run * COAST > -1.0
			val stays = sneak && abs((x - lastX) * intoX + (z - lastZ) * intoZ) < 0.01
			still = if (stays && aligned) still + 1 else 0
			val ahead = when {
				// Straight in: beside the hole the floor goes on, and a fast body steps up onto a ladder's plate.
				!aligned && far > ALIGN_AT || over -> 0
				// Taps near the edge: a longer stride reaches the floor beyond a narrow hole.
				run > (if (far > NEAR_EDGE) TAPPED else RUNNING) -> 0
				else -> 1
			}
			return press(ahead * intoX + backX, ahead * intoZ + backZ)
		}
		if (phaseTicks > ENTER_TICKS || far > PAST) return fail("not off the edge")
		if (sneakTicks > 0) {
			sneakTicks--
			sneak = true
		} else {
			sneakTicks = 1 + random.nextInt(MAX_SNEAK_TICKS)
			// Sneak stops the feet at the edge but not their speed: without the key they slide off with that, a tick of W runs over the hole.
			if (run > SLIDE_OFF) return
		}
		press(intoX.toDouble(), intoZ.toDouble())
	}

	// ── On it ───────────────────────────────────────────────────────────

	private fun up(x: Double, y: Double, z: Double, vx: Double, vz: Double, bodyYaw: Float, onGround: Boolean, inColumn: Boolean) {
		val aside = (x - middleX + vx * DRIFT) * wallZ - (z - middleZ + vz * DRIFT) * wallX
		if (overWall) {
			val inside = (x - middleX) * wallX + (z - middleZ) * wallZ - 0.5
			if (onGround && inside >= INSIDE && y > endFeet - FEET) return done()
		} else if (y >= endFeet - turnsAt && !onGround) {
			leave(y)
			return exit(x, y, z, vx, vz, bodyYaw, onGround, true)
		}
		if (letGoTicks > 0) {
			letGoTicks--
			return
		}
		val atEdge = y > climb.toY - 1.1
		if (!atEdge && !inColumn && onGround) {
			// On the floor beside the column W would run on past it: back into it first, unless the wall is in between by now.
			val isPast = (x - middleX) * wallX + (z - middleZ) * wallZ > WALL_ROOM
			return if (abs(y - climb.fromY) < AT_FLOOR && !isPast) begin(Phase.ENTER) else fail("beside the climb at ${Traveler.fmt(y)}")
		}
		if (!atEdge && offColumn(y, x, z, onGround, !inColumn && y < climb.fromY - AT_FLOOR)) return
		// Off an edge the body sinks before it climbs.
		if (y > bestY + GAIN || phaseTicks <= SINK_TICKS) {
			bestY = y
			bestTick = phaseTicks
		} else if (phaseTicks - bestTick > if (atEdge || y < climb.lowest) SLOW_STUCK_TICKS else STUCK_TICKS) {
			if (letGoOnce) return fail("no higher than ${Traveler.fmt(y)}")
			letGoOnce = true
			letGoTicks = LET_GO_TICKS
			bestY = Double.NEGATIVE_INFINITY
			bestTick = phaseTicks + LET_GO_TICKS
			return
		}
		if (isOffWall) isOffWall = (x - middleX) * wallX + (z - middleZ) * wallZ < (if (climb.ladder) PLATE_ROOM else WALL_ROOM)
		jump = if (onGround) y < climb.lowest - 0.01 else isOffWall && y < climb.toY - 1.0
		// Out of its side nothing stops the feet.
		val off = (x - middleX) * wallZ - (z - middleZ) * wallX
		forward = if (!atEdge && abs(off) > 0.5) 0 else 1
		// Held until the drift is gone, so the key does not flicker.
		if (abs(aside) > SIDE) sideKey = if (aside > 0.0) -1 else 1 else if (sideKey * aside >= 0.0) sideKey = 0
		// On the floor one tick of it would carry a fast body out of the column, but not where the feet are in a rung: it slows them. There W
		// goes to the wall from the side of the column with it: the camera leads W a little aside, and out of the column before it is there.
		val coming = off + (vx * wallZ - vz * wallX) * COAST
		left = if (!onGround) sideKey else if (abs(coming) <= AT_SIDE || !WalkClimb.climbs(cells, climb.x, floor(y).toInt(), climb.z)) 0 else if (coming > 0.0) -1 else 1
	}

	private fun down(x: Double, y: Double, z: Double, vx: Double, vz: Double, bodyYaw: Float, onGround: Boolean) {
		if (outX == 0 && outZ == 0) {
			if (onGround && y < endFeet + FEET) return done()
		} else if (y <= endFeet + HOLD_HEIGHT || (onGround && y < climb.toY + HOLD_HEIGHT) || y <= minOf(endFeet + turnsAt, climb.fromY - CLEAR)) {
			leave(y)
			return exit(x, y, z, vx, vz, bodyYaw, onGround, true)
		}
		if (y < climb.fromY - 0.5 && offColumn(y, x, z, onGround, false)) return
		if (-y > bestY + GAIN) {
			bestY = -y
			bestTick = phaseTicks
		} else if (phaseTicks - bestTick > HELD_TICKS) return fail("no lower than ${Traveler.fmt(y)}")
		// Clear of a ledge that begins further down: held above it until the body is over the column alone.
		val caught = y > endFeet + 1.0 && !Transmission.noCollision(cells, x, y - LEDGE_AHEAD, z)
		if (caught) return offLedge(x, z, back(x - middleX, wallX, ROOM, 0.0), back(z - middleZ, wallZ, ROOM, 0.0), onGround)
		// The last tick it stood on the ledge, now it is beside it: a key would still be a whole step.
		if (onGround && y > endFeet + 1.0) return
		press(back(x - middleX + vx * SLIDE, wallX, ROOM, WALL_ROOM), back(z - middleZ + vz * SLIDE, wallZ, ROOM, WALL_ROOM))
	}

	/**
	 * Still over a ledge, on it or a little above: sneaking towards the column's middle. Sneak stops the body at the ledge's
	 * edge as well (over it too, for its height is no fall), so there it lets go for a tick, whose step is short all the same.
	 */
	private fun offLedge(x: Double, z: Double, toX: Double, toZ: Double, onGround: Boolean) {
		still = if (abs((x - lastX) * toX + (z - lastZ) * toZ) < 1.0E-3) still + 1 else 0
		sneak = still < STILL_TICKS || !crouched
		if (!sneak) still = 0 else if (onGround && !crouched) return
		press(toX, toZ)
	}

	/**
	 * Which way (-1, 0, 1) back into the room the body has along an axis when it comes to stand [ahead] of the column's middle:
	 * [room] to both sides, but on the side of a ladder's plate none, and [opposite] on the other one.
	 */
	private fun back(ahead: Double, wall: Int, room: Double, opposite: Double): Double {
		if (!climb.ladder || wall == 0) return if (abs(ahead) > room) -Math.signum(ahead) else 0.0
		return if (ahead * wall > PLATE_ROOM) -wall.toDouble() else if (ahead * wall < -opposite) wall.toDouble() else 0.0
	}

	/** As [back], on the floor in front of the column: a wall there holds the body in its room. */
	private fun align(ahead: Double, wall: Int): Double =
		if (hall && ahead * wall < 0.0) 0.0 else back(ahead, wall, SNEAK_STEP, if (shaft) WALL_ROOM else 2 * SNEAK_STEP)

	/** Off the column without touching the plate, which lifts the body, nor what is beside the way out. */
	private fun offPlate(ahead: Double, wall: Int): Double =
		if (climb.ladder && wall != 0 && ahead * wall > -OFF_PLATE) -wall.toDouble() else if (abs(ahead) > ROOM) -Math.signum(ahead) else 0.0

	/** The feet are neither on a rung nor on anything else while they should climb: pushed out of the column, or a block is gone. [falls]: beside it and below the rungs. */
	private fun offColumn(y: Double, x: Double, z: Double, onGround: Boolean, falls: Boolean): Boolean {
		val between = (falls || y > climb.lowest + 0.05) && y < climb.highest + 1.0
		val climbs = WalkClimb.climbs(cells, floor(x).toInt(), floor(y).toInt(), floor(z).toInt())
		offTicks = if (between && !onGround && !climbs) offTicks + 1 else 0
		if (offTicks < OFF_TICKS) return false
		fail("off the climb at ${Traveler.fmt(y)}")
		return true
	}

	// ── Off it ──────────────────────────────────────────────────────────

	/** The camera turns to the floor beside the column. */
	private fun leave(y: Double) {
		begin(Phase.EXIT)
		lookX = outX
		lookZ = outZ
		base = EtherwarpRays.yawOf(lookX.toDouble(), lookZ.toDouble())
		// W leads a hair away from the ladder's plate, never against it: a fast body on the floor beside it steps up onto that.
		val offPlate = if (climb.ladder) outZ * wallX - outX * wallZ else 0
		aside = if (offPlate == 0) aside.coerceIn(-MIN_ASIDE, MIN_ASIDE) else offPlate * MIN_ASIDE
		wanderTicks = EXIT_TICKS
		yaw = Mth.wrapDegrees(base + aside)
		pitch = MIN_OUT + random.nextFloat() * (MAX_OUT - MIN_OUT)
		leftAt = y
	}

	/** Onto the floor beside the column, forwards: the camera is there or nearly when the feet are at its height. */
	private fun exit(x: Double, y: Double, z: Double, vx: Double, vz: Double, bodyYaw: Float, onGround: Boolean, inColumn: Boolean) {
		// A fast body may land a little beyond it.
		val near = abs(x - BlockPos.getX(climb.to) - 0.5) < NEAR && abs(z - BlockPos.getZ(climb.to) - 0.5) < NEAR
		if (near && !inColumn && onGround && y > endFeet - FEET && y < endFeet + BESIDE_FLOOR) return done()
		if (!near && !inColumn && onGround) return fail("past the floor beside it")
		if (phaseTicks > EXIT_TICKS) return fail("not off to the side")
		if (y < minOf(leftAt, endFeet) - 1.5) return fail("fell past the floor beside it")
		if (inColumn && abs(Mth.wrapDegrees(bodyYaw - base)) > FACING) {
			if (onGround) return
			// Not over the last rung, nor past the floor: there it would hop or fall.
			jump = y < endFeet - HOLD_BELOW
			sneak = !jump && y < endFeet + HOLD_HEIGHT
			return
		}
		// Until it touches the floor's edge the jump key keeps it at that height.
		jump = climb.isUp && inColumn && !onGround && y < endFeet
		// Down, the last rung is the last hold: there it goes on over to the floor sneaking.
		sneak = endsOnRung && inColumn && !onGround && y < endFeet + HOLD_HEIGHT
		// Under what is over the way out it slides on.
		if (inColumn && !onGround && y > endFeet && !Transmission.noCollision(cells, x + outX * PROBE, y, z + outZ * PROBE)) return
		val drift = if (onGround) COAST else DRIFT
		press(
			outX + if (outX == 0) offPlate(x - middleX + vx * drift, wallX) else 0.0,
			outZ + if (outZ == 0) offPlate(z - middleZ + vz * drift, wallZ) else 0.0,
		)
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
			aside = (aside + (if (random.nextBoolean()) 1 else -1) * restless * (1.0f + random.nextFloat() * 2.0f)).coerceIn(-restless * MAX_ASIDE, restless * MAX_ASIDE)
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
		/** Of a body's speed on the ground this much is left a tick later. */
		private const val GROUND_KEEP = 0.546
		/** The sneaking-speed attribute: one tick after the key as well the body still moves with it. */
		private const val SNEAK_SPEED = 0.3
		/** The deepest fall is seen well before. */
		private const val AHEAD_TICKS = 40
		/** From beside a ladder the feet may come this far into its column. */
		private const val BEYOND = 0.8
		/** On a ladder nine tenths of a drift stay and a key only pushes 0.02: the side key looks this many ticks ahead, the slide down fewer. */
		private const val DRIFT = 8.0
		private const val SLIDE = 3.0

		/** Half of what the shortest sneaking step at Speed 500 moves: nearer to the middle no key brings the body. */
		private const val SNEAK_STEP = 0.165
		/** The body touches a ladder's plate this far beyond the middle, less a hair. */
		private const val PLATE_ROOM = 0.01
		private const val OFF_PLATE = 0.04
		/** And a full wall this far: across from the ladder, or behind vines. */
		private const val WALL_ROOM = 0.19
		private const val ALIGNED = 0.18
		/** From this far beside the middle the camera's lead takes a fast body out of the column before it is at the wall. */
		private const val AT_SIDE = 0.25
		private const val PLATE_MIDDLE = 0.14
		private const val SIDE = 0.1
		/** The body is 0.2 smaller than its cell to each side. */
		private const val ROOM = 0.17
		private const val PRESS = 1.0E-3

		private const val EDGE_DEPTH = 0.05
		private const val STILL_TICKS = 2
		/** Blocks beyond the edge from which the body looks straight down the column: at three tenths it falls. */
		private const val OVER = 0.05
		private const val STANDS = 0.02
		private const val MAX_SNEAK_TICKS = 3
		private const val RUNNING = 0.15
		private const val ALIGN_AT = -1.0
		private const val NEAR_EDGE = -0.7
		private const val TAPPED = 0.05
		private const val SLIDE_OFF = 0.03
		private const val PAST = 1.3
		private const val ENTER_TICKS = 80
		/** A shelf or a step this far under the first cell is still its floor. */
		private const val AT_FLOOR = 1.2

		/** The middle of the body this far over the upper cell before the way goes on. */
		const val INSIDE = 0.2
		private const val FEET = 0.1
		private const val HOLD_HEIGHT = 0.2
		/** What is this far under the feet stops them within a tick. */
		private const val LEDGE_AHEAD = 0.2

		/** The camera is this near to the way off (degrees) when W goes down, and takes about this long to there. */
		private const val FACING = 50.0f
		private const val TURN_ASIDE_TICKS = 5
		private const val TURN_BACK_TICKS = 11
		private const val UP_A_TICK = 0.1176
		private const val DOWN_A_TICK = 0.15
		/** On the last rung the feet wait this far below the floor for a camera that is late. */
		private const val HOLD_BELOW = 0.25
		/** Down it slides this far while W takes it over to the floor. */
		private const val WALK_OFF = 0.7
		/** Below the edge it came over. */
		private const val CLEAR = 1.0
		private const val PROBE = 0.3
		private const val MIN_OUT = 5.0f
		private const val MAX_OUT = 25.0f

		private const val GAIN = 0.5
		private const val SINK_TICKS = 6
		private const val STUCK_TICKS = 10
		private const val SLOW_STUCK_TICKS = 24
		private const val LET_GO_TICKS = 4
		/** Down, where a ledge holds the body. */
		private const val HELD_TICKS = 40
		private const val OFF_TICKS = 2
		private const val EXIT_TICKS = 60
		private const val NEAR = 1.2
		/** On a block beside the way the feet stand this much over the floor they leave onto. */
		private const val BESIDE_FLOOR = 1.05
		private const val SLACK_TICKS = 80
	}
}

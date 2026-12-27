package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import java.util.EnumSet
import java.util.Random
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/**
 * The way out when a walk gets nowhere and nobody knows why (pure, unit-tested): a block the walker reads wrongly, a mob,
 * a boat, a corner. [stands] notices it, [next] says what is tried, one thing after the other at the same place:
 *
 * | Step | Keys |
 * |---|---|
 * | [Step.BACK_OFF] | a moment nothing, then one step away from where the feet were heading, where there is room for it |
 * | [Step.STEP_ASIDE] | a moment nothing, then one step sideways and a little back, to the side with more room |
 * | [Step.HOP] | the caller's etherwarp or transmission away from here |
 * | [Step.JUMP] | a little back, then a jump forwards and to one side: only where no teleport helps |
 * | [Step.WARP] | the caller's `/warp` on the same island |
 * | [Step.ALARM] | none: the trip is over, the player is called |
 *
 * Where something hurts the hop comes first, and the rest after it. No step goes into anything harmful: it is looked at before
 * it begins, and every tick of its keys is walked ahead with the body ([safe]).
 *
 * After each of them the caller plans again. What the feet stalled on gets dear ([prices]), so the next way goes around it
 * unless that is far; when they stall there again it is [banned] for the trip ([ban]), until nothing else leads on
 * ([giveIn]). A stall elsewhere, or later, begins with the first step again. The camera stays where it is: people press S or A, they do not turn round. A step is about as long at
 * every speed; lengths and sides are drawn.
 */
internal class WalkRescue(private val banned: LongOpenHashSet = LongOpenHashSet(), private val random: Random = Random()) {
	enum class Step { BACK_OFF, STEP_ASIDE, HOP, JUMP, WARP, ALARM }

	/** Forward (+1) / back (-1), left (+1) / right (-1), as [WalkSteering] has them. */
	var forward = 0
		private set
	var left = 0
		private set
	var jump = false
		private set
	var sneak = false
		private set

	/** Blocks of the way done so far, by [stands]. */
	var progress = 0.0
		private set
	private var lastY = Double.NaN
	/** The lowest the feet were since they last got further. */
	private var lowest = Double.NaN
	/** Where the way is measured from again after the feet were pushed back, the ticks they get no further from there, and all ticks without a new best. */
	private var mark = 0.0
	/** They came up from there once since the last best: back again they go to and fro. */
	private var cameUp = false
	private var stillTicks = 0.0
	private var slowTicks = 0.0
	/** Ticks for which standing still means nothing (a teleport just came). */
	private var graceTicks = 0

	private var last: Step? = null
	private var placeX = 0.0
	private var placeY = 0.0
	private var placeZ = 0.0
	private var placeTick = 0L
	/** The steps on the feet are tried a second time, with the other side: there is no `/warp` here. */
	private var again = false
	private var warped = false
	/** The steps that were begun or left out at this place, and the stalls here so far. */
	private val passed = EnumSet.noneOf(Step::class.java)
	private var stallsHere = 0
	/** Stalls since the way to go last got [GAIN] blocks shorter, and how long it was then. */
	private var stalls = 0
	private var shortest = Double.MAX_VALUE
	private var hurtTick = Long.MIN_VALUE / 2

	/** The step on the feet under way: its tick, how long nothing is pressed, how long it takes, and where it goes. */
	private var moveTick = 0
	private var pause = 0
	private var length = 0
	/** Blocks the step on the feet goes, and where it began and the body was a tick ago. */
	private var reach = 0.0
	private var fromX = 0.0
	private var fromZ = 0.0
	private var lastX = 0.0
	private var lastZ = 0.0
	private var toX = 0.0
	private var toZ = 0.0
	private var backX = 0.0
	private var backZ = 0.0
	/** +1: to the left of the way, -1: to the right; kept, so the next time it is the other one. */
	private var side = 0
	private var cell = NO_CELL
	/** That very cell, not just any the walker knows. */
	private var exactly = false
	/** The step goes on until no cobweb holds the body any more. */
	private var untilFree = false
	/** The line to that cell goes up by more than a step, or down over an edge. */
	private var lineJumps = false
	private var lineDrops = false
	/** Cells the feet did not get to from here. */
	private val missed = LongOpenHashSet()
	/** Sneak was down in the last tick: the body crouches a tick after the key, and pushes slowly for a tick after it. */
	private var crouched = false
	private var ahead: WalkMotion? = null
	private var aheadCells: WarpCells? = null

	private val bans = ArrayList<LongArray>()
	private val dear = LongOpenHashSet()
	/** The way the feet stalled on last and the cell of it behind what they stalled on ([behindStall]). */
	private var stalledOn: WalkPath? = null
	private var behind = 0

	// ── Noticing ────────────────────────────────────────────────────────

	/** A new way under the feet: progress starts at nothing again. */
	fun begin() {
		progress = 0.0
		mark = 0.0
		cameUp = false
		stillTicks = 0.0
		slowTicks = 0.0
		lastY = Double.NaN
		lowest = Double.NaN
	}

	/** A new trip: nothing is banned, nothing was tried. */
	fun reset() {
		begin()
		elsewhere()
		warped = false
		stalls = 0
		shortest = Double.MAX_VALUE
		graceTicks = 0
		hurtTick = Long.MIN_VALUE / 2
		forgetBans()
	}

	/** A teleport brought the feet here (a warp, the server's correction): they may stand for a moment. */
	fun landed() {
		stillTicks = 0.0
		slowTicks = 0.0
		graceTicks = GRACE_TICKS
	}

	/** The `/warp` out came: a new start, but the last one of this trip. */
	fun warpedOut() {
		reset()
		warped = true
		landed()
	}

	/**
	 * Once per tick on the way: the feet got no further for [STALL_TICKS], [progress] blocks along it, also when they go to and
	 * fro on the spot; feet that stand with the [keys] up for no reason count double, not those that [sneaks] holds at an edge
	 * before they creep on. A way that is only slow is no stall: a body pushed back ([PUSHED]) that walks up again counts as
	 * getting on, ticks do not count while it rises or falls, stands for a camera that [turns] or [waits] (a warp being aimed);
	 * in a cobweb ([held]) it takes longer. [SLOW_TICKS] without getting further than ever before are a stall in any case, also
	 * up and down on the spot: only a real fall, deeper all the time, is none.
	 *
	 * A body that [floats] is slow, and bobs up and down as it goes on: every tick counts, for less. Without the [keys] it comes up
	 * or waits for the camera to come round, which takes as long as it takes.
	 */
	fun stands(
		progress: Double, y: Double, held: Boolean = false, waits: Boolean = false, keys: Boolean = true, turns: Boolean = false, sneaks: Boolean = false,
		floats: Boolean = false,
	): Boolean {
		val risen = if (lastY.isNaN()) 0.0 else y - lastY
		val falls = risen < -AIR_STEP && y < lowest
		lastY = y
		lowest = if (lowest.isNaN()) y else minOf(lowest, y)
		if (progress > this.progress + PROGRESS_STEP || waits) {
			this.progress = maxOf(this.progress, progress)
			mark = progress
			cameUp = false
			stillTicks = 0.0
			slowTicks = 0.0
			lowest = y
			return false
		}
		if (graceTicks > 0) {
			graceTicks--
			return false
		}
		if (floats && !keys) return false
		// By shares of what the body may take where it is: in and out of the water they go on.
		if (!falls) slowTicks += if (floats) SLOW_TICKS / FLOAT_SLOW_TICKS else 1.0
		if (abs(risen) > AIR_STEP && !floats) return slowTicks >= SLOW_TICKS
		if (progress > mark + PROGRESS_STEP && progress < this.progress - PUSHED) {
			mark = progress
			cameUp = true
			stillTicks = 0.0
		} else {
			if (!cameUp) mark = minOf(mark, progress)
			val share = if (floats) STALL_TICKS / FLOAT_STALL_TICKS else 1.0
			if (keys) stillTicks += share else if (!turns) stillTicks += if (sneaks) 1.0 else 2.0
		}
		return stillTicks >= (if (held) HELD_STALL_TICKS else STALL_TICKS) || slowTicks >= SLOW_TICKS
	}

	/** The feet stand for something else this tick (a way that is being planned). */
	fun waits() {
		stillTicks = 0.0
		slowTicks = 0.0
	}

	/** Ticks without progress so far. */
	val standing: Int get() = stillTicks.toInt()

	/** The body lost health at [tick]; true when that happens again and again while it stands: away from here ([next]'s hurt). */
	fun hurts(tick: Long): Boolean {
		val again = tick - hurtTick in 1..HURT_TICKS
		hurtTick = tick
		return again
	}

	// ── Choosing ────────────────────────────────────────────────────────

	/**
	 * What is tried now, for a body at ([x], [y], [z]) that wanted to go ([dx], [dz]) with [remaining] blocks of way left. [hop]
	 * and [warp] start the caller's teleports and say whether there is one; the steps on the feet run through [tick].
	 * [hurt]: something here hurts, so the hop comes first. [onlyWarps]: the feet get nowhere from here.
	 */
	fun next(
		cells: WarpCells, tick: Long, x: Double, y: Double, z: Double, dx: Double, dz: Double, remaining: Double,
		hop: () -> Boolean, warp: () -> Boolean, hurt: Boolean = false, onlyWarps: Boolean = false,
	): Step {
		if (last == null || tick - placeTick > SAME_TICKS || hypot(hypot(x - placeX, z - placeZ), y - placeY) >= SAME_PLACE) elsewhere()
		placeX = x
		placeY = y
		placeZ = z
		placeTick = tick
		if (remaining < shortest - GAIN) {
			shortest = remaining
			stalls = 0
		}
		val length = hypot(dx, dz).coerceAtLeast(1.0E-6)
		val ux = dx / length
		val uz = dz / length
		stalls++
		stallsHere++
		// Enough of a trip that stalls here and there without getting nearer: hops, and when they do not do it the warp.
		val feet = !onlyWarps && stalls <= MAX_STALLS
		val hops = stalls <= MAX_STALLS + MAX_HOPS
		var step = begin(if (hurt) HURT_ORDER else ORDER, feet, hops, cells, x, y, z, ux, uz, hop, warp)
		if (step == null && feet && !again && !warped && last != Step.WARP) {
			again = true
			passed.removeAll(ON_FOOT)
			step = begin(ORDER, true, hops = false, cells, x, y, z, ux, uz, hop, warp)
		}
		stillTicks = 0.0
		slowTicks = 0.0
		return (step ?: Step.ALARM).also { last = it }
	}

	/** The first step of [order] that was not at this place yet and can be done; null when none is left. */
	private fun begin(
		order: Array<Step>, feet: Boolean, hops: Boolean, cells: WarpCells, x: Double, y: Double, z: Double, ux: Double, uz: Double, hop: () -> Boolean, warp: () -> Boolean,
	): Step? = order.firstOrNull { step ->
		(step !in ON_FOOT || feet) && (step != Step.HOP || hops) && passed.add(step) && when (step) {
			Step.BACK_OFF -> backOff(cells, x, y, z, ux, uz)
			Step.STEP_ASIDE -> stepAside(cells, x, y, z, ux, uz)
			Step.HOP -> hop()
			Step.JUMP -> jump(cells, x, y, z, ux, uz)
			Step.WARP -> warp()
			Step.ALARM -> true
		}
	}

	/** Another place: every step may be tried again. */
	private fun elsewhere() {
		last = null
		again = false
		stallsHere = 0
		passed.clear()
		missed.clear()
	}

	/** The second time also against a wall: one that is none, read wrongly, would leave no step at all. */
	private fun backOff(cells: WarpCells, x: Double, y: Double, z: Double, ux: Double, uz: Double): Boolean {
		if (held(cells, x, y, z) && outOfWeb(cells, x, y, z, ux, uz)) return true
		if (room(cells, x, y, z, -ux, -uz) < MIN_ROOM && !(again && harmless(cells, x, y, z, -ux, -uz))) return false
		move(REACTION + draw(), if (inWater(cells, x, y, z)) SWIM_STEP_TICKS else STEP_TICKS)
		toX = -ux
		toZ = -uz
		return true
	}

	/**
	 * A body that hangs in a cobweb moves less than a hundredth of a block a tick: the shortest way out of it, through as many
	 * webs as it takes, on until it is free. Not where it would come down in fire or in nothing.
	 */
	private fun outOfWeb(cells: WarpCells, x: Double, y: Double, z: Double, ux: Double, uz: Double): Boolean {
		var least = Double.MAX_VALUE
		var ticks = 0
		for (direction in 0 until 8) {
			val length = hypot(WalkCells.DIRECTIONS_X[direction].toDouble(), WalkCells.DIRECTIONS_Z[direction].toDouble())
			val wx = WalkCells.DIRECTIONS_X[direction] / length
			val wz = WalkCells.DIRECTIONS_Z[direction] / length
			val steps = (1..WEB_STEPS).firstOrNull { !held(cells, x + wx * it * WEB_STEP, y, z + wz * it * WEB_STEP) } ?: continue
			if ((1..steps).any { !Transmission.noCollision(cells, x + wx * it * WEB_STEP, y, z + wz * it * WEB_STEP) || harms(cells, x + wx * it * WEB_STEP, y, z + wz * it * WEB_STEP, x, y, z, webs = true) }) continue
			val ground = groundUnder(cells, x + wx * steps * WEB_STEP, y, z + wz * steps * WEB_STEP, WEB_DEPTH, webs = true) ?: continue
			// Of two ways about as long the one that leads on, and rather through one more web than down.
			val far = steps * WEB_STEP - (wx * ux + wz * uz) * WEB_STEP + abs(y - ground) * 0.5
			if (far >= least) continue
			least = far
			ticks = steps * WEB_STEP_TICKS
			toX = wx
			toZ = wz
		}
		if (least == Double.MAX_VALUE) return false
		move(REACTION + draw(), WEB_TICKS + ticks)
		reach = Double.MAX_VALUE
		untilFree = true
		return true
	}

	private fun stepAside(cells: WarpCells, x: Double, y: Double, z: Double, ux: Double, uz: Double): Boolean {
		val leftRoom = roomAside(cells, x, y, z, ux, uz, 1)
		val rightRoom = roomAside(cells, x, y, z, ux, uz, -1)
		if (leftRoom <= 0.0 && rightRoom <= 0.0) return false
		val wider = if (leftRoom > rightRoom) 1 else -1
		val other = if (side != 0) -side else if (random.nextBoolean()) 1 else -1
		side = when {
			minOf(leftRoom, rightRoom) <= 0.0 -> wider
			again || abs(leftRoom - rightRoom) < SAME_ROOM -> other
			else -> wider
		}
		move(REACTION + draw(), if (inWater(cells, x, y, z)) SWIM_STEP_TICKS else STEP_TICKS)
		toX = uz * side - ux * ASIDE_BACK
		toZ = -ux * side - uz * ASIDE_BACK
		return true
	}

	/** Not where a jump does nothing (a liquid, a cobweb) or hits the head, and not towards a hole. */
	private fun jump(cells: WarpCells, x: Double, y: Double, z: Double, ux: Double, uz: Double): Boolean {
		if (sinks(cells, x, y, z) || !Transmission.noCollision(cells, x, y + JUMP_ROOM, z)) return false
		val first = if (side != 0) -side else if (random.nextBoolean()) 1 else -1
		for (way in intArrayOf(first, -first)) {
			val jumpX = ux + uz * way * JUMP_ASIDE
			val jumpZ = uz - ux * way * JUMP_ASIDE
			if (roomAside(cells, x, y, z, ux, uz, way) <= 0.0 || !hasFloor(cells, x, y, z, jumpX, jumpZ)) continue
			side = way
			move(REACTION + draw(), JUMP_TICKS)
			toX = jumpX
			toZ = jumpZ
			// A little run-up, unless something harmful is behind the feet.
			val back = if (harmless(cells, x, y, z, -ux, -uz)) 1.0 else 0.0
			backX = -ux * back
			backZ = -uz * back
			return true
		}
		return false
	}

	/**
	 * The body at ([x], [y], [z]) stands on something no plan can start from (a fence, a head, the inside of a cauldron): straight
	 * to the nearest cell the walker knows that a clear [line] leads to, at most [maxDrop] down, and not to one it did not get to
	 * before. In a cobweb the shortest way out of it. False when there is none; [tick] ends once it is there.
	 */
	fun toKnownCell(cells: WarpCells, x: Double, y: Double, z: Double, maxDrop: Int): Boolean {
		if (held(cells, x, y, z)) return outOfWeb(cells, x, y, z, 0.0, 0.0).also { if (it) last = Step.BACK_OFF }
		val bx = floor(x).toInt()
		val by = floor(y).toInt()
		val bz = floor(z).toInt()
		val near = ArrayList<Pair<Double, Long>>()
		for (cx in bx - CELL_REACH..bx + CELL_REACH) for (cz in bz - CELL_REACH..bz + CELL_REACH) for (cy in by - maxDrop.coerceAtMost(CELL_DEPTH)..by + CELL_REACH) {
			val cell = BlockPos.asLong(cx, cy, cz)
			if (cell in missed || !WalkCells.standable(cells, cx, cy, cz)) continue
			val rise = WalkCells.feetY(cells, cx, cy, cz) - y
			if (rise <= MAX_RISE) near += hypot(cx + 0.5 - x, cz + 0.5 - z) + abs(rise) * 0.5 to cell
		}
		near.sortBy { it.first }
		val cell = near.firstOrNull { line(cells, x, y, z, it.second, maxDrop) }?.second ?: return false
		move(0, if (sinks(cells, x, y, z)) HELD_STALL_TICKS else TO_CELL_TICKS, cell)
		return true
	}

	/**
	 * No way begins at [standing], where the feet at ([x], [y], [z]) came to rest out of a stall (a ledge beside it): straight
	 * back to the last cell of [path] they came through on their first [progress] blocks. False when that is too far or high, or
	 * no clear [line] leads there.
	 */
	fun toWay(cells: WarpCells, path: WalkPath, progress: Double, standing: Long, x: Double, y: Double, z: Double, maxDrop: Int): Boolean {
		val at = path.cellAt(progress)
		for (index in at downTo (at - WAY_BACK).coerceAtLeast(0)) {
			val cell = path.cells[index]
			val cx = BlockPos.getX(cell)
			val cz = BlockPos.getZ(cell)
			if (cell == standing || cell in missed || WalkCells.feetY(cells, cx, BlockPos.getY(cell), cz) - y > MAX_RISE || hypot(cx + 0.5 - x, cz + 0.5 - z) > SAME_PLACE) continue
			if (!line(cells, x, y, z, cell, maxDrop)) continue
			move(0, TO_CELL_TICKS, cell)
			exactly = true
			return true
		}
		return false
	}

	/**
	 * A body gets straight from ([x], [y], [z]) into [cell]: over a floor all the way, steps and jumps of up to [MAX_RISE] up and
	 * falls of up to [maxDrop] down, past every wall and through nothing harmful. [lineJumps], [lineDrops]: what it takes.
	 */
	private fun line(cells: WarpCells, x: Double, y: Double, z: Double, cell: Long, maxDrop: Int): Boolean {
		lineJumps = false
		lineDrops = false
		val dx = BlockPos.getX(cell) + 0.5 - x
		val dz = BlockPos.getZ(cell) + 0.5 - z
		val samples = (hypot(dx, dz) / LINE_STEP).toInt() + 1
		var feet = y
		for (sample in 1..samples) {
			val px = x + dx * sample / samples
			val pz = z + dz * sample / samples
			var over = feet
			while (!Transmission.noCollision(cells, px, over, pz)) {
				over += RISE_STEP
				if (over > feet + MAX_RISE) return false
			}
			if (over > feet + WalkCells.STEP_HEIGHT) lineJumps = true
			if (harms(cells, px, over, pz, x, y, z)) return false
			val ground = groundUnder(cells, px, over, pz, maxDrop) ?: return false
			if (ground < y - maxDrop) return false
			if (ground < feet - WalkCells.STEP_HEIGHT) lineDrops = true
			feet = ground
		}
		return abs(feet - WalkCells.feetY(cells, cell)) < WalkCells.STEP_HEIGHT
	}

	private fun move(pause: Int, ticks: Int, cell: Long = NO_CELL) {
		moveTick = 0
		exactly = false
		untilFree = false
		this.pause = pause
		length = pause + ticks
		this.cell = cell
		reach = MIN_STEP + random.nextDouble() * (MAX_STEP - MIN_STEP)
	}

	private fun draw(): Int = random.nextInt(3) - 1

	// ── Moving ──────────────────────────────────────────────────────────

	/**
	 * The keys of the step under way for the next tick of [body]; false once it is over and the next plan may come. One that is
	 * [afloat] drifts for a moment at most: it falls off no edge, and sneaking would only sink it.
	 */
	fun tick(cells: WarpCells, body: WalkSteering.Body, afloat: Boolean = false): Boolean {
		forward = 0
		left = 0
		jump = false
		sneak = false
		if (moveTick == 0) crouched = false
		val goes = if (cell != NO_CELL) tickToCell(cells, body) else tickStep(cells, body)
		if (!goes) return false
		moveTick++
		if (afloat) {
			jump = false
			sneak = false
			crouched = false
			val length = hypot(toX, toZ).coerceAtLeast(1.0E-6)
			return !harms(cells, body.x + toX / length * DRIFT, body.y, body.z + toZ / length * DRIFT, body.x, body.y, body.z)
		}
		val goesOn = safe(cells, body) || creeps(cells, body)
		crouched = sneak
		// Held in front of what harms or at an edge: not there again.
		if (!goesOn && cell != NO_CELL) missed.add(cell)
		return goesOn
	}

	/** Not into what harms and not off an edge: as far as a sneaking step goes, then no further. A jump that is none any more ends. */
	private fun creeps(cells: WarpCells, body: WalkSteering.Body): Boolean {
		val leaps = cell == NO_CELL && last == Step.JUMP && moveTick > pause
		jump = false
		sneak = true
		if (!leaps && crouched && safe(cells, body)) return true
		forward = 0
		left = 0
		return !crouched || hypot(body.vx, body.vz) > AT_REST
	}

	private fun tickToCell(cells: WarpCells, body: WalkSteering.Body): Boolean {
		val feet = if (body.onGround) WalkCells.standingCell(cells, body.x, body.y, body.z) else null
		val there = !exactly || feet == cell && body.y - WalkCells.feetY(cells, cell) < WalkCells.STEP_HEIGHT
		if (feet != null && there) return false
		if (moveTick >= length) {
			missed.add(cell)
			return false
		}
		toX = BlockPos.getX(cell) + 0.5 - body.x
		toZ = BlockPos.getZ(cell) + 0.5 - body.z
		if (moveTick == 0) {
			fromX = body.x
			fromZ = body.z
		}
		val slides = if (moveTick == 0) 0.0 else hypot(body.x - lastX, body.z - lastZ) * GLIDE
		lastX = body.x
		lastZ = body.z
		// Up only over what no step gets over, or when the feet did not move: then something holds them that looks passable.
		jump = moveTick in CELL_JUMP && !sinks(cells, body.x, body.y, body.z) && (lineJumps || hypot(body.x - fromX, body.z - fromZ) < STUCK)
		val far = hypot(toX, toZ)
		// The slide goes the rest: on a narrow way the run must not end behind the cell.
		if (slides < AT_REST || far > slides + TAP) press(body.yaw, toX, toZ)
		sneak = !lineDrops && !lineJumps && body.onGround && !stays(cells, body.x, body.y, body.z, toX, toZ, minOf(EDGE_LOOK, far))
		return true
	}

	private fun tickStep(cells: WarpCells, body: WalkSteering.Body): Boolean {
		if (moveTick >= length || untilFree && !held(cells, body.x, body.y, body.z)) return false
		val x = body.x
		val z = body.z
		val jumps = last == Step.JUMP
		val begins = moveTick <= if (jumps) 0 else pause
		if (begins) {
			fromX = x
			fromZ = z
		}
		// With the keys up now the body slides on to where the step was to go.
		val far = !begins && hypot(x - fromX, z - fromZ) + hypot(x - lastX, z - lastZ) * GLIDE >= reach
		lastX = x
		lastZ = z
		if (far && !jumps) return false
		if (moveTick >= pause) {
			jump = jumps && moveTick < pause + JUMP_KEY_TICKS
			// A jump goes only as far as the floor was looked at ([hasFloor]), also at Speed 400.
			if (!jumps || hypot(x - fromX, z - fromZ) < JUMP_FAR) press(body.yaw, toX, toZ)
		} else if (jumps && !far) {
			press(body.yaw, backX, backZ)
		}
		// Down already before the keys: the server takes the Autostep step away a few ticks after the sneak.
		sneak = body.onGround && if (!jumps) !stays(cells, x, body.y, z, toX, toZ) else moveTick < pause && !stays(cells, x, body.y, z, backX, backZ)
		return true
	}

	/**
	 * A tick of the keys and the slide after it: the body goes through nothing harmful and a step stays on its ground, at most a block
	 * lower; a jump and the way to a cell may fall no deeper than [WalkPhysics.rescueDrop]. In harm already it has to get out.
	 */
	private fun safe(cells: WarpCells, body: WalkSteering.Body): Boolean {
		if (harms(cells, body.x, body.y, body.z)) return true
		if (aheadCells !== cells) {
			aheadCells = cells
			ahead = WalkMotion(cells)
		}
		val ahead = ahead ?: return true
		// In the air (over the edge, in a cobweb) it comes down there in any case.
		val deepest = if (cell == NO_CELL && last != Step.JUMP && body.onGround) STEP_DOWN else body.physics.rescueDrop.toDouble()
		ahead.place(body.x, body.y, body.z)
		ahead.vx = body.vx
		ahead.vy = body.vy
		ahead.vz = body.vz
		ahead.onGround = body.onGround
		ahead.fallen = body.fallen
		ahead.friction = body.friction
		ahead.stepHeight = body.stepHeight
		ahead.gravity = body.physics.gravity
		ahead.jumpStrength = body.physics.jumpStrength
		ahead.speed = body.physics.speed
		ahead.sprinting = false
		val push = TravelKeys.keyPush(body.yaw, forward, left, TravelKeys.keyInputScale(forward, left, crouched, 0.3))
		ahead.tick(push[0], push[1], jump, body.yaw, sneak)
		repeat(SAFE_TICKS) {
			if (ahead.cameThrough { x, z -> harms(cells, x, ahead.y, z, webs = untilFree) } || body.y - ahead.y > deepest) return false
			if (ahead.onGround && hypot(ahead.vx, ahead.vz) < SLID) return true
			ahead.tick(0.0, 0.0, sneak = sneak)
		}
		return true
	}

	private fun press(yaw: Float, dx: Double, dz: Double) {
		val keys = TravelKeys.keyAxes(yaw, dx, dz, hypot(dx, dz) * TravelKeys.KEY_DEADZONE)
		forward = keys[0]
		left = keys[1]
	}

	private fun stays(cells: WarpCells, x: Double, y: Double, z: Double, dx: Double, dz: Double, far: Double = EDGE_LOOK): Boolean {
		val length = hypot(dx, dz).coerceAtLeast(1.0E-6)
		return WalkEdges.staysOn(cells, x, y, z, dx / length * far, dz / length * far)
	}

	// ── Ways ────────────────────────────────────────────────────────────

	/**
	 * What the feet at ([x], [z]) in cell [feet] (null: none) stalled on, the step of [path] in segment [segment] they are at,
	 * gets dear the first time and is banned when they stall here again, or [at] once; the cells behind it only get dear. Returns
	 * the cell of the path it leads to, kept as [behindStall].
	 */
	fun ban(path: WalkPath, segment: Int, x: Double, z: Double, feet: Long?, at: Boolean = false): Int {
		val nearest = EtherwarpHops.nearestIndex(path, x, z, path.waypoints[(segment - 1).coerceAtLeast(0)], path.waypoints[segment.coerceAtMost(path.waypoints.size - 1)])
		val next = nearest + 1
		if (next >= path.cells.size) return nearest
		stalledOn = path
		behind = next
		if (!at && stallsHere <= 1) {
			dear.add(path.cells[next])
			return next
		}
		ban(path.cells[nearest], path.cells[next])
		if (feet != null && feet != path.cells[next]) ban(feet, path.cells[next])
		if (!at) for (index in next until (next + (last?.ordinal ?: 0).coerceAtMost(2)).coerceAtMost(path.cells.size - 1)) dear.add(path.cells[index])
		return next
	}

	/** The first cell of [path] behind what the feet stalled on last, 0 when that was on another way: back onto it only from there on. */
	fun behindStall(path: WalkPath): Int = if (path === stalledOn) behind else 0

	private fun ban(from: Long, to: Long) {
		val edge = WalkSearch.edgeKey(from, to)
		if (banned.add(edge)) bans += longArrayOf(edge, to)
	}

	/** No way without the banned steps: they are allowed again, at a price ([prices]). False when none was banned. */
	fun giveIn(): Boolean {
		if (bans.isEmpty()) return false
		for ((edge, to) in bans) {
			banned.remove(edge)
			dear.add(to)
		}
		bans.clear()
		return true
	}

	/** What standing in a cell the feet stalled at costs a plan (ticks), 0 for all others; as it is now, for the planner's thread. */
	fun prices(): (x: Int, y: Int, z: Int) -> Double {
		if (dear.isEmpty()) return { _, _, _ -> 0.0 }
		val dear = LongOpenHashSet(dear)
		return { x, y, z -> if (dear.contains(BlockPos.asLong(x, y, z))) PRICE_TICKS else 0.0 }
	}

	private fun forgetBans() {
		for ((edge, _) in bans) banned.remove(edge)
		bans.clear()
		dear.clear()
		stalledOn = null
	}

	companion object {
		private const val NO_CELL = Long.MIN_VALUE

		private val ORDER = arrayOf(Step.BACK_OFF, Step.STEP_ASIDE, Step.HOP, Step.JUMP, Step.WARP)
		private val HURT_ORDER = arrayOf(Step.HOP, Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP, Step.WARP)
		private val ON_FOOT: Set<Step> = EnumSet.of(Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP)

		/** The way along the path must grow by [PROGRESS_STEP] blocks in this many ticks. */
		const val STALL_TICKS = 16
		const val SLOW_TICKS = 60
		/** The same in the water, where a block takes about 10 ticks, up to 30 against a current, and the way up a bank 10 more. */
		const val FLOAT_STALL_TICKS = 40.0
		const val FLOAT_SLOW_TICKS = 150.0
		/** In a cobweb, which holds a body for up to 38 ticks a block. */
		const val HELD_STALL_TICKS = 60
		const val PROGRESS_STEP = 0.15
		/** So far behind where they were already the feet were pushed; nearer they stutter. */
		private const val PUSHED = 0.6
		private const val AIR_STEP = 0.1
		private const val GRACE_TICKS = 20

		/** A stall this near the last one and this soon after it is the same one. */
		const val SAME_PLACE = 3.0
		const val SAME_TICKS = 200L
		/** So many stalls without the way getting [GAIN] blocks shorter, and only a teleport is left. */
		const val MAX_STALLS = 12
		private const val MAX_HOPS = 2
		private const val GAIN = 8.0
		private const val HURT_TICKS = 20L

		/** A price that any way round of up to a few seconds beats. */
		const val PRICE_TICKS = 60.0

		/** Ticks until a player reacts (one more or less), and of the keys after it. */
		private const val REACTION = 2
		private const val STEP_TICKS = 10
		private const val SWIM_STEP_TICKS = 16
		/** A floating body drifts on at most this far (blocks) once the keys are up. */
		private const val DRIFT = 0.6
		/** A step out of the way goes about this far (blocks), a single tap of the key at Speed 400; a body slides on for so many times its last tick's move. */
		private const val MIN_STEP = 0.55
		private const val MAX_STEP = 0.85
		private const val GLIDE = 1.2
		private const val AT_REST = 0.05
		private const val TAP = 0.4
		/** Out of a cobweb: how far is looked (from the middle of five by five), how finely, how long the keys stay down at most, in all and for each step of a body that hangs in it, and how deep it may come down then. */
		private const val WEB_STEPS = 30
		private const val WEB_STEP = 0.1
		private const val WEB_TICKS = 20
		private const val WEB_STEP_TICKS = 24
		private const val WEB_DEPTH = 8
		private const val JUMP_TICKS = 10
		private const val JUMP_KEY_TICKS = 3
		private const val TO_CELL_TICKS = 30
		private val CELL_JUMP = 8..10

		/** Share of the way aside that goes back, and of the jump that goes aside. */
		private const val ASIDE_BACK = 0.5
		private const val JUMP_ASIDE = 0.7
		/** Rooms this close to each other are the same: the other side than last time. */
		private const val SAME_ROOM = 0.5
		private const val MAX_ROOM = 2.0
		private const val ROOM_STEP = 0.25
		/** A jump needs this much air over a standing body, and a floor at most this deep. */
		private const val JUMP_ROOM = 1.0
		private const val JUMP_DEPTH = 3
		/** So far in front of the middle of the body it touches what holds it up. */
		private const val LIP_AHEAD = 0.2
		private const val JUMP_REACH = 2
		/** With the keys up from here on it lands about there. */
		private const val JUMP_FAR = 1.2
		/** A step goes at most this far, also at Speed 500: with an edge nearer than that it is taken sneaking. */
		private const val EDGE_LOOK = 1.2

		private const val WAY_BACK = 4
		private const val CELL_REACH = 2
		private const val CELL_DEPTH = 3
		private const val MAX_RISE = 1.2
		/** Feet that moved less than this towards a cell are held by something. */
		private const val STUCK = 0.3
		/** The line to a cell is looked at this often, and what stands on it this fine. */
		private const val LINE_STEP = 0.2
		private const val RISE_STEP = 0.1
		/** Room for less than half a step back is none. */
		private const val MIN_ROOM = 0.25
		private const val HARM_STEP = 0.2
		private const val SAFE_TICKS = 40
		private const val STEP_DOWN = 1.1
		private const val BODY_HEIGHT = 1.8
		private const val SLID = 0.003
		private const val EPSILON = 1.0E-3
		/** A body this deep in a block is in it (vanilla). */
		private const val TOUCH = 1.0E-5
		/** Deep enough for the flat blocks that burn or poke the feet on them (magma, a campfire). */
		private const val UNDERFOOT = 0.2

		/** Some part of the body is in a cobweb. */
		fun held(cells: WarpCells, x: Double, y: Double, z: Double): Boolean {
			val half = WalkCells.BODY_HALF_WIDTH - TOUCH
			return (floor(x - half).toInt()..floor(x + half).toInt()).any { cx ->
				(floor(z - half).toInt()..floor(z + half).toInt()).any { cz ->
					(floor(y).toInt()..floor(y + BODY_HEIGHT).toInt()).any { cy -> cells.flags(cx, cy, cz) and WarpBlocks.STICKY != 0 }
				}
			}
		}

		/** What holds the feet up on their way towards ([dx], [dz]) is a lip too high for a step of [step] that a jump of [jump] blocks gets over. */
		fun onlyJumps(cells: WarpCells, x: Double, y: Double, z: Double, dx: Double, dz: Double, step: Double, jump: Double): Boolean {
			val length = hypot(dx, dz)
			if (length < 1.0E-6 || jump <= step) return false
			val px = x + dx / length * LIP_AHEAD
			val pz = z + dz / length * LIP_AHEAD
			return !Transmission.noCollision(cells, px, y + step, pz) && Transmission.noCollision(cells, px, y + jump, pz) && Transmission.noCollision(cells, x, y + jump, z)
		}

		/** Feet or head are in something a jump does not get out of (water, cobweb, powder snow, berries). */
		private fun sinks(cells: WarpCells, x: Double, y: Double, z: Double): Boolean =
			inside(cells, x, y, z) and (WarpBlocks.WATER or WarpBlocks.HARMFUL) != 0

		private fun inside(cells: WarpCells, x: Double, y: Double, z: Double): Int =
			cells.flags(floor(x).toInt(), floor(y).toInt(), floor(z).toInt()) or cells.flags(floor(x).toInt(), floor(y + 1.0).toInt(), floor(z).toInt())

		private fun inWater(cells: WarpCells, x: Double, y: Double, z: Double): Boolean {
			val at = floor(y).toInt()
			return (cells.flags(floor(x).toInt(), at, floor(z).toInt()) or cells.flags(floor(x).toInt(), at - 1, floor(z).toInt())) and WarpBlocks.WATER != 0
		}

		/** How far (blocks, at most [MAX_ROOM]) a body can go towards ([ux], [uz]) on the ground it stands on or through the water it is in, into nothing harmful. */
		private fun room(cells: WarpCells, x: Double, y: Double, z: Double, ux: Double, uz: Double): Double {
			val swims = inWater(cells, x, y, z)
			var room = 0.0
			while (room < MAX_ROOM) {
				val px = x + ux * (room + ROOM_STEP)
				val pz = z + uz * (room + ROOM_STEP)
				if (!Transmission.noCollision(cells, px, y, pz) && !Transmission.noCollision(cells, px, y + WalkCells.STEP_HEIGHT, pz)) break
				if (!WalkEdges.supported(cells, px, y, pz) && !(swims && inWater(cells, px, y, pz)) || harms(cells, px, y, pz, x, y, z)) break
				room += ROOM_STEP
			}
			return room
		}

		/** [room] to the [side] (1 left, -1 right) of ([ux], [uz]), or a little back as well, as the step goes: past the wall the feet press against. */
		private fun roomAside(cells: WarpCells, x: Double, y: Double, z: Double, ux: Double, uz: Double, side: Int): Double {
			val length = hypot(1.0, ASIDE_BACK)
			return maxOf(room(cells, x, y, z, uz * side, -ux * side), room(cells, x, y, z, (uz * side - ux * ASIDE_BACK) / length, (-ux * side - uz * ASIDE_BACK) / length))
		}

		/** As far as a step goes at most towards ([ux], [uz]) nothing harmful stands or lies. */
		private fun harmless(cells: WarpCells, x: Double, y: Double, z: Double, ux: Double, uz: Double): Boolean =
			(1..(EDGE_LOOK / HARM_STEP).toInt()).none { harms(cells, x + ux * it * HARM_STEP, y, z + uz * it * HARM_STEP, x, y, z) }

		/**
		 * The body at ([x], [y], [z]) is in something harmful, or stands on it with the middle; not counted where it already is at
		 * ([fromX], [fromY], [fromZ]), and what only holds it (a cobweb) not for a body that goes out through [webs].
		 */
		private fun harms(
			cells: WarpCells, x: Double, y: Double, z: Double, fromX: Double = Double.NaN, fromY: Double = Double.NaN, fromZ: Double = Double.NaN, webs: Boolean = false,
		): Boolean {
			val half = WalkCells.BODY_HALF_WIDTH - TOUCH
			for (cx in floor(x - half).toInt()..floor(x + half).toInt()) for (cz in floor(z - half).toInt()..floor(z + half).toInt()) {
				for (cy in floor(y + EPSILON).toInt()..floor(y + 1.0).toInt()) {
					val flags = cells.flags(cx, cy, cz)
					if (flags and WarpBlocks.HARMFUL == 0 || webs && flags and WarpBlocks.STICKY != 0) continue
					if (!covers(fromX, half, cx) || !covers(fromZ, half, cz) || fromY.isNaN() || cy !in floor(fromY).toInt()..floor(fromY + 1.0).toInt()) return true
				}
			}
			val under = cells.info(floor(x).toInt(), floor(y - UNDERFOOT).toInt(), floor(z).toInt())
			return under.flags and WarpBlocks.HARMFUL != 0 && under.boxes.isNotEmpty()
		}

		private fun covers(middle: Double, half: Double, cell: Int): Boolean = !middle.isNaN() && cell in floor(middle - half).toInt()..floor(middle + half).toInt()

		/** Height of the highest thing under the whole body at ([x], [y], [z]) that carries it, at most [deep] blocks down (through [webs]); null over nothing, water or something harmful. */
		private fun groundUnder(cells: WarpCells, x: Double, y: Double, z: Double, deep: Int, webs: Boolean = false): Double? {
			val half = WalkCells.BODY_HALF_WIDTH - EPSILON
			// Shapes taller than a block (a fence) reach up from the cell below.
			for (cy in floor(y + EPSILON).toInt() downTo floor(y - deep).toInt() - 1) {
				var top = Double.NEGATIVE_INFINITY
				var bad = false
				for (cx in floor(x - half).toInt()..floor(x + half).toInt()) for (cz in floor(z - half).toInt()..floor(z + half).toInt()) {
					val info = cells.info(cx, cy, cz)
					if (info.flags and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN or WarpBlocks.WATER) != 0 && !(webs && info.flags and WarpBlocks.STICKY != 0)) bad = true
					val boxes = info.boxes
					for (at in 0 until boxes.size - 5 step 6) {
						if (cx + boxes[at] >= x + half || cx + boxes[at + 3] <= x - half || cz + boxes[at + 2] >= z + half || cz + boxes[at + 5] <= z - half) continue
						if (cy + boxes[at + 4] <= y + RISE_STEP) top = maxOf(top, cy + boxes[at + 4])
					}
				}
				if (top >= y - deep) return top
				if (bad) return null
			}
			return null
		}

		/** Wherever a jump towards ([dx], [dz]) comes down there is a floor, not much lower. */
		private fun hasFloor(cells: WarpCells, x: Double, y: Double, z: Double, dx: Double, dz: Double): Boolean {
			val length = hypot(dx, dz)
			return (1..JUMP_REACH).all { ahead ->
				val cx = floor(x + dx / length * ahead).toInt()
				val cz = floor(z + dz / length * ahead).toInt()
				val by = floor(y).toInt()
				// The first block that stops a fall (a wall in front does too: the feet stay where they are).
				val column = (by + 1 downTo by - JUMP_DEPTH - 1).map { cells.flags(cx, it, cz) }
				val stop = column.indexOfFirst { it and WarpBlocks.PASSABLE == 0 }
				stop >= 0 && (0..stop).all { column[it] and (WarpBlocks.HARMFUL or WarpBlocks.WATER or WarpBlocks.UNKNOWN) == 0 }
			}
		}
	}
}

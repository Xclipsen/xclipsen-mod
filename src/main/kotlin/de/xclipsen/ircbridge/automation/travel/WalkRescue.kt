package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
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
 * | [Step.BACK_OFF] | a moment nothing, then away from where the feet were heading |
 * | [Step.STEP_ASIDE] | a moment nothing, then sideways and a little back, to the side with more room |
 * | [Step.JUMP] | a little back, then a jump forwards and to one side |
 * | [Step.HOP] | the caller's etherwarp or transmission away from here |
 * | [Step.WARP] | the caller's `/warp` on the same island |
 * | [Step.ALARM] | none: the trip is over, the player is called |
 *
 * After each of them the caller plans again. What the feet stalled on is [banned] for the trip ([ban]), so the same way
 * does not come again; when nothing else leads on, it only gets dear ([giveIn]). A stall elsewhere, or later, begins with the
 * first step again. The camera stays where it is: people press S or A, they do not turn round. Lengths and sides are drawn.
 */
internal class WalkRescue(private val banned: LongOpenHashSet = LongOpenHashSet(), private val random: Random = Random()) {
	enum class Step { BACK_OFF, STEP_ASIDE, JUMP, HOP, WARP, ALARM }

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
	private var stillTicks = 0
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
	/** Stalls since the way to go last got [GAIN] blocks shorter, and how long it was then. */
	private var stalls = 0
	private var shortest = Double.MAX_VALUE
	private var hurtTick = Long.MIN_VALUE / 2

	/** The step on the feet under way: its tick, how long nothing is pressed, how long it takes, and where it goes. */
	private var moveTick = 0
	private var pause = 0
	private var length = 0
	private var toX = 0.0
	private var toZ = 0.0
	private var backX = 0.0
	private var backZ = 0.0
	/** +1: to the left of the way, -1: to the right; kept, so the next time it is the other one. */
	private var side = 0
	private var cell = NO_CELL

	private val bans = ArrayList<LongArray>()
	private val dear = LongOpenHashSet()

	// ── Noticing ────────────────────────────────────────────────────────

	/** A new way under the feet: progress starts at nothing again. */
	fun begin() {
		progress = 0.0
		stillTicks = 0
		lastY = Double.NaN
	}

	/** A new trip: nothing is banned, nothing was tried. */
	fun reset() {
		begin()
		last = null
		again = false
		warped = false
		stalls = 0
		shortest = Double.MAX_VALUE
		graceTicks = 0
		hurtTick = Long.MIN_VALUE / 2
		forgetBans()
	}

	/** A teleport brought the feet here (a warp, the server's correction): they may stand for a moment. */
	fun landed() {
		stillTicks = 0
		graceTicks = GRACE_TICKS
	}

	/** The `/warp` out came: a new start, but the last one of this trip. */
	fun warpedOut() {
		reset()
		warped = true
		landed()
	}

	/**
	 * Once per tick with the keys down: the way got no further than [progress] blocks for [STALL_TICKS]. Ticks do not count
	 * while the body rises or falls, nor while the caller [waits] (a warp being aimed); in a cobweb ([held]) it takes longer.
	 */
	fun stands(progress: Double, y: Double, held: Boolean = false, waits: Boolean = false): Boolean {
		val risen = if (lastY.isNaN()) 0.0 else abs(y - lastY)
		lastY = y
		if (progress > this.progress + PROGRESS_STEP || waits) {
			this.progress = maxOf(this.progress, progress)
			stillTicks = 0
			return false
		}
		if (graceTicks > 0) {
			graceTicks--
			return false
		}
		if (risen > AIR_STEP) return false
		return ++stillTicks >= if (held) HELD_STALL_TICKS else STALL_TICKS
	}

	/** Ticks without progress so far. */
	val standing: Int get() = stillTicks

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
	 * [hurt]: something here hurts, only a teleport helps.
	 */
	fun next(
		cells: WarpCells, tick: Long, x: Double, y: Double, z: Double, dx: Double, dz: Double, remaining: Double,
		hop: () -> Boolean, warp: () -> Boolean, hurt: Boolean = false,
	): Step {
		val same = last != null && tick - placeTick <= SAME_TICKS && hypot(hypot(x - placeX, z - placeZ), y - placeY) < SAME_PLACE
		if (!same) {
			last = null
			again = false
		}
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
		val least = when {
			// Enough of a trip that stalls here and there without getting nearer: hops, and when they do not do it the warp.
			stalls > MAX_STALLS + MAX_HOPS -> Step.WARP
			stalls > MAX_STALLS || hurt -> Step.HOP
			else -> Step.BACK_OFF
		}
		var step = maxOf(least, last?.let { Step.entries[(it.ordinal + 1).coerceAtMost(Step.ALARM.ordinal)] } ?: least)
		while (true) {
			val begun = when (step) {
				Step.BACK_OFF -> backOff(ux, uz)
				Step.STEP_ASIDE -> stepAside(cells, x, y, z, ux, uz)
				Step.JUMP -> jump(cells, x, y, z, ux, uz)
				Step.HOP -> !again && hop()
				Step.WARP -> warp()
				Step.ALARM -> true
			}
			if (begun) break
			if (step == Step.WARP && !again && !warped && least == Step.BACK_OFF) {
				again = true
				step = Step.BACK_OFF
			} else {
				step = Step.entries[step.ordinal + 1]
			}
		}
		last = step
		stillTicks = 0
		return step
	}

	private fun backOff(ux: Double, uz: Double): Boolean {
		move(REACTION + draw(), BACK_OFF_TICKS)
		toX = -ux
		toZ = -uz
		return true
	}

	private fun stepAside(cells: WarpCells, x: Double, y: Double, z: Double, ux: Double, uz: Double): Boolean {
		val leftRoom = room(cells, x, y, z, uz, -ux)
		val rightRoom = room(cells, x, y, z, -uz, ux)
		if (leftRoom <= 0.0 && rightRoom <= 0.0) return false
		val wider = if (leftRoom > rightRoom) 1 else -1
		val other = if (side != 0) -side else if (random.nextBoolean()) 1 else -1
		side = when {
			minOf(leftRoom, rightRoom) <= 0.0 -> wider
			again || abs(leftRoom - rightRoom) < SAME_ROOM -> other
			else -> wider
		}
		move(REACTION + draw(), STEP_ASIDE_TICKS)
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
			if (room(cells, x, y, z, uz * way, -ux * way) <= 0.0 || !hasFloor(cells, x, y, z, jumpX, jumpZ)) continue
			side = way
			move(REACTION + draw(), JUMP_TICKS)
			toX = jumpX
			toZ = jumpZ
			backX = -ux
			backZ = -uz
			return true
		}
		return false
	}

	/**
	 * The body at ([x], [y], [z]) stands on something no plan can start from (a fence, a head, the inside of a cauldron): straight
	 * to the nearest cell the walker knows, at most one step up. False when there is none; [tick] ends once it is there.
	 */
	fun toKnownCell(cells: WarpCells, x: Double, y: Double, z: Double): Boolean {
		var nearest = NO_CELL
		var best = Double.MAX_VALUE
		val bx = floor(x).toInt()
		val by = floor(y).toInt()
		val bz = floor(z).toInt()
		for (cx in bx - CELL_REACH..bx + CELL_REACH) for (cz in bz - CELL_REACH..bz + CELL_REACH) for (cy in by - CELL_DEPTH..by + CELL_REACH) {
			if (!WalkCells.standable(cells, cx, cy, cz)) continue
			val rise = WalkCells.feetY(cells, cx, cy, cz) - y
			if (rise > MAX_RISE) continue
			val distance = hypot(cx + 0.5 - x, cz + 0.5 - z) + abs(rise) * 0.5
			if (distance >= best) continue
			best = distance
			nearest = BlockPos.asLong(cx, cy, cz)
		}
		if (nearest == NO_CELL) return false
		move(0, if (sinks(cells, x, y, z)) HELD_STALL_TICKS else TO_CELL_TICKS, nearest)
		return true
	}

	private fun move(pause: Int, ticks: Int, cell: Long = NO_CELL) {
		moveTick = 0
		this.pause = pause
		length = pause + ticks
		this.cell = cell
	}

	private fun draw(): Int = random.nextInt(3) - 1

	// ── Moving ──────────────────────────────────────────────────────────

	/** The keys of the step under way for the next tick, for a camera at [yaw]; false once it is over and the next plan may come. */
	fun tick(cells: WarpCells, x: Double, y: Double, z: Double, yaw: Float, onGround: Boolean): Boolean {
		forward = 0
		left = 0
		jump = false
		sneak = false
		if (cell != NO_CELL) {
			if (onGround && WalkCells.standingCell(cells, x, y, z) != null || moveTick >= length) return false
			toX = BlockPos.getX(cell) + 0.5 - x
			toZ = BlockPos.getZ(cell) + 0.5 - z
			jump = moveTick in CELL_JUMP && !sinks(cells, x, y, z)
			press(yaw, toX, toZ)
			moveTick++
			return true
		}
		if (moveTick >= length) return false
		val jumps = last == Step.JUMP
		if (moveTick >= pause) {
			jump = jumps && moveTick < pause + JUMP_KEY_TICKS
			press(yaw, toX, toZ)
		} else if (jumps) {
			press(yaw, backX, backZ)
		}
		// Down already before the keys: the server takes the Autostep step away a few ticks after the sneak.
		sneak = onGround && if (!jumps) !stays(cells, x, y, z, toX, toZ) else moveTick < pause && !stays(cells, x, y, z, backX, backZ)
		moveTick++
		return true
	}

	private fun press(yaw: Float, dx: Double, dz: Double) {
		val keys = TravelKeys.keyAxes(yaw, dx, dz, hypot(dx, dz) * TravelKeys.KEY_DEADZONE)
		forward = keys[0]
		left = keys[1]
	}

	private fun stays(cells: WarpCells, x: Double, y: Double, z: Double, dx: Double, dz: Double): Boolean {
		val length = hypot(dx, dz).coerceAtLeast(1.0E-6)
		return WalkEdges.staysOn(cells, x, y, z, dx / length * EDGE_LOOK, dz / length * EDGE_LOOK)
	}

	// ── Ways ────────────────────────────────────────────────────────────

	/**
	 * Bans what the feet at ([x], [z]) in cell [feet] (null: none) stalled on: the step of [path] in segment [segment] they are
	 * at, and with every further step tried here one or two cells behind it as well (those only get dear).
	 */
	fun ban(path: WalkPath, segment: Int, x: Double, z: Double, feet: Long?) {
		val nearest = EtherwarpHops.nearestIndex(path, x, z, path.waypoints[(segment - 1).coerceAtLeast(0)], path.waypoints[segment.coerceAtMost(path.waypoints.size - 1)])
		val next = nearest + 1
		if (next >= path.cells.size) return
		ban(path.cells[nearest], path.cells[next])
		if (feet != null && feet != path.cells[next]) ban(feet, path.cells[next])
		for (index in next until (next + (last?.ordinal ?: 0).coerceAtMost(2)).coerceAtMost(path.cells.size - 1)) dear.add(path.cells[index])
	}

	private fun ban(from: Long, to: Long) {
		val edge = WalkSearch.edgeKey(from, to)
		if (banned.add(edge)) bans += longArrayOf(edge, to)
	}

	/** No way without the banned steps: they are allowed again, at a price ([price]). False when none was banned. */
	fun giveIn(): Boolean {
		if (bans.isEmpty()) return false
		for ((edge, to) in bans) {
			banned.remove(edge)
			dear.add(to)
		}
		bans.clear()
		return true
	}

	/** What standing in a cell the feet stalled at costs a plan (ticks), 0 for all others. */
	fun price(x: Int, y: Int, z: Int): Double = if (!dear.isEmpty() && dear.contains(BlockPos.asLong(x, y, z))) PRICE_TICKS else 0.0

	private fun forgetBans() {
		for ((edge, _) in bans) banned.remove(edge)
		bans.clear()
		dear.clear()
	}

	companion object {
		private const val NO_CELL = Long.MIN_VALUE

		/** The way along the path must grow by [PROGRESS_STEP] blocks in this many ticks. */
		const val STALL_TICKS = 16
		/** In a cobweb, which holds a body for up to 38 ticks a block. */
		const val HELD_STALL_TICKS = 60
		const val PROGRESS_STEP = 0.15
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
		private const val BACK_OFF_TICKS = 6
		private const val STEP_ASIDE_TICKS = 8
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
		private const val JUMP_REACH = 2
		/** The body slides about this far once the keys are up: an edge nearer than that is taken sneaking. */
		private const val EDGE_LOOK = 1.8

		private const val CELL_REACH = 2
		private const val CELL_DEPTH = 3
		private const val MAX_RISE = 1.2

		/** Feet or head are in a cobweb. */
		fun held(cells: WarpCells, x: Double, y: Double, z: Double): Boolean = inside(cells, x, y, z) and WarpBlocks.STICKY != 0

		/** Feet or head are in something a jump does not get out of (water, cobweb, powder snow, berries). */
		private fun sinks(cells: WarpCells, x: Double, y: Double, z: Double): Boolean =
			inside(cells, x, y, z) and (WarpBlocks.WATER or WarpBlocks.HARMFUL) != 0

		private fun inside(cells: WarpCells, x: Double, y: Double, z: Double): Int =
			cells.flags(floor(x).toInt(), floor(y).toInt(), floor(z).toInt()) or cells.flags(floor(x).toInt(), floor(y + 1.0).toInt(), floor(z).toInt())

		/** How far (blocks, at most [MAX_ROOM]) a body can go towards ([ux], [uz]) on the ground it stands on, into nothing harmful. */
		private fun room(cells: WarpCells, x: Double, y: Double, z: Double, ux: Double, uz: Double): Double {
			var room = 0.0
			while (room < MAX_ROOM) {
				val px = x + ux * (room + ROOM_STEP)
				val pz = z + uz * (room + ROOM_STEP)
				if (!Transmission.noCollision(cells, px, y, pz) && !Transmission.noCollision(cells, px, y + WalkCells.STEP_HEIGHT, pz)) break
				val own = floor(px) == floor(x) && floor(pz) == floor(z)
				if (!WalkEdges.supported(cells, px, y, pz) || !own && inside(cells, px, y, pz) and WarpBlocks.HARMFUL != 0) break
				room += ROOM_STEP
			}
			return room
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

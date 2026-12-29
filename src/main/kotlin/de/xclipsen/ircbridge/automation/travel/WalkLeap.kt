package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Jumps as a part of a way (pure, any thread): up onto a ledge no step reaches, and over a gap. [over] finds where one of the
 * player's body as it is now ([WalkPhysics]: speed, Jump Boost, gravity) may lead, cheaply, for [WalkSearch]; [flies] then
 * looks at one of them with the body itself ([LeapFlight]) before the way takes it. [LeapDrive] moves the player over it.
 *
 * A leap goes straight, in one of the eight directions, from a standing cell over [Leap.run] level cells up to the edge and
 * from there to the cell it lands on. The run-up is as short as the distance allows. It is only taken where a miss does no
 * harm: under the flight and beside it is a floor within [MISS_DEPTH] from which the feet get on, and nothing that hurts, no
 * water, nothing unloaded.
 */
internal class WalkLeap(private val cells: WarpCells, private val physics: WalkPhysics, private val missed: MissedLeaps? = null) {
	/** A leap from standing cell [from] to [to], with [run] cells of run-up; [ticks] from the start of that until it stands. */
	class Leap(val from: Long, val to: Long, val run: Int, val ticks: Double) {
		/** The direction it goes, in cells, and as a camera yaw. */
		val dx: Int = Integer.signum(BlockPos.getX(to) - BlockPos.getX(from))
		val dz: Int = Integer.signum(BlockPos.getZ(to) - BlockPos.getZ(from))
		val yaw: Float = EtherwarpRays.yawOf(dx.toDouble(), dz.toDouble())
		val toX: Double get() = BlockPos.getX(to) + 0.5
		val toZ: Double get() = BlockPos.getZ(to) + 0.5

		/** The camera's yaw onto the landing from ([x], [z]); [before] where that no longer says where to look: right over it, and in the air near it. */
		fun look(x: Double, z: Double, inAir: Boolean, before: Float): Float {
			val dx = toX - x
			val dz = toZ - z
			return if (hypot(dx, dz) > if (inAir) AIR_LOOK else MIN_LOOK) EtherwarpRays.yawOf(dx, dz) else before
		}
	}

	private val rules by lazy(LazyThreadSafetyMode.NONE) { LeapRules(physics) }
	/** No leap is cheaper than this over and above the blocks it brings the feet on, and none is looked for that saves less than [GAIN_TICKS]. */
	val leastPrice: Double by lazy(LazyThreadSafetyMode.NONE) { GAIN_TICKS * physics.runSpeed + rules.leastExtra }
	private val flight = LeapFlight(cells, physics)
	private val columns = LeapColumns(cells)
	private val out = LongArray(1)
	private val grounds = Long2ObjectOpenHashMap<Ground>()

	/**
	 * Every leap that may jump off at standing cell ([x], [y], [z]) towards [direction], where the feet do not
	 * walk on: with its price, the blocks of a flat run in its time, as in [WalkSearch]. Not onto cells [done] already.
	 */
	fun over(x: Int, y: Int, z: Int, direction: Int, done: (Long) -> Boolean = { false }, visit: (Leap, Double) -> Unit) {
		val feet = WalkCells.feetY(cells, x, y, z)
		val dx = WalkCells.DIRECTIONS_X[direction]
		val dz = WalkCells.DIRECTIONS_Z[direction]
		val stride = if (direction >= 4) sqrt(2.0) else 1.0
		val highest = floor(feet + physics.jumpHeight).toInt()
		var last = rules.furthest(stride)
		var runs = -1
		var ahead = 0
		while (++ahead <= last) {
			val cx = x + dx * ahead
			val cz = z + dz * ahead
			val low = y - LANDING_DEPTH - 1
			columns.read(cx, cz, low, highest + 1)
			// Nothing lands in water, and nothing under it counts.
			val wet = columns.open and columns.bad and columns.rows
			val rows = if (wet == 0L) columns.rows else columns.rows and (-2L shl (63 - wet.countLeadingZeroBits()))
			var floors = columns.open.inv() and (columns.open shr 1) and rows
			while (floors != 0L) {
				val top = 63 - floors.countLeadingZeroBits()
				floors = floors xor (1L shl top)
				val cy = low + top
				if (done(BlockPos.asLong(cx, cy + 1, cz))) {
					if (ahead > 1 && cy + 1 >= y) last = minOf(last, ahead + BEYOND)
					continue
				}
				if (!WalkCells.standable(cells, cx, cy + 1, cz)) continue
				val rise = WalkCells.feetY(cells, cx, cy + 1, cz) - feet
				// What the feet reach by a step or a fall is no leap.
				if (rise > physics.jumpReach || rise < rules.lowestRise || ahead == 1 && rise < MIN_RISE) continue
				val run = rules.runUp(ahead * stride, rise)
				if (run < 0) continue
				if (run > 0 && runs < 0) runs = runUp(x, y, z, direction)
				// Beyond a floor as high as the edge the way goes on from there.
				if (rise > -WalkCells.SLOPE_STEP) last = minOf(last, ahead + BEYOND)
				if (run > runs.coerceAtLeast(0)) continue
				if (missed?.bars(BlockPos.asLong(x - dx * run, y, z - dz * run), BlockPos.asLong(cx, cy + 1, cz)) == true) continue
				val ticks = rules.ticks(run, ahead, rise)
				visit(Leap(BlockPos.asLong(x - dx * run, y, z - dz * run), BlockPos.asLong(cx, cy + 1, cz), run, ticks), rules.price(ticks, (run + ahead) * stride))
			}
			// Off a cliff or over something harmful no leap is ever safe, and none goes through a wall.
			val room = columns.open and (columns.open shr 1) and rows
			if (room and (-1L shl (y - low)) == 0L || ahead == 1 && floorBelow(cx, y, cz, y - MISS_DEPTH) == null) return
		}
	}

	/** Level cells one runs over towards [direction] until ([x], [y], [z]), at most [MAX_RUN]. */
	private fun runUp(x: Int, y: Int, z: Int, direction: Int): Int {
		val dx = WalkCells.DIRECTIONS_X[direction]
		val dz = WalkCells.DIRECTIONS_Z[direction]
		for (run in 1..MAX_RUN) {
			if (!WalkCells.standable(cells, x - dx * run, y, z - dz * run)) return run - 1
			if (WalkCells.move(cells, x - dx * run, y, z - dz * run, direction, out, physics) != WalkCells.WALK || BlockPos.getY(out[0]) != y) return run - 1
		}
		return MAX_RUN
	}

	/**
	 * The leap a plan took between two standing cells, for the feet that come to it; null once the blocks or the body changed. That
	 * a miss leads on was looked at for the plan, which takes far longer than the client's thread has.
	 */
	fun planned(from: Long, to: Long): Leap? = between(from, to)?.takeIf { isSafe(it, leadsOn = false) && flight.fromStand(it) }

	/** The body gets from one standing cell to the other with a leap, as [over] finds it there. */
	fun flies(from: Long, to: Long): Boolean = between(from, to)?.let(::flies) == true

	private fun between(from: Long, to: Long): Leap? {
		val dx = BlockPos.getX(to) - BlockPos.getX(from)
		val dz = BlockPos.getZ(to) - BlockPos.getZ(from)
		val direction = (0 until 8).firstOrNull {
			WalkCells.DIRECTIONS_X[it] == Integer.signum(dx) && WalkCells.DIRECTIONS_Z[it] == Integer.signum(dz)
		} ?: return null
		if (!WalkCells.standable(cells, from) || !WalkCells.standable(cells, to)) return null
		val y = BlockPos.getY(from)
		var x = BlockPos.getX(from)
		var z = BlockPos.getZ(from)
		var run = 0
		while (WalkCells.move(cells, x, y, z, direction, out, physics) == WalkCells.WALK) {
			if (++run > MAX_RUN || BlockPos.getY(out[0]) != y) return null
			x += WalkCells.DIRECTIONS_X[direction]
			z += WalkCells.DIRECTIONS_Z[direction]
		}
		return Leap(from, to, run, 0.0)
	}

	/** The body really gets there from wherever it may stand at its start, and nothing is lost when it does not. */
	fun flies(leap: Leap): Boolean {
		if (!isSafe(leap, leadsOn = true)) return false
		flown++
		return flight.fromAnyStand(leap)
	}

	/** Leaps flown so far: that takes far longer than all else about them. */
	var flown = 0
		private set

	/** A body that comes down short of the landing, beyond it or beside the line lands on a floor, not too deep, that does it no harm and [leadsOn]. */
	private fun isSafe(leap: Leap, leadsOn: Boolean): Boolean {
		val x = BlockPos.getX(leap.from) + leap.dx * leap.run
		val y = max(BlockPos.getY(leap.from), BlockPos.getY(leap.to))
		val z = BlockPos.getZ(leap.from) + leap.dz * leap.run
		val length = max(abs(BlockPos.getX(leap.to) - x), abs(BlockPos.getZ(leap.to) - z))
		val lowest = BlockPos.getY(leap.from) - rules.missDepth
		for (ahead in 1..length + if (length > 1) 1 else 0) for (side in -1..1) {
			val cx = x + leap.dx * ahead + if (leap.dx == 0 || leap.dz != 0) side else 0
			val cz = z + leap.dz * ahead + if (leap.dx != 0 && leap.dz == 0) side else 0
			val floor = floorBelow(cx, y, cz, lowest) ?: return false
			if (leadsOn && WalkCells.standable(cells, cx, floor + 1, cz) && !leadsOn(BlockPos.asLong(cx, floor + 1, cz), leap)) return false
		}
		return true
	}

	/** Height of the first block under ([x], [y], [z]), down to [lowest]; null when it does harm or there is none. */
	private fun floorBelow(x: Int, y: Int, z: Int, lowest: Int): Int? {
		columns.read(x, z, lowest - 1, y)
		val solid = columns.open.inv() and columns.rows
		if (solid == 0L) return null
		val top = 63 - solid.countLeadingZeroBits()
		return if (columns.bad and columns.rows shr top != 0L) null else lowest - 1 + top
	}

	/** The feet get from [cell] to one of the leap's ends or onto wide ground: a miss there is no pit. */
	private fun leadsOn(cell: Long, leap: Leap): Boolean {
		val first = ground(cell)
		if (first.isWide) return true
		val from = ground(leap.from)
		val to = ground(leap.to)
		val open = arrayListOf(first)
		var next = 0
		while (next < open.size) {
			val at = open[next++]
			if (at.isWide || at === from || at === to) return true
			for (exit in at.exits.iterator()) ground(exit).let { if (it !in open) open += it }
		}
		return false
	}

	/** The ground around standing [cell]: every cell is looked at once for all leaps. */
	private fun ground(cell: Long): Ground {
		grounds.get(cell)?.let { return it }
		val ground = Ground()
		val open = LongArrayList()
		grounds.put(cell, ground)
		open.add(cell)
		var next = 0
		while (next < open.size) {
			val at = open.getLong(next++)
			for (direction in 0 until 8) {
				if (WalkCells.move(cells, BlockPos.getX(at), BlockPos.getY(at), BlockPos.getZ(at), direction, out, physics) == WalkCells.NONE) continue
				val to = out[0]
				val known = grounds.get(to)
				when {
					known === ground -> Unit
					abs(BlockPos.getY(to) - BlockPos.getY(at)) > 1 -> ground.exits.add(to)
					known == null -> {
						grounds.put(to, ground)
						open.add(to)
					}
					known.isWide -> ground.isWide = true
					else -> ground.exits.add(to)
				}
			}
			if (next > WIDE) ground.isWide = true
			if (ground.isWide) break
		}
		return ground
	}

	/** Cells the feet get to from each other, a block up or down at a time; [exits] are those they only fall to. */
	private class Ground {
		/** Too large for a pit. */
		var isWide = false
		val exits = LongOpenHashSet()
	}

	companion object {
		/** Blocks across between the middles of the cells at both ends of a leap. */
		fun length(from: Long, to: Long): Double =
			hypot((BlockPos.getX(to) - BlockPos.getX(from)).toDouble(), (BlockPos.getZ(to) - BlockPos.getZ(from)).toDouble())

		/** Kind of a path's move over a leap, beside [WalkCells.WALK] and the others. */
		const val LEAP = 5

		/** Cells of run-up at most: after three the body runs as fast as it ever does. */
		const val MAX_RUN = 3
		/** A way round without a leap may take this much longer: it is planned in a fraction of the time, and people walk it too. */
		private const val GAIN_TICKS = 20.0
		/** Lower steps and falls are the walk's own. */
		const val MIN_RISE = 1.3
		/** A leap lands at most this far below its edge, and a miss at most this far (short of where a fall ends the run). */
		const val LANDING_DEPTH = 3
		const val MISS_DEPTH = 10
		private const val BEYOND = 1
		/** Ground this large is no pit. */
		private const val WIDE = 1_500

		/** Nearer than this (blocks across) the camera no longer follows the line to the landing, in the air from further on. */
		const val MIN_LOOK = 0.5
		private const val AIR_LOOK = 3.0
	}
}

/** Leaps that failed on a trip: its next plans go around them, and around their neighbours over the same gap, which would fail alike. */
internal class MissedLeaps(private val cells: LongArrayList = LongArrayList(), private var neighbours: Boolean = true) {
	fun add(from: Long, to: Long) {
		cells.add(from)
		cells.add(to)
		neighbours = true
	}

	fun clear() = cells.clear()

	/** No way without the neighbours: they are tried after all. False when none was left out. */
	fun giveIn(): Boolean {
		if (cells.isEmpty || !neighbours) return false
		neighbours = false
		return true
	}

	/** As it is now, for the planner's thread. */
	fun copy(): MissedLeaps = MissedLeaps(LongArrayList(cells), neighbours)

	fun bars(from: Long, to: Long): Boolean {
		for (index in 0 until cells.size step 2) {
			val missed = cells.getLong(index)
			val goal = cells.getLong(index + 1)
			if (if (neighbours) isNear(from, missed) && isNear(to, goal) else from == missed && to == goal) return true
		}
		return false
	}

	private fun isNear(a: Long, b: Long): Boolean =
		abs(BlockPos.getX(a) - BlockPos.getX(b)) <= NEAR && abs(BlockPos.getY(a) - BlockPos.getY(b)) <= 1 && abs(BlockPos.getZ(a) - BlockPos.getZ(b)) <= NEAR

	private companion object {
		const val NEAR = 3
	}
}

/** Blocks of a column as bits, read once: every edge around looks at the same ones for its leaps. */
internal class LeapColumns(private val cells: WarpCells) {
	/** By section of 16 blocks: open for the body in the low bits, harmful, water or unloaded in the 16 above. */
	private val sections = Long2LongOpenHashMap().apply { defaultReturnValue(-1L) }

	/** Of the last column [read], a bit a block from its lowest one: open for the body, bad for it, and those asked for. */
	var open = 0L
		private set
	var bad = 0L
		private set
	var rows = 0L
		private set

	fun read(x: Int, z: Int, low: Int, high: Int) {
		open = 0L
		bad = 0L
		val first = low shr 4
		for (section in first..(high shr 4)) {
			val bits = section(x, section, z)
			val at = (section - first) * 16
			open = open or ((bits and 0xFFFF) shl at)
			bad = bad or ((bits shr 16) shl at)
		}
		open = open shr (low and 15)
		bad = bad shr (low and 15)
		rows = (1L shl (high - low + 1)) - 1L
	}

	private fun section(x: Int, y: Int, z: Int): Long {
		val key = BlockPos.asLong(x, y, z)
		val known = sections.get(key)
		if (known >= 0L) return known
		var bits = 0L
		for (row in 0 until 16) {
			val flags = cells.flags(x, (y shl 4) + row, z)
			if (WalkCells.passable(flags)) bits = bits or (1L shl row)
			if (flags and (WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL or WarpBlocks.WATER) != 0) bits = bits or (1L shl (row + 16))
		}
		sections.put(key, bits)
		return bits
	}
}

/** Which leaps [WalkLeap] takes for possible by the body alone, and at what price (pure numbers, no blocks). */
internal class LeapRules(private val physics: WalkPhysics) {
	private val reach = LeapReach(physics)
	private val isUnhurt = physics.fallDamageMultiplier <= 0.0

	/** What any leap costs at least over and above the blocks it brings the feet on. */
	val leastExtra: Double = reach.least { rise, distance -> airTicks(rise) * physics.runSpeed - distance - REACH_MARGIN }

	/** The lowest landing the fall from the top of the jump does no damage onto: the first block over the safe distance is free. */
	val lowestRise: Double = if (isUnhurt) -WalkLeap.LANDING_DEPTH.toDouble() else physics.jumpHeight - physics.freeFall - 1.0 + FALL_MARGIN

	/** As far below its edge as a leap that misses may end. */
	val missDepth: Int = if (isUnhurt) WalkLeap.MISS_DEPTH else minOf(WalkLeap.MISS_DEPTH, floor(physics.freeFall).toInt())

	/** The furthest any leap goes, in cells of [stride] blocks. */
	fun furthest(stride: Double): Int = floor((reach.furthest(WalkLeap.MAX_RUN) + REACH_MARGIN) / stride).toInt()

	/** The shortest run-up (cells) for a leap over [length] blocks, middle to middle, onto a floor [rise] higher; -1 when none is long enough. */
	fun runUp(length: Double, rise: Double): Int = reach.runFor(length - REACH_MARGIN, rise)

	/** Ticks of a leap over [ahead] cells after [run] cells of run-up, from a stand until the run goes on. */
	fun ticks(run: Int, ahead: Int, rise: Double): Double = RUN_TICKS * run + airTicks(rise) + if (ahead > 1) GAP_TICKS else 0.0

	/** Ticks of a leap onto a floor [rise] higher but for its run-up. */
	private fun airTicks(rise: Double): Double = reach.airTicks(rise) + LAND_TICKS + if (rise < WalkLeap.MIN_RISE) 0.0 else STAND_TICKS

	/** The blocks of a flat run in the [ticks] of a leap over [length] blocks, run-up included. */
	fun price(ticks: Double, length: Double): Double = max(ticks * physics.runSpeed, length)

	private companion object {
		/** Ticks of one cell of run-up from a stand, of the landing until the run goes on, and what a gap has to save at least: people sprint, they do not hop. */
		const val RUN_TICKS = 1.4
		const val LAND_TICKS = 2.0
		const val GAP_TICKS = 6.0
		/** Up onto a ledge one slows down, looks up and jumps (measured offline on four islands). */
		const val STAND_TICKS = 7.0
		/** The body jumps off up to 0.8 beyond the middle of the edge cell and lands up to 0.8 before the middle of the other one: this much of it is counted on. */
		const val REACH_MARGIN = 0.9
		const val FALL_MARGIN = 0.05
	}
}

/** How far and how long a body with [physics] flies, by its run-up in cells (pure numbers, no blocks). */
internal class LeapReach(physics: WalkPhysics) {
	/** By run-up: distance from the take-off after every tick of a flight with the forward key down. The height is the same for all. */
	private val far = Array(WalkLeap.MAX_RUN + 1) { DoubleArray(MAX_TICKS + 1) }
	private val height = DoubleArray(MAX_TICKS + 1)

	init {
		for (run in 0..WalkLeap.MAX_RUN) {
			val body = WalkMotion(NOTHING)
			body.speed = physics.speed
			body.gravity = physics.gravity
			body.jumpStrength = physics.jumpStrength
			body.sprinting = true
			while (body.z < run - AT_EDGE) {
				body.onGround = true
				body.fallen = 0.0
				body.place(0.0, 0.0, body.z)
				body.vy = 0.0
				body.tick(0.0, KEY)
			}
			val edge = body.z
			body.place(0.0, 0.0, edge)
			body.vy = 0.0
			body.onGround = true
			body.fallen = 0.0
			for (tick in 1..MAX_TICKS) {
				body.tick(0.0, KEY, jump = tick == 1)
				far[run][tick] = body.z - edge
				height[tick] = body.y
			}
		}
	}

	/** The last tick on which the feet are still at least [rise] above the take-off; 0 when they never are. */
	private fun lastTick(rise: Double): Int {
		var tick = MAX_TICKS
		while (tick > 0 && height[tick] < rise) tick--
		return tick
	}

	/** Ticks from the take-off until the feet stand [rise] higher. */
	fun airTicks(rise: Double): Double = lastTick(rise) + 1.0

	fun distance(run: Int, rise: Double): Double = far[run][lastTick(rise)]

	/** The least [price] of a rise and the furthest that is reached with it, never below nothing. */
	fun least(price: (rise: Double, distance: Double) -> Double): Double {
		val top = height.max()
		return (0..RISES).minOf { step ->
			val rise = top * step / RISES
			price(rise, distance(WalkLeap.MAX_RUN, rise))
		}.coerceAtLeast(0.0)
	}

	/** The furthest any landing of a leap after a run-up of [run] cells may be. */
	fun furthest(run: Int): Double = distance(run, -DEEPEST)

	/** The shortest run-up (cells) that takes the body [distance] blocks far onto a floor [rise] higher; -1 when none does. */
	fun runFor(distance: Double, rise: Double): Int = (0..WalkLeap.MAX_RUN).firstOrNull { distance(it, rise) >= distance } ?: -1

	private companion object {
		const val MAX_TICKS = 60
		const val DEEPEST = 4.0
		const val RISES = 16
		const val AT_EDGE = 0.2
		const val KEY = 0.98
		val NOTHING = WarpCells { _, _, _ -> WarpBlocks.AIR_INFO }
	}
}

/**
 * One jump flown ahead with the body itself ([WalkMotion]) on the real blocks, with the keys [AirKeys] presses in the air: how
 * [LeapDrive] knows when to jump off, and [WalkLeap] whether there is a leap at all.
 */
internal class LeapFlight(private val cells: WarpCells, private val physics: WalkPhysics) {
	private val body = WalkMotion(cells)
	private val edge = WalkMotion(cells)
	private val keys = AirKeys()
	/** The camera's yaw, where it turns to, and how much of the rest of that it does in a tick. */
	private var camera = 0.0f
	private var goal = 0.0f
	private var turns = TURNS
	/** The one of the body right now. */
	var stepHeight = physics.stepHeight
	/** The last move the body really made ended its sprint ([WalkMotion.stopsSprint]). */
	var isBlocked = false

	/** Distance across between where the last flight came down and the middle of the cell it was to land on, and its ticks. */
	var miss = 0.0
		private set
	var ticks = 0
		private set

	/** [fromStand] from the middle of the first cell and around it: a body stops where it can, and the first try is to work. */
	fun fromAnyStand(leap: WalkLeap.Leap): Boolean {
		if (!fromStand(leap)) return false
		val feet = WalkCells.feetY(cells, leap.from)
		for (side in 0 until 4) {
			val dx = WalkCells.DIRECTIONS_X[side] * STANDS
			val dz = WalkCells.DIRECTIONS_Z[side] * STANDS
			// Against a wall it does not stand there.
			if (!Transmission.noCollision(cells, BlockPos.getX(leap.from) + 0.5 + dx, feet, BlockPos.getZ(leap.from) + 0.5 + dz)) continue
			if (!fromStand(leap, dx, dz)) return false
		}
		return true
	}

	/** From a stand ([dx], [dz]) beside the middle of the first cell: some tick of the run-up is good to jump off. */
	fun fromStand(leap: WalkLeap.Leap, dx: Double = 0.0, dz: Double = 0.0): Boolean {
		val x = BlockPos.getX(leap.from) + 0.5 + dx
		val z = BlockPos.getZ(leap.from) + 0.5 + dz
		val feet = WalkCells.feetY(cells, leap.from)
		val yaw = EtherwarpRays.yawOf(leap.toX - x, leap.toZ - z)
		for (sprint in SPRINTS) {
			body.place(x, feet, z)
			body.vx = 0.0
			// The pull that holds a standing body on its ground.
			body.vy = -physics.gravity * WalkMotion.FALL_KEEP
			body.vz = 0.0
			body.onGround = true
			body.fallen = 0.0
			body.friction = cells.info(BlockPos.getX(leap.from), BlockPos.getY(leap.from) - 1, BlockPos.getZ(leap.from)).friction
			camera = yaw
			goal = yaw
			turns = TURNS
			body.stopsSprint = false
			for (run in 0..MAX_WAIT) {
				if (run > 0 && !runs(leap, 1, sprint, feet)) break
				// The next try runs on from here.
				edge.become(body)
				val camera = camera
				val goal = goal
				if (lands(leap, sprint)) return true
				body.become(edge)
				this.camera = camera
				this.goal = goal
			}
		}
		return false
	}

	/** Sets the flight to begin at a body as it is now, with the camera at [yaw] on its turn to [goal], [turns] of the rest of that in a tick. */
	fun begin(
		x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, friction: Double, yaw: Float, goal: Float = yaw, turns: Float = TURNS,
	) {
		body.place(x, y, z)
		body.vx = vx
		body.vy = vy
		body.vz = vz
		body.onGround = true
		body.fallen = 0.0
		body.friction = friction
		camera = yaw
		this.goal = goal
		this.turns = turns
		body.stopsSprint = isBlocked
	}

	/** The camera turns on before the body moves in a tick: fast at first, the last degrees slowly. */
	private fun turn() {
		camera += (Mth.wrapDegrees(goal - camera) * turns).coerceIn(-MOST_TURN, MOST_TURN)
	}

	/**
	 * The body runs on for [ticks] while the camera turns onto the landing; false when it leaves the ground on the way, runs into
	 * something, touches harm or gets [under] the ledge it is to jump onto, seen from the height [began] of the run-up.
	 */
	fun runs(leap: WalkLeap.Leap, ticks: Int, sprint: Boolean, began: Double = body.y): Boolean {
		attributes(sprint)
		val feet = WalkCells.feetY(cells, leap.to)
		val rises = feet > began + WalkCells.STEP_HEIGHT
		repeat(ticks) {
			goal = leap.look(body.x, body.z, inAir = false, goal)
			turn()
			push(camera, 1, 0, sprint, jump = false)
			if (!body.onGround || body.collided || WalkEdges.meetsHarm(cells, body)) return false
			if (rises && abs(leap.toX - body.x) < UNDER && abs(leap.toZ - body.z) < UNDER && under(feet)) return false
		}
		return true
	}

	/** The body is right under a ledge with its floor at [feet]: from there it only gets up behind it and back, and nobody jumps so. */
	private fun under(feet: Double): Boolean = !Transmission.noCollision(cells, body.x, feet - UNDER_FLOOR, body.z)

	/**
	 * It jumps now while the camera turns onto the landing, and comes to rest on the leap's last cell, or right beside it at its
	 * height with nothing between.
	 */
	fun lands(leap: WalkLeap.Leap, sprint: Boolean): Boolean {
		attributes(sprint)
		val feet = WalkCells.feetY(cells, leap.to)
		val lowest = minOf(body.y, feet) - WalkCells.STEP_HEIGHT
		val rises = feet > body.y + WalkCells.STEP_HEIGHT
		var before = body.y
		goal = leap.look(body.x, body.z, inAir = false, goal)
		turn()
		push(camera, 1, 0, sprint, jump = true)
		ticks = 1
		while (!body.onGround) {
			if (++ticks > MAX_TICKS || body.y < lowest) return false
			if (WalkEdges.meetsHarm(cells, body, before, falling = true) || rises && body.y < feet - UNDER_FLOOR && under(feet)) return false
			// Vines and ladders catch it: there it hangs.
			if (WalkClimb.climbs(cells, floor(body.x).toInt(), floor(body.y).toInt(), floor(body.z).toInt())) return false
			before = body.y
			keys.towards(body.x, body.y, body.z, body.vx, body.vy, body.vz, physics.gravity, leap.toX, feet, leap.toZ, camera)
			goal = leap.look(body.x, body.z, inAir = true, goal)
			turn()
			push(camera, keys.forward, keys.left, sprint, jump = false)
		}
		// Not on the floor above it either.
		if (abs(body.y - feet) >= WalkCells.STEP_HEIGHT || WalkEdges.meetsHarm(cells, body, before)) return false
		miss = hypot(leap.toX - body.x, leap.toZ - body.z)
		if (miss > MAX_MISS) return false
		return WalkEdges.slide(cells, body, body.y, null) == WalkEdges.Rest.STAYS && getsTo(leap)
	}

	/** From where the body stands it gets straight onto the leap's last cell, in short steps: full ones may go past it. */
	fun getsTo(leap: WalkLeap.Leap): Boolean {
		attributes(sprint = false)
		val feet = WalkCells.feetY(cells, leap.to)
		repeat(LAND_TICKS) {
			if (floor(body.x).toInt() == BlockPos.getX(leap.to) && floor(body.z).toInt() == BlockPos.getZ(leap.to)) return abs(body.y - feet) < WalkCells.STEP_HEIGHT
			push(EtherwarpRays.yawOf(leap.toX - body.x, leap.toZ - body.z), 1, 0, sprint = false, jump = false, short = true)
		}
		return false
	}

	private fun attributes(sprint: Boolean) {
		body.speed = physics.speed
		body.stepHeight = stepHeight
		body.gravity = physics.gravity
		body.jumpStrength = physics.jumpStrength
		body.sprinting = sprint
	}

	private fun push(yaw: Float, forward: Int, left: Int, sprint: Boolean, jump: Boolean, short: Boolean = false) {
		body.sprinting = sprint && forward > 0 && !body.stopsSprint
		val input = TravelKeys.keyPush(yaw, forward, left, TravelKeys.keyInputScale(forward, left, short, 0.3))
		body.tick(input[0], input[1], jump, yaw)
	}

	companion object {
		val SPRINTS = booleanArrayOf(true, false)
		/** Of what is left of a turn the camera does this much in a tick, and at most so many degrees (measured with the pace of a walk). */
		const val TURNS = 0.4f
		private const val MOST_TURN = 24.0f
		/** Ticks of a run-up looked at. */
		const val MAX_WAIT = 12
		const val MAX_TICKS = 60
		/** A body that waits at the start stands up to this far beside the middle of the cell. */
		private const val STANDS = 0.2
		/** On the run only the ledge it is to land on counts, and nearer than this to its middle, both ways, the body may be [under] it. */
		private const val UNDER = 0.8
		private const val UNDER_FLOOR = 0.01
		/** Ticks from a landing beside the last cell until the feet are on it. */
		private const val LAND_TICKS = 20
		/** A landing further than this from the middle of the cell is on another one. */
		const val MAX_MISS = 1.3
	}
}

/** The keys in the air towards a landing: where the body comes down without any of them decides (pure). */
internal class AirKeys {
	/** Forward (+1) / back (-1), left (+1) / right (-1), as [WalkSteering] has them. */
	var forward = 0
		private set
	var left = 0
		private set

	/** For a body at ([x], [y], [z]) with the motion ([vx], [vy], [vz]) that is to come down at ([toX], [toY], [toZ]), the camera at [yaw]. */
	fun towards(
		x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, gravity: Double, toX: Double, toY: Double, toZ: Double, yaw: Float,
	) {
		var height = y
		var fall = vy
		var share = 1.0
		var slide = 0.0
		var ticks = 0
		while ((fall > 0.0 || height + fall > toY) && ticks++ < MAX_TICKS) {
			height += fall
			fall = (fall - gravity) * FALL_KEEP
			slide += share
			share *= AIR_KEEP
		}
		val dx = toX - x - vx * slide
		val dz = toZ - z - vz * slide
		val off = hypot(dx, dz)
		if (off < NEAR) {
			forward = 0
			left = 0
			return
		}
		val axes = TravelKeys.keyAxes(yaw, dx, dz, off * TravelKeys.KEY_DEADZONE)
		forward = axes[0]
		left = axes[1]
	}

	private companion object {
		const val MAX_TICKS = 80
		const val AIR_KEEP = 0.91
		const val FALL_KEEP = 0.98
		const val NEAR = 0.2
	}
}

package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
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
internal class WalkLeap(private val cells: WarpCells, private val physics: WalkPhysics) {
	/** A leap from standing cell [from] to [to], with [run] cells of run-up; [ticks] from the start of that until it stands. */
	class Leap(val from: Long, val to: Long, val run: Int, val ticks: Double) {
		/** The direction it goes, in cells, and as a camera yaw. */
		val dx: Int = Integer.signum(BlockPos.getX(to) - BlockPos.getX(from))
		val dz: Int = Integer.signum(BlockPos.getZ(to) - BlockPos.getZ(from))
		val yaw: Float = EtherwarpRays.yawOf(dx.toDouble(), dz.toDouble())
		val toX: Double get() = BlockPos.getX(to) + 0.5
		val toZ: Double get() = BlockPos.getZ(to) + 0.5
	}

	private val reach = LeapReach(physics)
	/** No leap is cheaper than this over and above the blocks it brings the feet on. */
	val leastPrice: Double = reach.least { rise, distance -> (reach.airTicks(rise) + LAND_TICKS) * physics.runSpeed - distance - REACH_MARGIN }
	private val flight = LeapFlight(cells, physics)
	private val out = LongArray(1)
	/** Floors under a leap from which the feet get on, and those they do not get far from, with all they get to there. */
	private val leading = LongOpenHashSet()
	private val pits = Long2ObjectOpenHashMap<LongOpenHashSet>()

	/**
	 * Every leap that may jump off at standing cell ([x], [y], [z]) towards [direction], where the feet do
	 * not walk on: with its price, the blocks of a flat run in its time, as in [WalkSearch].
	 */
	fun over(x: Int, y: Int, z: Int, direction: Int, visit: (Leap, Double) -> Unit) {
		val feet = WalkCells.feetY(cells, x, y, z)
		val dx = WalkCells.DIRECTIONS_X[direction]
		val dz = WalkCells.DIRECTIONS_Z[direction]
		val stride = if (direction >= 4) sqrt(2.0) else 1.0
		val highest = floor(feet + physics.jumpHeight).toInt()
		var last = floor((reach.furthest(MAX_RUN) + REACH_MARGIN) / stride).toInt()
		var runs = -1
		var ahead = 0
		while (++ahead <= last) {
			val cx = x + dx * ahead
			val cz = z + dz * ahead
			var open = false
			var passes = false
			for (cy in highest + 1 downTo y - LANDING_DEPTH - 1) {
				val flags = cells.flags(cx, cy, cz)
				if (WalkCells.passable(flags)) {
					// Nothing lands in water, and nothing under it counts.
					if (flags and (WarpBlocks.WATER or WarpBlocks.HARMFUL) != 0) break
					open = true
					passes = true
					continue
				}
				if (!open) continue
				open = false
				if (!WalkCells.standable(cells, cx, cy + 1, cz)) continue
				val rise = WalkCells.feetY(cells, cx, cy + 1, cz) - feet
				// What the feet reach by a step or a fall is no leap.
				if (rise > physics.jumpReach || ahead == 1 && rise < MIN_RISE) continue
				val run = reach.runFor(ahead * stride - REACH_MARGIN, rise)
				if (run < 0) continue
				if (run > 0 && runs < 0) runs = runUp(x, y, z, direction)
				// Beyond a floor as high as the edge the way goes on from there.
				if (rise > -WalkCells.SLOPE_STEP) last = minOf(last, ahead + BEYOND)
				if (run > runs.coerceAtLeast(0)) continue
				val ticks = RUN_TICKS * run + reach.airTicks(rise) + LAND_TICKS + if (ahead > 1) GAP_TICKS else 0.0
				visit(Leap(BlockPos.asLong(x - dx * run, y, z - dz * run), BlockPos.asLong(cx, cy + 1, cz), run, ticks), max(ticks * physics.runSpeed, (run + ahead) * stride))
			}
			// Off a cliff or over something harmful no leap is ever safe.
			if (!passes || ahead == 1 && floorBelow(cx, y, cz, y - MISS_DEPTH) == null) return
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

	/** The leap between two standing cells of a path as [over] finds it; null once the blocks or the body changed. */
	fun between(from: Long, to: Long): Leap? {
		val dx = BlockPos.getX(to) - BlockPos.getX(from)
		val dz = BlockPos.getZ(to) - BlockPos.getZ(from)
		val direction = (0 until 8).firstOrNull {
			WalkCells.DIRECTIONS_X[it] == Integer.signum(dx) && WalkCells.DIRECTIONS_Z[it] == Integer.signum(dz)
		} ?: return null
		var found: Leap? = null
		val y = BlockPos.getY(from)
		var x = BlockPos.getX(from)
		var z = BlockPos.getZ(from)
		for (run in 0..MAX_RUN) {
			if (WalkCells.move(cells, x, y, z, direction, out, physics) != WalkCells.WALK) {
				over(x, y, z, direction) { leap, _ -> if (leap.from == from && leap.to == to) found = leap }
				return found
			}
			if (BlockPos.getY(out[0]) != y) return null
			x += WalkCells.DIRECTIONS_X[direction]
			z += WalkCells.DIRECTIONS_Z[direction]
		}
		return null
	}

	/** The body really gets there from a stand at its start, and nothing is lost when it does not. */
	fun flies(leap: Leap): Boolean = isSafe(leap) && flight.fromStand(leap)

	/** A body that comes down short of the landing, beyond it or beside the line lands on a floor, not too deep, that does it no harm and leads on. */
	private fun isSafe(leap: Leap): Boolean {
		val x = BlockPos.getX(leap.from) + leap.dx * leap.run
		val y = max(BlockPos.getY(leap.from), BlockPos.getY(leap.to))
		val z = BlockPos.getZ(leap.from) + leap.dz * leap.run
		val length = max(kotlin.math.abs(BlockPos.getX(leap.to) - x), kotlin.math.abs(BlockPos.getZ(leap.to) - z))
		val lowest = BlockPos.getY(leap.from) - minOf(MISS_DEPTH, floor(physics.safeFallDistance).toInt())
		for (ahead in 1..length + if (length > 1) 1 else 0) for (side in -1..1) {
			val cx = x + leap.dx * ahead + if (leap.dx == 0 || leap.dz != 0) side else 0
			val cz = z + leap.dz * ahead + if (leap.dx != 0 && leap.dz == 0) side else 0
			val floor = floorBelow(cx, y, cz, lowest) ?: return false
			if (WalkCells.standable(cells, cx, floor + 1, cz) && !leadsOn(BlockPos.asLong(cx, floor + 1, cz), leap)) return false
		}
		return true
	}

	/** Height of the first block under ([x], [y], [z]), down to [lowest]; null when it does harm or there is none. */
	private fun floorBelow(x: Int, y: Int, z: Int, lowest: Int): Int? {
		for (cy in y downTo lowest - 1) {
			val flags = cells.flags(x, cy, z)
			if (flags and (WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL or WarpBlocks.WATER) != 0) return null
			if (!WalkCells.passable(flags)) return cy
		}
		return null
	}

	/** The feet get from [cell] to one of the leap's ends or over [WIDE] cells: a miss there is no pit. */
	private fun leadsOn(cell: Long, leap: Leap): Boolean {
		if (leading.contains(cell)) return true
		pits.get(cell)?.let { return it.contains(leap.to) || it.contains(leap.from) }
		val seen = LongOpenHashSet()
		val open = LongArrayList()
		seen.add(cell)
		open.add(cell)
		var next = 0
		while (next < open.size) {
			val at = open.getLong(next++)
			if (at == leap.to) return true
			if (at == leap.from || next > WIDE || leading.contains(at)) {
				leading.add(cell)
				return true
			}
			for (direction in 0 until 8) {
				if (WalkCells.move(cells, BlockPos.getX(at), BlockPos.getY(at), BlockPos.getZ(at), direction, out, physics) != WalkCells.NONE && seen.add(out[0])) open.add(out[0])
			}
		}
		for (at in open.iterator()) pits.put(at, seen)
		return false
	}

	companion object {
		/** Blocks across between the middles of the cells at both ends of a leap. */
		fun length(from: Long, to: Long): Double =
			hypot((BlockPos.getX(to) - BlockPos.getX(from)).toDouble(), (BlockPos.getZ(to) - BlockPos.getZ(from)).toDouble())

		/** Kind of a path's move over a leap, beside [WalkCells.WALK] and the others. */
		const val LEAP = 5

		/** Cells of run-up at most: after three the body runs as fast as it ever does. */
		const val MAX_RUN = 3
		/** Ticks of one cell of run-up from a stand, of the landing until the run goes on, and what a gap has to save at least: people sprint, they do not hop. */
		private const val RUN_TICKS = 1.4
		private const val LAND_TICKS = 2.0
		private const val GAP_TICKS = 6.0
		/** The body jumps off up to 0.8 beyond the middle of the edge cell and lands up to 0.8 before the middle of the other one: this much of it is counted on. */
		private const val REACH_MARGIN = 0.9
		/** Lower steps and falls are the walk's own. */
		private const val MIN_RISE = 1.3
		/** A leap lands at most this far below its edge, and a miss at most this far (short of where a fall ends the run). */
		private const val LANDING_DEPTH = 3
		private const val MISS_DEPTH = 10
		private const val BEYOND = 1
		/** Ground this large is no pit. */
		private const val WIDE = 1_500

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
				body.y = 0.0
				body.vy = 0.0
				body.tick(0.0, KEY)
			}
			val edge = body.z
			body.y = 0.0
			body.vy = 0.0
			body.onGround = true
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
	private val keys = AirKeys()

	/** Distance across between where the last flight came down and the middle of the cell it was to land on, and its ticks. */
	var miss = 0.0
		private set
	var ticks = 0
		private set

	/** From a stand in the middle of the first cell, straight ahead: some tick of the run-up is good to jump off. */
	fun fromStand(leap: WalkLeap.Leap): Boolean {
		for (sprint in SPRINTS) for (run in 0..MAX_WAIT) {
			body.x = BlockPos.getX(leap.from) + 0.5
			body.y = WalkCells.feetY(cells, leap.from)
			body.z = BlockPos.getZ(leap.from) + 0.5
			body.vx = 0.0
			// The pull that holds a standing body on its ground.
			body.vy = -physics.gravity * WalkMotion.FALL_KEEP
			body.vz = 0.0
			body.onGround = true
			body.friction = cells.info(BlockPos.getX(leap.from), BlockPos.getY(leap.from) - 1, BlockPos.getZ(leap.from)).friction
			if (!runs(leap.yaw, leap.yaw, run, sprint)) break
			if (lands(leap, leap.yaw, sprint)) return true
		}
		return false
	}

	/** Sets the flight to begin at a body as it is now. */
	fun begin(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, friction: Double) {
		body.x = x
		body.y = y
		body.z = z
		body.vx = vx
		body.vy = vy
		body.vz = vz
		body.onGround = true
		body.friction = friction
	}

	/** The body runs on with the camera at [yaw] ([first] for the first tick) for [ticks]; false when it leaves the ground on the way or runs into something. */
	fun runs(first: Float, yaw: Float, ticks: Int, sprint: Boolean): Boolean {
		attributes(sprint)
		repeat(ticks) {
			push(if (it == 0) first else yaw, 1, 0, sprint, jump = false)
			if (!body.onGround || body.collided) return false
		}
		return true
	}

	/** It jumps now with the camera at [yaw] and comes to rest on the leap's last cell, or right beside it at its height. */
	fun lands(leap: WalkLeap.Leap, yaw: Float, sprint: Boolean): Boolean {
		attributes(sprint)
		val feet = WalkCells.feetY(cells, leap.to)
		val lowest = minOf(body.y, feet) - WalkCells.STEP_HEIGHT
		push(yaw, 1, 0, sprint, jump = true)
		ticks = 1
		while (!body.onGround) {
			if (++ticks > MAX_TICKS || body.y < lowest) return false
			if (WalkEdges.harmful(cells, body, falling = true)) return false
			keys.towards(body.x, body.y, body.z, body.vx, body.vy, body.vz, physics.gravity, leap.toX, feet, leap.toZ, yaw)
			push(yaw, keys.forward, keys.left, sprint, jump = false)
		}
		if (body.y < feet - WalkCells.STEP_HEIGHT) return false
		miss = hypot(leap.toX - body.x, leap.toZ - body.z)
		if (miss > MAX_MISS) return false
		return WalkEdges.slide(cells, body, body.y, null) == WalkEdges.Rest.STAYS
	}

	private fun attributes(sprint: Boolean) {
		body.speed = physics.speed
		body.stepHeight = physics.stepHeight
		body.gravity = physics.gravity
		body.jumpStrength = physics.jumpStrength
		body.sprinting = sprint
	}

	private fun push(yaw: Float, forward: Int, left: Int, sprint: Boolean, jump: Boolean) {
		body.sprinting = sprint && forward > 0
		val input = TravelKeys.keyPush(yaw, forward, left, TravelKeys.keyInputScale(forward, left, sneaking = false, 1.0))
		body.tick(input[0], input[1], jump, yaw)
	}

	companion object {
		val SPRINTS = booleanArrayOf(true, false)
		val SPRINT = booleanArrayOf(true)
		/** Ticks of a run-up looked at. */
		const val MAX_WAIT = 12
		private const val MAX_TICKS = 60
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

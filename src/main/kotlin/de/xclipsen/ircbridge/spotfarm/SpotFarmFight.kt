package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.NoGoColumns
import de.xclipsen.ircbridge.automation.travel.SteerKeys
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.automation.travel.TravelTiming
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * The attack guard's exclusions (docs/spot-farming-one-hit.md, part B): a left click goes out on the target, or on
 * another matching mob under the crosshair (an opportunistic hit) only while the target choice could choose it too:
 * not blacklisted, not fought by another player (with Skip Contested Mobs), inside the farm area. Pure.
 */
object SpotFarmGuard {
	/** Why a left click must not land on the entity under the crosshair, or null when it may. */
	fun exclusion(
		isTarget: Boolean,
		matched: Boolean,
		inArea: Boolean,
		contested: Boolean,
		blacklisted: Boolean,
		skipContested: Boolean,
	): String? = when {
		isTarget -> null
		!matched -> "the crosshair is on another entity"
		blacklisted -> "the mob under the crosshair is blacklisted"
		skipContested && contested -> "another player fights the mob under the crosshair"
		!inArea -> "the mob under the crosshair is outside the farm area"
		else -> null
	}
}

/**
 * The look-ahead chain of the target choice (decision 22): the next [LENGTH] mobs in the order that takes the least
 * total time, walking plus turning, from the player's place and view. Priority comes first: the chain starts with a mob
 * of the highest priority and never visits a higher priority after a lower one. Walking times come from the path-time
 * flood ([SpotFarmPathTimes]), straight lines where it did not reach; bonuses (low health, Cleave neighbours) count as
 * saved ticks. Runs off the client thread on at most [MAX_NODES] candidates. Pure.
 */
object SpotFarmChain {
	const val LENGTH = 3
	const val MAX_NODES = 5

	/** One candidate: [walkTicks] from the player (already reduced by the reach), [bonusTicks] saved by choosing it. */
	class Node(val id: Int, val priority: Int, val x: Double, val z: Double, val walkTicks: Double, val bonusTicks: Double)

	/** The chosen order (entity ids) and its total ticks. */
	class Chain(val ids: IntArray, val ticks: Double) {
		val first: Int? get() = ids.firstOrNull()

		fun text(label: (Int) -> String): String =
			if (ids.isEmpty()) "none" else ids.joinToString(" > ") { label(it) } + String.format(java.util.Locale.ROOT, " (%.0f ticks)", ticks)

		companion object {
			val EMPTY = Chain(IntArray(0), 0.0)
		}
	}

	/**
	 * The best chain over [nodes] (the caller keeps at most [MAX_NODES], best first) for a player at [playerX], [playerZ]
	 * looking along [playerYaw]; [pairTicks] gives the walk from node i to node j (indices into [nodes]).
	 */
	fun order(
		nodes: List<Node>,
		playerX: Double,
		playerZ: Double,
		playerYaw: Float,
		pairTicks: (Int, Int) -> Double,
		length: Int = LENGTH,
	): Chain {
		if (nodes.isEmpty()) return Chain.EMPTY
		val size = nodes.size.coerceAtMost(MAX_NODES)
		val depth = length.coerceAtMost(size)
		val top = (0 until size).maxOf { nodes[it].priority }
		val path = IntArray(depth)
		val best = IntArray(depth)
		var bestTicks = Double.POSITIVE_INFINITY
		val used = BooleanArray(size)

		fun visit(level: Int, ticks: Double, fromX: Double, fromZ: Double, heading: Double) {
			if (ticks >= bestTicks) return
			if (level == depth) {
				bestTicks = ticks
				path.copyInto(best)
				return
			}
			for (index in 0 until size) {
				if (used[index]) continue
				val node = nodes[index]
				if (level == 0 && node.priority != top) continue
				if (level > 0 && node.priority > nodes[path[level - 1]].priority) continue
				val bearing = bearing(fromX, fromZ, node.x, node.z)
				val walk = if (level == 0) node.walkTicks else pairTicks(path[level - 1], index)
				val step = walk + TravelTiming.turnTicks(wrap(bearing - heading)) - node.bonusTicks
				used[index] = true
				path[level] = index
				visit(level + 1, ticks + step, node.x, node.z, bearing)
				used[index] = false
			}
		}

		visit(0, 0.0, playerX, playerZ, playerYaw.toDouble())
		if (bestTicks == Double.POSITIVE_INFINITY) return Chain.EMPTY
		return Chain(IntArray(depth) { nodes[best[it]].id }, bestTicks)
	}

	/** Minecraft's yaw of the direction from (x1, z1) to (x2, z2): 0 = +Z, 90 = -X. */
	fun bearing(x1: Double, z1: Double, x2: Double, z2: Double): Double {
		val dx = x2 - x1
		val dz = z2 - z1
		if (dx * dx + dz * dz < 1.0E-6) return 0.0
		return Math.toDegrees(atan2(-dx, dz))
	}

	private fun wrap(degrees: Double): Double {
		var wrapped = degrees % 360.0
		if (wrapped >= 180.0) wrapped -= 360.0
		if (wrapped < -180.0) wrapped += 360.0
		return wrapped
	}
}

/**
 * The multi-hit fight's spacing (decision 20): the bot keeps a mob at the edge of its reach instead of standing in
 * front of it. Farther than [far] from the eyes it walks in, closer than [near] it sneaks backwards, in between it
 * strafes; it never stands still while a step is safe. Every step is checked against the world snapshot first
 * ([safeStep]): ground to stand on, no drop of more than [MAX_DROP] block, inside the farm area, and a rise only while
 * the step height walks up it unsneaked (the Autostep Talisman, [Autostep.SETTLE_TICKS] after the last sneak). Pure.
 */
internal object SpotFarmSpacing {
	const val FORWARD = SteerKeys.FORWARD
	const val LEFT = SteerKeys.LEFT
	const val RIGHT = SteerKeys.RIGHT
	const val BACK = 32
	const val SNEAK = 64
	/**
	 * The band below the reach: back off closer than reach minus this, walk in farther than reach minus [FAR_MARGIN].
	 * The distance is to the nearest point of the mob's box; the crosshair's ray meets the box farther away, so the
	 * band keeps clear of the reach itself (at 2.45–2.9 for reach 3 the sim's clicks missed more often than not).
	 */
	const val NEAR_MARGIN = 0.9
	const val FAR_MARGIN = 0.45
	/** The closest band edge whatever the reach. */
	const val MIN_NEAR = 1.5
	/** A step is checked this far ahead at least (blocks; a sneak step moves about 0.07 per tick). */
	const val MIN_LOOKAHEAD = 0.7
	const val MAX_DROP = 1
	/** The strafe side changes after this many ticks plus up to [STRAFE_SPREAD_TICKS]. */
	const val STRAFE_MIN_TICKS = 8
	const val STRAFE_SPREAD_TICKS = 12

	fun near(range: Double): Double = (range - NEAR_MARGIN).coerceAtLeast(MIN_NEAR)

	fun far(range: Double): Double = (range - FAR_MARGIN).coerceAtLeast(near(range) + 0.2)

	/** After this many ticks of the crosshair missing the aimed-at target, the target counts as out of reach. */
	const val SHORT_TICKS = 2
	/** After this many ticks of missing, a held-back click counts as dropped again (a mob the bot cannot close in on). */
	const val SHORT_COUNT_TICKS = 60

	/**
	 * The distance the spacing works with: the box distance, unless the crosshair has missed the target it is aimed at
	 * for [shortTicks] (the view ray meets the box beyond the pick range, as from above or below): then it is out of
	 * reach whatever the box distance says and the spacing walks in.
	 */
	fun spacingDistance(distance: Double, range: Double, shortTicks: Int): Double =
		if (shortTicks >= SHORT_TICKS) kotlin.math.max(distance, far(range) + 0.05) else distance

	/**
	 * Whether a click held back because the crosshair is off the target counts as dropped: on a block or a mob it may
	 * not hit at once; on nothing ([missed], the spacing walks in) only after [SHORT_COUNT_TICKS].
	 */
	fun heldBackCounts(missed: Boolean, shortTicks: Int): Boolean = !missed || shortTicks >= SHORT_COUNT_TICKS

	/**
	 * The keys for one tick: [distance] from the eyes to the mob's box, the mob at [dx], [dz] (horizontal) from the feet,
	 * the view along [yawDegrees], [strafeRight] the current strafe side. [safe] answers whether a step with the given
	 * keys is safe. Walking in and backing off go straight (the mob's bearing stays put, so the crosshair stays on it),
	 * then with the strafe, then the strafe alone; within the band the strafe sneaks (a walking strafe at this distance
	 * turns the bearing faster than the camera follows). 0 (stand) only when nothing is safe.
	 */
	fun keys(distance: Double, range: Double, yawDegrees: Float, dx: Double, dz: Double, strafeRight: Boolean, safe: (Int) -> Boolean): Int {
		val side = if (strafeRight) RIGHT else LEFT
		val other = if (strafeRight) LEFT else RIGHT
		// The mob off to the side: walk in or back off along the view only once the camera faces it.
		val facing = sqrt(dx * dx + dz * dz) < 1.0E-3 || kotlin.math.abs(offAngle(yawDegrees, dx, dz)) <= SteerKeys.FORWARD_DEGREES
		val base = when {
			!facing -> 0
			distance > far(range) -> FORWARD
			distance < near(range) -> BACK or SNEAK
			else -> 0
		}
		val sneakSide = side or SNEAK
		val sneakOther = other or SNEAK
		val choices = if (base == 0) {
			intArrayOf(sneakSide, sneakOther)
		} else {
			intArrayOf(base, base or side, base or other, sneakSide, sneakOther)
		}
		for (choice in choices) if (safe(choice)) return choice
		return 0
	}

	/** The degrees the mob at [dx], [dz] lies off the view along [yawDegrees] (positive: to the right). */
	fun offAngle(yawDegrees: Float, dx: Double, dz: Double): Double {
		var delta = (Math.toDegrees(atan2(-dx, dz)) - yawDegrees) % 360.0
		if (delta >= 180.0) delta -= 360.0
		if (delta < -180.0) delta += 360.0
		return delta
	}

	/** The unit direction the [keys] push the player facing [yawDegrees] into [out] (x, z); false for none. */
	fun direction(keys: Int, yawDegrees: Float, out: DoubleArray): Boolean {
		val forward = (if (keys and FORWARD != 0) 1.0 else 0.0) - (if (keys and BACK != 0) 1.0 else 0.0)
		val strafe = (if (keys and LEFT != 0) 1.0 else 0.0) - (if (keys and RIGHT != 0) 1.0 else 0.0)
		if (forward == 0.0 && strafe == 0.0) return false
		val radians = Math.toRadians(yawDegrees.toDouble())
		val sin = kotlin.math.sin(radians)
		val cos = kotlin.math.cos(radians)
		val x = -sin * forward + cos * strafe
		val z = cos * forward + sin * strafe
		val length = sqrt(x * x + z * z)
		out[0] = x / length
		out[1] = z / length
		return true
	}

	/**
	 * Whether a step from the feet at [x], [y], [z] along ([dirX], [dirZ]) for [distance] blocks is safe: at half and
	 * full length the column has a standable cell at the feet's level or up to [MAX_DROP] lower, or one higher when
	 * [mayRise] (the step height walks it up now), and the point lies in the farm area ([inArea]).
	 */
	fun safeStep(
		cells: WarpCells,
		x: Double,
		y: Double,
		z: Double,
		dirX: Double,
		dirZ: Double,
		distance: Double,
		mayRise: Boolean,
		inArea: (Double, Double, Double) -> Boolean,
		noGo: NoGoColumns = NoGoColumns.NONE,
	): Boolean {
		val length = distance.coerceAtLeast(MIN_LOOKAHEAD)
		// Feet on a bottom slab (half a block up) stand in the cell above it ([TravelRays.feetY]).
		val feet = floor(y + 0.5).toInt()
		for (fraction in SAMPLES) {
			val px = x + dirX * length * fraction
			val pz = z + dirZ * length * fraction
			if (!inArea(px, y, pz)) return false
			val cx = floor(px).toInt()
			val cz = floor(pz).toInt()
			if (cx == floor(x).toInt() && cz == floor(z).toInt()) continue
			var ok = false
			for (drop in 0..MAX_DROP) {
				if (TravelRays.isStandable(cells, cx, feet - drop, cz, noGo)) {
					ok = true
					break
				}
			}
			if (!ok && mayRise && TravelRays.isStandable(cells, cx, feet + 1, cz, noGo)) ok = true
			// The body crosses into the column at the feet's height: room for the head there too.
			if (!ok || cells.flags(cx, feet + 1, cz) and WarpBlocks.PASSABLE == 0) return false
		}
		return true
	}

	private val SAMPLES = doubleArrayOf(0.5, 1.0)
}

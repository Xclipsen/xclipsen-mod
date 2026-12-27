package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.doubles.DoubleArrayList
import it.unimi.dsi.fastutil.ints.IntArrayList
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Plans the [VeinLine] of a vein for a player standing on [start] (pure, single thread), in slices: call [run] every tick
 * with a budget until the status is no longer [Status.RUNNING]. It floods the vein ([VeinMap.flood]), finds the ground
 * beside it and what each cell sees ([VeinCells]), then picks stations, each the cell with the most new ore for its extra
 * way, joins them by the cheapest ways and tidies the path: stations, loops and ends that bring little ore leave, a long
 * stretch without ore cuts it, and the corners are rounded where the ground allows.
 *
 * Without [steps] the line stays on level ground.
 */
internal class VeinLinePlanner(
	private val map: VeinMap,
	private val cells: WarpCells,
	private val ores: VeinMap.Ores,
	private val start: Long,
	steps: Boolean = true,
) {
	enum class Status { RUNNING, FOUND, NO_ORE, NO_GROUND, OUT_OF_REACH }

	private enum class Stage { VEIN, GROUND, SIGHT, STATIONS, TIDY, LINE }

	private val ground = VeinCells(cells, map, steps)
	private var stage = Stage.VEIN
	private val stations = ArrayList<VeinCells.Ways>()

	var status = Status.RUNNING
		private set

	/** The planned line once the status is [Status.FOUND]. */
	var line: VeinLine? = null
		private set

	/** Blocks some cell of the player's floor sees, with the line or without. */
	var seenFromGround = 0
		private set
	val cellCount: Int get() = ground.size
	val sightChecks: Int get() = ground.sightChecks

	/** Does about [budget] sight checks' worth of work. */
	fun run(budget: Int): Status {
		if (status != Status.RUNNING) return status
		when (stage) {
			Stage.VEIN -> if (map.flood(cells, ores, share(budget, CHECKS_PER_BLOCK))) {
				when {
					map.size == 0 -> status = Status.NO_ORE
					!ground.enter(start) -> status = Status.NO_GROUND
					else -> stage = Stage.GROUND
				}
			}
			Stage.GROUND -> if (ground.grow(share(budget, CHECKS_PER_CELL))) stage = Stage.SIGHT
			Stage.SIGHT -> if (ground.see(budget)) {
				val seen = LongArray(ground.words)
				for (cell in 0 until ground.size) ground.cover(cell, seen)
				seenFromGround = count(seen)
				if (seenFromGround == 0) status = Status.OUT_OF_REACH else stage = Stage.STATIONS
			}
			Stage.STATIONS -> if (!addStation()) stage = Stage.TIDY
			Stage.TIDY -> {
				dropPoorStations()
				stage = Stage.LINE
			}
			Stage.LINE -> {
				line = smooth(trim(longestLively(withoutLoops(trim(pathThrough(stations))))))
				status = Status.FOUND
			}
		}
		return status
	}

	private fun share(budget: Int, cost: Int): Int = max(1, budget / cost)

	// ── Stations ────────────────────────────────────────────────────────

	/** Adds the next station where it lengthens the way least; false when enough ore is covered or none is worth its way. */
	private fun addStation(): Boolean {
		if (stations.isEmpty()) {
			stations += ground.waysFrom(firstStation())
			return true
		}
		val covered = covered(pathThrough(stations))
		if (stations.size >= MAX_STATIONS || count(covered) >= ENOUGH_ORE) return false
		var best = -1
		var bestRate = MIN_RATE
		var bestPlace = 0
		for (cell in 0 until ground.size) {
			val fresh = ground.newOre(cell, covered)
			if (fresh < MIN_NEW_ORE) continue
			val before = stations.first().cost[cell]
			val after = stations.last().cost[cell]
			var extra = min(before, after)
			var place = if (before < after) 0 else stations.size
			for (i in 1 until stations.size) {
				val detour = stations[i - 1].cost[cell] + stations[i].cost[cell] - stations[i - 1].cost[stations[i].from]
				if (detour < extra) {
					extra = detour
					place = i
				}
			}
			val rate = fresh / (extra + BASE_WAY)
			if (rate > bestRate) {
				best = cell
				bestRate = rate
				bestPlace = place
			}
		}
		if (best < 0) return false
		stations.add(bestPlace, ground.waysFrom(best))
		return true
	}

	/** The cell with the most ore for its cost, one near the player before one far off. */
	private fun firstStation(): Int {
		val fromPlayer = ground.waysFrom(0).cost
		return (0 until ground.size).maxBy { ground.seen(it) / (ground.costOf(it) + BASE_WAY) - PLAYER_WAY * fromPlayer[it] }
	}

	/** A station leaves again when the ore only it brings is not worth its way (spurs, long tails). */
	private fun dropPoorStations() {
		while (stations.size > 2) {
			val way = way(stations)
			val ore = count(covered(pathThrough(stations)))
			var worst = PRUNE_RATE
			var rest: List<VeinCells.Ways>? = null
			for (i in stations.indices) {
				val others = stations.filterIndexed { at, _ -> at != i }
				val rate = (ore - count(covered(pathThrough(others)))) / (way - way(others) + 1.0)
				if (rate < worst) {
					worst = rate
					rest = others
				}
			}
			val kept = rest ?: return
			stations.clear()
			stations += kept
		}
	}

	private fun way(stations: List<VeinCells.Ways>): Double = (1 until stations.size).sumOf { stations[it - 1].cost[stations[it].from] }

	private fun pathThrough(stations: List<VeinCells.Ways>): IntArrayList {
		val path = IntArrayList()
		path.add(stations[0].from)
		for (i in 1 until stations.size) stations[i - 1].appendTo(path, stations[i].from)
		return path
	}

	// ── The path ────────────────────────────────────────────────────────

	/** Out-and-back pieces and small loops leave when only they bring a few blocks. */
	private fun withoutLoops(path: IntArrayList): IntArrayList {
		var kept = path
		repeat(MAX_LOOPS) {
			val ore = count(covered(kept))
			var best: IntArrayList? = null
			for (i in 0 until kept.size) for (j in kept.size - 1 downTo i + 2) {
				val same = kept.getInt(i) == kept.getInt(j)
				if (!same && (j - i < MIN_LOOP || !ground.levelNeighbours(kept.getInt(i), kept.getInt(j)))) continue
				val shorter = IntArrayList(kept.subList(0, i + 1))
				shorter.addAll(kept.subList(if (same) j + 1 else j, kept.size))
				if (best != null && shorter.size >= best.size) continue
				if (ore - count(covered(shorter)) < LOOP_ORE * max(1.0, (j - i) / 2.0)) best = shorter
			}
			kept = best ?: return kept
		}
		return kept
	}

	/** More than [MAX_DULL] cells in a row with next to no ore in reach cut the path; the piece with the most ore stays. */
	private fun longestLively(path: IntArrayList): IntArrayList {
		val pieces = ArrayList<IntArrayList>()
		var piece = IntArrayList()
		var i = 0
		while (i < path.size) {
			var dull = i
			while (dull < path.size && ground.seen(path.getInt(dull)) < DULL_ORE) dull++
			if (dull - i > MAX_DULL) {
				if (!piece.isEmpty) pieces += piece
				piece = IntArrayList()
				i = dull
			} else {
				val end = max(dull, i + 1)
				piece.addAll(path.subList(i, end))
				i = end
			}
		}
		if (!piece.isEmpty) pieces += piece
		return pieces.maxByOrNull { count(covered(it)) } ?: path
	}

	/** An end cell leaves while the rest still covers nearly the same ore. */
	private fun trim(path: IntArrayList): IntArrayList {
		val least = KEPT_ORE * count(covered(path))
		var kept = path
		while (kept.size > MIN_CELLS && count(covered(kept.subList(1, kept.size))) >= least) kept = IntArrayList(kept.subList(1, kept.size))
		while (kept.size > MIN_CELLS && count(covered(kept.subList(0, kept.size - 1))) >= least) kept = IntArrayList(kept.subList(0, kept.size - 1))
		return kept
	}

	private fun covered(path: List<Int>): LongArray = LongArray(ground.words).also { bits -> path.forEach { ground.cover(it, bits) } }

	private fun count(bits: LongArray): Int = bits.sumOf { java.lang.Long.bitCount(it) }

	// ── The line ────────────────────────────────────────────────────────

	/**
	 * The path through the cells' middles as points [SPACING] apart, each pulled to the average of its surroundings
	 * (about [SMOOTHING] blocks, less towards the ends and the steps, which stay in place), only as far as the ground carries
	 * the body.
	 */
	private fun smooth(path: IntArrayList): VeinLine {
		val along = DoubleArray(path.size)
		for (i in 1 until path.size) {
			val a = path.getInt(i - 1)
			val b = path.getInt(i)
			along[i] = along[i - 1] + if (ground.x(a) != ground.x(b) && ground.z(a) != ground.z(b)) SQRT2 else 1.0
		}
		val length = along.last()
		val points = if (path.size == 1) 1 else max(2, (length / SPACING).toInt() + 1)
		val gap = if (points == 1) 0.0 else length / (points - 1)
		val xs = DoubleArray(points)
		val zs = DoubleArray(points)
		val feet = DoubleArray(points)
		val sight = LongArray(points * ground.words)
		val bits = LongArray(ground.words)
		var next = 0
		for (point in 0 until points) {
			val s = point * gap
			while (next < path.size - 1 && along[next] < s) next++
			val from = max(0, next - 1)
			val t = if (next == from) 0.0 else ((s - along[from]) / (along[next] - along[from])).coerceIn(0.0, 1.0)
			val a = path.getInt(from)
			val b = path.getInt(next)
			xs[point] = ground.x(a) + (ground.x(b) - ground.x(a)) * t
			zs[point] = ground.z(a) + (ground.z(b) - ground.z(a)) * t
			feet[point] = ground.feetY(a) + (ground.feetY(b) - ground.feetY(a)) * t
			bits.fill(0L)
			ground.cover(if (t < 0.5) a else b, bits)
			bits.copyInto(sight, point * ground.words)
		}
		val stepPoints = DoubleArrayList()
		val stepPlaces = ArrayList<VeinLine.Place>()
		for (i in 1 until path.size) {
			if (!ground.isStep(path.getInt(i - 1), path.getInt(i))) continue
			stepPoints.add((along[i - 1] + along[i]) / 2 / gap)
			for (cell in intArrayOf(path.getInt(i - 1), path.getInt(i))) stepPlaces.add(VeinLine.Place(ground.x(cell), ground.feetY(cell), ground.z(cell)))
		}
		val smoothX = DoubleArray(points)
		val smoothZ = DoubleArray(points)
		for (point in 0 until points) {
			// The same reach to both sides keeps the ends in place.
			val reach = min(min(point, points - 1 - point), if (gap > 0.0) (3 * SMOOTHING / gap).toInt() else 0)
			var weights = 0.0
			var x = 0.0
			var z = 0.0
			for (other in point - reach..point + reach) {
				val away = (other - point) * gap / SMOOTHING
				val weight = exp(-0.5 * away * away)
				weights += weight
				x += xs[other] * weight
				z += zs[other] * weight
			}
			// Through its steps the line leads straight, from one middle to the other.
			val free = min(1.0, (stepPoints.minOfOrNull { abs(it - point) * gap } ?: Double.MAX_VALUE).minus(STEP_STRAIGHT).coerceAtLeast(0.0) / STEP_EASE)
			val pull = PULLS.firstOrNull { ground.carries(mix(xs[point], x / weights, it * free), mix(zs[point], z / weights, it * free), feet[point]) } ?: 0.0
			smoothX[point] = mix(xs[point], x / weights, pull * free)
			smoothZ[point] = mix(zs[point], z / weights, pull * free)
		}
		return VeinLine(smoothX, smoothZ, feet, sight, ground.words, ground.blocks, map, stepPoints.toDoubleArray(), stepPlaces)
	}

	private fun mix(a: Double, b: Double, share: Double): Double = a + (b - a) * share

	private companion object {
		/** Work of one flooded block and of one cell's ways, in sight checks (up to three rays each). */
		const val CHECKS_PER_BLOCK = 4
		const val CHECKS_PER_CELL = 8

		/** More ore than la's pace needs until the first of it is back (about 155) gains nothing. */
		const val ENOUGH_ORE = 200
		const val MAX_STATIONS = 9
		const val MIN_NEW_ORE = 6
		/** A station's new ore per extra way: at least this to join, and to stay in the end. */
		const val MIN_RATE = 0.4
		const val PRUNE_RATE = 0.5
		/** Added to every way, so a station next door does not win with a few blocks. */
		const val BASE_WAY = 4.0
		/** What the way from the player takes off the first station's score. */
		const val PLAYER_WAY = 0.15

		const val MAX_LOOPS = 20
		const val MIN_LOOP = 4
		const val LOOP_ORE = 4.0
		const val MAX_DULL = 3
		const val DULL_ORE = 8
		const val KEPT_ORE = 0.985
		const val MIN_CELLS = 3

		const val SPACING = 0.5
		const val SMOOTHING = 2.0
		/** From a step's middle to both sides nothing is smoothed this far, and all of it this much further on. */
		const val STEP_STRAIGHT = 0.75
		const val STEP_EASE = 1.5
		/** Shares of the way to the smoothed place, tried in turn. */
		val PULLS = doubleArrayOf(1.0, 0.6, 0.3)
		const val SQRT2 = 1.4142135623730951
	}
}

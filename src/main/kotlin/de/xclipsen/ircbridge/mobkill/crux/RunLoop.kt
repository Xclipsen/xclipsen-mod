package de.xclipsen.ircbridge.mobkill.crux

import de.xclipsen.ircbridge.automation.travel.WalkSearch
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.abs

/**
 * Where to run: on and on in a loop, or out of danger. Reads the cells a survey settled, so every one of them can be walked to. Pure;
 * runs on the planner's thread.
 */
internal object RunLoop {
	/**
	 * A run in a loop: where the feet were lately ([track], x and z, the newest last) and the middle of the place to stay around. No way leads
	 * past the [chaser], who follows as fast as the feet run, or through one of the [zones], if there is another; when it [isStrict] none ever leaves the cells that are allowed.
	 */
	class Course(
		val track: List<Pair<Double, Double>>, val homeX: Double, val homeZ: Double, val zones: DangerZones = DangerZones.NONE, val chaser: Pair<Double, Double>? = null,
		val isStrict: Boolean = false,
	)

	/** The nearest cell outside all [zones], or the one least deep in them when there is none outside; null when nothing is settled. */
	fun out(search: WalkSearch, zones: DangerZones): Long? {
		var best: Long? = null
		var bestScore = Double.NEGATIVE_INFINITY
		search.forEachSettled { cell, cost ->
			val depth = zones.depth(cell)
			val score = if (depth <= -OUTSIDE) -cost else -OUT_OF_REACH - depth * DEPTH_COST - cost
			if (score > bestScore) {
				bestScore = score
				best = cell
			}
		}
		return best
	}

	/**
	 * The next cell of a run: [NEAREST] to [FARTHEST] blocks of way ahead, not back over the [Course.track], and on a loop, that is with
	 * another way back than the one there; of several the one that keeps farthest off the [Course.chaser]. [allows] tells what a cell has to be besides. Without a loop anywhere the one with the most room behind it; null when there is nowhere to go.
	 */
	fun onward(search: WalkSearch, course: Course, allows: (Long) -> Boolean = { true }): Long? {
		val room = LongOpenHashSet()
		val ahead = ArrayList<Pair<Long, Double>>()
		search.forEachSettled { cell, cost ->
			if (course.zones.depth(cell) > 0.0 || !allows(cell)) return@forEachSettled
			room.add(cell)
			if (cost in NEAREST..FARTHEST) ahead += cell to score(cell, cost, course)
		}
		ahead.sortByDescending { it.second }
		var loop: Long? = null
		var loopOff = Double.NEGATIVE_INFINITY
		var spare: Long? = null
		var spareRoom = -1
		// With no way that is good all along: one past the chaser, and only then one through a zone.
		var past: Long? = null
		var pastOff = Double.NEGATIVE_INFINITY
		var through: Long? = null
		var throughOff = Double.NEGATIVE_INFINITY
		val tried = ArrayList<Long>()
		val left = ArrayList<Long>()
		for ((cell, _) in ahead) {
			if (tried.any { near(it, cell, APART) } || left.any { near(it, cell, APART) }) continue
			val path = search.pathTo(cell)?.cells ?: continue
			val leaves = (FIRST_STEPS until path.size).any { !room.contains(path[it]) }
			val off = course.chaser?.let { off(path, it) } ?: Double.POSITIVE_INFINITY
			if (leaves || off < 0.0) {
				if (!leaves && off > pastOff) {
					pastOff = off
					past = cell
				} else if (leaves && off > throughOff) {
					throughOff = off
					through = cell
				}
				left += cell
				continue
			}
			val found = flood(room, cell, path, search)
			if (found == LOOP) {
				if (course.chaser == null) return cell
				// Every turn lets it catch up a little, and nothing brings that back.
				if (off > loopOff) {
					loopOff = off
					loop = cell
				}
			} else if (found > spareRoom) {
				spareRoom = found
				spare = cell
			}
			tried += cell
			if (tried.size >= TRIES) break
		}
		return loop ?: spare ?: if (course.isStrict) null else past ?: through
	}

	/** How far the feet stay out of the reach of the [chaser] on that way, block for block behind them all along; negative when it gets to them. */
	private fun off(path: LongArray, chaser: Pair<Double, Double>): Double {
		var (cx, cz) = chaser
		var x = BlockPos.getX(path.first()) + 0.5
		var z = BlockPos.getZ(path.first()) + 0.5
		val begun = Bearings.distance(x, z, cx, cz)
		var least = begun
		for (cell in path) {
			val nextX = BlockPos.getX(cell) + 0.5
			val nextZ = BlockPos.getZ(cell) + 0.5
			val step = Bearings.distance(x, z, nextX, nextZ)
			x = nextX
			z = nextZ
			val distance = Bearings.distance(x, z, cx, cz)
			val share = if (distance <= step) 1.0 else step / distance
			cx += (x - cx) * share
			cz += (z - cz) * share
			least = minOf(least, Bearings.distance(x, z, cx, cz))
		}
		return least - minOf(KEEP_OFF, begun - NEARER)
	}

	/** Far from where the feet just came from, and not too far from home. */
	private fun score(cell: Long, cost: Double, course: Course): Double {
		val x = BlockPos.getX(cell) + 0.5
		val z = BlockPos.getZ(cell) + 0.5
		val behind = course.track.minOfOrNull { (tx, tz) -> Bearings.distance(x, z, tx, tz) } ?: 0.0
		val strayed = (Bearings.distance(x, z, course.homeX, course.homeZ) - HOME_BLOCKS).coerceAtLeast(0.0)
		return behind.coerceAtMost(FARTHEST) - strayed * STRAY_COST + cost * WAY_WORTH
	}

	/**
	 * Fills the [room] from [end] without the way there: [LOOP] when that comes round to where the way ([path]) began, else the number of
	 * cells it found.
	 */
	private fun flood(room: LongOpenHashSet, end: Long, path: LongArray, search: WalkSearch): Int {
		val closed = lane(room, path, search)
		closed.remove(end)
		val start = path.first()
		var isLoop = false
		val seen = fill(listOf(end)) { cell ->
			if (near(cell, start, ROUND) && search.costOf(cell) <= ROUND + 1.0) isLoop = true
			!isLoop && room.contains(cell) && !closed.contains(cell)
		}
		return if (isLoop) LOOP else seen.size
	}

	/** The way there but for its ends, over the whole width of a lane: what lies beside it, as far from the start as it, up to [BESIDE] blocks. */
	private fun lane(room: LongOpenHashSet, path: LongArray, search: WalkSearch): LongOpenHashSet {
		val middle = path.slice(minOf(MARGIN, path.size / 2)..maxOf(path.lastIndex - MARGIN, path.size / 2))
		val costs = search.costOf(middle.first()) - 1.0..search.costOf(middle.last()) + 1.0
		return fill(middle) { cell -> room.contains(cell) && search.costOf(cell) in costs && middle.any { near(it, cell, BESIDE) } }
	}

	/** All cells next to one another from [from] on that are [open]. */
	private inline fun fill(from: List<Long>, open: (Long) -> Boolean): LongOpenHashSet {
		val queue = LongArrayFIFOQueue()
		val seen = LongOpenHashSet()
		for (cell in from) if (seen.add(cell)) queue.enqueue(cell)
		while (!queue.isEmpty) {
			val cell = queue.dequeueLong()
			for (dx in -1..1) for (dz in -1..1) for (dy in -1..1) {
				if (dx != 0 && dz != 0) continue
				val next = BlockPos.offset(cell, dx, dy, dz)
				if (!seen.contains(next) && open(next)) {
					seen.add(next)
					queue.enqueue(next)
				}
			}
		}
		return seen
	}

	private fun near(a: Long, b: Long, blocks: Double): Boolean =
		abs(BlockPos.getX(a) - BlockPos.getX(b)) <= blocks && abs(BlockPos.getZ(a) - BlockPos.getZ(b)) <= blocks && abs(BlockPos.getY(a) - BlockPos.getY(b)) <= blocks

	private const val LOOP = Int.MAX_VALUE

	/** Blocks of way to the next cell of a run. */
	const val NEAREST = 9.0
	const val FARTHEST = 18.0
	private const val TRIES = 8

	/** Where the feet are is not chosen. */
	private const val FIRST_STEPS = 3

	/** So far from a Shadow the feet stay; who was caught ran past within a block of it (videos), or turned back towards it after 20 blocks (la). */
	private const val KEEP_OFF = 3.0
	private const val NEARER = 0.75
	private const val APART = 3.0

	/** The way there is closed for the way back, but for its first and last cells, and up to so many blocks to both sides: what is no wider is a lane, not a place. */
	private const val MARGIN = 4
	private const val BESIDE = 5.0
	private const val ROUND = 2.0
	private const val HOME_BLOCKS = 30.0
	private const val STRAY_COST = 1.0
	private const val WAY_WORTH = 0.1

	/** Out of a zone means so far out, and nothing inside is worth as much as a cell outside. */
	private const val OUTSIDE = 0.5
	private const val OUT_OF_REACH = 10_000.0
	private const val DEPTH_COST = 100.0
}

package de.xclipsen.ircbridge.debug

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.ClimbWarps
import de.xclipsen.ircbridge.automation.travel.LadderRays
import de.xclipsen.ircbridge.automation.travel.LavaEdges
import de.xclipsen.ircbridge.automation.travel.LiquidCells
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkClimb
import de.xclipsen.ircbridge.automation.travel.WalkFollower
import de.xclipsen.ircbridge.automation.travel.WalkLeap
import de.xclipsen.ircbridge.automation.travel.WalkPath
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** What `/xclipsen dev path course` measures, one thing each. */
internal enum class CourseStage(
	/** How the summary in chat calls it. */
	val label: String,
	/** Why it is left out when there is no place for it around the feet. */
	val missing: String,
	/** Needs an Aspect of the Void with Etherwarp and the mana for it. */
	val warps: Boolean = false,
	/** Only in `course full`. */
	val full: Boolean = false,
) {
	RUN("Run", "no straight level way of ${CoursePlaces.RUN_LEAST} blocks"),
	STEPS("Steps", "no straight flight of ${CoursePlaces.RISE_LEAST} blocks up"),
	DROP("Drop", "no edge about ${CoursePlaces.DROP_WANTED} blocks up with good ground below"),
	LADDER("Ladder", "no ladder with a rung a warp ends on", warps = true),
	LADDER_SIGHT("Etherwarp past a ladder", "no block that only shows behind a ladder", warps = true),
	WARPS("Warps", "no goal ${CoursePlaces.TRIP_LEAST} blocks of way from here", warps = true),
	DEEP_DROP("Deep drop", "no edge about ${CoursePlaces.DEEP_DROP_WANTED} blocks up with good ground below", full = true),
	WARP_COMMAND("/warp", "no /warp on this island that leads far enough", full = true),
	;

	/** How deep its planned drop goes, or null. */
	val depths: IntRange?
		get() = when (this) {
			DROP -> CoursePlaces.around(CoursePlaces.DROP_WANTED)
			DEEP_DROP -> CoursePlaces.around(CoursePlaces.DEEP_DROP_WANTED)
			else -> null
		}
}

/** Where a [stage] is measured: from the feet cell [start], [cost] blocks of way from here, to [end]. */
internal class CoursePlace(
	val stage: CourseStage,
	val start: Long,
	val end: Long,
	val cost: Double,
	/** The block of an etherwarp. */
	val target: Long = EtherwarpRays.NONE,
)

/**
 * The places around the feet that suit the stages of the course (pure, on the planner's thread): what [survey] reached, for a
 * body with [physics]. Every place is one where a slip does no harm ([isSafe]), and what the walker is to do there is what it
 * plans there anyway. [etherwarpRange] and [transmissionRange]: of the AOTV in the hotbar.
 */
internal class CoursePlaces(
	private val survey: WalkSearch,
	private val physics: WalkPhysics,
	private val etherwarpRange: Double,
	private val transmissionRange: Double,
	private val random: Random,
) {
	private val cells: WarpCells = survey.cells
	private val lava = LavaEdges(cells)
	private val out = LongArray(1)

	/** The cells of the survey a stage may lead over. */
	private val ground = LongOpenHashSet().also { ground -> survey.forEachSettled { cell, _ -> if (isSafe(cell)) ground.add(cell) } }

	private class Ladder(val climb: WalkClimb.Climb, val cost: Double)

	/** The ladders up from the [ground], no higher than a fall the body takes, the nearest first. By hand the way up one is longer than the survey looks. */
	private val ladders: List<Ladder> by lazy(LazyThreadSafetyMode.NONE) {
		val found = ArrayList<Ladder>()
		val climbs = WalkClimb(cells, physics)
		ground.forEach { cell ->
			climbs.from(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell)) { climb, _ ->
				if (climb.isUp && climb.ladder && climb.toY - climb.fromY <= physics.maxDrop && isSafe(climb.to)) found += Ladder(climb, survey.costOf(cell))
			}
		}
		found.sortedBy { it.cost }.take(MOST_LADDERS)
	}

	fun find(stage: CourseStage): CoursePlace? = when (stage) {
		CourseStage.RUN -> run()
		CourseStage.STEPS -> steps()
		CourseStage.DROP, CourseStage.DEEP_DROP -> drop(stage, checkNotNull(stage.depths))
		CourseStage.LADDER -> ladder()
		CourseStage.LADDER_SIGHT -> ladderSight()
		CourseStage.WARPS -> trip()
		// Its places are listed ([de.xclipsen.ircbridge.automation.travel.Warps]).
		CourseStage.WARP_COMMAND -> null
	}

	/**
	 * Dry floor where neither a slip nor a slide of [aside] blocks ends badly: no lava, nothing harmful, no hole without a bottom,
	 * and no fall deeper than the body takes.
	 */
	private fun isSafe(cell: Long, aside: Int = ASIDE): Boolean {
		if (!WalkCells.standable(cells, cell) || LiquidCells.wet(cells, cell) || WalkCells.nearHarm(cells, cell) || lava.ring(cell) != 0) return false
		val y = BlockPos.getY(cell)
		for (x in BlockPos.getX(cell) - aside..BlockPos.getX(cell) + aside) for (z in BlockPos.getZ(cell) - aside..BlockPos.getZ(cell) + aside) {
			if (!WalkCells.passable(cells.flags(x, y, z)) || !WalkCells.passable(cells.flags(x, y + 1, z))) continue
			val end = LiquidCells.fallEnd(cells, x, y, z) ?: return false
			if (y - end - 1 > physics.maxDrop || cells.flags(x, end, z) and (WarpBlocks.HARMFUL or WarpBlocks.LAVA or WarpBlocks.UNKNOWN) != 0) return false
		}
		return true
	}

	// ── Straight ways ───────────────────────────────────────────────────

	/** The next cell of a straight way over the [ground] in [direction], or [EtherwarpRays.NONE]. */
	private fun next(from: Long, direction: Int, fits: (rise: Double, to: Long) -> Boolean): Long {
		val kind = WalkCells.move(cells, BlockPos.getX(from), BlockPos.getY(from), BlockPos.getZ(from), direction, out, physics)
		if (kind != WalkCells.WALK && kind != WalkCells.JUMP) return EtherwarpRays.NONE
		val to = out[0]
		return if (ground.contains(to) && fits(WalkCells.feetY(cells, to) - WalkCells.feetY(cells, from), to)) to else EtherwarpRays.NONE
	}

	private fun behind(cell: Long, direction: Int, y: Int = BlockPos.getY(cell)): Long =
		BlockPos.asLong(BlockPos.getX(cell) - WalkCells.DIRECTIONS_X[direction], y, BlockPos.getZ(cell) - WalkCells.DIRECTIONS_Z[direction])

	/** Every straight way over the [ground] in one of the [directions] whose moves all [fits], from its first cell to its last. */
	private fun lines(directions: IntRange, fits: (rise: Double, to: Long) -> Boolean, visit: (line: LongArrayList, direction: Int) -> Unit) {
		val line = LongArrayList()
		ground.forEach { first ->
			for (direction in directions) {
				val goesOn = (BlockPos.getY(first) - 1..BlockPos.getY(first)).any { y -> behind(first, direction, y).let { ground.contains(it) && next(it, direction, fits) == first } }
				if (goesOn) continue
				line.clear()
				var cell = first
				while (cell != EtherwarpRays.NONE && line.size < LONGEST_LINE) {
					line.add(cell)
					cell = next(cell, direction, fits)
				}
				visit(line, direction)
			}
		}
	}

	/** The longest level way that is not far off, all on floor with the usual grip. */
	private fun run(): CoursePlace? {
		var best: CoursePlace? = null
		var bestWorth = 0.0
		lines(0..7, { rise, to -> abs(rise) < LEVEL && grips(to) }) { line, direction ->
			val step = if (direction < 4) 1.0 else sqrt(2.0)
			val moves = minOf(line.size - 1, (RUN_MOST / step).toInt())
			val cost = survey.costOf(line.getLong(0))
			val worth = moves * step - cost * WAY_WORTH
			if (moves * step < RUN_LEAST || best != null && worth <= bestWorth) return@lines
			best = CoursePlace(CourseStage.RUN, line.getLong(0), line.getLong(moves), cost)
			bestWorth = worth
		}
		return best
	}

	private fun grips(cell: Long): Boolean = cells.info(BlockPos.getX(cell), BlockPos.getY(cell) - 1, BlockPos.getZ(cell)).friction <= WalkFollower.NORMAL_FRICTION + LEVEL

	/** The highest straight flight of stairs or steps that is not far off, from its foot to its top. */
	private fun steps(): CoursePlace? {
		var best: CoursePlace? = null
		var bestWorth = 0.0
		lines(0..3, { rise, _ -> rise > -LEVEL }) { line, _ ->
			var foot = -1
			var flat = 0
			for (index in 1 until line.size) {
				if (WalkCells.feetY(cells, line.getLong(index)) - WalkCells.feetY(cells, line.getLong(index - 1)) < LEVEL) {
					if (++flat > FLAT_STEPS) foot = -1
					continue
				}
				flat = 0
				if (foot < 0) foot = index - 1
				val rise = WalkCells.feetY(cells, line.getLong(index)) - WalkCells.feetY(cells, line.getLong(foot))
				if (rise < RISE_LEAST || rise > RISE_MOST || rise < (index - foot) * SLOPE) continue
				val cost = survey.costOf(line.getLong(foot))
				val worth = rise - cost * WAY_WORTH
				if (best != null && worth <= bestWorth) continue
				best = CoursePlace(CourseStage.STEPS, line.getLong(foot), line.getLong(index), cost)
				bestWorth = worth
			}
		}
		return best
	}

	// ── Down ────────────────────────────────────────────────────────────

	/** An edge of one of the [depths] over known [ground], the nearest one the walker takes from a few blocks before it. */
	private fun drop(stage: CourseStage, depths: IntRange): CoursePlace? {
		val edges = ArrayList<Pair<CoursePlace, Int>>()
		ground.forEach { edge ->
			for (direction in 0 until 4) {
				if (WalkCells.move(cells, BlockPos.getX(edge), BlockPos.getY(edge), BlockPos.getZ(edge), direction, out, physics) != WalkCells.DROP) continue
				val landing = out[0]
				if (BlockPos.getY(edge) - BlockPos.getY(landing) in depths && ground.contains(landing) && isSafe(landing, LANDING_ASIDE)) edges += CoursePlace(stage, edge, landing, survey.costOf(edge)) to direction
			}
		}
		for ((place, direction) in edges.sortedBy { it.first.cost }.take(MOST_EDGES)) {
			var start = place.start
			var cost = place.cost
			repeat(RUN_UP) {
				val before = behind(start, direction)
				if (!ground.contains(before) || next(before, direction) { rise, _ -> abs(rise) < LEVEL } != start) return@repeat
				start = before
				cost = survey.costOf(start)
			}
			if (start != place.start && dropsOnTheWay(start, place.end, depths)) return CoursePlace(stage, start, place.end, cost)
		}
		return null
	}

	/** The way the walker plans from [start] to [end], up and down ladders with [warps] or by hand, or null. */
	private fun way(start: Long, end: Long, warps: ClimbWarps.Gear? = null): WalkPath.Raw? {
		val search = WalkSearch(cells, start, end, maxNodes = WAY_NODES, physics = physics, climbs = WalkClimb(cells, physics, warps), leaps = WalkLeap(cells, physics))
		search.runAll()
		return if (search.found) search.partialPath() else null
	}

	/** That way is the one drop of one of the [depths], not a way round it. */
	private fun dropsOnTheWay(start: Long, end: Long, depths: IntRange): Boolean {
		val way = way(start, end) ?: return false
		val drops = (1 until way.cells.size).filter { way.kinds[it].toInt() == WalkCells.DROP }.map { BlockPos.getY(way.cells[it - 1]) - BlockPos.getY(way.cells[it]) }
		return drops.count { it > WalkPhysics.SHORT_DROP } == 1 && drops.max() in depths
	}

	// ── Warps ───────────────────────────────────────────────────────────

	/** A ladder so high that the first transmission up it ends on a rung, and whose top no etherwarp from its foot gets to. */
	private fun ladder(): CoursePlace? {
		for (ladder in ladders) {
			val climb = ladder.climb
			val yaw = EtherwarpRays.yawOf(WalkCells.DIRECTIONS_X[climb.wall].toDouble(), WalkCells.DIRECTIONS_Z[climb.wall].toDouble())
			val first = ClimbWarps(cells, climb).first(yaw, transmissionRange)
			if (first == null || BlockPos.getY(first.landing) >= climb.toY || shows(LadderRays.of(cells), climb.from, climb.to.below())) continue
			// Not where the walker runs or jumps round it.
			if (way(climb.from, climb.to, ClimbWarps.Gear(transmissionRange, LADDER_WARP_TICKS, LADDER_WARPS))?.cells?.size != 2) continue
			return CoursePlace(CourseStage.LADDER, climb.from, climb.to, ladder.cost)
		}
		return null
	}

	/** The block at the top of a ladder's wall, from where every line to it goes through the ladder. */
	private fun ladderSight(): CoursePlace? {
		for (ladder in ladders) {
			val climb = ladder.climb
			if (!climb.endsOverWall || climb.highest != climb.toY - 1) continue
			val target = climb.to.below()
			if (EtherwarpRays.etherwarpLanding(cells, target) != climb.to) continue
			val stands = LongArrayList()
			ground.forEach { if (straight(it, target) in SIGHT_LEAST..minOf(etherwarpRange - 1.0, SIGHT_MOST)) stands.add(it) }
			val stand = stands.sortedBy { survey.costOf(it) }.take(MOST_STANDS).firstOrNull { stand -> SPOTS.all { (x, z) -> shows(cells, stand, target, x, z) && !shows(LadderRays.of(cells), stand, target, x, z) } } ?: continue
			return CoursePlace(CourseStage.LADDER_SIGHT, stand, climb.to, survey.costOf(stand), target)
		}
		return null
	}

	/** An etherwarp from the crouched feet on [stand], ([asideX], [asideZ]) off its middle, gets to the block [target] through this [world], as the standing one is aimed. */
	private fun shows(world: WarpCells, stand: Long, target: Long, asideX: Double = 0.0, asideZ: Double = 0.0): Boolean {
		val x = BlockPos.getX(stand) + 0.5 + asideX
		val y = WalkCells.feetY(cells, stand) + EtherwarpRays.SNEAK_EYE_HEIGHT
		val z = BlockPos.getZ(stand) + 0.5 + asideZ
		val aim = EtherwarpRays.bestAim(world, x, y, z, target, etherwarpRange) ?: return false
		return EtherwarpRays.hitsRobustly(world, x, y, z, aim[0], aim[1], target, etherwarpRange)
	}

	/** Any goal as far as a mixed trip goes, from where the feet are. */
	private fun trip(): CoursePlace? {
		val goals = LongArrayList()
		ground.forEach { if (survey.costOf(it) in TRIP_LEAST.toDouble()..TRIP_MOST && straight(survey.start, it) >= TRIP_STRAIGHT) goals.add(it) }
		return if (goals.isEmpty) null else CoursePlace(CourseStage.WARPS, survey.start, goals.getLong(random.nextInt(goals.size)), 0.0)
	}

	private fun straight(a: Long, b: Long): Double =
		hypot(hypot((BlockPos.getX(a) - BlockPos.getX(b)).toDouble(), (BlockPos.getZ(a) - BlockPos.getZ(b)).toDouble()), (BlockPos.getY(a) - BlockPos.getY(b)).toDouble())

	private fun Long.below(): Long = BlockPos.offset(this, 0, -1, 0)

	companion object {
		/** Blocks of way the survey for the places looks around, and its cells at most: a trip has to fit in. */
		const val LOOK_BLOCKS = 100.0
		const val LOOK_NODES = 40_000

		const val RUN_LEAST = 25
		private const val RUN_MOST = 40.0
		const val RISE_LEAST = 4
		private const val RISE_MOST = 10.0
		const val DROP_WANTED = 10
		const val DEEP_DROP_WANTED = 20
		const val TRIP_LEAST = 60
		private const val TRIP_MOST = 95.0
		private const val TRIP_STRAIGHT = 40.0

		/** Blocks beside a stage's way that count for [isSafe]. */
		private const val ASIDE = 2
		/** And beside the landing of a drop, which the body may fly past. */
		private const val LANDING_ASIDE = 4
		private const val LEVEL = 0.01
		private const val LONGEST_LINE = 128
		/** Level steps in a row within a flight, and how much it rises per block at least. */
		private const val FLAT_STEPS = 2
		private const val SLOPE = 0.4
		/** What a block of way to a place counts against one more block of it. */
		private const val WAY_WORTH = 0.25
		/** Cells before an edge the feet start from. */
		private const val RUN_UP = 4
		private const val WAY_NODES = 4_000
		private const val MOST_EDGES = 16
		private const val MOST_LADDERS = 24
		/** About what one transmission up a ladder takes, and how many of them there is mana for. */
		private const val LADDER_WARP_TICKS = 8.0
		private const val LADDER_WARPS = 3
		private const val MOST_STANDS = 200
		/** Where on its cell the walker comes to stand, from the middle. */
		private val SPOTS = listOf(0.0 to 0.0, 0.4 to 0.4, 0.4 to -0.4, -0.4 to 0.4, -0.4 to -0.4)
		private const val SIGHT_LEAST = 4.0
		private const val SIGHT_MOST = 30.0

		fun around(depth: Int): IntRange = depth - depth / 5..depth + depth / 5
	}
}

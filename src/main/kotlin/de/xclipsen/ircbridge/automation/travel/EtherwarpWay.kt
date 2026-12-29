package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.doubles.DoubleArrayList
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.longs.LongSet
import it.unimi.dsi.fastutil.longs.LongSets
import net.minecraft.core.BlockPos
import java.util.BitSet
import kotlin.math.abs

/**
 * The way from [start] to a goal that no way on foot leads to: by an etherwarp from a place the feet get to straight onto a block the goal can
 * be walked to from, or by a few of them in a row (pure, one thread: the planner's). It is a way like any other, its warps moves of the kind
 * [WalkWarp.WARP], which the [Traveler] clicks standing where they begin.
 *
 * Looked for from both ends: a [GoalField] backwards from the goal says where a warp may land and how far it is from there, a search without
 * a goal where one may begin. That goes on a step at a time ([Ground]), and after each rays are cast from the places it came to at the nearest
 * landings; the cheapest that hits is taken once a search finds the rest of the way from its landing. When none does, the places that see a
 * landing are the goal of the next look: the way to them is by a warp as well then, [Gear.most] in all. [to] ends at the goal, [out] anywhere a
 * way leads on from out of the loaded world.
 *
 * What a look finds is right, what it does not find may still be there: places are tried in steps, and only as long as the [budget] lasts, as
 * the feet stand and wait for it.
 */
internal class EtherwarpWay(
	private val cells: WarpCells,
	private val start: Long,
	private val map: StandMap,
	private val gear: Gear,
	/** A field over [map] nothing was begun in yet, with leaps or without. */
	private val field: (leaps: Boolean) -> GoalField,
	/** A search to a goal, or without one over all the feet get to, with leaps or without. */
	private val walk: (from: Long, to: TravelGoal?, leaps: Boolean) -> WalkSearch,
	/** Runs a search to its end, or until it has come far enough; it may go on from there. */
	private val run: (search: WalkSearch, isEnough: ((WalkSearch) -> Boolean)?) -> Unit,
	/** No warp goes onto this block. */
	private val skip: (target: Long) -> Boolean = { false },
	/** Moves ([WalkSearch.edgeKey]) that did not work. */
	private val banned: LongSet = LongSets.EMPTY_SET,
	/** Where in [start] the feet are ([x, z]): a warp from there begins without a step. Null: in its middle. */
	private val feet: DoubleArray? = null,
	private val budget: Budget = Budget(),
	/** Called over and over; it may end the search with an exception. */
	private val pause: () -> Unit = {},
) {
	/** An etherwarp over [range] blocks is worth [price] blocks of running, and there is mana for [most] of them. */
	class Gear(val range: Double, val price: Double, val most: Int)

	/** [to] and [out] together may take so much [work], in rays, a cell of a search counting as [CELL_RAYS] of them, or [millis] where that takes longer. */
	class Budget(private val work: Int = WORK, private val millis: Long = MILLIS) {
		private var until = 0L
		private var end = 0
		private var limit = 0

		var spent = 0
			private set
		val isSpent: Boolean get() = spent >= limit || System.nanoTime() > until

		/** What comes next may take this [share] of what is left. */
		fun begin(share: Double) {
			if (until == 0L) until = System.nanoTime() + millis * 1_000_000L
			end = spent + ((work - spent) * share).toInt()
			limit = end
		}

		fun spend(rays: Int) {
			spent += rays
		}

		/** And the next look of that this [share] of what is left of it. */
		fun share(share: Double) {
			limit = spent + ((end - spent) * share).toInt()
		}
	}

	/** Places and what it costs to get to them, or from them to the goal; the cheapest first. */
	private class Places(val cells: LongArray, val costs: DoubleArray) {
		val size: Int get() = cells.size
	}

	/** A block to warp onto, with the feet cell over it, what the way on from there costs at least, and which of its sides are open. */
	private class Landing(val cell: Long, val target: Long, val cost: Double, val sides: Int) {
		/** The cheapest way to it by a warp so far. */
		var best = Double.POSITIVE_INFINITY
	}

	/** A warp from a cell and what the way over it costs, [extra] of it only as its aim may fail. */
	private class Shot(val from: Long, val landing: Landing, val cost: Double, val extra: Double = 0.0)

	/** What comes after a landing: the goal, or one more of these [shots], by where they begin, and what is [next] then. */
	private class Step(val shots: Long2ObjectOpenHashMap<Shot>? = null, val next: Step? = null)

	private val rays = LadderRays.of(cells)
	private val lava = LavaEdges(cells)
	private val rotation = FloatArray(2)
	private val look = DoubleArray(3)

	/**
	 * All the feet get to, as far as it is known, the nearest first: on foot alone, and once there is no more of that with leaps too. A body that
	 * jumps high finds these at every edge, and to look for them takes ten times as long as all the rest.
	 */
	private inner class Ground {
		private val searches = arrayListOf(walk(start, null, false))
		/** The nodes of the last of them that are in [steps]. */
		private val taken = BitSet()
		/** What the last cell it came to costs. */
		val beyond: Double get() = searches.last().reached
		/** Where a warp may begin, by the steps that came to it. */
		val steps = ArrayList<Places>()

		/** Every place the feet get to is known. */
		var isWhole = false
			private set

		/** Goes on for a step. */
		fun grow() {
			if (isWhole) return
			if (searches.last().status != WalkSearch.Status.RUNNING) {
				searches += walk(start, null, true)
				taken.clear()
			}
			val search = searches.last()
			val before = search.settled
			run(search) { it.settled >= before + STEP_CELLS }
			budget.spend((search.settled - before) * CELL_RAYS)
			val found = LongArrayList()
			val costs = DoubleArrayList()
			for (node in 0 until search.nodeCount) {
				if (!search.isClosed(node) || taken.get(node)) continue
				taken.set(node)
				val cell = search.cellAt(node)
				if (searches.size > 1 && searches[0].knows(cell) || LiquidCells.wet(cells, cell)) continue
				found.add(cell)
				costs.add(search.costAt(node))
			}
			steps += sorted(found, costs)
			isWhole = search.status != WalkSearch.Status.RUNNING && searches.size == 2
		}

		fun has(cell: Long): Boolean = searches.any { it.knows(cell) }

		fun pathTo(cell: Long): WalkPath.Raw? = searches.firstNotNullOfOrNull { it.pathTo(cell) }

		/** Where a way ends that leads to [cell] ([WalkSearch.over]). */
		fun over(cell: Long): Long = searches[0].over(cell)

		/** Everywhere it came to so far and a warp may begin. */
		fun launches(): Places {
			val found = LongArrayList()
			val costs = DoubleArrayList()
			for (step in steps) for (index in 0 until step.size) {
				found.add(step.cells[index])
				costs.add(step.costs[index])
			}
			return sorted(found, costs)
		}

		private fun WalkSearch.knows(cell: Long): Boolean = !costOf(cell).isNaN()
	}

	private val ground by lazy(LazyThreadSafetyMode.NONE) { Ground() }

	/** From where nothing leads to the goal, as a search found out. */
	private val dead = LongOpenHashSet()
	private var walks = 0

	/** How much it looked at, in rays. */
	val spent: Int get() = budget.spent

	/** The way to [goal], whose cells the feet get to over [over] them ([WalkSearch.over]); null when none was found. */
	fun to(goal: TravelGoal): WalkPath.Raw? = search(goal, TO_SHARE) { field -> beginAt(goal, field) }

	/**
	 * The way to a place that leads on out of the loaded world, or to [goal]: from one that nothing leads out of. Null as well when the feet
	 * get to the end of that world by themselves, or so far that it did not come to the end of it.
	 */
	fun out(goal: TravelGoal): WalkPath.Raw? {
		budget.begin(1.0)
		while (!leaves() && !ground.isWhole && !budget.isSpent) ground.grow()
		if (!ground.isWhole || leaves()) return null
		return search(null, 1.0) { field ->
			beginAt(goal, field)
			map.forEachBorder { cell, _ -> field.begin(cell, goal.distance(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5) * WalkSearch.BEYOND_COST) }
		}
	}

	private fun leaves(): Boolean {
		var leaves = false
		map.forEachBorder { cell, _ -> if (ground.has(cell)) leaves = true }
		return leaves
	}

	private fun beginAt(goal: TravelGoal, field: GoalField) {
		goal.cells.forEach { cell ->
			field.begin(ground.over(cell), 0.0)
			map.forEachNear(cell, goal.reach) { near -> goal.detour(near).let { if (it < Double.POSITIVE_INFINITY) field.begin(near, it) } }
		}
	}

	private fun search(goal: TravelGoal?, share: Double, begin: (GoalField) -> Unit): WalkPath.Raw? {
		if (gear.most < 1) return null
		budget.begin(share)
		walks = 0
		var ahead = Step()
		var seeds = begin
		for (warps in 1..gear.most) {
			val last = warps == gear.most
			// A field takes more leaps for possible than there are: where it needs one from a landing on comes after all that it knows a way on foot from.
			val onFoot = field(false, seeds)
			budget.share(if (last) LAST_SHARE else FOOT_SHARE)
			cast(Landings(onFoot) { !ground.has(it) }, ahead, goal)?.let { return it }
			val field = field(true, seeds)
			budget.share(if (last) 1.0 else LEAPS_SHARE)
			cast(Landings(field) { onFoot.least(it) == Double.POSITIVE_INFINITY && !ground.has(it) }, ahead, goal)?.let { return it }
			if (last) break
			budget.share(LAUNCHES_SHARE)
			val shots = shotsOnto(Landings(field) { !ground.has(it) }.next(MOST_LANDINGS, SPACED), field, Around(ground.launches().cells))
			if (shots.isEmpty()) break
			ahead = Step(shots, ahead)
			seeds = { next -> shots.forEach { (cell, shot) -> next.begin(cell, shot.cost) } }
		}
		return null
	}

	private fun field(leaps: Boolean, begin: (GoalField) -> Unit): GoalField = field.invoke(leaps).also {
		begin(it)
		it.run(pause = pause)
		budget.spend(it.settled / PLACES_PER_RAY)
	}

	// ── From where the feet get to ──────────────────────────────────────

	/** The cheapest way over one of [landings], and then [ahead]. */
	private fun cast(landings: Landings, ahead: Step, goal: TravelGoal?): WalkPath.Raw? {
		// Right at the goal every place counts.
		val nearest = landings.next(NEAREST, 1)
		if (nearest.isEmpty()) return null
		castInSteps(nearest, nearest + landings.next(MOST_LANDINGS, SPACED), ahead, goal)?.let { return it }
		if (budget.isSpent) return null
		val launches = ground.launches()
		cast(launches, nearest, POINTS, ahead, goal) { nearest }?.let { return it }
		// What is left of the budget goes into the places that were passed over.
		val from = thinned(launches)
		while (!budget.isSpent) {
			val more = landings.next(MOST_AT_ONCE, 1)
			if (more.isEmpty()) return null
			cast(from, more, 1, ahead, goal) { more }?.let { return it }
		}
		return null
	}

	/** The cheapest way from the places the feet are first to get to, a step of the [ground] at a time: it may be wide, and the place to warp from near. */
	private fun castInSteps(nearest: List<Landing>, all: List<Landing>, ahead: Step, goal: TravelGoal?): WalkPath.Raw? {
		var best: WalkPath.Raw? = null
		var at = 0
		var seen = 0
		var enough = Int.MAX_VALUE
		while (!budget.isSpent && seen < enough) {
			pause()
			if (at == ground.steps.size) {
				if (ground.isWhole || best != null && ground.beyond + gear.price + nearest.first().cost >= best.cost) break
				ground.grow()
			}
			val step = ground.steps[at++]
			seen += step.size
			val few = step.size < FEW
			val from = if (few) step else thinned(step)
			// What turned out to be ground of the feet leads to no goal, whatever the field says.
			val close = nearest.filter { !ground.has(it.cell) }
			val near = NearLandings(all.filter { !ground.has(it.cell) })
			for (closely in listOf(true, false)) {
				val most = best?.cost ?: Double.POSITIVE_INFINITY
				val way = if (closely) cast(from, close, if (few) POINTS else 1, ahead, goal, most) { close } else cast(from, all, 1, ahead, goal, most, near::of)
				if (way != null && way.cost < most) best = way
			}
			// A shorter one farther away is worth about as much time again.
			if (best != null) enough = minOf(enough, 2 * seen)
		}
		return best
	}

	/** The cheapest way by one shot at [all] landings, of which those [onto] a cell are tried from there; none for [most] or more. */
	private inline fun cast(
		from: Places, all: List<Landing>, points: Int, ahead: Step, goal: TravelGoal?, most: Double = Double.POSITIVE_INFINITY, onto: (cell: Long) -> List<Landing>,
	): WalkPath.Raw? {
		val least = all.minOfOrNull { it.cost } ?: return null
		val shots = ArrayList<Shot>()
		var best = most
		var until = Int.MAX_VALUE
		for (index in 0 until from.size) {
			val cost = from.costs[index] + gear.price
			if (budget.isSpent || budget.spent > until || cost + least >= best) break
			pause()
			val cell = from.cells[index]
			var high = Double.NaN
			for (landing in onto(cell)) {
				if (cost + landing.cost >= best) break
				if (cost + landing.cost >= landing.best || isFar(cell, landing.target)) continue
				if (high.isNaN()) high = WalkCells.feetY(cells, cell)
				if (!sees(cell, high, landing, points)) continue
				val steady = shows(cell, high, landing.target)
				if (steady == HIDDEN || lava.harms(cell) || dead.contains(landing.cell) || banned.contains(WalkSearch.edgeKey(cell, landing.cell))) continue
				val extra = if (steady == SHAKY) SHAKY_COST else 0.0
				val whole = cost + landing.cost + extra
				if (whole >= landing.best) continue
				landing.best = whole
				shots += Shot(cell, landing, whole, extra)
				best = minOf(best, whole)
				// The first one is mostly about as good as any.
				if (until == Int.MAX_VALUE) until = budget.spent + AFTER_FIRST
			}
		}
		return taken(shots, ahead, goal)
	}

	/** The way over the cheapest of [shots] that leads on. */
	private fun taken(shots: List<Shot>, ahead: Step, goal: TravelGoal?): WalkPath.Raw? {
		for (shot in shots.sortedBy { it.cost }) {
			if (walks >= MOST_WALKS) return null
			val rest = onward(shot.landing.cell, ahead, goal) ?: continue
			val first = ground.pathTo(shot.from) ?: continue
			return joined(first, rest, shot.extra)
		}
		return null
	}

	// ── From one landing to the next ────────────────────────────────────

	/** The places that see one of [onto], which the [field] leads on from, while neither it nor the feet get to them: a warp there leads on by another. Those in range of the feet ([from]) first. */
	private fun shotsOnto(onto: List<Landing>, field: GoalField, from: Around): Long2ObjectOpenHashMap<Shot> {
		val shots = Long2ObjectOpenHashMap<Shot>()
		if (onto.isEmpty()) return shots
		val around = NearLandings(onto)
		val near = Around(LongArray(onto.size) { onto[it].cell })
		val tried = LongOpenHashSet()
		val done = LongOpenHashSet()
		for (inRange in listOf(true, false)) forEachPlace { cell ->
			if (budget.isSpent) return shots
			pause()
			if (from.reaches(cell) != inRange || !near.reaches(cell) || done.contains(coarse(cell, DONE_AROUND)) || ground.has(cell)) return@forEachPlace
			if (field.least(cell) < Double.POSITIVE_INFINITY && !dead.contains(cell) || !tried.add(coarse(cell, SPACED))) return@forEachPlace
			val high = WalkCells.feetY(cells, cell)
			val landing = around.of(cell).firstOrNull { !isFar(cell, it.target) && sees(cell, high, it, 1) && shows(cell, high, it.target) == STEADY }
			if (landing == null || lava.harms(cell) || banned.contains(WalkSearch.edgeKey(cell, landing.cell))) return@forEachPlace
			shots.put(cell, Shot(cell, landing, gear.price + landing.cost))
			done.add(coarse(cell, DONE_AROUND))
		}
		return shots
	}

	/** The way from the landing [from] over what is [ahead] to the [goal]; without one [from] is where it ends. */
	private fun onward(from: Long, ahead: Step, goal: TravelGoal?): WalkPath.Raw? {
		if (dead.contains(from)) return null
		val shots = ahead.shots
		if (shots == null) {
			if (goal == null) return WalkPath.Raw(longArrayOf(from), byteArrayOf(WalkCells.WALK.toByte()), 0.0, stepHeight)
			val search = search(from, goal)
			if (search.found) return search.partialPath()
			dead.add(from)
			if (search.status != WalkSearch.Status.RUNNING && !search.isCut) search.forEachSettled { cell, _ -> dead.add(cell) }
			return null
		}
		while (!shots.isEmpty() && walks < MOST_WALKS) {
			val search = search(from, TravelGoal.AnyOf(LongOpenHashSet(shots.keys)))
			if (!search.found) return null
			val way = search.partialPath() ?: return null
			val shot = shots.get(way.cells.last()) ?: return null
			onward(shot.landing.cell, checkNotNull(ahead.next), goal)?.let { return joined(way, it) }
			shots.values.removeIf { dead.contains(it.landing.cell) || it === shot }
		}
		return null
	}

	private fun search(from: Long, to: TravelGoal): WalkSearch = walk(from, to, true).also {
		run(it) { search -> search.settled >= MOST_ONWARD }
		walks++
		budget.spend(it.settled * CELL_RAYS)
	}

	private val stepHeight: Double by lazy(LazyThreadSafetyMode.NONE) { ground.pathTo(start)?.stepHeight ?: WalkCells.STEP_HEIGHT }

	/** The way [first], a warp from its last cell onto the first one of [rest], and that. */
	private fun joined(first: WalkPath.Raw, rest: WalkPath.Raw, extra: Double = 0.0): WalkPath.Raw {
		val kinds = rest.kinds.clone().also { it[0] = WalkWarp.WARP.toByte() }
		return WalkPath.Raw(first.cells + rest.cells, first.kinds + kinds, first.cost + gear.price + extra + rest.cost, first.stepHeight)
	}

	// ── Places ──────────────────────────────────────────────────────────

	/** Every dry place on the map. */
	private inline fun forEachPlace(visit: (cell: Long) -> Unit) {
		for (index in 0 until map.size) {
			val chunk = map.chunk(index) ?: continue
			for (stand in 0 until chunk.size) {
				if (chunk.has(stand, ChunkStands.WET)) continue
				val column = chunk.column(stand)
				visit(BlockPos.asLong((chunk.chunkX shl 4) + (column and 15), chunk.y(stand), (chunk.chunkZ shl 4) + (column shr 4)))
			}
		}
	}

	/** The places a [field] knows the way on from and [counts], to be taken from the nearest on. */
	private inner class Landings(field: GoalField, counts: (cell: Long) -> Boolean) {
		private val places: Places
		private val taken = LongOpenHashSet()
		private val spaced = LongOpenHashSet()
		private val rims = LongOpenHashSet()
		private var at = 0
		private var spacing = 0

		init {
			val found = LongArrayList()
			val costs = DoubleArrayList()
			forEachPlace { cell ->
				val cost = field.least(cell)
				if (cost < Double.POSITIVE_INFINITY && counts(cell)) {
					found.add(cell)
					costs.add(cost)
				}
			}
			places = sorted(found, costs)
		}

		/** The next [most] that a warp may land on: in a cube of [spacing] blocks the cheapest, and the cheapest at an edge, as from afar mostly only the side of a block shows. */
		fun next(most: Int, spacing: Int): List<Landing> {
			if (spacing != this.spacing) at = 0
			this.spacing = spacing
			val landings = ArrayList<Landing>()
			while (at < places.size && landings.size < most) {
				val cell = places.cells[at]
				val cost = places.costs[at++]
				val cube = coarse(cell, spacing)
				if (taken.contains(cell) || dead.contains(cell) || spacing > 1 && spaced.contains(cube) && rims.contains(cube)) continue
				val target = EtherwarpHops.floorTarget(cells, cell)
				if (target == EtherwarpRays.NONE || !WalkCells.standable(cells, cell) || skip(target)) continue
				val sides = openSides(target)
				if (spacing > 1 && !(if (sides == TOP_ONLY) spaced else rims).add(cube)) continue
				taken.add(cell)
				landings += Landing(cell, target, cost, sides)
			}
			return landings
		}
	}

	/**
	 * Which of [landings], the cheapest first, are worth a ray from a place: the few nearest to it, as of a wide ledge mostly only the rim towards
	 * it shows, and the few cheapest. The same for a cube of [CUBE] blocks.
	 */
	private inner class NearLandings(private val landings: List<Landing>) {
		private val known = Long2ObjectOpenHashMap<List<Landing>>()

		fun of(cell: Long): List<Landing> = known.computeIfAbsent(coarse(cell, CUBE)) { cube ->
			val x = BlockPos.getX(cube) * CUBE + CUBE / 2
			val y = BlockPos.getY(cube) * CUBE + CUBE / 2
			val z = BlockPos.getZ(cube) * CUBE + CUBE / 2
			fun far(landing: Landing): Int = (BlockPos.getX(landing.cell) - x).let { it * it } + (BlockPos.getY(landing.cell) - y).let { it * it } + (BlockPos.getZ(landing.cell) - z).let { it * it }
			val within = landings.filter { far(it) <= (gear.range + CUBE).let { most -> most * most } }
			(within.sortedBy(::far).take(NEAR_ONES) + within.take(CHEAP_ONES)).distinct().sortedBy { it.cost }
		}
	}

	private fun sorted(found: LongArrayList, costs: DoubleArrayList): Places {
		val order = LongArray(found.size) { ((costs.getDouble(it) * COST_STEPS).toLong() shl Int.SIZE_BITS) or it.toLong() }
		order.sort()
		return Places(LongArray(order.size) { found.getLong(order[it].toInt()) }, DoubleArray(order.size) { costs.getDouble(order[it].toInt()) })
	}

	/** Of [places] the cheapest in every cube of [SPACED] blocks. */
	private fun thinned(places: Places): Places {
		val seen = LongOpenHashSet()
		val kept = places.cells.indices.filter { seen.add(coarse(places.cells[it], SPACED)) }
		return Places(LongArray(kept.size) { places.cells[kept[it]] }, DoubleArray(kept.size) { places.costs[kept[it]] })
	}

	private fun coarse(cell: Long, size: Int): Long =
		BlockPos.asLong(Math.floorDiv(BlockPos.getX(cell), size), Math.floorDiv(BlockPos.getY(cell), size), Math.floorDiv(BlockPos.getZ(cell), size))

	/** Tells quickly what is out of the range of all [places]. */
	private inner class Around(places: LongArray) {
		private val cubes = LongOpenHashSet().also { cubes -> places.forEach { cubes.add(coarse(it, CUBE)) } }.toLongArray()
		private val known = Long2BooleanOpenHashMap()

		fun reaches(cell: Long): Boolean = known.computeIfAbsent(coarse(cell, CUBE)) { cube -> cubes.any { isNear(it, cube) } }

		private fun isNear(a: Long, b: Long): Boolean {
			val dx = apart(BlockPos.getX(a), BlockPos.getX(b))
			val dy = apart(BlockPos.getY(a), BlockPos.getY(b))
			val dz = apart(BlockPos.getZ(a), BlockPos.getZ(b))
			return dx * dx + dy * dy + dz * dz <= gear.range * gear.range
		}

		private fun apart(a: Int, b: Int): Int = maxOf(0, abs(a - b) - 1) * CUBE
	}

	// ── Rays ────────────────────────────────────────────────────────────

	private fun count(rays: Int) {
		budget.spend(rays)
		looked += rays
	}

	/** The middle of the block is farther from the eye over [cell] than a warp goes. */
	private fun isFar(cell: Long, target: Long): Boolean {
		val dx = BlockPos.getX(target) - BlockPos.getX(cell)
		val dy = BlockPos.getY(target) - BlockPos.getY(cell) - 1
		val dz = BlockPos.getZ(target) - BlockPos.getZ(cell)
		return dx * dx + dy * dy + dz * dz > (gear.range - 1.0) * (gear.range - 1.0)
	}

	/** Bits of the sides a ray gets to: the top of a landing is always free. */
	private fun openSides(target: Long): Int = SIDES.indices.fold(0) { sides, side ->
		val (dx, dy, dz) = SIDES[side]
		val beside = cells.flags(BlockPos.getX(target) + dx, BlockPos.getY(target) + dy, BlockPos.getZ(target) + dz)
		if (dy > 0 || beside and WarpBlocks.ETHER_PASS != 0) sides or (1 shl side) else sides
	}

	private fun eyeX(cell: Long): Double = if (cell == start && feet != null) feet[0] else BlockPos.getX(cell) + 0.5

	private fun eyeZ(cell: Long): Double = if (cell == start && feet != null) feet[1] else BlockPos.getZ(cell) + 0.5

	/** One of the first so many [points] of a side of [landing] is in plain sight of the sneaking eye over [cell], where the feet stand at the height [high]. */
	private fun sees(cell: Long, high: Double, landing: Landing, points: Int): Boolean {
		val eyeX = eyeX(cell)
		val eyeY = high + EtherwarpRays.SNEAK_EYE_HEIGHT
		val eyeZ = eyeZ(cell)
		val x = BlockPos.getX(landing.target) - eyeX
		val y = BlockPos.getY(landing.target) - eyeY
		val z = BlockPos.getZ(landing.target) - eyeZ
		for (side in SIDES.indices) {
			if (landing.sides and (1 shl side) == 0) continue
			val (dx, dy, dz) = SIDES[side]
			// Only one turned to the eye.
			if ((x + 0.5 + dx * 0.5) * dx + (y + 0.5 + dy * 0.5) * dy + (z + 0.5 + dz * 0.5) * dz >= 0.0) continue
			if (side == TOP && EtherwarpRays.grazes(cells, eyeX, eyeY, eyeZ, landing.target)) return false
			for (point in 0 until points) {
				val a = POINTS_ACROSS[point]
				val b = POINTS_ALONG[point]
				count(1)
				val px = if (dx != 0) INSIDE + dx * INSIDE_FACE else a
				val py = if (dy != 0) INSIDE + dy * INSIDE_FACE else b
				val pz = if (dz != 0) INSIDE + dz * INSIDE_FACE else if (dx != 0) a else b
				if (EtherwarpRays.sees(rays, eyeX, eyeY, eyeZ, x + px, y + py, z + pz, landing.target, gear.range)) return true
			}
		}
		return false
	}

	/** Feet that came to rest in [cell], at the height [high], have a robust aim on [target]: [STEADY] also a little beside its middle, or as they stand there already. */
	private fun shows(cell: Long, high: Double, target: Long): Int {
		val stand = cell == start && feet != null
		for (index in ASIDE_X.indices) {
			if (stand && index > 0) break
			count(AIM_RAYS)
			if (!EtherwarpHops.shows(rays, eyeX(cell) + ASIDE_X[index], high + EtherwarpRays.SNEAK_EYE_HEIGHT, eyeZ(cell) + ASIDE_Z[index], target, gear.range, rotation, look)) return if (index == 0) HIDDEN else SHAKY
		}
		return STEADY
	}

	companion object {
		/** Rays of all looks so far. */
		@Volatile
		var looked = 0L
			private set

		/** What a look takes at most, about three seconds of the planner: the feet stand meanwhile. */
		private const val WORK = 600_000
		private const val MILLIS = 3_000L
		/** So much of it is for the way to the goal. */
		private const val TO_SHARE = 0.75
		/** Of what is left of that the look for one warp to where the goal can be walked to from takes this much, that for one to where it takes a leap, and that for where another warp may begin. */
		private const val FOOT_SHARE = 0.5
		private const val LEAPS_SHARE = 0.25
		private const val LAUNCHES_SHARE = 0.4
		private const val LAST_SHARE = 0.75
		/** So many more once a way was found, for a shorter one. */
		private const val AFTER_FIRST = 20_000
		/** What a cell of a search takes, in rays, and how many places of a field take as long as one. */
		private const val CELL_RAYS = 2
		private const val PLACES_PER_RAY = 6
		/** Searches from a landing to the goal, and cells one of them may look at. */
		private const val MOST_WALKS = 12
		private const val MOST_ONWARD = 5_000

		/** The ground is looked at in steps of so many cells. */
		private const val STEP_CELLS = 4_000
		/** Fewer places of a step are all looked at, and closely. */
		private const val FEW = 200
		/** Landings right at the goal; those looked at farther away, and how many of them from one place; at a time of what is left. */
		private const val NEAREST = 24
		private const val MOST_LANDINGS = 4_000
		private const val NEAR_ONES = 12
		private const val CHEAP_ONES = 6
		private const val MOST_AT_ONCE = 64
		/** Of the rest one in a cube of so many blocks is looked at. */
		private const val SPACED = 3
		/** And one place that sees a landing does for so many blocks around. */
		private const val DONE_AROUND = 6
		private const val CUBE = 16
		private const val COST_STEPS = 16.0

		private const val HIDDEN = 0
		private const val SHAKY = 1
		private const val STEADY = 2
		/** Blocks of way worth walking for an aim that does not hang on where in their cell the feet come to rest. */
		private const val SHAKY_COST = 24.0
		private val ASIDE_X = doubleArrayOf(0.0, 0.25, -0.25, 0.25, -0.25)
		private val ASIDE_Z = doubleArrayOf(0.0, 0.25, 0.25, -0.25, -0.25)
		/** What a robust aim takes, in rays. */
		private const val AIM_RAYS = 12

		private const val TOP = 0
		private const val TOP_ONLY = 1 shl TOP
		private val SIDES = arrayOf(intArrayOf(0, 1, 0), intArrayOf(-1, 0, 0), intArrayOf(1, 0, 0), intArrayOf(0, 0, -1), intArrayOf(0, 0, 1), intArrayOf(0, -1, 0))
		/** Just inside a side: the ray ends in the block and not in the one before it. */
		private const val INSIDE = 0.5
		private const val INSIDE_FACE = 0.499
		/** Points of a side, its middle first. */
		private val POINTS_ACROSS = doubleArrayOf(0.5, 0.2, 0.8, 0.2, 0.8)
		private val POINTS_ALONG = doubleArrayOf(0.5, 0.8, 0.8, 0.2, 0.2)
		private const val POINTS = 5
	}
}

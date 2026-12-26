package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.Transmission
import de.xclipsen.ircbridge.automation.travel.TravelRays
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Rules an escape landing must meet: feet [minDistance]..[maxDistance] blocks horizontally from the shulker centre,
 * standing at most [maxRise] cells above the shulker cell floor, and (when [needsSight]) the shulker centre in sight
 * from the landing or from the good stand walked to after it.
 */
internal class HideonleafEscapeBand(
	val name: String,
	val minDistance: Double,
	private val baseMaxDistance: Double,
	val maxRise: Int,
	val needsSight: Boolean,
	/** The landing only qualifies with a short walk ([HideonleafEscape.walkPath]) to a good fight stand. */
	val walkOut: Boolean = false,
	/** Deepest standing cell below the shulker cell floor, and the longest fall after a transmission landing. */
	val maxDrop: Int = 6,
	val maxFall: Int = 3,
	/** A near band: its farthest landing grows with Click Distance, at least [HideonleafMacroOptions.clickDistance] + 0.5. */
	private val growsWithFight: Boolean = false,
	/**
	 * Out of a walled-in shell ([HideonleafEscape.EXIT]): the landing need only leave the shell's column, and the walk
	 * from it goes to the stand [HideonleafEscape.shellWalk] would pick (none qualifies without one).
	 */
	val shellExit: Boolean = false,
) {
	val maxDistance: Double
		get() = if (growsWithFight) maxOf(baseMaxDistance, HideonleafMacroOptions.clickDistance + 0.5) else baseMaxDistance
}

/** kind is AOTV or ETHER; target is the etherwarp target block for ETHER, else EtherwarpRays.NONE. Landing = predicted feet position. */
internal class HideonleafEscapeAim(
	val kind: HideonleafStepKind,
	val yaw: Float,
	val pitch: Float,
	val landingX: Double,
	val landingY: Double,
	val landingZ: Double,
	val target: Long,
	val band: HideonleafEscapeBand,
	/** Cells (BlockPos longs, feet cells) to walk through after landing, the fight spot last ([HideonleafEscape.WALK], [HideonleafEscape.EXIT] and flawed landings). */
	val walkPath: LongArray? = null,
	/** An etherwarp line along a block edge, a coin toss: only taken when no other escape was found ([EtherwarpRays.aimAt]). */
	val touching: Boolean = false,
)

/** Outcome of one [HideonleafEscape.find]: the aim (or null), a debug summary and whether a time budget cut it short. */
internal class HideonleafEscapeResult(val aim: HideonleafEscapeAim?, val stats: String, val budgetHit: Boolean, val micros: Long)

/**
 * Time budgets of one [HideonleafEscape.find]: the transmission grid, the whole search, and the extension the walk and
 * low bands may use. The search runs on the escape worker thread ([HideonleafEscapeWorker]), never on the client tick.
 */
internal class HideonleafEscapeBudget(val gridNanos: Long, val totalNanos: Long, val walkNanos: Long) {
	companion object {
		/** The bot waits for this result on the shell top: complete in one go, yet well within a tick or two. */
		val BACKGROUND = HideonleafEscapeBudget(20_000_000L, 30_000_000L, 40_000_000L)
		/** `/xclipsen dev hideonleaf escapes precompute`: nobody waits, so the grid and bands may run longer. */
		val PRECOMPUTE = HideonleafEscapeBudget(50_000_000L, 80_000_000L, 100_000_000L)
	}
}

/**
 * A remembered (or freshly delivered) escape re-checked from the live feet: the aim to use (rotation possibly nudged a
 * little, landing predicted from these feet), its [score] (lower is better), the number of ±2° neighbours that still
 * qualify, whether the landing cell [moved] from the remembered one and the rotation nudge in degrees.
 */
internal class HideonleafEscapeCheck(val aim: HideonleafEscapeAim, val score: Double, val robust: Int, val moved: Boolean, val nudge: Float)

/**
 * Escape teleport out of a Hideonleaf's cell, tried band by band until one works, then a short walk to a good fight
 * stand (la, 2026-12-08: "teleport away from the shulker, up or down does not matter, then walk to a good spot"). The
 * landing only has to be safe (ground, no fall, at least [MIN_LANDING_DISTANCE] out, never the feet's own column); a
 * good stand ([goodStand]: at least Click Distance, default 3, dry ground of any kind at any height, no drop or snag
 * beside it, not a shaft, the shulker in sight) is taken at the landing itself or a few cells' walk away ([walkPath]),
 * and only when neither exists does a landing count with its flaws. Bands, in order (all take any height up to
 * [MAX_RISE] above and their drop limit below):
 * 1. [STRICT], [WIDE]: near (up to [NEAR_MAX_DISTANCE], 4 blocks; more with a Click Distance beyond 3.5), the shulker
 *    in sight from the landing or the walked stand; instant transmission, then etherwarp ([ETHER_WIDE]);
 * 2. [ANY]: near, no line of sight needed (instant transmission);
 * 3. [WALK]: a landing (1.5–3.3 blocks) only with a walk to a good stand;
 * 4. [FAR] and [ETHER_FAR]: 3.2–10 blocks by instant transmission (no line of sight needed) or 3.3–9 by etherwarp;
 * 5. [LOW]: 3–10 blocks and up to 12 below the shulker floor (a transmission may fall up to 10), for a small ledge or
 *    platform with nothing in reach at its own height;
 * 6. [CLOSE]: 2–3.3 blocks, line of sight (kept for remembered escapes);
 * 7. [EXIT]: out of a walled-in shell (a 1×1 shaft whose only opening is a corridor at the shell top, [-596,112,-39]):
 *    a short transmission into a neighbouring column (from [EXIT_MIN_DISTANCE]), then the walk on to a stand;
 * 8. an etherwarp whose line runs along a block edge ([HideonleafEscapeAim.touching]), which Hypixel carries out about
 *    every other time. Only when nothing at all qualifies is there no escape.
 *
 * The instant-transmission grid (32 yaws × 14 pitches, the yaws next to the current look first) is predicted once per
 * search and scored per band: a good stand by its distance to [IDEAL_DISTANCE], a walked one by its walk, a flawed one
 * by [BAD_STAND_COST], distance, closeness below Click Distance, cliff edges, sight and walls; plus fall and rotation
 * from the current look.
 * Landings in water or beside a void gap never qualify. The best few are checked for robustness: a ±2° yaw or pitch
 * neighbour without a landing, or one that would not settle within a few blocks above the shulker floor's drop limit
 * (a fall), rejects the aim outright, and so does an aim (or neighbour) whose teleport would fall if it went one step
 * past a ledge edge (Hypixel does not always stop on the close floor, see [Transmission]); neighbours that merely leave the band pay per failing neighbour, so a tiny aim
 * error cannot turn the escape into a full-range teleport. [find] runs on the escape worker thread against a block
 * snapshot under one [HideonleafEscapeBudget]: the grid stops after its grid budget (a fixed order keeps repeated
 * searches from the same spot consistent) and everything after it (band scoring, robustness checks, etherwarp scans and
 * aims) stops at the total budget; whatever was found until then is used, but only a strict candidate may go without
 * its robustness check. [revalidate] re-checks a remembered escape cheaply on the client thread.
 */
internal object HideonleafEscape {
	/**
	 * Nearest landing (horizontally from the shulker) any band accepts, and the distance from which the bot counts an
	 * escape as landed at all (closer is "still at the shell" and retried). Both must agree: a diagonal neighbour of the
	 * shulker cell (1.41) was picked and reached, then taken for a failed escape, and the retries aimed at the bot's own
	 * feet ("There are blocks in the way!", no teleport, hit at the shell).
	 */
	const val MIN_LANDING_DISTANCE = 1.5

	val STRICT = HideonleafEscapeBand("strict", NEAR_MIN_DISTANCE, NEAR_MAX_DISTANCE, MAX_RISE, true, growsWithFight = true)
	val WIDE = HideonleafEscapeBand("wide", NEAR_MIN_DISTANCE, NEAR_MAX_DISTANCE, MAX_RISE, true, growsWithFight = true)
	val ETHER_WIDE = HideonleafEscapeBand("ether-wide", NEAR_MIN_DISTANCE, NEAR_MAX_DISTANCE, MAX_RISE, true, growsWithFight = true)
	val ANY = HideonleafEscapeBand("any", NEAR_MIN_DISTANCE, NEAR_MAX_DISTANCE, MAX_RISE, false, growsWithFight = true)
	val WALK = HideonleafEscapeBand("walk", MIN_LANDING_DISTANCE, 3.3, MAX_RISE, false, walkOut = true)
	/** Fallback when nothing near qualifies: the former wide bands; the fight walks in from there. */
	val FAR = HideonleafEscapeBand("far", 3.2, 10.0, MAX_RISE, false)
	val ETHER_FAR = HideonleafEscapeBand("ether-far", 3.3, 9.0, MAX_RISE, true)
	/** Far below (a small ledge or platform with nothing else around): the user fights from lower ground just as well. */
	val LOW = HideonleafEscapeBand("low", 3.0, 10.0, MAX_RISE, false, maxDrop = LOW_MAX_DROP, maxFall = LOW_MAX_FALL)
	/**
	 * Last resort before fighting on the shell: a close landing in sight, when no band above qualifies and no walk
	 * reaches the fight distance. Standing on the open shell the player is pushed, pinned and hit at point blank.
	 */
	val CLOSE = HideonleafEscapeBand("close", CLOSE_MIN_DISTANCE, 3.3, MAX_RISE, true)
	/**
	 * Out of a walled-in shell, when nothing else qualifies (la, 2026-12-19: "einfach AOTV gegen die Wand und dann ein
	 * bisschen rauslaufen"). Hypixel pins the player on the closed shell top while the client sinks into the open shell
	 * and bounces there, never standing, so the walk off it stalls at the corridor's edge a block up. The transmission
	 * goes from the server's position on the shell top, level with the corridor: it lands in the corridor beside the
	 * shell, and the fight walks on from there ([shellWalk]'s stand).
	 */
	val EXIT = HideonleafEscapeBand("exit", EXIT_MIN_DISTANCE, 3.3, MAX_RISE, false, shellExit = true)

	/** All bands, in the order [find] tries them; the index ranks remembered escapes too. */
	val BANDS: List<HideonleafEscapeBand> = listOf(STRICT, WIDE, ETHER_WIDE, ANY, WALK, FAR, ETHER_FAR, LOW, CLOSE, EXIT)

	fun bandByName(name: String?): HideonleafEscapeBand? = BANDS.firstOrNull { it.name == name }

	/**
	 * The transmission landing lies in the feet's own column: no teleport at all (Hypixel answers "There are blocks in
	 * the way!"), so it is never an escape, whatever its distance from the shulker.
	 */
	fun landsAtFeet(landing: DoubleArray, feetX: Double, feetZ: Double): Boolean =
		floor(landing[0]).toInt() == floor(feetX).toInt() && floor(landing[2]).toInt() == floor(feetZ).toInt()

	/**
	 * Debug notes of one search: why landings were rejected (see [REJECT_NAMES], summarised in the result's stats when
	 * nothing qualifies) and distinct close landings whose walk out failed. One per search, so searches on different
	 * threads never share them; client-thread checks pass none.
	 */
	private class Notes {
		val rejects = IntArray(R_COUNT)
		val walkFails = LinkedHashMap<Long, String>()
		/** [cachedWalk] results per standing cell (null: no walk reaches a good stand). */
		val walks = HashMap<Long, LongArray?>()
		/** [exitWalk] results per standing cell (null: no walk reaches a stand). */
		val exitWalks = HashMap<Long, LongArray?>()
	}

	private fun reject(notes: Notes?, reason: Int): Double {
		if (notes != null) notes.rejects[reason]++
		return Double.NaN
	}

	/**
	 * The transmission grid of the last search. A search from the same spot within [GRID_CACHE_NANOS] continues it
	 * instead of predicting from scratch, so a search cut short by its budget does not leave the later directions
	 * unchecked on every retry. Only touched inside the synchronized [find] (the escape worker thread).
	 */
	private var gridCache: GridCache? = null

	private class GridCache(
		val key: DoubleArray,
		val doneSteps: Set<String>,
		val landing: Array<DoubleArray?>,
		val computed: BooleanArray,
		val createdNanos: Long,
	)

	@Synchronized
	fun find(
		cells: WarpCells,
		feetX: Double,
		feetY: Double,
		feetZ: Double,
		eyeHeight: Double,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		aotvRange: Double,
		etherRange: Double,
		blocked: LongOpenHashSet,
		lookYaw: Float = Float.NaN,
		lookPitch: Float = Float.NaN,
		allowEther: Boolean = true,
		budget: HideonleafEscapeBudget = HideonleafEscapeBudget.BACKGROUND,
	): HideonleafEscapeResult {
		val started = System.nanoTime()
		val notes = Notes()
		val rejects = notes.rejects
		val walkFails = notes.walkFails
		val search = Search(
			CachedCells(cells), feetX, feetY, feetZ, eyeHeight, shulkerX, shulkerY, shulkerZ, aotvRange, blocked, lookYaw, lookPitch,
			started + budget.totalNanos, notes,
		)
		search.resumeGrid(gridCache, started)
		search.predictGrid(started + budget.gridNanos)
		val walkDeadline = started + budget.walkNanos
		val inShell = inShellColumn(feetX, feetZ, shulkerX, shulkerZ)
		// Band order; the walk band reuses the predicted grid and a small etherwarp scan and gets its own short budget
		// extension, so a search whose wide bands used up the budget (a cold cache) still finds a close landing to walk from.
		val steps: List<Pair<String, () -> HideonleafEscapeAim?>> = listOf(
			"aotv-strict" to { search.aotv(STRICT) },
			"ether-strict" to { if (allowEther) search.ether(STRICT, etherRange) else null },
			"aotv-wide" to { search.aotv(WIDE) },
			"ether-wide" to { if (allowEther) search.ether(ETHER_WIDE, etherRange) else null },
			"aotv-any" to { search.aotv(ANY) },
			"aotv-walk" to { search.extend(walkDeadline).aotv(WALK) },
			"ether-any" to { if (allowEther) search.ether(ANY, etherRange) else null },
			"ether-walk" to { if (allowEther) search.extend(walkDeadline).ether(WALK, etherRange) else null },
			"aotv-low" to { search.extend(walkDeadline).aotv(LOW) },
			"ether-low" to { if (allowEther) search.extend(walkDeadline).ether(LOW, etherRange) else null },
			"aotv-close" to { search.extend(walkDeadline).aotv(CLOSE) },
			"ether-close" to { if (allowEther) search.extend(walkDeadline).ether(CLOSE, etherRange) else null },
			EXIT_STEP to { if (inShell) search.extend(walkDeadline).aotv(EXIT) else null },
			TOUCHING_STEP to { if (allowEther) search.extend(walkDeadline).touchingEther(etherRange) else null },
		)
		var aim: HideonleafEscapeAim? = null
		for ((name, step) in steps) {
			// A step that already ran to the end without a result from this very spot is skipped, so repeated searches
			// under a tight budget get further down the list each time.
			if (name in search.doneSteps) continue
			// The exit and then an etherwarp along an edge are the last resorts: only once every step before them ran to its
			// end from this spot without a landing, never in place of a band the budget cut short (a later search gets there).
			if ((name == EXIT_STEP || name == TOUCHING_STEP) && steps.takeWhile { it.first != name }.any { it.first !in search.doneSteps }) break
			aim = step()
			if (aim != null) break
			val aotvStep = name.startsWith("aotv")
			if (!search.budgetHit && (!aotvStep || search.gridComplete)) search.doneSteps += name
		}
		gridCache = search.gridSnapshot(started)
		val budgetHit = search.budgetHit || search.gridCount < YAW_ORDER.size * PITCHES.size
		val micros = (System.nanoTime() - started) / 1000
		val stats = "$micros us grid=${search.gridCount}/${YAW_ORDER.size * PITCHES.size}" +
			(if (search.budgetHit) " budget hit" else "") +
			if (aim == null) " rejects: " + REJECT_NAMES.indices.filter { rejects[it] > 0 }.joinToString(" ") { "${REJECT_NAMES[it]}=${rejects[it]}" } +
				(if (walkFails.isEmpty()) "" else " walkFails: " + walkFails.keys.joinToString(" ") { HideonleafDebug.cell(it) })
			else ""
		return HideonleafEscapeResult(aim, stats, budgetHit, micros)
	}

	/** Feet in the shell's own column (on its closed top or sunk into it): the only place an [EXIT] is cast from. */
	private fun inShellColumn(feetX: Double, feetZ: Double, shulkerX: Double, shulkerZ: Double): Boolean =
		floor(feetX).toInt() == floor(shulkerX).toInt() && floor(feetZ).toInt() == floor(shulkerZ).toInt()

	/** Whether a predicted landing (feet position right after the teleport) qualifies in [band]. */
	fun qualifies(
		cells: WarpCells,
		landing: DoubleArray,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		band: HideonleafEscapeBand,
		blocked: LongOpenHashSet,
	): Boolean = !landingScore(cells, landing[0], landing[1], landing[2], shulkerX, shulkerY, shulkerZ, band, blocked, null).isNaN()

	/** Shulker cell floor. Hypixel Hideonleafs are tiny, so the box centre sits only a little above the floor; an open full-size shell rises to +0.75. */
	private fun floorY(shulkerY: Double): Int = floor(shulkerY - SHELL_CENTER_MARGIN).toInt()

	/** Landing score in [band] (lower is better), or NaN when the landing does not qualify. */
	private fun landingScore(
		cells: WarpCells,
		x: Double,
		y: Double,
		z: Double,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		band: HideonleafEscapeBand,
		blocked: LongOpenHashSet,
		notes: Notes?,
	): Double {
		val dx = x - shulkerX
		val dz = z - shulkerZ
		val horizontal = sqrt(dx * dx + dz * dz)
		if (horizontal < band.minDistance) return reject(notes, R_NEAR)
		if (horizontal > band.maxDistance) return reject(notes, R_FAR)
		val bx = floor(x).toInt()
		val by = floor(y + 1.0E-6).toInt()
		val bz = floor(z).toInt()
		val standY = HideonleafStands.settle(cells, bx, by, bz, band.maxFall) ?: return reject(notes, R_NO_SETTLE)
		val floorY = floorY(shulkerY)
		val rise = standY - floorY
		if (rise > band.maxRise) return reject(notes, R_HIGH)
		if (rise < -band.maxDrop) return reject(notes, R_LOW)
		for (cy in standY..by + 1) {
			if (blocked.contains(BlockPos.asLong(bx, cy, bz))) return reject(notes, R_BLOCKED)
		}
		// A wet landing makes the player swim (the fight then runs underwater); a void gap beside it can swallow the
		// player on a small landing error. Deep cliff edges only pay, so they win only when nothing else qualifies.
		if (!TravelRays.isDry(cells, bx, standY, bz)) return reject(notes, R_WET)
		// Sugar cane or tall grass at the feet or head catches every left click (it hits the plant).
		if (TravelRays.isSnagged(cells, bx, standY, bz)) return reject(notes, R_SNAG)
		val edges = TravelRays.edgeColumns(cells, bx, standY, bz, EDGE_DEPTH, VOID_DEPTH)
		if (edges == TravelRays.VOID_EDGE) return reject(notes, R_VOID_EDGE)
		if (band.shellExit) {
			// Out of the shell's column, a dry stand, and a walk on to a stand that sees the shulker: nothing else counts.
			if (floor(shulkerX).toInt() == bx && floor(shulkerZ).toInt() == bz) return reject(notes, R_NEAR)
			val exit = cachedExitWalk(cells, bx, standY, bz, shulkerX, shulkerY, shulkerZ, blocked, notes) ?: return reject(notes, R_NO_WALK)
			return EXIT_BASE_COST + pathLength(bx, bz, exit) * SHELL_WALK_STEP_COST + (by - standY) * FALL_COST + edges * EDGE_COST
		}
		val eyeY = TravelRays.feetY(cells, bx, standY, bz) + EtherwarpRays.STAND_EYE_HEIGHT
		val sight = TravelRays.lineOfSight(cells, x, eyeY, z, shulkerX, shulkerY, shulkerZ)
		// The landing only has to be safe: a good fight stand right there wins, else one a short walk away, else the
		// landing itself pays for every flaw (the fight then steps back from it or fights there).
		val good = sight && goodStand(cells, bx, standY, bz, shulkerX, shulkerY, shulkerZ)
		val walk = if (good) null else cachedWalk(cells, bx, standY, bz, shulkerX, shulkerY, shulkerZ, blocked, notes)
		if (band.walkOut && walk == null) {
			val key = BlockPos.asLong(bx, standY, bz)
			if (notes != null && notes.walkFails.size < MAX_WALK_FAIL_NOTES && key !in notes.walkFails) notes.walkFails[key] = ""
			return reject(notes, R_NO_WALK)
		}
		if (band.needsSight && !sight && walk == null) return reject(notes, R_NO_SIGHT)
		val fall = (by - standY) * FALL_COST
		val far = if (horizontal > CLOSE_MAX_DISTANCE) (horizontal - CLOSE_MAX_DISTANCE) * FAR_COST else 0.0
		if (good) return abs(horizontal - IDEAL_DISTANCE) + far + fall
		if (walk != null) {
			val length = pathLength(bx, bz, walk) + (standY - BlockPos.getY(walk[walk.size - 1])) * WALK_STEP_DOWN_COST
			return WALK_BASE_COST + length * WALK_COST + fall
		}
		// Click Distance is a minimum: a closer stand makes the fight step back first (and a ledge may stop it there).
		val under = if (horizontal < IDEAL_DISTANCE) (IDEAL_DISTANCE - horizontal) * UNDER_COST else 0.0
		val shaft = (closedSides(cells, bx, standY, bz) - MAX_CLOSED_SIDES).coerceAtLeast(0) * SHAFT_COST
		return BAD_STAND_COST + abs(horizontal - IDEAL_DISTANCE) + far + under + fall + edges * EDGE_COST +
			(if (sight) 0.0 else NO_SIGHT_COST) + shaft
	}

	/**
	 * A good fight stand for feet cell ([x], [y], [z]): [WALK_GOAL_MIN]..[WALK_GOAL_MAX] from the shulker (Click
	 * Distance is a minimum), dry ground of any kind (leaves too) at any height, no plant at the feet or head that
	 * catches the left clicks, no drop deeper than [WALK_EDGE_DEPTH] beside it, not walled in on more than
	 * [MAX_CLOSED_SIDES] sides (a 1×1 shaft or a dead end), and the standing eye sees the shulker.
	 */
	private fun goodStand(cells: WarpCells, x: Int, y: Int, z: Int, shulkerX: Double, shulkerY: Double, shulkerZ: Double): Boolean {
		val dx = x + 0.5 - shulkerX
		val dz = z + 0.5 - shulkerZ
		val distance = sqrt(dx * dx + dz * dz)
		if (distance !in WALK_GOAL_MIN..WALK_GOAL_MAX) return false
		if (!walkable(cells, x, y, z) || TravelRays.isSnagged(cells, x, y, z)) return false
		if (TravelRays.edgeColumns(cells, x, y, z, WALK_EDGE_DEPTH, VOID_DEPTH) != 0) return false
		if (closedSides(cells, x, y, z) > MAX_CLOSED_SIDES) return false
		val eyeY = TravelRays.feetY(cells, x, y, z) + EtherwarpRays.STAND_EYE_HEIGHT
		return TravelRays.lineOfSight(cells, x + 0.5, eyeY, z + 0.5, shulkerX, shulkerY, shulkerZ)
	}

	/** The four sides of feet cell ([x], [y], [z]) a body cannot pass through at feet or head height. */
	private fun closedSides(cells: WarpCells, x: Int, y: Int, z: Int): Int {
		var closed = 0
		if (!passable(cells, x + 1, y, z)) closed++
		if (!passable(cells, x - 1, y, z)) closed++
		if (!passable(cells, x, y, z + 1)) closed++
		if (!passable(cells, x, y, z - 1)) closed++
		return closed
	}

	/** [walkPath] memoised per standing cell for one search ([Notes]); the grid has many landings in the same few cells. */
	private fun cachedWalk(
		cells: WarpCells,
		x: Int,
		y: Int,
		z: Int,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		blocked: LongOpenHashSet,
		notes: Notes?,
	): LongArray? {
		val key = BlockPos.asLong(x, y, z)
		if (notes != null && notes.walks.containsKey(key)) return notes.walks[key]
		val path = walkPath(cells, x, y, z, shulkerX, shulkerY, shulkerZ, blocked)
		notes?.walks?.put(key, path)
		return path
	}

	/** [exitWalk] memoised per standing cell for one search ([Notes]). */
	private fun cachedExitWalk(
		cells: WarpCells,
		x: Int,
		y: Int,
		z: Int,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		blocked: LongOpenHashSet,
		notes: Notes?,
	): LongArray? {
		val key = BlockPos.asLong(x, y, z)
		if (notes != null && notes.exitWalks.containsKey(key)) return notes.exitWalks[key]
		val path = exitWalk(cells, x, y, z, shulkerX, shulkerY, shulkerZ, blocked)
		notes?.exitWalks?.put(key, path)
		return path
	}

	/**
	 * The walk after an [EXIT] landing in the stand cell ([x], [standY], [z]): to the stand [shellWalk] would pick from
	 * there (a good stand first, else the one nearest Click Distance that sees the shulker from [MIN_LANDING_DISTANCE]).
	 * Empty when the landing is that stand itself, null when no such stand is in reach.
	 */
	fun exitWalk(
		cells: WarpCells,
		x: Int,
		standY: Int,
		z: Int,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		blocked: LongOpenHashSet,
	): LongArray? {
		val start = BlockPos.asLong(x, standY, z)
		return shellWalkFrom(cells, start, shulkerX, shulkerY, shulkerZ, blocked, avoidSnag = true)
			?: shellWalkFrom(cells, start, shulkerX, shulkerY, shulkerZ, blocked, avoidSnag = false)
	}

	/** The walk after a landing in [band] from [landing]: [exitWalk] for [EXIT] (null when empty), else [fightWalk]. */
	fun bandWalk(
		cells: WarpCells,
		landing: DoubleArray,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		band: HideonleafEscapeBand,
		blocked: LongOpenHashSet,
	): LongArray? {
		if (!band.shellExit) return fightWalk(cells, landing, shulkerX, shulkerY, shulkerZ, band.maxFall, blocked)
		val bx = floor(landing[0]).toInt()
		val bz = floor(landing[2]).toInt()
		val standY = HideonleafStands.settle(cells, bx, floor(landing[1] + 1.0E-6).toInt(), bz, band.maxFall) ?: return null
		return exitWalk(cells, bx, standY, bz, shulkerX, shulkerY, shulkerZ, blocked)?.takeIf { it.isNotEmpty() }
	}

	/**
	 * The walk from the stand under [landing] to a good fight stand ([goodStand]) when the stand itself is none, or
	 * null (a good stand already, no walk reaches one, or the landing does not settle within [maxFall]).
	 */
	fun fightWalk(
		cells: WarpCells,
		landing: DoubleArray,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		maxFall: Int,
		blocked: LongOpenHashSet,
	): LongArray? {
		val bx = floor(landing[0]).toInt()
		val bz = floor(landing[2]).toInt()
		val standY = HideonleafStands.settle(cells, bx, floor(landing[1] + 1.0E-6).toInt(), bz, maxFall) ?: return null
		val eyeY = TravelRays.feetY(cells, bx, standY, bz) + EtherwarpRays.STAND_EYE_HEIGHT
		if (TravelRays.lineOfSight(cells, landing[0], eyeY, landing[2], shulkerX, shulkerY, shulkerZ) &&
			goodStand(cells, bx, standY, bz, shulkerX, shulkerY, shulkerZ)
		) {
			return null
		}
		return walkPath(cells, bx, standY, bz, shulkerX, shulkerY, shulkerZ, blocked)
	}

	/**
	 * Shortest walk (8-neighbour cells, diagonals only past two walkable sides, at most [WALK_MAX_CELLS] cells and one
	 * step down) from the landing cell ([x], [standY], [z]) to a good fight stand ([goodStand]). Returns the cells after
	 * the landing, the fight spot last, or null. A few hundred cell lookups at most.
	 */
	fun walkPath(
		cells: WarpCells,
		x: Int,
		standY: Int,
		z: Int,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		blocked: LongOpenHashSet,
	): LongArray? =
		// Around sugar cane, tall plants and vines when that reaches a good stand too; through them only otherwise.
		walkPath(cells, x, standY, z, shulkerX, shulkerY, shulkerZ, blocked, avoidSnag = true)
			?: walkPath(cells, x, standY, z, shulkerX, shulkerY, shulkerZ, blocked, avoidSnag = false)

	private fun walkPath(
		cells: WarpCells,
		x: Int,
		standY: Int,
		z: Int,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		blocked: LongOpenHashSet,
		avoidSnag: Boolean,
	): LongArray? {
		val start = BlockPos.asLong(x, standY, z)
		val parent = HashMap<Long, Long>()
		val depth = HashMap<Long, Int>()
		val queue = ArrayDeque<Long>()
		depth[start] = 0
		queue.add(start)
		while (queue.isNotEmpty()) {
			val node = queue.removeFirst()
			val d = depth.getValue(node)
			val nx = BlockPos.getX(node)
			val ny = BlockPos.getY(node)
			val nz = BlockPos.getZ(node)
			if (node != start) {
				// The fight spot must not border a drop either: the walk may coast a little past it.
				if (goodStand(cells, nx, ny, nz, shulkerX, shulkerY, shulkerZ)) {
					val path = ArrayList<Long>()
					var at = node
					while (at != start) {
						path.add(at)
						at = parent.getValue(at)
					}
					path.reverse()
					val cellsPath = path.toLongArray()
					// Only a walk that ends before the first bullet comes ([WALK_MAX_BLOCKS]).
					if (pathLength(x, z, cellsPath) <= WALK_MAX_BLOCKS + 1.0E-6) return cellsPath
				}
			}
			if (d >= WALK_MAX_CELLS) continue
			walkSteps(cells, nx, ny, nz, standY, blocked, avoidSnag) { next ->
				if (next !in depth) {
					depth[next] = d + 1
					parent[next] = node
					queue.add(next)
				}
			}
		}
		return null
	}

	/**
	 * The walk steps from cell ([nx], [ny], [nz]) of a walk that started at height [standY]: the 8 neighbours on the same
	 * level, or one step down while the walk has not stepped down yet; diagonals only past two passable sides, never
	 * into a shulker.
	 */
	private inline fun walkSteps(
		cells: WarpCells,
		nx: Int,
		ny: Int,
		nz: Int,
		standY: Int,
		blocked: LongOpenHashSet,
		avoidSnag: Boolean,
		visit: (Long) -> Unit,
	) {
		for (ox in -1..1) {
			for (oz in -1..1) {
				if (ox == 0 && oz == 0) continue
				val tx = nx + ox
				val tz = nz + oz
				// Same level, or one step down if the walk has not stepped down yet.
				val ty = when {
					walkable(cells, tx, ny, tz) -> ny
					// The step down is walked without sneaking, so the cell it lands on must not border a drop.
					ny == standY && passable(cells, tx, ny, tz) && walkable(cells, tx, ny - 1, tz) &&
						TravelRays.edgeColumns(cells, tx, ny - 1, tz, WALK_EDGE_DEPTH, VOID_DEPTH) == 0 -> ny - 1
					else -> continue
				}
				if (ox != 0 && oz != 0 && (!passable(cells, nx + ox, ny, nz) || !passable(cells, nx, ny, nz + oz))) continue
				val next = BlockPos.asLong(tx, ty, tz)
				if (blocked.contains(next) || blocked.contains(BlockPos.offset(next, 0, 1, 0))) continue
				if (avoidSnag && TravelRays.isSnagged(cells, tx, ty, tz)) continue
				visit(next)
			}
		}
	}

	enum class ShellExit { CLEAR, WALK, JUMP }

	/**
	 * A correction can put the player back in the shaft after the walk passed its first corner. Aim for
	 * the exit again until the feet leave the shell column. The route starts on the closed top, so feet
	 * grounded a block below its first step need a jump even though the planned walk is level.
	 */
	fun shellExit(shell: Long, feet: Long, first: Long, grounded: Boolean): ShellExit = when {
		BlockPos.getX(feet) != BlockPos.getX(shell) || BlockPos.getZ(feet) != BlockPos.getZ(shell) -> ShellExit.CLEAR
		grounded && feet == shell && BlockPos.getY(first) == BlockPos.getY(feet) + 1 -> ShellExit.JUMP
		else -> ShellExit.WALK
	}

	/**
	 * The walk off the open shell when no escape teleport exists from it (live 18:37 and 18:38 at the pit
	 * [-596,112,-39]: the shell sits at the bottom of a 1×1 shaft walled by mushroom blocks whose only opening is a
	 * corridor at the feet; every transmission went up the shaft or into a wall, every etherwarp aim was walled off, and
	 * the bot fought bobbing on the shell and was hit). From the feet's column on the shell, at most
	 * [SHELL_WALK_MAX_CELLS] cells (the steps of [walkPath]) to the stand that sees the shulker from
	 * [MIN_LANDING_DISTANCE] or more: a good stand ([goodStand]) first, else the one nearest Click Distance, shorter walks
	 * and stands without a drop beside them preferred. Returns the cells after the shell, the fight spot last, or null.
	 */
	fun shellWalk(cells: WarpCells, shulkerX: Double, shulkerY: Double, shulkerZ: Double, blocked: LongOpenHashSet): LongArray? =
		// Around sugar cane, tall plants and vines when that reaches a stand too; through them only otherwise.
		shellWalk(cells, shulkerX, shulkerY, shulkerZ, blocked, avoidSnag = true)
			?: shellWalk(cells, shulkerX, shulkerY, shulkerZ, blocked, avoidSnag = false)

	private fun shellWalk(
		cells: WarpCells,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		blocked: LongOpenHashSet,
		avoidSnag: Boolean,
	): LongArray? =
		shellWalkFrom(cells, BlockPos.asLong(floor(shulkerX).toInt(), floorY(shulkerY) + 1, floor(shulkerZ).toInt()), shulkerX, shulkerY, shulkerZ, blocked, avoidSnag)

	/** [shellWalk] from the feet cell [start] (the closed shell top, or an [EXIT] landing); empty when [start] is the stand. */
	private fun shellWalkFrom(
		cells: WarpCells,
		start: Long,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		blocked: LongOpenHashSet,
		avoidSnag: Boolean,
	): LongArray? {
		val startY = BlockPos.getY(start)
		val parent = HashMap<Long, Long>()
		val depth = HashMap<Long, Int>()
		val queue = ArrayDeque<Long>()
		depth[start] = 0
		queue.add(start)
		var best = EtherwarpRays.NONE
		var bestScore = Double.MAX_VALUE
		while (queue.isNotEmpty()) {
			val node = queue.removeFirst()
			val d = depth.getValue(node)
			// The start counts too (an exit landing may be the best stand itself; the shell top never is one).
			val score = shellWalkScore(cells, node, shulkerX, shulkerY, shulkerZ, d)
			if (score < bestScore) {
				bestScore = score
				best = node
			}
			if (d >= SHELL_WALK_MAX_CELLS) continue
			walkSteps(cells, BlockPos.getX(node), BlockPos.getY(node), BlockPos.getZ(node), startY, blocked, avoidSnag) { next ->
				if (next !in depth && next != start) {
					depth[next] = d + 1
					parent[next] = node
					queue.add(next)
				}
			}
		}
		if (best == EtherwarpRays.NONE) return null
		if (best == start) return LongArray(0)
		val path = ArrayList<Long>()
		var at = best
		while (at != start) {
			path.add(at)
			at = parent.getValue(at)
		}
		path.reverse()
		return path.toLongArray()
	}

	/** [shellWalk]'s score of the stand [cell] reached in [cells] steps (lower is better), or MAX_VALUE when it is none. */
	private fun shellWalkScore(cells: WarpCells, cell: Long, shulkerX: Double, shulkerY: Double, shulkerZ: Double, steps: Int): Double {
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		val dx = x + 0.5 - shulkerX
		val dz = z + 0.5 - shulkerZ
		val distance = sqrt(dx * dx + dz * dz)
		if (distance < MIN_LANDING_DISTANCE || TravelRays.isSnagged(cells, x, y, z)) return Double.MAX_VALUE
		val edges = TravelRays.edgeColumns(cells, x, y, z, WALK_EDGE_DEPTH, VOID_DEPTH)
		if (edges == TravelRays.VOID_EDGE) return Double.MAX_VALUE
		val eyeY = TravelRays.feetY(cells, x, y, z) + EtherwarpRays.STAND_EYE_HEIGHT
		if (!TravelRays.lineOfSight(cells, x + 0.5, eyeY, z + 0.5, shulkerX, shulkerY, shulkerZ)) return Double.MAX_VALUE
		val good = goodStand(cells, x, y, z, shulkerX, shulkerY, shulkerZ)
		return (if (good) 0.0 else BAD_STAND_COST) + abs(distance - IDEAL_DISTANCE) + steps * SHELL_WALK_STEP_COST +
			(if (edges != 0) EDGE_COST else 0.0)
	}

	/** A cell the body can pass through at feet level [y] (feet and head free); used for diagonal corners. */
	private fun passable(cells: WarpCells, x: Int, y: Int, z: Int): Boolean =
		cells.flags(x, y, z) and cells.flags(x, y + 1, z) and WarpBlocks.PASSABLE != 0

	/** Horizontal length of [path] from the landing cell ([x], [z]), cell centre to cell centre. */
	private fun pathLength(x: Int, z: Int, path: LongArray): Double {
		var length = 0.0
		var px = x
		var pz = z
		for (cell in path) {
			val cx = BlockPos.getX(cell)
			val cz = BlockPos.getZ(cell)
			length += sqrt(((cx - px) * (cx - px) + (cz - pz) * (cz - pz)).toDouble())
			px = cx
			pz = cz
		}
		return length
	}

	/** A dry cell the player can stand in. */
	fun walkable(cells: WarpCells, x: Int, y: Int, z: Int): Boolean =
		HideonleafStands.isStandable(cells, x, y, z) && TravelRays.isDry(cells, x, y, z)

	/**
	 * Safety of a ±2° neighbour landing that does not qualify in the band: it must still settle within [MAX_FALL]
	 * blocks, no deeper than [MAX_DROP] below the shulker floor and not beside a void gap. Otherwise a tiny aim or model
	 * error turns the escape into a fall.
	 */
	private fun safeNeighbour(cells: WarpCells, landing: DoubleArray, floorY: Int, maxFall: Int = MAX_FALL, maxDrop: Int = MAX_DROP): Boolean {
		val bx = floor(landing[0]).toInt()
		val by = floor(landing[1] + 1.0E-6).toInt()
		val bz = floor(landing[2]).toInt()
		val standY = HideonleafStands.settle(cells, bx, by, bz, maxFall) ?: return false
		if (standY < floorY - maxDrop) return false
		return TravelRays.edgeColumns(cells, bx, standY, bz, EDGE_DEPTH, VOID_DEPTH) != TravelRays.VOID_EDGE
	}

	/**
	 * Whether the transmission along ([dx], [dy], [dz]) also ends safely (see [safeNeighbour]) when Hypixel ignores the
	 * close-floor rule (see [Transmission]): on a ledge edge the real teleport may go one step further, beside the
	 * ledge into the air, and the player falls. No such landing at all counts as unsafe too.
	 */
	private fun overshootSafe(
		cells: WarpCells,
		feetX: Double,
		feetY: Double,
		feetZ: Double,
		eyeHeight: Double,
		dx: Double,
		dy: Double,
		dz: Double,
		aotvRange: Double,
		floorY: Int,
		maxFall: Int = MAX_FALL,
		maxDrop: Int = MAX_DROP,
	): Boolean {
		val landing = Transmission.predict(cells, feetX, feetY, feetZ, eyeHeight, dx, dy, dz, aotvRange, closeFloor = false) ?: return false
		return safeNeighbour(cells, landing, floorY, maxFall, maxDrop)
	}

	/**
	 * Whether the ±2° neighbours of an instant-transmission look all end safely (see [safeNeighbour]); checked before
	 * the bot adopts a qualifying current look as its escape aim.
	 */
	fun lookSafe(
		cells: WarpCells,
		feetX: Double,
		feetY: Double,
		feetZ: Double,
		eyeHeight: Double,
		shulkerY: Double,
		aotvRange: Double,
		yaw: Float,
		pitch: Float,
	): Boolean {
		val floorY = floorY(shulkerY)
		val look = EtherwarpRays.look(yaw, pitch)
		if (!overshootSafe(cells, feetX, feetY, feetZ, eyeHeight, look[0], look[1], look[2], aotvRange, floorY)) return false
		for (offset in 0 until NEIGHBOURS) {
			val direction = EtherwarpRays.look(neighbourYaw(yaw, offset), neighbourPitch(pitch, offset))
			val landing = Transmission.predict(cells, feetX, feetY, feetZ, eyeHeight, direction[0], direction[1], direction[2], aotvRange)
				?: return false
			if (!safeNeighbour(cells, landing, floorY)) return false
			if (!overshootSafe(cells, feetX, feetY, feetZ, eyeHeight, direction[0], direction[1], direction[2], aotvRange, floorY)) return false
		}
		return true
	}

	/**
	 * Number of ±2° neighbours of an instant-transmission aim that qualify in [band], or [UNSAFE] when one has no
	 * landing at all or would end in a fall (see [safeNeighbour]): such an aim is never clicked, however good its own
	 * landing.
	 */
	private fun robustness(
		cells: WarpCells,
		feetX: Double,
		feetY: Double,
		feetZ: Double,
		eyeHeight: Double,
		aotvRange: Double,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		band: HideonleafEscapeBand,
		blocked: LongOpenHashSet,
		yaw: Float,
		pitch: Float,
		notes: Notes?,
	): Int {
		val floorY = floorY(shulkerY)
		val look = EtherwarpRays.look(yaw, pitch)
		if (!overshootSafe(cells, feetX, feetY, feetZ, eyeHeight, look[0], look[1], look[2], aotvRange, floorY, band.maxFall, band.maxDrop)) {
			return UNSAFE
		}
		var count = 0
		for (offset in 0 until NEIGHBOURS) {
			val direction = EtherwarpRays.look(neighbourYaw(yaw, offset), neighbourPitch(pitch, offset))
			val landing = Transmission.predict(cells, feetX, feetY, feetZ, eyeHeight, direction[0], direction[1], direction[2], aotvRange)
				?: return UNSAFE
			if (!landingScore(cells, landing[0], landing[1], landing[2], shulkerX, shulkerY, shulkerZ, band, blocked, notes).isNaN()) {
				count++
			} else if (!safeNeighbour(cells, landing, floorY, band.maxFall, band.maxDrop)) {
				return UNSAFE
			}
			if (!overshootSafe(cells, feetX, feetY, feetZ, eyeHeight, direction[0], direction[1], direction[2], aotvRange, floorY, band.maxFall, band.maxDrop)) {
				return UNSAFE
			}
		}
		return count
	}

	/**
	 * Re-checks a remembered escape [aim] from the live feet on the client thread (a handful of predictions, stopped at
	 * [deadline]). An etherwarp needs a fresh aim at the same target block landing in the same cell, within its band.
	 * A transmission tries the remembered rotation and small [NUDGES] around it: the first that lands in the remembered
	 * cell with all ±2° neighbours qualifying wins at once, otherwise the best qualifying one without an unsafe
	 * neighbour (a moved landing cell, a nudge and fragile neighbours pay). Null when nothing qualifies any more.
	 */
	fun revalidate(
		cells: WarpCells,
		aim: HideonleafEscapeAim,
		feetX: Double,
		feetY: Double,
		feetZ: Double,
		eyeHeight: Double,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		aotvRange: Double,
		etherRange: Double,
		blocked: LongOpenHashSet,
		allowEther: Boolean,
		deadline: Long,
	): HideonleafEscapeCheck? {
		val band = aim.band
		// A remembered exit only from the shell itself, like the search's (beside it, the normal bands search).
		if (band.shellExit && !inShellColumn(feetX, feetZ, shulkerX, shulkerZ)) return null
		val cached = CachedCells(cells)
		// Walks per stand cell once per call (an exit's walk is a BFS; the nudges and their neighbours share cells).
		val notes = Notes()
		if (aim.kind == HideonleafStepKind.ETHER) {
			if (!allowEther || aim.target == EtherwarpRays.NONE) return null
			val landingCell = EtherwarpRays.etherwarpLanding(cached, aim.target)
			if (landingCell != BlockPos.asLong(floor(aim.landingX).toInt(), floor(aim.landingY + 1.0E-6).toInt(), floor(aim.landingZ).toInt())) return null
			val x = BlockPos.getX(landingCell)
			val y = BlockPos.getY(landingCell)
			val z = BlockPos.getZ(landingCell)
			if (!HideonleafStands.isStandable(cached, x, y, z)) return null
			val score = landingScore(cached, x + 0.5, y.toDouble(), z + 0.5, shulkerX, shulkerY, shulkerZ, band, blocked, notes)
			if (score.isNaN()) return null
			val eyeY = feetY + EtherwarpRays.SNEAK_EYE_HEIGHT
			// Only the last resort of a search may run along an edge, and only until a clear line shows.
			val rotation = EtherwarpRays.aimAt(cached, feetX, eyeY, feetZ, aim.target, etherRange, touching = aim.touching) ?: return null
			val touching = aim.touching && !EtherwarpRays.hitsClearly(cached, feetX, eyeY, feetZ, rotation[0], rotation[1], aim.target, etherRange)
			val walk = bandWalk(cached, doubleArrayOf(x + 0.5, y.toDouble(), z + 0.5), shulkerX, shulkerY, shulkerZ, band, blocked)
			return HideonleafEscapeCheck(
				HideonleafEscapeAim(HideonleafStepKind.ETHER, rotation[0], rotation[1], x + 0.5, y.toDouble(), z + 0.5, aim.target, band, walk, touching),
				score, NEIGHBOURS, false, 0.0f,
			)
		}
		val wantX = floor(aim.landingX).toInt()
		val wantZ = floor(aim.landingZ).toInt()
		val wantY = HideonleafStands.settle(cached, wantX, floor(aim.landingY + 1.0E-6).toInt(), wantZ, band.maxFall) ?: Int.MIN_VALUE
		var best: HideonleafEscapeCheck? = null
		var bestLanding: DoubleArray? = null
		var index = 0
		while (index < NUDGES.size) {
			if (index > 0 && System.nanoTime() > deadline) break
			val yawNudge = NUDGES[index]
			val pitchNudge = NUDGES[index + 1]
			index += 2
			val yaw = Mth.wrapDegrees(aim.yaw + yawNudge)
			val pitch = (aim.pitch + pitchNudge).coerceIn(-90.0f, 90.0f)
			val direction = EtherwarpRays.look(yaw, pitch)
			val landing = Transmission.predict(cached, feetX, feetY, feetZ, eyeHeight, direction[0], direction[1], direction[2], aotvRange) ?: continue
			if (landsAtFeet(landing, feetX, feetZ)) continue
			val score = landingScore(cached, landing[0], landing[1], landing[2], shulkerX, shulkerY, shulkerZ, band, blocked, notes)
			if (score.isNaN()) continue
			val bx = floor(landing[0]).toInt()
			val bz = floor(landing[2]).toInt()
			val standY = HideonleafStands.settle(cached, bx, floor(landing[1] + 1.0E-6).toInt(), bz, band.maxFall)
			val moved = bx != wantX || bz != wantZ || standY != wantY
			val robust = robustness(cached, feetX, feetY, feetZ, eyeHeight, aotvRange, shulkerX, shulkerY, shulkerZ, band, blocked, yaw, pitch, notes)
			if (robust == UNSAFE) continue
			val nudge = abs(yawNudge) + abs(pitchNudge)
			val total = score + (NEIGHBOURS - robust) * FRAGILE_COST + (if (moved) MOVED_COST else 0.0) + nudge * NUDGE_COST
			val check = HideonleafEscapeCheck(
				HideonleafEscapeAim(HideonleafStepKind.AOTV, yaw, pitch, landing[0], landing[1], landing[2], EtherwarpRays.NONE, band),
				total, robust, moved, nudge,
			)
			if (best == null || total < best.score) {
				best = check
				bestLanding = landing
			}
			if (!moved && robust == NEIGHBOURS) break
		}
		val chosen = best ?: return null
		// The aim carries the walk to a good stand from the landing actually predicted now (a short BFS for the chosen one).
		val landing = bestLanding ?: return null
		val walk = bandWalk(cached, landing, shulkerX, shulkerY, shulkerZ, band, blocked)
		if (walk == null && band.walkOut) return null
		if (walk == null) return chosen
		val aimed = chosen.aim
		return HideonleafEscapeCheck(
			HideonleafEscapeAim(aimed.kind, aimed.yaw, aimed.pitch, aimed.landingX, aimed.landingY, aimed.landingZ, aimed.target, band, walk),
			chosen.score, chosen.robust, chosen.moved, chosen.nudge,
		)
	}

	/**
	 * Standing feet position (x, real feet height, z) after a teleport whose predicted feet are [landing], or null when
	 * it would not settle within [MAX_FALL] blocks.
	 */
	fun standingFeet(cells: WarpCells, landing: DoubleArray): DoubleArray? {
		val bx = floor(landing[0]).toInt()
		val by = floor(landing[1] + 1.0E-6).toInt()
		val bz = floor(landing[2]).toInt()
		val standY = HideonleafStands.settle(cells, bx, by, bz, LOW_MAX_FALL) ?: return null
		return doubleArrayOf(landing[0], TravelRays.feetY(cells, bx, standY, bz), landing[2])
	}

	/**
	 * Etherwarp target of the fall guard: the block, the aim from the given eye and the predicted feet cell. [touching]: the
	 * line runs along a block edge, no clear one was found in time.
	 */
	class Rescue(val target: Long, val yaw: Float, val pitch: Float, val landing: Long, val candidates: Int, val touching: Boolean)

	/** A cell the fall guard may etherwarp onto: standable, dry, not in a shulker and not beside a void gap. */
	fun rescueLandingOk(cells: WarpCells, landing: Long, blocked: LongOpenHashSet): Boolean {
		val x = BlockPos.getX(landing)
		val y = BlockPos.getY(landing)
		val z = BlockPos.getZ(landing)
		if (!HideonleafStands.isStandable(cells, x, y, z) || !TravelRays.isDry(cells, x, y, z)) return false
		if (blocked.contains(landing) || blocked.contains(BlockPos.offset(landing, 0, 1, 0))) return false
		return TravelRays.edgeColumns(cells, x, y, z, EDGE_DEPTH, VOID_DEPTH) != TravelRays.VOID_EDGE
	}

	/**
	 * Fall guard: the nearest safe etherwarp landing around a falling player (the [Search.ether] scan without band
	 * rules), preferring landings near ([preferX], [preferY], [preferZ]) (the current target; NaN for none) and a small
	 * turn from the current look. Candidates are scored cheaply, then the best are verified with
	 * [EtherwarpRays.aimAt] from the eye ([eyeX], [eyeY], [eyeZ]: one tick ahead) until one hits, all under
	 * [budgetNanos]. When none does, the first one a line along a block edge reaches ([Rescue.touching]).
	 */
	fun rescue(
		cells: WarpCells,
		eyeX: Double,
		eyeY: Double,
		eyeZ: Double,
		preferX: Double,
		preferY: Double,
		preferZ: Double,
		etherRange: Double,
		blocked: LongOpenHashSet,
		lookYaw: Float,
		lookPitch: Float,
		budgetNanos: Long = RESCUE_BUDGET_NANOS,
	): Rescue? {
		val started = System.nanoTime()
		val cached = CachedCells(cells)
		val centerX = floor(eyeX).toInt()
		val centerY = floor(eyeY).toInt()
		val centerZ = floor(eyeZ).toInt()
		val reach = min(RESCUE_RADIUS.toDouble(), etherRange - 1.0)
		val scores = ArrayList<Double>()
		val landings = ArrayList<Long>()
		for (dx in -RESCUE_RADIUS..RESCUE_RADIUS) {
			for (dz in -RESCUE_RADIUS..RESCUE_RADIUS) {
				if (dx * dx + dz * dz > reach * reach) continue
				val x = centerX + dx
				val z = centerZ + dz
				for (y in centerY + RESCUE_UP downTo centerY - RESCUE_DOWN) {
					if (!HideonleafStands.isStandable(cached, x, y, z)) continue
					val cx = x + 0.5 - eyeX
					val cy = y - eyeY
					val cz = z + 0.5 - eyeZ
					val distance = sqrt(cx * cx + cy * cy + cz * cz)
					if (distance > etherRange) continue
					val landing = BlockPos.asLong(x, y, z)
					if (EtherwarpRays.etherwarpLanding(cached, BlockPos.asLong(x, y - 1, z)) != landing) continue
					if (!rescueLandingOk(cached, landing, blocked)) continue
					var score = distance
					if (!preferX.isNaN()) {
						val px = x + 0.5 - preferX
						val pz = z + 0.5 - preferZ
						score += (sqrt(px * px + pz * pz) + abs(y - preferY) * 0.5) * RESCUE_PREFER_WEIGHT
					}
					if (!lookYaw.isNaN()) {
						val rotation = EtherwarpRays.rotationTo(eyeX, eyeY, eyeZ, x + 0.5, y.toDouble(), z + 0.5)
						score += (abs(Mth.wrapDegrees(rotation[0] - lookYaw)) + abs(rotation[1] - lookPitch)) / RESCUE_DEGREES_PER_BLOCK
					}
					scores += score
					landings += landing
				}
			}
			if (System.nanoTime() - started > budgetNanos) break
		}
		val order = scores.indices.sortedBy { scores[it] }
		for ((checked, index) in order.withIndex()) {
			if (checked >= MAX_RESCUE_AIMS || System.nanoTime() - started > budgetNanos) break
			val landing = landings[index]
			val target = BlockPos.offset(landing, 0, -1, 0)
			val aim = EtherwarpRays.aimAt(cached, eyeX, eyeY, eyeZ, target, etherRange) ?: continue
			return Rescue(target, aim[0], aim[1], landing, order.size, touching = false)
		}
		// No clear line in time: in a fall one along an edge, a coin toss, is still better than none.
		for (index in order.take(MAX_RESCUE_AIMS)) {
			val landing = landings[index]
			val target = BlockPos.offset(landing, 0, -1, 0)
			val aim = EtherwarpRays.aimAt(cached, eyeX, eyeY, eyeZ, target, etherRange, touching = true) ?: continue
			val clear = EtherwarpRays.hitsClearly(cached, eyeX, eyeY, eyeZ, aim[0], aim[1], target, etherRange)
			return Rescue(target, aim[0], aim[1], landing, order.size, touching = !clear)
		}
		return null
	}

	private fun neighbourYaw(yaw: Float, offset: Int): Float = when (offset) {
		0 -> Mth.wrapDegrees(yaw + ROBUST_DEGREES)
		1 -> Mth.wrapDegrees(yaw - ROBUST_DEGREES)
		else -> yaw
	}

	private fun neighbourPitch(pitch: Float, offset: Int): Float = when (offset) {
		2 -> (pitch + ROBUST_DEGREES).coerceAtMost(90.0f)
		3 -> (pitch - ROBUST_DEGREES).coerceAtLeast(-90.0f)
		else -> pitch
	}

	private class Candidate(val yaw: Float, val pitch: Float, val score: Double, val landing: DoubleArray) {
		var robust = UNCHECKED
	}

	private class Search(
		val cells: WarpCells,
		val feetX: Double,
		val feetY: Double,
		val feetZ: Double,
		val eyeHeight: Double,
		val shulkerX: Double,
		val shulkerY: Double,
		val shulkerZ: Double,
		val aotvRange: Double,
		val blocked: LongOpenHashSet,
		val lookYaw: Float,
		val lookPitch: Float,
		var deadline: Long,
		val notes: Notes,
	) {
		val floorY = floorY(shulkerY)
		var budgetHit = false
			private set
		val gridCount: Int
			get() = gridSize

		/** Moves the deadline out to [until] (never earlier) and clears the budget flag if that leaves time. */
		fun extend(until: Long): Search {
			if (until > deadline) deadline = until
			if (budgetHit && System.nanoTime() < deadline) budgetHit = false
			return this
		}

		/** True once the search's total budget is used up (sticky). */
		fun expired(): Boolean {
			if (!budgetHit && System.nanoTime() > deadline) budgetHit = true
			return budgetHit
		}

		private val gridYaw = FloatArray(YAW_ORDER.size * PITCHES.size)
		private val gridPitch = FloatArray(gridYaw.size)
		private val gridLanding = arrayOfNulls<DoubleArray>(gridYaw.size)
		private var gridSize = 0

		/** Grid yaws are absolute multiples of [YAW_STEP]; the order starts at the one nearest the current look. */
		private val baseIndex = if (lookYaw.isNaN()) 0 else Math.floorMod(Math.round(Mth.wrapDegrees(lookYaw) / YAW_STEP), YAW_STEPS)

		/** Predictions by absolute (yaw index × pitch index), shared with the next search from the same spot. */
		private var absLanding = arrayOfNulls<DoubleArray>(YAW_STEPS * PITCHES.size)
		private var absComputed = BooleanArray(YAW_STEPS * PITCHES.size)

		/** Everything the predictions depend on; a cached grid is only reused for an identical key. */
		private val gridKey = doubleArrayOf(feetX, feetY, feetZ, eyeHeight, aotvRange, shulkerX, shulkerY, shulkerZ)

		/** Takes over the predictions of [cache] when it was made from the same spot within [GRID_CACHE_NANOS]. */
		fun resumeGrid(cache: GridCache?, now: Long) {
			if (cache == null || now - cache.createdNanos > GRID_CACHE_NANOS || !cache.key.contentEquals(gridKey)) return
			absLanding = cache.landing.copyOf()
			absComputed = cache.computed.copyOf()
			doneSteps += cache.doneSteps
		}

		/** Band steps of [find] that ran to the end without a result from this spot (carried over with the grid). */
		val doneSteps = HashSet<String>()

		val gridComplete: Boolean
			get() = gridSize == gridYaw.size

		/** The predictions so far, for the next search from the same spot (keeps the original creation time). */
		fun gridSnapshot(now: Long): GridCache {
			val previous = gridCache
			val created = if (previous != null && previous.key.contentEquals(gridKey) && now - previous.createdNanos <= GRID_CACHE_NANOS) {
				previous.createdNanos
			} else {
				now
			}
			return GridCache(gridKey, doneSteps.toSet(), absLanding, absComputed, created)
		}

		/**
		 * Fills the grid in look order (until [gridDeadline]), predicting only rotations no earlier search from this spot
		 * predicted; the bands only re-score these landings.
		 */
		fun predictGrid(gridDeadline: Long) {
			while (gridSize < gridYaw.size) {
				val yawIndex = Math.floorMod(baseIndex + YAW_ORDER[gridSize / PITCHES.size], YAW_STEPS)
				val yaw = Mth.wrapDegrees(yawIndex * YAW_STEP)
				var predicted = false
				for (pitchIndex in gridSize % PITCHES.size until PITCHES.size) {
					val abs = yawIndex * PITCHES.size + pitchIndex
					if (!absComputed[abs]) {
						absLanding[abs] = predict(yaw, PITCHES[pitchIndex])
						absComputed[abs] = true
						predicted = true
					}
					gridYaw[gridSize] = yaw
					gridPitch[gridSize] = PITCHES[pitchIndex]
					gridLanding[gridSize] = absLanding[abs]
					gridSize++
				}
				if (predicted && System.nanoTime() > gridDeadline) break
			}
		}

		fun aotv(band: HideonleafEscapeBand): HideonleafEscapeAim? {
			val top = ArrayList<Candidate>(TOP_CANDIDATES + 1)
			for (i in 0 until gridSize) {
				if ((i and 31) == 0 && expired()) break
				val landing = gridLanding[i]
				if (landing == null) {
					notes.rejects[R_NO_LANDING]++
					continue
				}
				val score = score(landing, band)
				if (score.isNaN()) continue
				val yaw = gridYaw[i]
				val pitch = gridPitch[i]
				val candidate = Candidate(yaw, pitch, score + rotationCost(yaw, pitch), landing)
				if (candidate.score < GREAT_SCORE && !expired()) {
					candidate.robust = robustness(yaw, pitch, band)
					if (candidate.robust == NEIGHBOURS) return aim(candidate, band)
					if (candidate.robust == UNSAFE) {
						notes.rejects[R_UNSAFE]++
						continue
					}
				}
				insert(top, candidate)
			}
			var best: Candidate? = null
			var bestScore = Double.MAX_VALUE
			for (candidate in top) {
				if (candidate.robust == UNCHECKED) {
					// Out of time: only a strict (close, level) landing may be clicked without its neighbour check.
					if (expired()) {
						if (band !== STRICT) continue
						// Still never one whose overshoot (see [overshootSafe]) would fall: a single prediction.
						val look = EtherwarpRays.look(candidate.yaw, candidate.pitch)
						if (!overshootSafe(cells, feetX, feetY, feetZ, eyeHeight, look[0], look[1], look[2], aotvRange, floorY, band.maxFall, band.maxDrop)) {
							notes.rejects[R_UNSAFE]++
							continue
						}
						candidate.robust = 0
					} else {
						candidate.robust = robustness(candidate.yaw, candidate.pitch, band)
					}
				}
				if (candidate.robust == UNSAFE) {
					notes.rejects[R_UNSAFE]++
					continue
				}
				val score = candidate.score + (NEIGHBOURS - candidate.robust) * FRAGILE_COST
				if (score < bestScore) {
					bestScore = score
					best = candidate
				}
			}
			return best?.let { aim(it, band) }
		}

		/** The first landing of any etherwarp band that only a line along a block edge reaches. */
		fun touchingEther(etherRange: Double): HideonleafEscapeAim? =
			ETHER_BANDS.firstNotNullOfOrNull { ether(it, etherRange, touching = true) }

		fun ether(band: HideonleafEscapeBand, etherRange: Double, touching: Boolean = false): HideonleafEscapeAim? {
			val eyeX = feetX
			val eyeY = feetY + EtherwarpRays.SNEAK_EYE_HEIGHT
			val eyeZ = feetZ
			val centerX = floor(shulkerX).toInt()
			val centerZ = floor(shulkerZ).toInt()
			val reach = ceil(band.maxDistance).toInt() + 1
			val found = ArrayList<Candidate>()
			for (dx in -reach..reach) {
				if (expired()) break
				for (dz in -reach..reach) {
					val x = centerX + dx
					val z = centerZ + dz
					for (y in floorY + band.maxRise downTo floorY - maxOf(MAX_ETHER_DROP, band.maxDrop)) {
						if (!HideonleafStands.isStandable(cells, x, y, z) || !TravelRays.isDry(cells, x, y, z)) continue
						val target = BlockPos.asLong(x, y - 1, z)
						if (EtherwarpRays.etherwarpLanding(cells, target) != BlockPos.asLong(x, y, z)) continue
						val landing = doubleArrayOf(x + 0.5, y.toDouble(), z + 0.5)
						val score = score(landing, band)
						if (score.isNaN()) continue
						val feet = TravelRays.feetY(cells, x, y, z)
						val rotation = EtherwarpRays.rotationTo(eyeX, eyeY, eyeZ, x + 0.5, feet, z + 0.5)
						found += Candidate(rotation[0], rotation[1], score + rotationCost(rotation[0], rotation[1]), landing)
						break
					}
				}
			}
			found.sortBy { it.score }
			for (candidate in found.take(MAX_ETHER_AIMS)) {
				if (expired()) break
				val landing = candidate.landing
				val target = BlockPos.asLong(floor(landing[0]).toInt(), landing[1].toInt() - 1, floor(landing[2]).toInt())
				val aim = EtherwarpRays.aimAt(cells, eyeX, eyeY, eyeZ, target, etherRange, touching = touching)
				if (aim == null) {
					notes.rejects[R_ETHER_NO_AIM]++
					continue
				}
				return HideonleafEscapeAim(
					HideonleafStepKind.ETHER, aim[0], aim[1], landing[0], landing[1], landing[2], target, band, walkPathFor(landing, band), touching,
				)
			}
			return null
		}

		private fun predict(yaw: Float, pitch: Float): DoubleArray? {
			val direction = EtherwarpRays.look(yaw, pitch)
			return Transmission.predict(cells, feetX, feetY, feetZ, eyeHeight, direction[0], direction[1], direction[2], aotvRange)
		}

		private fun score(landing: DoubleArray, band: HideonleafEscapeBand): Double =
			if (landsAtFeet(landing, feetX, feetZ)) {
				reject(notes, R_FEET)
			} else {
				landingScore(cells, landing[0], landing[1], landing[2], shulkerX, shulkerY, shulkerZ, band, blocked, notes)
			}

		private fun robustness(yaw: Float, pitch: Float, band: HideonleafEscapeBand): Int =
			robustness(cells, feetX, feetY, feetZ, eyeHeight, aotvRange, shulkerX, shulkerY, shulkerZ, band, blocked, yaw, pitch, notes)

		private fun rotationCost(yaw: Float, pitch: Float): Double {
			if (lookYaw.isNaN() || lookPitch.isNaN()) return 0.0
			return (abs(Mth.wrapDegrees(yaw - lookYaw)) + abs(pitch - lookPitch)) / 180.0 * ROTATION_COST
		}

		private fun insert(top: ArrayList<Candidate>, candidate: Candidate) {
			var index = top.size
			while (index > 0 && top[index - 1].score > candidate.score) index--
			if (index >= TOP_CANDIDATES) return
			top.add(index, candidate)
			if (top.size > TOP_CANDIDATES) top.removeAt(top.size - 1)
		}

		private fun aim(candidate: Candidate, band: HideonleafEscapeBand): HideonleafEscapeAim {
			val landing = candidate.landing
			return HideonleafEscapeAim(
				HideonleafStepKind.AOTV, candidate.yaw, candidate.pitch, landing[0], landing[1], landing[2], EtherwarpRays.NONE, band,
				walkPathFor(landing, band),
			)
		}

		/** The walk from the stand under [landing] to a good fight stand, if it needs one (for the chosen candidate only). */
		fun walkPathFor(landing: DoubleArray, band: HideonleafEscapeBand): LongArray? =
			bandWalk(cells, landing, shulkerX, shulkerY, shulkerZ, band, blocked)
	}

	/** Memoises cell lookups for one search; the transmission model reads the same few hundred cells many times. */
	private class CachedCells(private val cells: WarpCells) : WarpCells {
		private val cache = Long2ObjectOpenHashMap<WarpBlockInfo>(1024)

		override fun info(x: Int, y: Int, z: Int): WarpBlockInfo {
			val key = BlockPos.asLong(x, y, z)
			val cached = cache.get(key)
			if (cached != null) return cached
			val info = cells.info(x, y, z)
			cache.put(key, info)
			return info
		}
	}

	/**
	 * Preferred horizontal landing distance: Click Distance ([HideonleafMacroOptions.clickDistance], default 3), where
	 * the fight is fought and its minimum; a closer landing pays [UNDER_COST] extra (the fight steps back sneaking from
	 * there). [CLOSE_MAX_DISTANCE] sits 0.5 beyond it, the [WALK] goal is [WALK_GOAL_MIN]..[WALK_GOAL_MAX].
	 */
	private val IDEAL_DISTANCE: Double get() = HideonleafMacroOptions.clickDistance
	/** Landings farther than this pay [FAR_COST] per block on top of the distance error. */
	private val CLOSE_MAX_DISTANCE: Double get() = HideonleafMacroOptions.clickDistance + 0.5
	/**
	 * Near bands: any stand from [MIN_LANDING_DISTANCE] up to 4 blocks, the farthest a left click still reaches the
	 * bullet at the shell from.
	 */
	private const val NEAR_MIN_DISTANCE = MIN_LANDING_DISTANCE
	private const val NEAR_MAX_DISTANCE = 4.0
	private const val FAR_COST = 1.0
	/** Per block closer than Click Distance, on top of the distance error. */
	private const val UNDER_COST = 1.0
	/** Below the smallest Hideonleaf half-height, so floor(centerY - margin) is the cell floor for tiny and full shells. */
	private const val SHELL_CENTER_MARGIN = 0.05
	private const val MAX_FALL = 3
	/** Deepest landing below the shulker cell floor that still counts as a fight position. */
	private const val MAX_DROP = 6
	/** Etherwarp landings are scanned this deep below the shulker floor (as deep as [MAX_DROP]: a small ledge may have no closer spot). */
	private const val MAX_ETHER_DROP = 6
	/** [LOW] band: standing up to this far below the shulker floor, after a transmission fall of up to [LOW_MAX_FALL]. */
	private const val LOW_MAX_DROP = 12
	private const val LOW_MAX_FALL = 10
	/** [CLOSE] band: nearest landing that still takes the player off the shell and out of its push. */
	private const val CLOSE_MIN_DISTANCE = 2.0
	/**
	 * [EXIT] band: nearest landing, below a neighbour column's 1.0 and well beyond the bounce in the shell (within a few
	 * tenths of its centre); the bot counts an [EXIT] escape as landed from here too.
	 */
	const val EXIT_MIN_DISTANCE = 0.9
	/** An [EXIT] landing ranks behind every other band's landing (they are tried first anyway). */
	private const val EXIT_BASE_COST = 10.0
	private const val EXIT_STEP = "aotv-exit"
	private const val TOUCHING_STEP = "ether-touching"
	/** The etherwarp bands in the order [find] tries them. */
	private val ETHER_BANDS = listOf(STRICT, ETHER_WIDE, ANY, WALK, LOW, CLOSE)
	private const val MAX_ETHER_AIMS = 12
	private const val NO_SIGHT_COST = 3.0
	private const val FALL_COST = 0.25
	private const val ROTATION_COST = 0.6
	private const val FRAGILE_COST = 1.2
	/** Robustness markers: not yet checked, and a neighbour aim that would end in a fall. */
	private const val UNCHECKED = -1
	private const val UNSAFE = -2
	/** A neighbour column whose first fall-stopping block lies deeper than this below the floor is a cliff edge... */
	private const val EDGE_DEPTH = 6
	/** ...and one without any within this depth (or with unknown cells) is a void gap: such a landing is rejected. */
	private const val VOID_DEPTH = 24
	/** Per cliff-edge neighbour column; a landing on a cliff edge wins only when nothing else qualifies. */
	private const val EDGE_COST = 3.0
	/** Fall guard scan: horizontal radius, cells above and below the eye, aims verified, time budget. */
	private const val RESCUE_RADIUS = 12
	private const val RESCUE_UP = 6
	private const val RESCUE_DOWN = 16
	private const val MAX_RESCUE_AIMS = 10
	private const val RESCUE_BUDGET_NANOS = 4_000_000L
	/** Weight of the distance from the preferred point (the target) relative to the eye distance. */
	private const val RESCUE_PREFER_WEIGHT = 0.5
	/** Degrees of turn worth one block of distance (a short turn clicks sooner while falling). */
	private const val RESCUE_DEGREES_PER_BLOCK = 30.0
	private const val GREAT_SCORE = 0.6
	/**
	 * Walks after the landing: at most [WALK_MAX_CELLS] cells to a good stand [WALK_GOAL_MIN]..[WALK_GOAL_MAX] from the
	 * shulker; such a landing pays [WALK_BASE_COST] plus [WALK_COST] per block walked, less than a landing that is no good
	 * stand itself ([BAD_STAND_COST] plus its flaws), so a safe landing with a good stand nearby wins over a bad one at
	 * Click Distance.
	 */
	private const val WALK_MAX_CELLS = 3
	/**
	 * The walk off the shell ([shellWalk]) may go further than a walk after a landing: it is the only way out, and the
	 * fight's left clicks run during it.
	 */
	private const val SHELL_WALK_MAX_CELLS = 6
	/** [shellWalk]: every cell walked costs this much (a cell nearer Click Distance is worth about two more cells). */
	private const val SHELL_WALK_STEP_COST = 0.5
	/**
	 * Longest walk after the landing, so the bot stands at its fight spot before the first bullet (being hit means
	 * levitation): Galatea logs 2026-12-08 show the first bullet thrown [FIRST_BULLET_TICKS] after the shell starts
	 * opening at the earliest (44–62, mostly 45–47), the escape landing about [ESCAPE_LANDED_TICKS] after it (click median
	 * +16, landing +4..6), and the sneaking walk at about [SNEAK_WALK_SPEED] blocks a tick (0.10–0.13 measured); minus
	 * [WALK_SETTLE_TICKS] to stand and turn: (44 − 20 − 4) × 0.12 = 2.4 blocks (two straight cells or one diagonal). The
	 * bullet still needs about 15 ticks to fly 3 blocks, and the fight's left clicks run during the walk.
	 */
	private const val FIRST_BULLET_TICKS = 44
	private const val ESCAPE_LANDED_TICKS = 20
	private const val WALK_SETTLE_TICKS = 4
	private const val SNEAK_WALK_SPEED = 0.12
	private const val WALK_MAX_BLOCKS = (FIRST_BULLET_TICKS - ESCAPE_LANDED_TICKS - WALK_SETTLE_TICKS) * SNEAK_WALK_SPEED
	/** A walk-path neighbour column whose floor lies deeper than this below the cell is a drop (step-down cells, fight spot). */
	private const val WALK_EDGE_DEPTH = 1
	/** A good stand lies from Click Distance (a minimum) to 0.75 beyond it. */
	private val WALK_GOAL_MIN: Double get() = maxOf(NEAR_MIN_DISTANCE, HideonleafMacroOptions.clickDistance - GOAL_EPSILON)
	private val WALK_GOAL_MAX: Double get() = HideonleafMacroOptions.clickDistance + 0.75
	/** Rounding slack of a cell centre exactly at Click Distance. */
	private const val GOAL_EPSILON = 1.0E-6
	private const val WALK_BASE_COST = 1.0
	private const val WALK_COST = 0.5
	/** A landing that is no good stand and has no walk to one. */
	private const val BAD_STAND_COST = 1.0
	/** A good stand is walled in on at most this many of its four sides (a corridor); per side more, [SHAFT_COST]. */
	private const val MAX_CLOSED_SIDES = 2
	private const val SHAFT_COST = 1.5
	/** Every band takes a landing this many cells above the shulker floor: the height does not matter, only the stand. */
	private const val MAX_RISE = 4
	private const val WALK_STEP_DOWN_COST = 1.0
	private const val MAX_WALK_FAIL_NOTES = 8
	private const val ROBUST_DEGREES = 2.0f
	private const val NEIGHBOURS = 4
	private const val TOP_CANDIDATES = 6
	private const val YAW_BITS = 5
	private const val YAW_STEPS = 1 shl YAW_BITS
	private const val YAW_STEP = 360.0f / YAW_STEPS
	/** A cached transmission grid is continued by searches from the same spot for this long. */
	private const val GRID_CACHE_NANOS = 1_500_000_000L
	/**
	 * [revalidate]: rotation nudges (yaw, pitch pairs in degrees, smallest first) tried when the remembered rotation no
	 * longer lands in its cell from the live feet (the player is pulled around on the shell top).
	 */
	private val NUDGES = floatArrayOf(
		0.0f, 0.0f, 1.0f, 0.0f, -1.0f, 0.0f, 0.0f, 1.0f, 0.0f, -1.0f, 2.0f, 0.0f, -2.0f, 0.0f, 0.0f, 2.0f, 0.0f, -2.0f,
		1.0f, 1.0f, -1.0f, 1.0f, 1.0f, -1.0f, -1.0f, -1.0f, 3.0f, 0.0f, -3.0f, 0.0f, 0.0f, 3.0f, 0.0f, -3.0f,
	)
	/** A re-checked escape that now lands in another cell pays this much; each degree of nudge pays [NUDGE_COST]. */
	private const val MOVED_COST = 1.0
	private const val NUDGE_COST = 0.1

	/** Reject reasons counted per search (indices into [REJECT_NAMES]); landings are counted once per band tried. */
	private const val R_NO_LANDING = 0
	private const val R_NEAR = 1
	private const val R_FAR = 2
	private const val R_NO_SETTLE = 3
	private const val R_HIGH = 4
	private const val R_LOW = 5
	private const val R_BLOCKED = 6
	private const val R_WET = 7
	private const val R_VOID_EDGE = 8
	private const val R_NO_SIGHT = 9
	private const val R_UNSAFE = 10
	private const val R_ETHER_NO_AIM = 11
	private const val R_NO_WALK = 12
	private const val R_SNAG = 13
	private const val R_FEET = 14
	private const val R_COUNT = 15
	private val REJECT_NAMES = arrayOf(
		"noLanding", "near", "far", "noSettle", "high", "low", "blocked", "wet", "voidEdge", "noSight", "unsafeNeighbour", "etherNoAim", "noWalkOut",
		"snag", "ownFeet",
	)

	/** Yaw step offsets from the current look: 0, ±1, ±2, then 180°, 90°, 270°, 45°, ... */
	private val YAW_ORDER: IntArray = run {
		val near = intArrayOf(0, 1, YAW_STEPS - 1, 2, YAW_STEPS - 2)
		val spread = (0 until YAW_STEPS).map { Integer.reverse(it) ushr (Int.SIZE_BITS - YAW_BITS) }.filter { it !in near }
		near + spread
	}

	/** Downward pitches, densest around 31–48° where a 2.5–4 block landing from on top of the shell lies. */
	private val PITCHES = floatArrayOf(0.0f, 12.0f, 20.0f, 25.0f, 28.0f, 31.0f, 34.0f, 37.0f, 40.0f, 43.0f, 46.0f, 50.0f, 56.0f, 68.0f)
}

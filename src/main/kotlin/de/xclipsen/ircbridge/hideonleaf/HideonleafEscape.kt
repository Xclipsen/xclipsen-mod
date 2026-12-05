package de.xclipsen.ircbridge.hideonleaf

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
 * standing at most [maxRise] cells above the shulker cell floor, and (when [needsSight]) a standing eye that sees the
 * shulker centre.
 */
internal class HideonleafEscapeBand(
	val name: String,
	val minDistance: Double,
	val maxDistance: Double,
	val maxRise: Int,
	val needsSight: Boolean,
	/** Landing closer than the fight band: it only qualifies when a straight walk away from the shulker reaches the band. */
	val walkOut: Boolean = false,
)

/** kind is AOTV or ETHER; target is the etherwarp target block for ETHER, else HideonleafRays.NONE. Landing = predicted feet position. */
internal class HideonleafEscapeAim(
	val kind: HideonleafStepKind,
	val yaw: Float,
	val pitch: Float,
	val landingX: Double,
	val landingY: Double,
	val landingZ: Double,
	val target: Long,
	val band: HideonleafEscapeBand,
)

/**
 * Escape teleport out of a Hideonleaf's cell, tried band by band until one works:
 * 1. [STRICT]: 3.3–5.5 blocks, same level or lower, line of sight (a close fight position: every block farther adds about
 *    10 ticks per bullet round trip), instant transmission first, then etherwarp;
 * 2. [WIDE]: 3.2–7 blocks and up to one cell higher (instant transmission), then [ETHER_WIDE]: an etherwarp 3.3–8 blocks;
 * 3. [ANY]: 3.2–10 blocks, up to one cell higher, no line of sight;
 * 4. [WALK]: a closer landing (1.2–3.3 blocks) from which a straight, level, dry walk away from the shulker reaches the
 *    fight band (the fight's step back then walks it). Only when nothing at all qualifies is there no escape.
 *
 * The instant-transmission grid (32 yaws × 14 pitches, the yaws next to the current look first) is predicted once per
 * search and scored per band. Candidates score by distance to [IDEAL_DISTANCE] (a close fight position keeps every
 * bullet round trip short; landings beyond [CLOSE_MAX_DISTANCE] pay [FAR_COST] per block extra, so a farther landing
 * only wins when nothing close works), height change, fall, cliff-edge neighbours and rotation from the current look.
 * Landings in water or beside a void gap never qualify. The best few are checked for robustness: a ±2° yaw or pitch
 * neighbour without a landing, or one that would not settle within a few blocks above the shulker floor's drop limit
 * (a fall), rejects the aim outright; neighbours that merely leave the band pay per failing neighbour, so a tiny aim
 * error cannot turn the escape into a full-range teleport. Runs on the client thread under one time budget: the grid
 * stops after [GRID_BUDGET_NANOS] (a fixed order keeps repeated searches from the same spot consistent) and everything
 * after it (band scoring, robustness checks, etherwarp scans and aims) stops at [BUDGET_NANOS]; whatever was found
 * until then is used, but only a strict candidate may go without its robustness check.
 */
internal object HideonleafEscape {
	val STRICT = HideonleafEscapeBand("strict", 3.3, 5.5, 0, true)
	val WIDE = HideonleafEscapeBand("wide", 3.2, 7.0, 1, true)
	val ETHER_WIDE = HideonleafEscapeBand("ether-wide", 3.3, 8.0, 1, true)
	val ANY = HideonleafEscapeBand("any", 3.2, 10.0, 1, false)
	val WALK = HideonleafEscapeBand("walk", 1.2, 3.3, 1, false, walkOut = true)

	/** Debug summary of the last [find]: time, predicted grid size and whether the budget ran out. */
	var lastStats = "none"
		private set

	/**
	 * Why landings were rejected during the current [find] (debug only): see [REJECT_NAMES]. Written on the client
	 * thread only, reset at the start of every search and summarised in [lastStats] when nothing qualifies.
	 */
	private val rejects = IntArray(R_COUNT)

	/** Debug: distinct close landings whose walk out failed during the current [find], with the blocking cell. */
	private val walkFails = LinkedHashMap<Long, String>()

	private fun reject(reason: Int): Double {
		rejects[reason]++
		return Double.NaN
	}

	/** Whether the last [find] ran out of its grid or total time budget (callers back off before searching again). */
	var lastBudgetHit = false
		private set

	fun find(
		cells: HideonleafCells,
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
	): HideonleafEscapeAim? {
		val started = System.nanoTime()
		rejects.fill(0)
		walkFails.clear()
		val search = Search(
			CachedCells(cells), feetX, feetY, feetZ, eyeHeight, shulkerX, shulkerY, shulkerZ, aotvRange, blocked, lookYaw, lookPitch,
			started + BUDGET_NANOS,
		)
		search.predictGrid(started + GRID_BUDGET_NANOS)
		val aim = search.aotv(STRICT)
			?: (if (allowEther) search.ether(STRICT, etherRange) else null)
			?: search.aotv(WIDE)
			?: (if (allowEther) search.ether(ETHER_WIDE, etherRange) else null)
			?: search.aotv(ANY)
			?: (if (allowEther) search.ether(ANY, etherRange) else null)
			?: search.aotv(WALK)
			?: (if (allowEther) search.ether(WALK, etherRange) else null)
		lastBudgetHit = search.budgetHit || search.gridCount < YAW_ORDER.size * PITCHES.size
		lastStats = "${(System.nanoTime() - started) / 1000} us grid=${search.gridCount}/${YAW_ORDER.size * PITCHES.size}" +
			(if (search.budgetHit) " budget hit" else "") +
			if (aim == null) " rejects: " + REJECT_NAMES.indices.filter { rejects[it] > 0 }.joinToString(" ") { "${REJECT_NAMES[it]}=${rejects[it]}" } +
				(if (walkFails.isEmpty()) "" else " walkFails: " + walkFails.entries.joinToString(" ") { "${BlockPos.of(it.key).toShortString()}${it.value}" })
			else ""
		return aim
	}

	/** Whether a predicted landing (feet position right after the teleport) qualifies in [band]. */
	fun qualifies(
		cells: HideonleafCells,
		landing: DoubleArray,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		band: HideonleafEscapeBand,
		blocked: LongOpenHashSet,
	): Boolean = !landingScore(cells, landing[0], landing[1], landing[2], shulkerX, shulkerY, shulkerZ, band, blocked).isNaN()

	/** Shulker cell floor. Hypixel Hideonleafs are tiny, so the box centre sits only a little above the floor; an open full-size shell rises to +0.75. */
	private fun floorY(shulkerY: Double): Int = floor(shulkerY - SHELL_CENTER_MARGIN).toInt()

	/** Landing score in [band] (lower is better), or NaN when the landing does not qualify. */
	private fun landingScore(
		cells: HideonleafCells,
		x: Double,
		y: Double,
		z: Double,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		band: HideonleafEscapeBand,
		blocked: LongOpenHashSet,
	): Double {
		val dx = x - shulkerX
		val dz = z - shulkerZ
		val horizontal = sqrt(dx * dx + dz * dz)
		if (horizontal < band.minDistance) return reject(R_NEAR)
		if (horizontal > band.maxDistance) return reject(R_FAR)
		val bx = floor(x).toInt()
		val by = floor(y + 1.0E-6).toInt()
		val bz = floor(z).toInt()
		val standY = HideonleafRays.settle(cells, bx, by, bz, MAX_FALL) ?: return reject(R_NO_SETTLE)
		val floorY = floorY(shulkerY)
		val rise = standY - floorY
		if (rise > band.maxRise) return reject(R_HIGH)
		if (rise < -MAX_DROP) return reject(R_LOW)
		for (cy in standY..by + 1) {
			if (blocked.contains(BlockPos.asLong(bx, cy, bz))) return reject(R_BLOCKED)
		}
		// A wet landing makes the player swim (the fight then runs underwater); a void gap beside it can swallow the
		// player on a small landing error. Deep cliff edges only pay, so they win only when nothing else qualifies.
		if (!HideonleafRays.isDry(cells, bx, standY, bz)) return reject(R_WET)
		val edges = HideonleafRays.edgeColumns(cells, bx, standY, bz, EDGE_DEPTH, VOID_DEPTH)
		if (edges == HideonleafRays.VOID_EDGE) return reject(R_VOID_EDGE)
		val eyeY = HideonleafRays.feetY(cells, bx, standY, bz) + HideonleafRays.STAND_EYE_HEIGHT
		val sight = HideonleafRays.lineOfSight(cells, x, eyeY, z, shulkerX, shulkerY, shulkerZ)
		if (band.needsSight && !sight) return reject(R_NO_SIGHT)
		var walk = 0.0
		if (band.walkOut) {
			walk = walkOutLength(cells, x, standY, z, shulkerX, shulkerZ, horizontal)
			if (walk.isNaN()) {
				val key = BlockPos.asLong(bx, standY, bz)
				if (walkFails.size < MAX_WALK_FAIL_NOTES && key !in walkFails) walkFails[key] = "->${walkBlock ?: "?"}"
				return reject(R_NO_WALK)
			}
		}
		val far = if (horizontal > CLOSE_MAX_DISTANCE) (horizontal - CLOSE_MAX_DISTANCE) * FAR_COST else 0.0
		return abs(horizontal - IDEAL_DISTANCE) + far + (if (rise < 0) -rise * LOWER_COST else rise * RISE_COST) +
			(by - standY) * FALL_COST + edges * EDGE_COST + (if (sight) 0.0 else NO_SIGHT_COST) +
			if (band.walkOut) WALK_BASE_COST + walk * WALK_COST else 0.0
	}

	/**
	 * Length of the straight walk from a close landing ([x], [z] at feet cell [standY], [horizontal] from the shulker)
	 * directly away from the shulker until [WALK_OUT_TO] from it, or NaN when a sample on the way has no floor or is
	 * wet. The walk may step down one block once (off the leaves or ledge beside the shell); the fight's step back
	 * checks the same line before it walks.
	 */
	private fun walkOutLength(
		cells: HideonleafCells,
		x: Double,
		standY: Int,
		z: Double,
		shulkerX: Double,
		shulkerZ: Double,
		horizontal: Double,
	): Double {
		if (horizontal < 1.0E-3) return Double.NaN
		val ux = (x - shulkerX) / horizontal
		val uz = (z - shulkerZ) / horizontal
		val length = WALK_OUT_TO - horizontal
		var feetY = standY
		var along = WALK_STEP
		while (along <= length + 1.0E-6) {
			val bx = floor(x + ux * along).toInt()
			val bz = floor(z + uz * along).toInt()
			if (!walkable(cells, bx, feetY, bz)) {
				if (feetY != standY || !walkable(cells, bx, feetY - 1, bz)) {
					walkBlock = "[$bx,$feetY,$bz]"
					return Double.NaN
				}
				feetY--
			}
			along += WALK_STEP
		}
		return length + (standY - feetY) * WALK_STEP_DOWN_COST
	}

	/** Debug: the cell that stopped the last failed [walkOutLength]. */
	private var walkBlock: String? = null

	/** A dry cell the player can stand in. */
	fun walkable(cells: HideonleafCells, x: Int, y: Int, z: Int): Boolean =
		HideonleafRays.isStandable(cells, x, y, z) && HideonleafRays.isDry(cells, x, y, z)

	/**
	 * Safety of a ±2° neighbour landing that does not qualify in the band: it must still settle within [MAX_FALL]
	 * blocks, no deeper than [MAX_DROP] below the shulker floor and not beside a void gap. Otherwise a tiny aim or model
	 * error turns the escape into a fall.
	 */
	private fun safeNeighbour(cells: HideonleafCells, landing: DoubleArray, floorY: Int): Boolean {
		val bx = floor(landing[0]).toInt()
		val by = floor(landing[1] + 1.0E-6).toInt()
		val bz = floor(landing[2]).toInt()
		val standY = HideonleafRays.settle(cells, bx, by, bz, MAX_FALL) ?: return false
		if (standY < floorY - MAX_DROP) return false
		return HideonleafRays.edgeColumns(cells, bx, standY, bz, EDGE_DEPTH, VOID_DEPTH) != HideonleafRays.VOID_EDGE
	}

	/**
	 * Whether the ±2° neighbours of an instant-transmission look all end safely (see [safeNeighbour]); checked before
	 * the bot adopts a qualifying current look as its escape aim.
	 */
	fun lookSafe(
		cells: HideonleafCells,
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
		for (offset in 0 until NEIGHBOURS) {
			val direction = HideonleafRays.look(neighbourYaw(yaw, offset), neighbourPitch(pitch, offset))
			val landing = HideonleafAotv.predict(cells, feetX, feetY, feetZ, eyeHeight, direction[0], direction[1], direction[2], aotvRange)
				?: return false
			if (!safeNeighbour(cells, landing, floorY)) return false
		}
		return true
	}

	/**
	 * Standing feet position (x, real feet height, z) after a teleport whose predicted feet are [landing], or null when
	 * it would not settle within [MAX_FALL] blocks.
	 */
	fun standingFeet(cells: HideonleafCells, landing: DoubleArray): DoubleArray? {
		val bx = floor(landing[0]).toInt()
		val by = floor(landing[1] + 1.0E-6).toInt()
		val bz = floor(landing[2]).toInt()
		val standY = HideonleafRays.settle(cells, bx, by, bz, MAX_FALL) ?: return null
		return doubleArrayOf(landing[0], HideonleafRays.feetY(cells, bx, standY, bz), landing[2])
	}

	/** Etherwarp target of the fall guard: the block, the aim from the given eye and the predicted feet cell. */
	class Rescue(val target: Long, val yaw: Float, val pitch: Float, val landing: Long, val candidates: Int)

	/** A cell the fall guard may etherwarp onto: standable, dry, not in a shulker and not beside a void gap. */
	fun rescueLandingOk(cells: HideonleafCells, landing: Long, blocked: LongOpenHashSet): Boolean {
		val x = BlockPos.getX(landing)
		val y = BlockPos.getY(landing)
		val z = BlockPos.getZ(landing)
		if (!HideonleafRays.isStandable(cells, x, y, z) || !HideonleafRays.isDry(cells, x, y, z)) return false
		if (blocked.contains(landing) || blocked.contains(BlockPos.offset(landing, 0, 1, 0))) return false
		return HideonleafRays.edgeColumns(cells, x, y, z, EDGE_DEPTH, VOID_DEPTH) != HideonleafRays.VOID_EDGE
	}

	/**
	 * Fall guard: the nearest safe etherwarp landing around a falling player (the [Search.ether] scan without band
	 * rules), preferring landings near ([preferX], [preferY], [preferZ]) (the current target; NaN for none) and a small
	 * turn from the current look. Candidates are scored cheaply, then the best are verified with
	 * [HideonleafRays.aimAt] from the eye ([eyeX], [eyeY], [eyeZ]: one tick ahead) until one hits, all under
	 * [RESCUE_BUDGET_NANOS].
	 */
	fun rescue(
		cells: HideonleafCells,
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
					if (!HideonleafRays.isStandable(cached, x, y, z)) continue
					val cx = x + 0.5 - eyeX
					val cy = y - eyeY
					val cz = z + 0.5 - eyeZ
					val distance = sqrt(cx * cx + cy * cy + cz * cz)
					if (distance > etherRange) continue
					val landing = BlockPos.asLong(x, y, z)
					if (HideonleafRays.etherwarpLanding(cached, BlockPos.asLong(x, y - 1, z)) != landing) continue
					if (!rescueLandingOk(cached, landing, blocked)) continue
					var score = distance
					if (!preferX.isNaN()) {
						val px = x + 0.5 - preferX
						val pz = z + 0.5 - preferZ
						score += (sqrt(px * px + pz * pz) + abs(y - preferY) * 0.5) * RESCUE_PREFER_WEIGHT
					}
					if (!lookYaw.isNaN()) {
						val rotation = HideonleafRays.rotationTo(eyeX, eyeY, eyeZ, x + 0.5, y.toDouble(), z + 0.5)
						score += (abs(Mth.wrapDegrees(rotation[0] - lookYaw)) + abs(rotation[1] - lookPitch)) / RESCUE_DEGREES_PER_BLOCK
					}
					scores += score
					landings += landing
				}
			}
			if (System.nanoTime() - started > RESCUE_BUDGET_NANOS) break
		}
		val order = scores.indices.sortedBy { scores[it] }
		for ((checked, index) in order.withIndex()) {
			if (checked >= MAX_RESCUE_AIMS || System.nanoTime() - started > RESCUE_BUDGET_NANOS) break
			val landing = landings[index]
			val target = BlockPos.offset(landing, 0, -1, 0)
			val aim = HideonleafRays.aimAt(cached, eyeX, eyeY, eyeZ, target, etherRange) ?: continue
			return Rescue(target, aim[0], aim[1], landing, order.size)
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
		val cells: HideonleafCells,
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
		val deadline: Long,
	) {
		val floorY = floorY(shulkerY)
		var budgetHit = false
			private set
		val gridCount: Int
			get() = gridSize

		/** True once the search's total budget is used up (sticky). */
		fun expired(): Boolean {
			if (!budgetHit && System.nanoTime() > deadline) budgetHit = true
			return budgetHit
		}

		private val gridYaw = FloatArray(YAW_ORDER.size * PITCHES.size)
		private val gridPitch = FloatArray(gridYaw.size)
		private val gridLanding = arrayOfNulls<DoubleArray>(gridYaw.size)
		private var gridSize = 0

		/** Predicts every grid rotation once (until [deadline]); the bands only re-score these landings. */
		fun predictGrid(gridDeadline: Long) {
			val baseYaw = if (lookYaw.isNaN()) 0.0f else Mth.wrapDegrees(lookYaw)
			for (offset in YAW_ORDER) {
				val yaw = Mth.wrapDegrees(baseYaw + offset * YAW_STEP)
				for (pitch in PITCHES) {
					gridYaw[gridSize] = yaw
					gridPitch[gridSize] = pitch
					gridLanding[gridSize] = predict(yaw, pitch)
					gridSize++
				}
				if (System.nanoTime() > gridDeadline) break
			}
		}

		fun aotv(band: HideonleafEscapeBand): HideonleafEscapeAim? {
			val top = ArrayList<Candidate>(TOP_CANDIDATES + 1)
			for (i in 0 until gridSize) {
				if ((i and 31) == 0 && expired()) break
				val landing = gridLanding[i]
				if (landing == null) {
					rejects[R_NO_LANDING]++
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
						rejects[R_UNSAFE]++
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
						candidate.robust = 0
					} else {
						candidate.robust = robustness(candidate.yaw, candidate.pitch, band)
					}
				}
				if (candidate.robust == UNSAFE) {
					rejects[R_UNSAFE]++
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

		fun ether(band: HideonleafEscapeBand, etherRange: Double): HideonleafEscapeAim? {
			val eyeX = feetX
			val eyeY = feetY + HideonleafRays.SNEAK_EYE_HEIGHT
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
					for (y in floorY + band.maxRise downTo floorY - MAX_ETHER_DROP) {
						if (!HideonleafRays.isStandable(cells, x, y, z) || !HideonleafRays.isDry(cells, x, y, z)) continue
						val target = BlockPos.asLong(x, y - 1, z)
						if (HideonleafRays.etherwarpLanding(cells, target) != BlockPos.asLong(x, y, z)) continue
						val landing = doubleArrayOf(x + 0.5, y.toDouble(), z + 0.5)
						val score = score(landing, band)
						if (score.isNaN()) continue
						val feet = HideonleafRays.feetY(cells, x, y, z)
						val rotation = HideonleafRays.rotationTo(eyeX, eyeY, eyeZ, x + 0.5, feet, z + 0.5)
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
				val aim = HideonleafRays.aimAt(cells, eyeX, eyeY, eyeZ, target, etherRange)
				if (aim == null) {
					rejects[R_ETHER_NO_AIM]++
					continue
				}
				return HideonleafEscapeAim(HideonleafStepKind.ETHER, aim[0], aim[1], landing[0], landing[1], landing[2], target, band)
			}
			return null
		}

		private fun predict(yaw: Float, pitch: Float): DoubleArray? {
			val direction = HideonleafRays.look(yaw, pitch)
			return HideonleafAotv.predict(cells, feetX, feetY, feetZ, eyeHeight, direction[0], direction[1], direction[2], aotvRange)
		}

		private fun score(landing: DoubleArray, band: HideonleafEscapeBand): Double =
			landingScore(cells, landing[0], landing[1], landing[2], shulkerX, shulkerY, shulkerZ, band, blocked)

		/**
		 * Number of ±2° neighbours that qualify in [band], or [UNSAFE] when one has no landing at all or would end in a
		 * fall (see [safeNeighbour]): such an aim is never clicked, however good its own landing.
		 */
		private fun robustness(yaw: Float, pitch: Float, band: HideonleafEscapeBand): Int {
			var count = 0
			for (offset in 0 until NEIGHBOURS) {
				val landing = predict(neighbourYaw(yaw, offset), neighbourPitch(pitch, offset)) ?: return UNSAFE
				if (!score(landing, band).isNaN()) {
					count++
				} else if (!safeNeighbour(cells, landing, floorY)) {
					return UNSAFE
				}
			}
			return count
		}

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
				HideonleafStepKind.AOTV, candidate.yaw, candidate.pitch, landing[0], landing[1], landing[2], HideonleafRays.NONE, band,
			)
		}
	}

	/** Memoises cell lookups for one search; the transmission model reads the same few hundred cells many times. */
	private class CachedCells(private val cells: HideonleafCells) : HideonleafCells {
		private val cache = Long2ObjectOpenHashMap<HideonleafBlockInfo>(1024)

		override fun info(x: Int, y: Int, z: Int): HideonleafBlockInfo {
			val key = BlockPos.asLong(x, y, z)
			val cached = cache.get(key)
			if (cached != null) return cached
			val info = cells.info(x, y, z)
			cache.put(key, info)
			return info
		}
	}

	/**
	 * Preferred horizontal landing distance: close to the shell (recorded fights stood about 3–4 blocks away) yet
	 * far enough above the 3.3-block minimum that the ±2° robustness check still lands within the band.
	 */
	private const val IDEAL_DISTANCE = 3.8
	/** Landings farther than this pay [FAR_COST] per block on top of the distance error. */
	private const val CLOSE_MAX_DISTANCE = 4.3
	private const val FAR_COST = 1.0
	/** Below the smallest Hideonleaf half-height, so floor(centerY - margin) is the cell floor for tiny and full shells. */
	private const val SHELL_CENTER_MARGIN = 0.05
	private const val MAX_FALL = 3
	/** Deepest landing below the shulker cell floor that still counts as a fight position. */
	private const val MAX_DROP = 6
	private const val MAX_ETHER_DROP = 4
	private const val MAX_ETHER_AIMS = 12
	private const val LOWER_COST = 0.35
	/** A landing one cell above the shulker floor (fallback bands only) costs about a block of distance error. */
	private const val RISE_COST = 1.0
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
	 * [WALK] landings: the walk out ends this far from the shulker (the fight's step back target 3.6 plus its 1.0 check
	 * margin), sampled every [WALK_STEP]; they pay [WALK_BASE_COST] plus [WALK_COST] per block walked.
	 */
	private const val WALK_OUT_TO = 4.6
	private const val WALK_STEP = 0.25
	private const val WALK_BASE_COST = 2.0
	private const val WALK_COST = 1.0
	private const val WALK_STEP_DOWN_COST = 1.0
	private const val MAX_WALK_FAIL_NOTES = 8
	private const val ROBUST_DEGREES = 2.0f
	private const val NEIGHBOURS = 4
	private const val TOP_CANDIDATES = 6
	private const val YAW_BITS = 5
	private const val YAW_STEPS = 1 shl YAW_BITS
	private const val YAW_STEP = 360.0f / YAW_STEPS
	/** Time for the transmission grid, and for the whole search including robustness checks and etherwarp bands. */
	private const val GRID_BUDGET_NANOS = 4_000_000L
	private const val BUDGET_NANOS = 8_000_000L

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
	private const val R_COUNT = 13
	private val REJECT_NAMES = arrayOf(
		"noLanding", "near", "far", "noSettle", "high", "low", "blocked", "wet", "voidEdge", "noSight", "unsafeNeighbour", "etherNoAim", "noWalkOut",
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

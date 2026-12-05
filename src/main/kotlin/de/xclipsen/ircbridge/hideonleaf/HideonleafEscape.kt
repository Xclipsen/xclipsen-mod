package de.xclipsen.ircbridge.hideonleaf

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/** kind is AOTV or ETHER; target is the etherwarp target block for ETHER, else HideonleafRays.NONE. Landing = predicted feet position. */
internal class HideonleafEscapeAim(
	val kind: HideonleafStepKind,
	val yaw: Float,
	val pitch: Float,
	val landingX: Double,
	val landingY: Double,
	val landingZ: Double,
	val target: Long,
)

/**
 * Escape teleport out of a Hideonleaf's cell. A landing qualifies when its feet are 4–8 blocks horizontally from the
 * shulker centre, at most on the shulker cell floor (same level or lower), it stands or settles within [MAX_FALL]
 * blocks, the standing eye sees the shulker centre and no feet/head/fall cell is a shulker cell.
 *
 * Instant transmission is searched first on a fixed yaw × pitch grid (the yaws next to the current look first, then
 * bit-reversed, so a grid cut short by the budget still covers all directions). Candidates score by distance to 5.5,
 * blocks below the shulker level, fall and rotation from the optional current look. The best few are checked for
 * robustness (±2° yaw and pitch must qualify too) and pay per failing neighbour, so a tiny aim error cannot turn the
 * escape into a full-range teleport. A robust great candidate returns immediately. Etherwarp onto a block in the
 * same band is the fallback. Runs on the client thread; the grid stops after [BUDGET_NANOS].
 */
internal object HideonleafEscape {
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
	): HideonleafEscapeAim? {
		val search = Search(CachedCells(cells), feetX, feetY, feetZ, eyeHeight, shulkerX, shulkerY, shulkerZ, aotvRange, blocked, lookYaw, lookPitch)
		return search.aotv(System.nanoTime() + BUDGET_NANOS) ?: search.ether(etherRange)
	}

	private class Candidate(val yaw: Float, val pitch: Float, val score: Double, val landing: DoubleArray) {
		var robust = -1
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
	) {
		/** Shulker cell floor. Hypixel Hideonleafs are tiny, so the box centre sits only a little above the floor; an open full-size shell rises to +0.75. */
		val floorY = floor(shulkerY - SHELL_CENTER_MARGIN).toInt()
		private var landing: DoubleArray? = null

		fun aotv(deadline: Long): HideonleafEscapeAim? {
			val top = ArrayList<Candidate>(TOP_CANDIDATES + 1)
			val baseYaw = if (lookYaw.isNaN()) 0.0f else Mth.wrapDegrees(lookYaw)
			grid@ for (offset in YAW_ORDER) {
				val yaw = Mth.wrapDegrees(baseYaw + offset * YAW_STEP)
				for (pitch in PITCHES) {
					val score = evaluate(yaw, pitch)
					if (score.isNaN()) continue
					val total = score + rotationCost(yaw, pitch)
					val candidate = Candidate(yaw, pitch, total, landing!!)
					if (total < GREAT_SCORE) {
						candidate.robust = robustness(yaw, pitch)
						if (candidate.robust == NEIGHBOURS) return aim(candidate)
					}
					insert(top, candidate)
				}
				if (System.nanoTime() > deadline) break@grid
			}
			var best: Candidate? = null
			var bestScore = Double.MAX_VALUE
			for (candidate in top) {
				if (candidate.robust < 0) candidate.robust = robustness(candidate.yaw, candidate.pitch)
				val score = candidate.score + (NEIGHBOURS - candidate.robust) * FRAGILE_COST
				if (score < bestScore) {
					bestScore = score
					best = candidate
				}
			}
			return best?.let(::aim)
		}

		fun ether(etherRange: Double): HideonleafEscapeAim? {
			val eyeX = feetX
			val eyeY = feetY + HideonleafRays.SNEAK_EYE_HEIGHT
			val eyeZ = feetZ
			val centerX = floor(shulkerX).toInt()
			val centerZ = floor(shulkerZ).toInt()
			val reach = MAX_DISTANCE.toInt() + 1
			val found = ArrayList<Candidate>()
			for (dx in -reach..reach) {
				for (dz in -reach..reach) {
					val x = centerX + dx
					val z = centerZ + dz
					for (y in floorY downTo floorY - MAX_ETHER_DROP) {
						if (!HideonleafRays.isStandable(cells, x, y, z)) continue
						val target = BlockPos.asLong(x, y - 1, z)
						if (HideonleafRays.etherwarpLanding(cells, target) != BlockPos.asLong(x, y, z)) continue
						val score = landingScore(x + 0.5, y.toDouble(), z + 0.5)
						if (score.isNaN()) continue
						val rotation = HideonleafRays.rotationTo(eyeX, eyeY, eyeZ, x + 0.5, y.toDouble(), z + 0.5)
						found += Candidate(rotation[0], rotation[1], score + rotationCost(rotation[0], rotation[1]), doubleArrayOf(x + 0.5, y.toDouble(), z + 0.5))
						break
					}
				}
			}
			found.sortBy { it.score }
			for (candidate in found.take(MAX_ETHER_AIMS)) {
				val landing = candidate.landing
				val target = BlockPos.asLong(floor(landing[0]).toInt(), landing[1].toInt() - 1, floor(landing[2]).toInt())
				val aim = HideonleafRays.aimAt(cells, eyeX, eyeY, eyeZ, target, etherRange) ?: continue
				return HideonleafEscapeAim(HideonleafStepKind.ETHER, aim[0], aim[1], landing[0], landing[1], landing[2], target)
			}
			return null
		}

		/** Landing score of an instant transmission aim (NaN when it does not qualify); the landing is kept in [landing]. */
		private fun evaluate(yaw: Float, pitch: Float): Double {
			val direction = HideonleafRays.look(yaw, pitch)
			val predicted = HideonleafAotv.predict(cells, feetX, feetY, feetZ, eyeHeight, direction[0], direction[1], direction[2], aotvRange)
				?: return Double.NaN
			landing = predicted
			return landingScore(predicted[0], predicted[1], predicted[2])
		}

		private fun robustness(yaw: Float, pitch: Float): Int {
			var count = 0
			if (!evaluate(Mth.wrapDegrees(yaw + ROBUST_DEGREES), pitch).isNaN()) count++
			if (!evaluate(Mth.wrapDegrees(yaw - ROBUST_DEGREES), pitch).isNaN()) count++
			if (!evaluate(yaw, (pitch + ROBUST_DEGREES).coerceAtMost(90.0f)).isNaN()) count++
			if (!evaluate(yaw, (pitch - ROBUST_DEGREES).coerceAtLeast(-90.0f)).isNaN()) count++
			return count
		}

		private fun landingScore(x: Double, y: Double, z: Double): Double {
			if (y > floorY + 0.5) return Double.NaN
			val dx = x - shulkerX
			val dz = z - shulkerZ
			val horizontal = sqrt(dx * dx + dz * dz)
			if (horizontal < MIN_DISTANCE || horizontal > MAX_DISTANCE) return Double.NaN
			val bx = floor(x).toInt()
			val by = floor(y + 1.0E-6).toInt()
			val bz = floor(z).toInt()
			val standY = HideonleafRays.settle(cells, bx, by, bz, MAX_FALL) ?: return Double.NaN
			for (cy in standY..by + 1) {
				if (blocked.contains(BlockPos.asLong(bx, cy, bz))) return Double.NaN
			}
			if (!HideonleafRays.lineOfSight(cells, x, standY + HideonleafRays.STAND_EYE_HEIGHT, z, shulkerX, shulkerY, shulkerZ)) return Double.NaN
			return abs(horizontal - IDEAL_DISTANCE) + (floorY - standY) * LOWER_COST + (by - standY) * FALL_COST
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

		private fun aim(candidate: Candidate): HideonleafEscapeAim {
			val landing = candidate.landing
			return HideonleafEscapeAim(HideonleafStepKind.AOTV, candidate.yaw, candidate.pitch, landing[0], landing[1], landing[2], HideonleafRays.NONE)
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

	private const val MIN_DISTANCE = 4.0
	private const val MAX_DISTANCE = 8.0
	private const val IDEAL_DISTANCE = 5.5
	/** Below the smallest Hideonleaf half-height, so floor(centerY - margin) is the cell floor for tiny and full shells. */
	private const val SHELL_CENTER_MARGIN = 0.05
	private const val MAX_FALL = 3
	private const val MAX_ETHER_DROP = 4
	private const val MAX_ETHER_AIMS = 12
	private const val LOWER_COST = 0.35
	private const val FALL_COST = 0.25
	private const val ROTATION_COST = 0.6
	private const val FRAGILE_COST = 1.2
	private const val GREAT_SCORE = 0.6
	private const val ROBUST_DEGREES = 2.0f
	private const val NEIGHBOURS = 4
	private const val TOP_CANDIDATES = 6
	private const val YAW_BITS = 5
	private const val YAW_STEPS = 1 shl YAW_BITS
	private const val YAW_STEP = 360.0f / YAW_STEPS
	private const val BUDGET_NANOS = 1_200_000L

	/** Yaw step offsets from the current look: 0, ±1, ±2, then 180°, 90°, 270°, 45°, ... */
	private val YAW_ORDER: IntArray = run {
		val near = intArrayOf(0, 1, YAW_STEPS - 1, 2, YAW_STEPS - 2)
		val spread = (0 until YAW_STEPS).map { Integer.reverse(it) ushr (Int.SIZE_BITS - YAW_BITS) }.filter { it !in near }
		near + spread
	}

	/** Mostly shallow downward pitches: on flat ground a 4–8 block teleport ends where the eye ray meets the floor. */
	private val PITCHES = floatArrayOf(-10.0f, 0.0f, 7.0f, 12.0f, 16.0f, 20.0f, 25.0f, 31.0f, 39.0f, 52.0f, 68.0f)
}

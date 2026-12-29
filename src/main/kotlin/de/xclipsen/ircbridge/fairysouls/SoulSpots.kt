package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.Transmission
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkEdges
import de.xclipsen.ircbridge.automation.travel.WalkMotion
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.hypot

/** An exact place for the feet to click a soul from. Its [cell] is the one to go to, the rest is up to small sneaked steps. */
internal class SoulSpot(
	val cell: Long, val x: Double, val y: Double, val z: Double,
	/** The click goes out crouched: at an edge, and wherever only the lower eyes see the soul. */
	val sneaks: Boolean,
	/** The click goes out in a jump on the spot. */
	val hops: Boolean,
	/** With a free look at the soul's head ([SoulStands.isClear]). */
	val isClear: Boolean = true,
)

/**
 * The exact places a soul's armor stand [box] can be clicked from where no middle of a cell will do ([SoulStands]): beside the
 * middle, at an edge and sneaking out over it, and in a jump on the spot. The reach and the free sight are the same everywhere.
 * For one stand as it hangs now, pure.
 */
internal class SoulSpots(private val cells: WarpCells, private val sight: SoulSight, private val box: AABB) {
	/** Where a look can be told to end in a full block without the game's exact shapes; most of them do. */
	private val quickSight = SoulSight { from, to -> !meetsWall(from, to) && sight.isFree(from, to) }
	private val walls = HashMap<Long, Boolean>()

	/** The best spot of every cell that has one and is none of [without]: of those with a free look at the head, or [clear] being false of the others. */
	fun find(without: Set<Long> = emptySet(), clear: Boolean = true): Map<Long, SoulSpot> = eachCell(without, UPPER_EYES) { cell, x, feet, z ->
		var best: SoulSpot? = null
		var least = Double.MAX_VALUE
		for (offset in OFFSETS) for (sneaks in POSES) {
			val far = hypot(offset[0], offset[1]) * FAR_COST
			if (far >= least) continue
			val px = x + offset[0]
			val pz = z + offset[1]
			val y = rest(px, feet, pz)
			if (y.isNaN() || rest(x + offset[0] / 2, feet, z + offset[1] / 2).isNaN()) continue
			val edge = isEdge(px, y, pz)
			val cost = far + if (!sneaks) (if (edge) EDGE_COST else 0.0) else SNEAK_COST
			if (cost >= least || !sees(px, y, pz, sneaks, clear) || !clear && isClear(px, y, pz, sneaks)) continue
			val beside = BESIDE.count { sees(px + it[0], y, pz + it[1], sneaks, clear) || !isSteady(px + it[0], y, pz + it[1], sneaks) }
			val all = cost + (BESIDE.size - beside) * TIGHT_COST
			if (all >= least) continue
			least = all
			best = SoulSpot(cell, px, y, pz, sneaks, hops = false, isClear = clear)
		}
		best
	}

	/** The spots to jump on: with the soul in the crosshair for some ticks of the jump, and no edge near. */
	fun findHops(physics: WalkPhysics, without: Set<Long> = emptySet(), clear: Boolean = true): Map<Long, SoulSpot> = eachCell(without, UPPER_EYES + physics.jumpHeight) { cell, x, feet, z ->
		var best: SoulSpot? = null
		var most = 0
		for (offset in HOP_OFFSETS) {
			val px = x + offset[0]
			val pz = z + offset[1]
			val y = rest(px, feet, pz)
			if (y.isNaN()) continue
			val ticks = hop(px, y, pz, physics, clear)?.ticks ?: continue
			if (ticks <= most || !clear && hop(px, y, pz, physics) != null) continue
			most = ticks
			best = SoulSpot(cell, px, y, pz, sneaks = false, hops = true, isClear = clear)
		}
		best
	}

	private inline fun eachCell(without: Set<Long>, highestEyes: Double, spot: (cell: Long, x: Double, feet: Double, z: Double) -> SoulSpot?): Map<Long, SoulSpot> {
		val found = LinkedHashMap<Long, SoulSpot>()
		val near = SoulStands.REACH + FARTHEST - 0.5
		for (cx in Mth.floor(box.minX - near)..Mth.floor(box.maxX + near)) for (cz in Mth.floor(box.minZ - near)..Mth.floor(box.maxZ + near)) {
			for (cy in Mth.floor(box.minY - SoulStands.REACH - highestEyes)..Mth.floor(box.maxY + SoulStands.REACH - LOWER_EYES) + 1) {
				val cell = BlockPos.asLong(cx, cy, cz)
				if (cell in without || !WalkCells.standable(cells, cx, cy, cz)) continue
				spot(cell, cx + 0.5, WalkCells.feetY(cells, cx, cy, cz), cz + 0.5)?.let { found[cell] = it }
			}
		}
		return found
	}

	/** Whether the soul can be clicked by a body that rests at feet ([x], [y], [z]), crouched if it [sneaks], and that is safe there; [clear]: only with a free look at the head. */
	fun sees(x: Double, y: Double, z: Double, sneaks: Boolean, clear: Boolean = false): Boolean {
		val eyes = eyes(x, y, z, sneaks)
		if (box.distanceToSqr(eyes) > SoulStands.REACH * SoulStands.REACH || !isSteady(x, y, z, sneaks)) return false
		return (!clear || SoulStands.isClear(quickSight, eyes, box)) && SoulStands.sees(quickSight, eyes, box)
	}

	private fun isClear(x: Double, y: Double, z: Double, sneaks: Boolean): Boolean = SoulStands.isClear(quickSight, eyes(x, y, z, sneaks), box)

	private fun eyes(x: Double, y: Double, z: Double, sneaks: Boolean) = Vec3(x, y + if (sneaks) LOWER_EYES else UPPER_EYES, z)

	/** A body at rest there stays: it has room, ground and no harm, and stands up only with its middle well over the ground. */
	private fun isSteady(x: Double, y: Double, z: Double, sneaks: Boolean): Boolean {
		val rests = rest(x, y, z)
		return abs(rests - y) < LEVEL && !SoulStands.isInside(x, y, z, box, BESIDE_STAND) && (sneaks || abs(floor(x, y, z, MIDDLE) - y) < LEVEL)
	}

	/** Where the feet of a body at ([x], [z]) rest, a step up or down from [feet] at most; NaN where it has no room, no hold or harm. */
	private fun rest(x: Double, feet: Double, z: Double): Double {
		val y = floor(x, feet, z, WalkCells.BODY_HALF_WIDTH)
		// It has to hold on to what carries it by more than a hair.
		if (y.isNaN() || floor(x, feet, z, WalkCells.BODY_HALF_WIDTH - HOLD) != y || !Transmission.noCollision(cells, x, y, z)) return Double.NaN
		overColumns(x, z, WalkCells.BODY_HALF_WIDTH) { cx, cz ->
			for (cy in Mth.floor(y + LEVEL)..Mth.floor(y + 1.0)) if (cells.flags(cx, cy, cz) and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN or WarpBlocks.WATER) != 0) return Double.NaN
		}
		return y
	}

	/** The highest floor under a body of [half] a width at ([x], [z]), at most a step above or below [feet]; NaN without one, or on one that hurts. */
	private fun floor(x: Double, feet: Double, z: Double, half: Double): Double {
		var best = Double.NaN
		var hurts = false
		overColumns(x, z, half) { cx, cz ->
			for (cy in Mth.floor(feet + WalkCells.STEP_HEIGHT) downTo Mth.floor(feet - WalkCells.STEP_HEIGHT) - 1) {
				val info = cells.info(cx, cy, cz)
				val top = info.topUnder(x - half - cx, z - half - cz, x + half - cx, z + half - cz)
				if (top <= 0.0 || abs(cy + top - feet) > WalkCells.STEP_HEIGHT || !best.isNaN() && cy + top <= best) continue
				best = cy + top
				hurts = info.flags and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0
			}
		}
		return if (hurts) Double.NaN else best
	}

	/** Something beside the feet is lower than a step: a careless one would fall. */
	private fun isEdge(x: Double, y: Double, z: Double): Boolean {
		overColumns(x, z, EDGE) { cx, cz -> if (!WalkEdges.supported(cells, cx + 0.5, y, cz + 0.5)) return true }
		return false
	}

	private inline fun overColumns(x: Double, z: Double, half: Double, each: (Int, Int) -> Unit) {
		for (cx in Mth.floor(x - half + LEVEL)..Mth.floor(x + half - LEVEL)) for (cz in Mth.floor(z - half + LEVEL)..Mth.floor(z + half - LEVEL)) each(cx, cz)
	}

	/** Where to look before a jump on the spot so that the crosshair is on the soul on the way, and for how many ticks. */
	class Hop(val yaw: Float, val pitch: Float, val ticks: Int)

	/** The best [Hop] of a body at rest at feet ([x], [y], [z]); null when it does not work from there, or an edge is near. [clear]: only with a free look at the head. */
	fun hop(x: Double, y: Double, z: Double, physics: WalkPhysics, clear: Boolean = true): Hop? {
		if (isEdge(x, y, z) || SoulStands.isInside(x, y, z, box, BESIDE_STAND)) return null
		val eyes = jump(x, y, z, physics).map { Vec3(x, it + UPPER_EYES, z) }
			.filter { box.distanceToSqr(it) <= SoulStands.REACH * SoulStands.REACH && (!clear || SoulStands.isClear(quickSight, it, box)) }
		if (eyes.size < HOP_TICKS) return null
		return eyes.mapNotNull { eye ->
			val at = SoulStands.glance(quickSight, eye, box) ?: return@mapNotNull null
			val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, at.x, at.y, at.z)
			// The camera ends up a little beside it, and right along an edge that would be a look at the block.
			val looks = TURNS.map { EtherwarpRays.look(rotation[0] + it, rotation[1]).let { look -> Vec3(look[0], look[1], look[2]) } }
			Hop(rotation[0], rotation[1], eyes.count { from -> looks.all { SoulStands.isOn(quickSight, from, it, box) } })
		}.maxByOrNull { it.ticks }?.takeIf { it.ticks >= HOP_TICKS }
	}

	/** The heights of the feet, tick by tick, from the ground up and down again. */
	private fun jump(x: Double, y: Double, z: Double, physics: WalkPhysics): List<Double> {
		val body = WalkMotion(cells)
		body.place(x, y, z)
		body.gravity = physics.gravity
		body.jumpStrength = physics.jumpStrength
		val heights = ArrayList<Double>()
		do {
			body.tick(0.0, 0.0, jump = heights.isEmpty())
			heights += body.y
		} while (!body.onGround && heights.size < MOST_JUMP_TICKS)
		return heights
	}

	/** Samples of the line in cells filled by a block: whatever else it meets, it ends there. */
	private fun meetsWall(from: Vec3, to: Vec3): Boolean {
		val steps = (from.distanceTo(to) / WALL_STEP).toInt() + 1
		var last = Long.MIN_VALUE
		for (step in 0 until steps) {
			val share = step.toDouble() / steps
			val cell = BlockPos.asLong(Mth.floor(Mth.lerp(share, from.x, to.x)), Mth.floor(Mth.lerp(share, from.y, to.y)), Mth.floor(Mth.lerp(share, from.z, to.z)))
			if (cell == last) continue
			last = cell
			if (walls.getOrPut(cell) { cells.info(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell)).aotv and TransmissionFlags.FULL_CUBE != 0 }) return true
		}
		return false
	}

	private companion object {
		const val UPPER_EYES = WalkCells.EYE_HEIGHT
		const val LOWER_EYES = EtherwarpRays.SNEAK_EYE_HEIGHT

		/** As far as a sneaking body gets over the rim of a block with a hold on it of [HOLD]. */
		const val FARTHEST = 0.72
		const val HOLD = 0.06

		/** Along each side, from the middle of a cell: beside a wall, at the edge, and over it. */
		val SHIFTS = doubleArrayOf(0.0, 0.2, 0.4, 0.55, FARTHEST).flatMap { if (it == 0.0) listOf(it) else listOf(-it, it) }
		val OFFSETS = SHIFTS.flatMap { x -> SHIFTS.map { z -> doubleArrayOf(x, z) } }.sortedBy { hypot(it[0], it[1]) }
		val HOP_OFFSETS = OFFSETS.filter { maxOf(abs(it[0]), abs(it[1])).let { side -> side == 0.0 || side == HOP_SHIFT } }
		const val HOP_SHIFT = 0.2
		val POSES = booleanArrayOf(false, true)

		/** The feet come to rest about this close to the spot. */
		const val NEAR = 0.08
		val BESIDE = listOf(doubleArrayOf(-NEAR, 0.0), doubleArrayOf(NEAR, 0.0), doubleArrayOf(0.0, -NEAR), doubleArrayOf(0.0, NEAR))

		/** What a spot has against it: upright without an edge near is best, then crouched, and upright at an edge only without those. */
		const val FAR_COST = 0.5
		const val SNEAK_COST = 1.0
		const val EDGE_COST = 2.0
		const val TIGHT_COST = 0.6
		const val EDGE = 0.45

		/** The middle of an upright body stays over the ground by this much. */
		const val MIDDLE = 0.04
		const val BESIDE_STAND = 0.05
		const val LEVEL = 1.0E-3

		/** The click is chosen in one tick and goes out in the next. */
		const val HOP_TICKS = 3

		/** Degrees. */
		val TURNS = floatArrayOf(0.0f, -0.3f, 0.3f).toList()
		const val MOST_JUMP_TICKS = 30
		const val WALL_STEP = 0.2
	}
}

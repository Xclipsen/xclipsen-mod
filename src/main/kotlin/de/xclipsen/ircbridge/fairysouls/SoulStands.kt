package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.LiquidCells
import de.xclipsen.ircbridge.automation.travel.ReachStands
import de.xclipsen.ircbridge.automation.travel.WalkCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/** Whether nothing the crosshair would stop at lies between two points: the outlines of the blocks, as the game's own pick sees them. */
internal fun interface SoulSight {
	fun isFree(from: Vec3, to: Vec3): Boolean
}

/** From which cells, and where to, a soul's armor stand can be clicked ([SoulSpots]: from which exact places in them). Pure. */
internal object SoulStands {
	/**
	 * The feet cells the armor stand [box] can be clicked from, none of them inside it or one of [without]: those that reach it
	 * from wherever in the cell the feet come to rest, and only without any, those that do from about their middle. From the
	 * middle [sight] has to be free as well.
	 */
	fun find(cells: WarpCells, sight: SoulSight, box: AABB, without: Set<Long> = emptySet()): LongOpenHashSet =
		find(cells, sight, box, without, STAND_REACH).ifEmpty { find(cells, sight, box, without, MIDDLE_REACH) }

	private fun find(cells: WarpCells, sight: SoulSight, box: AABB, without: Set<Long>, reach: Double): LongOpenHashSet {
		val stands = LongOpenHashSet()
		for (part in PARTS) {
			val y = box.minY + (box.maxY - box.minY) * part
			stands.addAll(ReachStands.find(cells, (box.minX + box.maxX) / 2, y, (box.minZ + box.maxZ) / 2, reach))
		}
		val all = stands.iterator()
		while (all.hasNext()) {
			val cell = all.nextLong()
			if (cell in without || isInside(cells, cell, box) || aim(sight, eyeOver(cells, cell), box) == null) all.remove()
		}
		return stands
	}

	private fun eyeOver(cells: WarpCells, cell: Long): Vec3 =
		Vec3(BlockPos.getX(cell) + 0.5, WalkCells.feetY(cells, cell) + WalkCells.EYE_HEIGHT, BlockPos.getZ(cell) + 0.5)

	/** The cell of a body with its feet at ([x], [y], [z]), as [find] and the way there name it: on a slab the one above. */
	fun cellOf(cells: WarpCells, x: Double, y: Double, z: Double): Long? = LiquidCells.standingCell(cells, x, y, z)

	/**
	 * Where on [box] to look from an eye at [eye] to click it, in [sight] and within the reach, or null: the nearest place on
	 * the way to its middle axis, and only without any there, one on the way to its corners.
	 */
	fun aim(sight: SoulSight, eye: Vec3, box: AABB): Vec3? {
		if (box.distanceToSqr(eye) > REACH * REACH) return null
		if (box.contains(eye)) return Vec3((box.minX + box.maxX) / 2, (box.minY + box.maxY) / 2, (box.minZ + box.maxZ) / 2)
		return nearest(sight, eye, box, AXIS) ?: nearest(sight, eye, box, CORNERS)
	}

	private fun nearest(sight: SoulSight, eye: Vec3, box: AABB, parts: List<Vec3>): Vec3? {
		var best: Vec3? = null
		var bestDistance = REACH * REACH
		for (part in parts) {
			val face = face(eye, box, part)
			val distance = face.distanceToSqr(eye)
			if (distance > bestDistance || !sight.isFree(eye, face)) continue
			best = face
			bestDistance = distance
		}
		return best
	}

	/** Where a look from [eye] to the point of [box] at [part] (shares of its size) enters it. */
	private fun face(eye: Vec3, box: AABB, part: Vec3): Vec3 {
		val dx = box.minX + (box.maxX - box.minX) * part.x - eye.x
		val dy = box.minY + (box.maxY - box.minY) * part.y - eye.y
		val dz = box.minZ + (box.maxZ - box.minZ) * part.z - eye.z
		val share = maxOf(enters(eye.x, dx, box.minX, box.maxX), enters(eye.y, dy, box.minY, box.maxY), enters(eye.z, dz, box.minZ, box.maxZ))
		return Vec3(eye.x + dx * share, eye.y + dy * share, eye.z + dz * share)
	}

	private fun enters(from: Double, way: Double, min: Double, max: Double): Double =
		if (from < min) (min - from) / way else if (from > max) (max - from) / way else 0.0

	/** Whether a look from [eye] along [look] (one block long) meets [box] in [sight] and within the reach. */
	fun isOn(sight: SoulSight, eye: Vec3, look: Vec3, box: AABB): Boolean =
		box.contains(eye) || box.clip(eye, eye.add(look.scale(REACH))).map { sight.isFree(eye, it) }.orElse(false)

	/** Whether a body in [cell], wherever in it the feet come to rest, may stand in [box]. */
	private fun isInside(cells: WarpCells, cell: Long, box: AABB): Boolean =
		isInside(BlockPos.getX(cell) + 0.5, WalkCells.feetY(cells, cell), BlockPos.getZ(cell) + 0.5, box, REST_SLACK)

	/** Whether a body at feet ([x], [y], [z]) stands in [box] or less than [slack] beside it. */
	fun isInside(x: Double, y: Double, z: Double, box: AABB, slack: Double): Boolean {
		val apart = WalkCells.BODY_HALF_WIDTH + (box.maxX - box.minX) / 2 + slack
		return y < box.maxY && y + BODY_HEIGHT > box.minY && abs(x - (box.minX + box.maxX) / 2) < apart && abs(z - (box.minZ + box.maxZ) / 2) < apart
	}

	/** Vanilla's reach for entities, from the eye to the hitbox. */
	const val REACH = 3.0

	/** From the eye to the middle axis of the hitbox, which is a quarter of a block behind its face. */
	private const val STAND_REACH = 3.1

	/** As [ReachStands] takes half a block off for the feet's place in the cell: 3 blocks from its middle to the axis. */
	private const val MIDDLE_REACH = 3.5
	private const val BODY_HEIGHT = 1.8

	/** Feet rarely come to rest farther from the middle of their cell. */
	private const val REST_SLACK = 0.2
	private val PARTS = doubleArrayOf(0.5, 0.85, 0.15, 0.7, 0.3).toList()
	private val AXIS = PARTS.map { Vec3(0.5, it, 0.5) }

	/** Not quite at the sides: the camera is exact, but not to the last digit. */
	private val SIDES = doubleArrayOf(0.12, 0.5, 0.88).toList()
	private val CORNERS = SIDES.flatMap { x -> SIDES.flatMap { z -> PARTS.map { y -> Vec3(x, y, z) } } }.filter { it.x != 0.5 || it.z != 0.5 }
}

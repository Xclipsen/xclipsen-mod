package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.LiquidCells
import de.xclipsen.ircbridge.automation.travel.ReachStands
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.automation.travel.WalkCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/** From where, and where to, a soul's armor stand can be clicked. Pure. */
internal object SoulStands {
	/**
	 * The feet cells the armor stand [box] can be clicked from, none of them inside it or one of [without]: those that reach it
	 * from wherever in the cell the feet come to rest, and only without any, those that do from about their middle.
	 */
	fun find(cells: WarpCells, box: AABB, without: Set<Long> = emptySet()): LongOpenHashSet =
		find(cells, box, without, STAND_REACH).ifEmpty { find(cells, box, without, MIDDLE_REACH) }

	private fun find(cells: WarpCells, box: AABB, without: Set<Long>, reach: Double): LongOpenHashSet {
		val stands = LongOpenHashSet()
		for (point in points(box)) stands.addAll(ReachStands.find(cells, point.x, point.y, point.z, reach))
		val all = stands.iterator()
		while (all.hasNext()) {
			val cell = all.nextLong()
			if (cell in without || isInside(cells, cell, box)) all.remove()
		}
		return stands
	}

	/** The cell of a body with its feet at ([x], [y], [z]), as [find] and the way there name it: on a slab the one above. */
	fun cellOf(cells: WarpCells, x: Double, y: Double, z: Double): Long? = LiquidCells.standingCell(cells, x, y, z)

	/** Where to look from an eye at [eye] to click [box]: the nearest part of it in sight and within the reach, or null. */
	fun aim(cells: WarpCells, eye: Vec3, box: AABB): Vec3? = points(box)
		.filter { point -> isInReach(eye, point, box) && TravelRays.lineOfSight(cells, eye.x, eye.y, eye.z, point.x, point.y, point.z) }
		.minByOrNull { it.distanceToSqr(eye) }

	private fun isInReach(eye: Vec3, point: Vec3, box: AABB): Boolean {
		if (box.contains(eye)) return true
		val hit = box.clip(eye, point).orElse(point)
		return hit.distanceToSqr(eye) <= REACH * REACH
	}

	/** On the middle axis of [box], from its middle to both ends. */
	private fun points(box: AABB): List<Vec3> = PARTS.map { Vec3((box.minX + box.maxX) / 2, box.minY + (box.maxY - box.minY) * it, (box.minZ + box.maxZ) / 2) }

	/** Whether a body in [cell], wherever in it the feet come to rest, may stand in [box]. */
	private fun isInside(cells: WarpCells, cell: Long, box: AABB): Boolean {
		val feet = WalkCells.feetY(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))
		val apart = BODY / 2 + (box.maxX - box.minX) / 2 + REST_SLACK
		return feet < box.maxY && feet + BODY_HEIGHT > box.minY &&
			abs(BlockPos.getX(cell) + 0.5 - (box.minX + box.maxX) / 2) < apart && abs(BlockPos.getZ(cell) + 0.5 - (box.minZ + box.maxZ) / 2) < apart
	}

	/** Vanilla's reach for entities, from the eye to the hitbox. */
	const val REACH = 3.0

	/** From the eye to the middle axis of the hitbox, which is a quarter of a block behind its face. */
	private const val STAND_REACH = 3.1

	/** As [ReachStands] takes half a block off for the feet's place in the cell: 3 blocks from its middle to the axis. */
	private const val MIDDLE_REACH = 3.5
	private const val BODY = 0.6
	private const val BODY_HEIGHT = 1.8

	/** Feet rarely come to rest farther from the middle of their cell. */
	private const val REST_SLACK = 0.2
	private val PARTS = doubleArrayOf(0.5, 0.85, 0.15, 0.7, 0.3).toList()
}

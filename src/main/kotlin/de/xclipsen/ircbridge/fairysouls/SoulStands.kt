package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.LiquidCells
import de.xclipsen.ircbridge.automation.travel.ReachStands
import de.xclipsen.ircbridge.automation.travel.Transmission
import de.xclipsen.ircbridge.automation.travel.WalkCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.hypot

/** Whether a line between two points meets nothing the crosshair would stop at: the outlines of the blocks, as the game itself picks them. */
internal fun interface SoulSight {
	fun isFree(from: Vec3, to: Vec3): Boolean
}

/** From where, and where to, a soul's armor stand can be clicked. Pure. */
internal object SoulStands {
	/**
	 * The feet cells the armor stand [box] can be clicked from, none of them inside it or one of [without]: those it is in
	 * [sight] from wherever in the cell the feet come to rest, and only without any, those with a free look from their middle.
	 * [clear]: only with a free look at the head ([isClear]), or else only those without it.
	 */
	fun find(cells: WarpCells, sight: SoulSight, box: AABB, without: Set<Long> = emptySet(), clear: Boolean = true): LongOpenHashSet {
		val near = LongOpenHashSet()
		for (part in PARTS) {
			val y = box.minY + (box.maxY - box.minY) * part
			near.addAll(ReachStands.find(cells, (box.minX + box.maxX) / 2, y, (box.minZ + box.maxZ) / 2, MIDDLE_REACH))
		}
		val good = LongOpenHashSet()
		val tight = LongOpenHashSet()
		for (cell in near.toLongArray()) {
			if (cell in without || isInside(cells, cell, box)) continue
			val x = BlockPos.getX(cell) + 0.5
			val y = WalkCells.feetY(cells, cell)
			val z = BlockPos.getZ(cell) + 0.5
			fun eye(dx: Double, dz: Double) = Vec3(x + dx, y + WalkCells.EYE_HEIGHT, z + dz)
			fun sees(dx: Double, dz: Double) = eye(dx, dz).let { (!clear || isClear(sight, it, box)) && sees(sight, it, box) }
			if (!sees(0.0, 0.0) || !clear && isClear(sight, eye(0.0, 0.0), box)) continue
			val everywhere = SLACK.all { dx -> SLACK.all { dz -> !Transmission.noCollision(cells, x + dx, y, z + dz) || sees(dx, dz) } }
			(if (everywhere) good else tight).add(cell)
		}
		return good.ifEmpty { tight }
	}

	/** The cell of a body with its feet at ([x], [y], [z]), as [find] and the way there name it: on a slab the one above. */
	fun cellOf(cells: WarpCells, x: Double, y: Double, z: Double): Long? = LiquidCells.standingCell(cells, x, y, z)

	/** Whether [box] can be clicked from an eye at [eye]: one of a few looks all over it meets it in [sight] and within the reach. */
	fun sees(sight: SoulSight, eye: Vec3, box: AABB): Boolean = glance(sight, eye, box) != null

	/**
	 * Whether the head at the top of [box] is in free [sight] from an eye at [eye], with some room around the line. Hypixel answered
	 * every click checked that had it, and none of the two without, of which it says nothing (in the game, 2026-12-29).
	 */
	fun isClear(sight: SoulSight, eye: Vec3, box: AABB): Boolean {
		val head = Vec3(box.center.x, box.minY + (box.maxY - box.minY) * HEAD, box.center.z)
		val way = head.subtract(eye)
		if (way.length() < ROOM) return true
		val ahead = way.normalize()
		val right = rightOf(ahead)
		val up = right.cross(ahead)
		return listOf(Vec3.ZERO, right.scale(ROOM), right.scale(-ROOM), up.scale(ROOM), up.scale(-ROOM)).all { sight.isFree(eye.add(it), head.add(it)) }
	}

	/** Only the eyes of a crouching body with its [feet] there see the head as [isClear] says: right under a block, say. */
	fun isClearCrouched(sight: SoulSight, feet: Vec3, box: AABB): Boolean =
		!isClear(sight, feet.add(0.0, WalkCells.EYE_HEIGHT, 0.0), box) && isClear(sight, feet.add(0.0, EtherwarpRays.SNEAK_EYE_HEIGHT, 0.0), box)

	private fun rightOf(ahead: Vec3): Vec3 = if (hypot(ahead.x, ahead.z) < STRAIGHT_UP) Vec3(1.0, 0.0, 0.0) else Vec3(-ahead.z, 0.0, ahead.x).normalize()

	/** The first of those looks: where to look to click [box], but maybe right beside an edge. [aim] looks closer and takes ten times as long. */
	fun glance(sight: SoulSight, eye: Vec3, box: AABB): Vec3? {
		if (box.contains(eye)) return box.center
		if (box.distanceToSqr(eye) > REACH * REACH) return null
		for (part in GLANCES) {
			val at = Vec3(box.minX + (box.maxX - box.minX) * part.x, box.minY + (box.maxY - box.minY) * part.y, box.minZ + (box.maxZ - box.minZ) * part.z)
			val face = box.clip(eye, at).orElse(at)
			if (face.distanceToSqr(eye) <= REACH * REACH && meets(sight, eye, face)) return face
		}
		return null
	}

	/**
	 * Where to look from an eye at [eye] to click [box], or null when it cannot be clicked from there: of all looks that meet it
	 * in [sight] and within the reach the one farthest from those that meet something else, an edge of a block above all.
	 */
	fun aim(sight: SoulSight, eye: Vec3, box: AABB): Vec3? {
		if (box.contains(eye)) return box.center
		val (free, others) = looks(eye, box).partition { it.at != null && meets(sight, eye, it.at) }
		return free.maxByOrNull { look -> others.minOfOrNull { hypot(it.right - look.right, it.up - look.up) } ?: 0.0 }?.at
	}

	/** A look that goes [right] and [up] of the one to the middle of a box (blocks at its distance), and where it enters the box ([at]; null: not at all, or too far away). */
	private class Look(val right: Double, val up: Double, val at: Vec3?)

	/** Looks from [eye] all over [box] and right beside it, those to its middle first. */
	private fun looks(eye: Vec3, box: AABB): List<Look> {
		val middle = box.center.subtract(eye)
		val ahead = middle.normalize()
		val right = rightOf(ahead)
		val up = right.cross(ahead)
		val distance = middle.length()
		var wide = 0.0
		var high = 0.0
		for (x in listOf(box.minX, box.maxX)) for (y in listOf(box.minY, box.maxY)) for (z in listOf(box.minZ, box.maxZ)) {
			val corner = Vec3(x, y, z).subtract(eye)
			// A corner beside the eyes would be endlessly far out.
			val scale = distance / corner.dot(ahead).coerceAtLeast(distance / WIDEST)
			wide = maxOf(wide, abs(corner.dot(right)) * scale)
			high = maxOf(high, abs(corner.dot(up)) * scale)
		}
		val step = maxOf(STEP, wide / MOST_STEPS, high / MOST_STEPS)
		val columns = (wide / step).toInt() + 1
		val rows = (high / step).toInt() + 1
		val looks = ArrayList<Look>((2 * columns + 1) * (2 * rows + 1))
		for (row in -rows..rows) for (column in -columns..columns) {
			val way = middle.add(right.scale(column * step)).add(up.scale(row * step)).normalize()
			looks += Look(column * step, row * step, box.clip(eye, eye.add(way.scale(REACH))).orElse(null))
		}
		looks.sortBy { hypot(it.right, it.up) }
		return looks
	}

	/** Whether a look from [eye] along [look] (one block long) meets [box] in [sight] and within the reach. */
	fun isOn(sight: SoulSight, eye: Vec3, look: Vec3, box: AABB): Boolean =
		box.contains(eye) || box.clip(eye, eye.add(look.scale(REACH))).map { meets(sight, eye, it) }.orElse(false)

	/** The soul is what the look from [eye] meets first at [face], where it enters its box: with a block right there too the game takes the block. */
	private fun meets(sight: SoulSight, eye: Vec3, face: Vec3): Boolean = sight.isFree(eye, face.add(face.subtract(eye).normalize().scale(AHEAD)))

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

	/** As [ReachStands] takes half a block off for the feet's place in the cell: 3 blocks from its middle to the axis of the hitbox. */
	private const val MIDDLE_REACH = 3.5
	private const val BODY_HEIGHT = 1.8

	/** The middle of an armor stand's head, as a share of its height, and the room around the line to it (blocks). */
	private const val HEAD = 0.86
	private const val ROOM = 0.06

	/** Blocks: nothing else so soon behind the side of the soul's box the look meets. */
	private const val AHEAD = 1.0E-3

	/** Feet rarely come to rest farther from the middle of their cell. */
	private const val REST_SLACK = 0.2
	private val SLACK = doubleArrayOf(-0.25, 0.25).toList()

	/** Heights of the hitbox a place next to it is looked for from. */
	private val PARTS = doubleArrayOf(0.5, 0.85, 0.15, 0.7, 0.3).toList()

	/** Shares of the hitbox's size: along its middle axis first, then near its corners and sides. */
	private val GLANCES = doubleArrayOf(0.5, 0.12, 0.88).toList().let { sides -> sides.flatMap { x -> sides.flatMap { z -> PARTS.map { y -> Vec3(x, y, z) } } } }

	/** Blocks between two [looks], at the distance of the hitbox; more for a hitbox right in front of the eyes. */
	private const val STEP = 0.06
	private const val MOST_STEPS = 17
	private const val WIDEST = 3.0
	private const val STRAIGHT_UP = 1.0E-3
}

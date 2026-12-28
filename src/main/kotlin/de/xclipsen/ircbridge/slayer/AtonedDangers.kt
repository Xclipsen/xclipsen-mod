package de.xclipsen.ircbridge.slayer

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import net.minecraft.core.BlockPos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/**
 * What the T5 boss does besides hitting: its TNT, announced by a circle of blocks it puts under the player's feet (each hit
 * heals the boss), and Thermonuclear, a countdown (a `Boom!` above it) that ends with lightning around it. Only blocks that
 * change near the boss count, never the ground of the island. Pure.
 */
internal class AtonedDangers {
	/** The blocks of the circle, each with the tick it came. */
	private val marks = Long2LongOpenHashMap()
	private var isArmed = false
	private var bossX = 0.0
	private var bossZ = 0.0

	/** When the current countdown was first and last seen (-1: none), and where the boss was then. */
	private var blastFrom = -1L
	private var blastSeen = -1L
	private var blastX = 0.0
	private var blastZ = 0.0

	val markCount: Int get() = marks.size

	/** The own T5 boss is at ([x], [z]) at [tick]; [isBooming]: the countdown is above it. */
	fun follow(x: Double, z: Double, isBooming: Boolean, tick: Long) {
		isArmed = true
		bossX = x
		bossZ = z
		if (!isBooming) return
		if (blastSeen < 0 || tick - blastSeen > BLAST_GRACE_TICKS) blastFrom = tick
		blastSeen = tick
		blastX = x
		blastZ = z
	}

	/** No own T5 boss any more. */
	fun clear() {
		isArmed = false
		marks.clear()
		blastFrom = -1L
		blastSeen = -1L
	}

	/** The block at ([x], [y], [z]) changed; [isMark] tells whether to one the circle is made of. */
	fun onBlock(x: Int, y: Int, z: Int, isMark: Boolean, tick: Long) {
		if (!isArmed) return
		val key = BlockPos.asLong(x, y, z)
		if (!isMark) marks.remove(key)
		else if (hypot(x + 0.5 - bossX, z + 0.5 - bossZ) <= MARK_RADIUS && marks.size < MAX_MARKS) marks.put(key, tick)
	}

	/** Forgets marks whose removal was never seen. */
	fun prune(tick: Long) {
		if (!marks.isEmpty()) marks.long2LongEntrySet().removeIf { tick - it.longValue > MARK_TICKS }
	}

	/** Feet at height [y] in column ([x], [z]) are on the circle: on its block, or up to two above it. */
	private fun isMarked(x: Int, z: Int, y: Int): Boolean = (y - 2..y).any { marks.containsKey(BlockPos.asLong(x, it, z)) }

	/** Whether a body at ([x], [y], [z]) touches the circle. */
	fun isOnMarks(x: Double, y: Double, z: Double): Boolean {
		if (marks.isEmpty()) return false
		val feet = floor(y + EPSILON).toInt()
		return CORNERS.any { dx -> CORNERS.any { dz -> isMarked(floor(x + dx).toInt(), floor(z + dz).toInt(), feet) } }
	}

	/** Whether a body clear of the circle would touch it within [blocks] towards ([dx], [dz]) (length 1). */
	fun leadsOnto(x: Double, y: Double, z: Double, dx: Double, dz: Double, blocks: Double = AHEAD): Boolean {
		if (marks.isEmpty() || isOnMarks(x, y, z)) return false
		return steps(blocks).any { isOnMarks(x + dx * it, y, z + dz * it) }
	}

	/** The ways (x, z; length 1) off the circle for a body on it, the shortest first; none leads into a blast to come. */
	fun waysOff(x: Double, y: Double, z: Double, tick: Long): List<DoubleArray> {
		if (!isOnMarks(x, y, z)) return emptyList()
		return (0 until WAYS).mapNotNull { index ->
			val angle = index * 2.0 * Math.PI / WAYS
			val dx = cos(angle)
			val dz = sin(angle)
			val clear = steps(FARTHEST).firstOrNull { !isOnMarks(x + dx * it, y, z + dz * it) } ?: return@mapNotNull null
			if (isInBlast(x + dx * clear, z + dz * clear, tick)) null else clear to doubleArrayOf(dx, dz)
		}.sortedBy { it.first }.map { it.second }
	}

	/** The lightning is still to come: some seconds after the countdown began, or as long as it is there. */
	fun isBlastPending(tick: Long): Boolean = blastFrom >= 0 && (tick - blastFrom <= BLAST_TICKS || tick - blastSeen <= BLAST_GRACE_TICKS)

	fun isInBlast(x: Double, z: Double, tick: Long): Boolean = isBlastPending(tick) && fromBlast(x, z) < BLAST_RADIUS

	/** Blocks from where the lightning will strike. */
	fun fromBlast(x: Double, z: Double): Double = hypot(x - blastX, z - blastZ)

	private fun steps(blocks: Double): List<Double> = (1..(blocks / STEP).toInt()).map { it * STEP }

	companion object {
		/** Thermonuclear strikes within 7 blocks of the boss: 2 more for its moves. A way out ends a little farther still. */
		const val BLAST_RADIUS = 9.0
		const val SAFE_RADIUS = 10.5

		/** The lightning follows about 5 seconds after the countdown began, and one look may miss that. */
		const val BLAST_TICKS = 130L
		const val BLAST_GRACE_TICKS = 30L
		const val MARK_TICKS = 120L
		private const val MARK_RADIUS = 24.0
		private const val MAX_MARKS = 512

		/** A step is not to lead onto the circle within so many blocks. */
		const val AHEAD = 2.0
		private const val FARTHEST = 7.0
		private const val STEP = 0.5
		private const val WAYS = 16
		private const val EPSILON = 0.01

		/** Half the width of a body: every corner must be clear. */
		private val CORNERS = doubleArrayOf(-0.3, 0.3)

		/** The label of the countdown. */
		const val BOOM = "Boom!"
	}
}

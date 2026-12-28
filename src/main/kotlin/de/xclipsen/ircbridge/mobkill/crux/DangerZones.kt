package de.xclipsen.ircbridge.mobkill.crux

import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Nobody goes nearer than [radius] blocks to ([x], [z]), at about the height [y]. */
internal class DangerZone(val label: String, val x: Double, val y: Double, val z: Double, val radius: Double, private val height: Double = HEIGHT) {
	/** How far ([x], [z]) lies inside it; negative outside. */
	fun depth(x: Double, y: Double, z: Double): Double =
		if (abs(y - this.y) > height) Double.NEGATIVE_INFINITY else radius - Bearings.distance(x, z, this.x, this.z)

	private companion object {
		/** A floor this much higher or lower is another place. A guess. */
		const val HEIGHT = 10.0
	}
}

/** The places to keep out of right now. Never changes, so a search on another thread may use it. Pure. */
internal class DangerZones(val all: List<DangerZone>) {
	val isEmpty: Boolean get() = all.isEmpty()

	/** How deep ([x], [y], [z]) lies in the deepest of them; negative outside of all. */
	fun depth(x: Double, y: Double, z: Double): Double = all.maxOfOrNull { it.depth(x, y, z) } ?: Double.NEGATIVE_INFINITY

	/** The one ([x], [y], [z]) lies deepest in, or nearest to; null without any at that height. */
	fun deepest(x: Double, y: Double, z: Double): DangerZone? = all.filter { it.depth(x, y, z) > Double.NEGATIVE_INFINITY }.maxByOrNull { it.depth(x, y, z) }

	fun depth(cell: Long): Double = depth(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5)

	/**
	 * The way (x, z) to run from ([x], [y], [z]) away from ([fromX], [fromZ]), straight or up to a right angle off that, which leads into
	 * none of them and nowhere deeper into one it begins in; null when there is no such way.
	 */
	fun away(x: Double, y: Double, z: Double, fromX: Double, fromZ: Double): Pair<Double, Double>? {
		val away = Bearings.distance(x, z, fromX, fromZ)
		// Right on the spot any way leads off it.
		val dx = if (away > ON_SPOT) (x - fromX) / away else 1.0
		val dz = if (away > ON_SPOT) (z - fromZ) / away else 0.0
		return AWAY_TURNS.map { (dx * cos(it) - dz * sin(it)) to (dz * cos(it) + dx * sin(it)) }.firstOrNull { (toX, toZ) ->
			all.none { zone ->
				val here = zone.depth(x, y, z).coerceAtLeast(0.0)
				(1..AWAY_BLOCKS).any { zone.depth(x + toX * it, y, z + toZ * it) > here }
			}
		}
	}

	/** Whether a way over [cells] from the index [from] on leads into one of them; along the rim it may go. */
	fun cross(cells: LongArray, from: Int = 0): Boolean = !isEmpty && (from until cells.size).any { depth(cells[it]) > RIM }

	companion object {
		val NONE = DangerZones(emptyList())
		private const val RIM = 0.8
		private const val ON_SPOT = 0.05
		private const val AWAY_BLOCKS = 3
		private val AWAY_TURNS = doubleArrayOf(0.0, 45.0, -45.0, 90.0, -90.0).map(Math::toRadians)
	}
}

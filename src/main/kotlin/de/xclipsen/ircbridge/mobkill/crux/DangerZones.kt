package de.xclipsen.ircbridge.mobkill.crux

import net.minecraft.core.BlockPos
import kotlin.math.abs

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

	/** Whether a way over [cells] from the index [from] on leads into one of them; along the rim it may go. */
	fun cross(cells: LongArray, from: Int = 0): Boolean = !isEmpty && (from until cells.size).any { depth(cells[it]) > RIM }

	companion object {
		val NONE = DangerZones(emptyList())
		private const val RIM = 0.8
	}
}

package de.xclipsen.ircbridge.spotfarm

import kotlin.math.max
import kotlin.math.min

/** An inclusive block box: block (x, y, z) is inside when minX <= x <= maxX and so on. Pure. */
data class SpotFarmBox(val minX: Int, val minY: Int, val minZ: Int, val maxX: Int, val maxY: Int, val maxZ: Int) {
	val sizeX: Int get() = maxX - minX + 1
	val sizeY: Int get() = maxY - minY + 1
	val sizeZ: Int get() = maxZ - minZ + 1

	/** Centre of the box's floor (feet height of its lowest block layer). */
	val centerX: Double get() = (minX + maxX + 1) / 2.0
	val centerZ: Double get() = (minZ + maxZ + 1) / 2.0
	val floorY: Double get() = minY.toDouble()

	/** Whether the point (an entity's feet) lies in the box, grown by [margin] blocks on every side. */
	fun contains(x: Double, y: Double, z: Double, margin: Double = 0.0): Boolean =
		x >= minX - margin && x < maxX + 1 + margin &&
			y >= minY - margin && y < maxY + 1 + margin &&
			z >= minZ - margin && z < maxZ + 1 + margin

	/** Squared distance from the point to the box (0 inside). */
	fun distanceSquared(x: Double, y: Double, z: Double): Double {
		val dx = axisGap(x, minX.toDouble(), maxX + 1.0)
		val dy = axisGap(y, minY.toDouble(), maxY + 1.0)
		val dz = axisGap(z, minZ.toDouble(), maxZ + 1.0)
		return dx * dx + dy * dy + dz * dz
	}

	/** Half the shorter horizontal edge: how far the travel goal may be from the centre and still be inside. */
	fun innerRadius(): Double = min(sizeX, sizeZ) / 2.0

	fun describe(): String = "$minX $minY $minZ -> $maxX $maxY $maxZ (${sizeX}x${sizeY}x$sizeZ)"

	private fun axisGap(value: Double, low: Double, high: Double): Double = when {
		value < low -> low - value
		value > high -> value - high
		else -> 0.0
	}

	companion object {
		fun of(x1: Int, y1: Int, z1: Int, x2: Int, y2: Int, z2: Int): SpotFarmBox =
			SpotFarmBox(min(x1, x2), min(y1, y2), min(z1, z2), max(x1, x2), max(y1, y2), max(z1, z2))
	}
}

/** The farm area of a spot: the union of its boxes. Pure. */
class SpotFarmArea(val boxes: List<SpotFarmBox>) {
	val isEmpty: Boolean get() = boxes.isEmpty()

	/** Whether the point lies in any box grown by [margin]. */
	fun contains(x: Double, y: Double, z: Double, margin: Double = 0.0): Boolean = boxes.any { it.contains(x, y, z, margin) }

	/** Squared distance from the point to the nearest box (0 inside), or infinity without boxes. */
	fun distanceSquared(x: Double, y: Double, z: Double): Double =
		boxes.minOfOrNull { it.distanceSquared(x, y, z) } ?: Double.POSITIVE_INFINITY

	/** The box a trip back to the area heads for: the one containing the point, else the nearest. */
	fun travelBox(x: Double, y: Double, z: Double): SpotFarmBox? = boxes.minByOrNull { it.distanceSquared(x, y, z) }
}

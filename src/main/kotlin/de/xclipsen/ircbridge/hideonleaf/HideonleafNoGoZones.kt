package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.travel.NoGoColumns
import net.minecraft.core.BlockPos

/**
 * Galatea areas the bot never goes to: no walk, etherwarp or transmission landing, escape stand or scouting vantage
 * inside, and Hideonleafs there are ignored. Hypixel spawns none there, so a trip is wasted and a landing strands the
 * bot far from every spawn.
 *
 * Taurus island: the separate island south of the main island (its north edge at z 127, the main island ends at
 * z 110, every known spawn lies at z 96 or less), measured from a Bobby capture of Galatea.
 *
 * Passed to the travel layer as its [NoGoColumns] (plan requests, settle and standable checks).
 */
internal object HideonleafNoGoZones : NoGoColumns {
	private class Zone(val name: String, val minX: Int, val maxX: Int, val minZ: Int, val maxZ: Int)

	private val ZONES = arrayOf(
		Zone("Taurus island", minX = -800, maxX = -500, minZ = 118, maxZ = 500),
	)

	/** Whether column (x, z) lies in a no-go zone (zones span every height). */
	override fun contains(x: Int, z: Int): Boolean = zoneAt(x, z) != null

	fun contains(cell: Long): Boolean = contains(BlockPos.getX(cell), BlockPos.getZ(cell))

	fun contains(x: Double, z: Double): Boolean = contains(kotlin.math.floor(x).toInt(), kotlin.math.floor(z).toInt())

	/** Name of the zone column (x, z) lies in, or null. */
	fun zoneAt(x: Int, z: Int): String? {
		for (zone in ZONES) {
			if (x in zone.minX..zone.maxX && z in zone.minZ..zone.maxZ) return zone.name
		}
		return null
	}
}

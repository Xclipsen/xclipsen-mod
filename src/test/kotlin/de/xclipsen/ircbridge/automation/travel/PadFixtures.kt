package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import kotlin.math.hypot

/** Small worlds with a slime patch at x 10..12, z -1..1, flush with a floor of top y 100 ([PadGuardTest], [PadKeysTest]). */
internal object PadFixtures {
	val SLIME = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "slime_block",
	)
	val PORTAL = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "nether_portal")

	/** The patch as a line of the list, moved by [dx] and [dy]. */
	fun pad(kind: PadKind = PadKind.PAD_INSIDE, lands: Long? = cell(30, 100, 0), dx: Int = 0, dy: Int = 0) =
		TravelPad(IslandType.HUB, kind, 10 + dx, 99 + dy, -1, 12 + dx, 99 + dy, 1, if (kind == PadKind.EXIT) IslandType.THE_PARK else null, lands, "terrain")

	fun field(): WalkGrid = WalkGrid.floor().box(10, 99, -1, 12, 99, 1, SLIME)

	/** What a live level reports for the blocks of [grid]; sections from x [loadedTo] on are not loaded. [asked]: once per section read. */
	fun blocksOf(grid: WalkGrid, loadedTo: () -> Int = { Int.MAX_VALUE }, asked: () -> Unit = {}) = PadBlocks { sx, sy, sz ->
		asked()
		if (sx shl 4 >= loadedTo()) return@PadBlocks null
		val found = ArrayList<Long>()
		for (x in 0 until 16) for (y in 0 until 16) for (z in 0 until 16) {
			val name = grid.info((sx shl 4) + x, (sy shl 4) + y, (sz shl 4) + z).name
			if (name == "slime_block" || name == "nether_portal") found += BlockPos.asLong((sx shl 4) + x, (sy shl 4) + y, (sz shl 4) + z)
		}
		found.toLongArray()
	}

	fun path(cells: WarpCells, from: Long, to: Long): WalkPath? {
		val search = WalkSearch(cells, from, to)
		if (search.runAll() != WalkSearch.Status.FOUND) return null
		return WalkPath.smooth(cells, search.partialPath()!!)
	}

	/** Blocks from ([x], [z]) to the patch, 0 above it. */
	fun distance(x: Double, z: Double): Double = hypot(maxOf(10.0 - x, 0.0, x - 13.0), maxOf(-1.0 - z, 0.0, z - 2.0))

	/** Closest the middle of the body comes to the patch on the smoothed [path], in blocks. */
	fun clearance(path: WalkPath): Double {
		var best = Double.MAX_VALUE
		var arc = 0.0
		val point = DoubleArray(3)
		while (arc <= path.length) {
			path.pointAt(arc, point)
			best = minOf(best, distance(point[0], point[2]))
			arc += 0.05
		}
		return best
	}
}

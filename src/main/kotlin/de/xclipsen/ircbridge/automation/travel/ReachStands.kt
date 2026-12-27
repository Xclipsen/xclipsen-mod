package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Where to stand to click something (pure): an NPC, a chest, a lever. A module travels to `TravelGoal.AnyOf` the cells it
 * [finds][find], so the [Traveler] takes the one it is at first.
 */
internal object ReachStands {
	/**
	 * The feet cells whose standing eye has a free line to the point ([x], [y], [z]) and is within [reach] blocks of it, wherever
	 * in the cell the feet come to rest; their middle at least [apart] blocks beside the point, for one inside a body.
	 */
	fun find(cells: WarpCells, x: Double, y: Double, z: Double, reach: Double, apart: Double = 0.0): LongOpenHashSet {
		val found = LongOpenHashSet()
		val near = reach - REST_SLACK
		for (cx in Mth.floor(x - near)..Mth.floor(x + near)) for (cz in Mth.floor(z - near)..Mth.floor(z + near)) {
			val beside = hypot(cx + 0.5 - x, cz + 0.5 - z)
			if (beside < apart || beside > near) continue
			val up = sqrt(near * near - beside * beside)
			// Feet rest up to a block under the top of the cell below theirs.
			for (cy in Mth.floor(y - up - WalkCells.EYE_HEIGHT)..Mth.floor(y + up - WalkCells.EYE_HEIGHT) + 1) {
				if (!WalkCells.standable(cells, cx, cy, cz)) continue
				val eyeY = WalkCells.feetY(cells, cx, cy, cz) + WalkCells.EYE_HEIGHT
				if (eyeY in y - up..y + up && TravelRays.lineOfSight(cells, cx + 0.5, eyeY, cz + 0.5, x, y, z)) found.add(BlockPos.asLong(cx, cy, cz))
			}
		}
		return found
	}

	/** The feet come to rest up to this far from the middle of their cell. */
	private const val REST_SLACK = 0.5
}

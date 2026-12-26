package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Where a player can fish in a hotspot (pure, any thread): on the ground under water inside its circle, looking down, as players do,
 * or, at lava and where there is no such ground, on dry floor around it with the cast that ends in the circle ([Bobber]). A module
 * travels to `TravelGoal.AnyOf` the [cells] and turns to the [Stand] it arrived on.
 */
internal object FishingStands {
	/** The circle around ([x], [z]) at the liquid whose topmost blocks are at height [surface]. */
	class Spot(val x: Double, val z: Double, val surface: Int, val radius: Double, val lava: Boolean = false)

	/** The feet cell, the look of the cast, and how many blocks of water are over the ground ([LiquidCells.ground]; 0 on dry floor). */
	class Stand(val cell: Long, val yaw: Float, val pitch: Float, val depth: Int)

	fun cells(stands: List<Stand>): LongOpenHashSet = LongOpenHashSet(LongArray(stands.size) { stands[it].cell })

	/**
	 * The stands at [spot]: those on the ground under its water if there are any, no deeper than [LOW] where some are not, else the
	 * dry ones, and none within [CROWDED] blocks of one of the other [players] (x, y, z) unless there is no other.
	 */
	fun find(cells: WarpCells, spot: Spot, players: List<DoubleArray> = emptyList()): List<Stand> {
		val under = if (spot.lava) emptyList() else under(cells, spot)
		val free = under.filter { free(it, players) }
		if (free.isNotEmpty()) return free.filter { it.depth <= LOW }.ifEmpty { free }
		val dry = dry(cells, spot)
		return dry.filter { free(it, players) }.ifEmpty { under }.ifEmpty { dry }
	}

	private fun free(stand: Stand, players: List<DoubleArray>): Boolean = players.none {
		hypot(it[0] - middleX(stand.cell), it[2] - middleZ(stand.cell)) < CROWDED && abs(it[1] - BlockPos.getY(stand.cell)) < CROWDED
	}

	private fun under(cells: WarpCells, spot: Spot): List<Stand> {
		val stands = ArrayList<Stand>()
		columns(spot, spot.radius) { x, z, _ ->
			val cell = LiquidCells.ground(cells, BlockPos.asLong(x, spot.surface, z))
			if (cell != null) looksDown(cells, spot, cell)?.let(stands::add)
		}
		// Beside a lily pad the body has to come up exactly in the middle of its cell.
		return stands.filterNot { lids(cells, spot, it.cell) }.ifEmpty { stands }
	}

	private fun lids(cells: WarpCells, spot: Spot, cell: Long): Boolean = (0 until 8).any {
		val x = BlockPos.getX(cell) + WalkCells.DIRECTIONS_X[it]
		val z = BlockPos.getZ(cell) + WalkCells.DIRECTIONS_Z[it]
		cells.flags(x, spot.surface, z) and WarpBlocks.WATER != 0 && !LiquidCells.swims(cells, x, spot.surface, z)
	}

	/** Down in front of the feet: towards the middle, or to a side where nothing is in the way of the bobber. */
	private fun looksDown(cells: WarpCells, spot: Spot, cell: Long): Stand? {
		val towards = EtherwarpRays.yawOf(spot.x - middleX(cell), spot.z - middleZ(cell))
		for (turn in TURNS) {
			val rest = cast(cells, cell, towards + turn, Bobber.DOWN) ?: continue
			if (inside(rest, spot, IN_CIRCLE)) return Stand(cell, towards + turn, Bobber.DOWN, spot.surface - BlockPos.getY(cell) + 1)
		}
		return null
	}

	private fun dry(cells: WarpCells, spot: Spot): List<Stand> {
		val lava = LavaEdges(cells)
		val stands = ArrayList<Stand>()
		val rings = ArrayList<Int>()
		columns(spot, MAX_CAST + spot.radius) { x, z, away ->
			if (away < NEAREST_SHORE) return@columns
			for (y in spot.surface - 1..spot.surface + MAX_HEIGHT) {
				if (LiquidCells.kind(cells, x, y, z) != LiquidCells.DRY || LiquidCells.wet(cells, x, y, z)) continue
				val ring = lava.ring(x, y, z)
				if (ring == 1) continue
				casts(cells, spot, BlockPos.asLong(x, y, z))?.let {
					stands += it
					rings += ring
				}
			}
		}
		// A push from two blocks beside the lava ends in it: only where nothing better is.
		return stands.filterIndexed { index, _ -> rings[index] == 0 }.ifEmpty { stands }
	}

	/** Of the casts that end well inside the circle the one nearest to its middle. */
	private fun casts(cells: WarpCells, spot: Spot, cell: Long): Stand? {
		val yaw = EtherwarpRays.yawOf(spot.x - middleX(cell), spot.z - middleZ(cell))
		var best: Stand? = null
		var nearest = maxOf(IN_SMALL_CIRCLE, spot.radius - 1.0)
		var pitch = HIGHEST
		while (pitch <= LOWEST) {
			val rest = cast(cells, cell, yaw, pitch)
			if (rest != null && inside(rest, spot, spot.radius - nearest)) {
				nearest = hypot(rest[0] - spot.x, rest[2] - spot.z)
				best = Stand(cell, yaw, pitch, 0)
			}
			pitch += PITCH_STEP
		}
		return best
	}

	private fun cast(cells: WarpCells, cell: Long, yaw: Float, pitch: Float): DoubleArray? =
		Bobber.cast(cells, middleX(cell), WalkCells.feetY(cells, cell) + WalkCells.EYE_HEIGHT, middleZ(cell), yaw, pitch)

	/** At least [margin] blocks inside the circle, in its liquid. */
	private fun inside(rest: DoubleArray, spot: Spot, margin: Double): Boolean =
		hypot(rest[0] - spot.x, rest[2] - spot.z) <= spot.radius - margin && abs(rest[1] - spot.surface - 0.9) < 0.5

	/** Every column with its middle within [reach] of the spot's, with that distance. */
	private inline fun columns(spot: Spot, reach: Double, look: (x: Int, z: Int, away: Double) -> Unit) {
		for (x in floor(spot.x - reach).toInt()..ceil(spot.x + reach).toInt()) for (z in floor(spot.z - reach).toInt()..ceil(spot.z + reach).toInt()) {
			val away = hypot(x + 0.5 - spot.x, z + 0.5 - spot.z)
			if (away <= reach) look(x, z, away)
		}
	}

	private fun middleX(cell: Long): Double = BlockPos.getX(cell) + 0.5

	private fun middleZ(cell: Long): Double = BlockPos.getZ(cell) + 0.5

	/** From deeper a body spends more and more of its time on the way up for air and back: 12 deep nearly half of it, up to here a sixth. */
	private const val LOW = 4
	/** Another player this close would be in the way. */
	private const val CROWDED = 2.0
	private const val IN_CIRCLE = 0.3
	private const val IN_SMALL_CIRCLE = 0.5
	private val TURNS = floatArrayOf(0f, 45f, -45f, 90f, -90f, 135f, -135f, 180f)

	/** A cast from the shore: how far it gets, how near it can end, and from how far above the surface. */
	private const val MAX_CAST = 11.0
	private const val NEAREST_SHORE = 2.0
	private const val MAX_HEIGHT = 12
	private const val HIGHEST = -30.0f
	private const val LOWEST = 60.0f
	private const val PITCH_STEP = 2.5f
}

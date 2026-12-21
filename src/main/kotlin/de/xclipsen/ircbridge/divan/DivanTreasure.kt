package de.xclipsen.ircbridge.divan

import de.xclipsen.ircbridge.ChBlockReader
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The Metal Detector treasure of the Mines of Divan, pure so it is testable. The treasure lies on one of 39 fixed spots
 * (SkyHanni's list): each is the base point B minus an offset, a gold block in the floor with two air blocks above it.
 * B is a barrier block of the Mines of Divan, found from the CH Scanner's marker ([findBase]). While the Metal Detector
 * is held there, the action bar reads `TREASURE: 12.3m` ([parseReading]): the distance from the feet to the lower
 * corner of the block above the treasure spot ([readingAt]). [Candidates] narrows the spots down across readings
 * (Skyblocker's way), [separatingOption] picks where to stand to tell the rest apart.
 */
internal object DivanTreasure {
	/** SkyHanni's treasure offsets as x, y, z triples: spot = B - offset. */
	private val OFFSETS = intArrayOf(
		-7, 38, -2, -15, 38, 31, -17, 38, 19, 47, 37, 33, 36, 38, 45, 48, 39, 45, 45, 39, -13, -38, 38, 21, 42, 38, 27, 29, 39, -7,
		22, 38, -15, -7, 39, -26, -2, 38, -6, 43, 39, -21, 10, 38, -11, 17, 38, 49, 19, 38, -17, -35, 39, 35, 25, 39, 5,
		-37, 36, 46, -24, 38, 49, -7, 38, 48, -14, 39, -24, -18, 39, 44, -1, 38, -23, 41, 37, -37, 19, 38, -38, -7, 39, 27,
		42, 38, 19, -33, 39, 31, 6, 39, 25, -2, 38, -17, -15, 39, 5, -20, 39, -12, -25, 38, 30, 28, 39, -35, -19, 39, -22,
		4, 38, -15, 36, 38, 17,
	)

	val SPOT_COUNT: Int = OFFSETS.size / 3

	/** B relative to the CH Scanner's marker, measured in la's lobby (marker 740,92,397, B 749,104,406). */
	const val BASE_FROM_MARKER_X = 9
	const val BASE_FROM_MARKER_Y = 12
	const val BASE_FROM_MARKER_Z = 9

	/** Readings within this of a spot's distance match it (Skyblocker; the action bar rounds to 0.1). */
	const val TOLERANCE = 0.25

	/** A stand tells two candidates apart when their expected readings differ by at least this. */
	const val SEPARATION_GAP = 0.75

	/** The treasure spots (the gold blocks) of base point [base]. */
	fun spots(base: BlockPos): LongArray = LongArray(SPOT_COUNT) { index ->
		BlockPos.asLong(base.x - OFFSETS[index * 3], base.y - OFFSETS[index * 3 + 1], base.z - OFFSETS[index * 3 + 2])
	}

	/** The base point the marker gives without a search: [BASE_FROM_MARKER_X], … from it. */
	fun baseGuess(marker: BlockPos): BlockPos = marker.offset(BASE_FROM_MARKER_X, BASE_FROM_MARKER_Y, BASE_FROM_MARKER_Z)

	private val READING = Regex("TREASURE: ([0-9]+(?:\\.[0-9]+)?)m")
	private val FORMATTING = Regex("§.")
	private val FOUND = Regex("^You found .+ with your Metal Detector!$")

	/** The treasure distance from an action-bar line (with or without colour codes, `§3§lTREASURE: §b12.3m`), or null. */
	fun parseReading(text: String): Double? {
		val plain = FORMATTING.replace(text, "")
		return READING.find(plain)?.groupValues?.get(1)?.toDoubleOrNull()
	}

	/** Hypixel's line for a treasure dug up: "You found ☘ Flawed Jade Gemstone x4 with your Metal Detector!". */
	fun isFoundLine(text: String): Boolean = FOUND.matches(FORMATTING.replace(text, "").trim())

	/** What the action bar reads with the feet at [x], [y], [z] when the treasure lies on [spot]. */
	fun readingAt(spot: Long, x: Double, y: Double, z: Double): Double {
		val dx = BlockPos.getX(spot) - x
		val dy = BlockPos.getY(spot) + 1 - y
		val dz = BlockPos.getZ(spot) - z
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	/** The feet cell on top of [spot], where an etherwarp onto the spot lands. */
	fun standCell(spot: Long): Long = BlockPos.offset(spot, 0, 1, 0)

	/**
	 * Of the stand cells [options] (feet cells; the feet stand at their centre), the one where [candidates] (indices into
	 * [spots]) read furthest apart: the smallest difference of their expected readings at least [minGap], and of those
	 * the one nearest the feet ([fromX], [fromY], [fromZ]); without such a stand the one with the largest smallest
	 * difference. -1 without options. With one candidate or none, the nearest option.
	 */
	fun separatingOption(
		spots: LongArray,
		candidates: IntArray,
		options: LongArray,
		fromX: Double,
		fromY: Double,
		fromZ: Double,
		minGap: Double = SEPARATION_GAP,
	): Int {
		var bestGood = -1
		var bestGoodDistance = Double.MAX_VALUE
		var bestAny = -1
		var bestAnyGap = -1.0
		val readings = DoubleArray(candidates.size)
		for (option in options.indices) {
			val cell = options[option]
			val x = BlockPos.getX(cell) + 0.5
			val y = BlockPos.getY(cell).toDouble()
			val z = BlockPos.getZ(cell) + 0.5
			for (index in candidates.indices) readings[index] = readingAt(spots[candidates[index]], x, y, z)
			var gap = Double.MAX_VALUE
			for (a in readings.indices) for (b in a + 1 until readings.size) gap = minOf(gap, abs(readings[a] - readings[b]))
			val dx = x - fromX
			val dy = y - fromY
			val dz = z - fromZ
			val distance = dx * dx + dy * dy + dz * dz
			if (gap >= minGap && distance < bestGoodDistance) {
				bestGood = option
				bestGoodDistance = distance
			}
			if (gap > bestAnyGap) {
				bestAny = option
				bestAnyGap = gap
			}
		}
		return if (bestGood >= 0) bestGood else bestAny
	}

	/**
	 * The base point B for the CH Scanner's [marker]: the block [baseGuess] when it is a barrier; else SkyHanni's search
	 * around the marker, a quartz stairs block with a barrier exactly 13 above it (the one nearest the marker), and from
	 * that barrier on along connected barriers in +x, then +y, then +z ([walkBarriers]). Null when neither is found (the
	 * chunks are not loaded yet).
	 */
	fun findBase(reader: ChBlockReader, marker: BlockPos): BlockPos? {
		val guess = baseGuess(marker)
		if (reader.state(guess.x, guess.y, guess.z).block === Blocks.BARRIER) return guess
		var best: BlockPos? = null
		var bestDistance = Int.MAX_VALUE
		for (dy in -SEARCH_BELOW..SEARCH_ABOVE) for (dx in -SEARCH_RADIUS..SEARCH_RADIUS) for (dz in -SEARCH_RADIUS..SEARCH_RADIUS) {
			val distance = dx * dx + dy * dy + dz * dz
			if (distance >= bestDistance) continue
			val x = marker.x + dx
			val y = marker.y + dy
			val z = marker.z + dz
			if (reader.state(x, y, z).block !== Blocks.QUARTZ_STAIRS) continue
			if (reader.state(x, y + STAIRS_TO_BARRIER, z).block !== Blocks.BARRIER) continue
			best = BlockPos(x, y + STAIRS_TO_BARRIER, z)
			bestDistance = distance
		}
		return best?.let { walkBarriers(reader, it) }
	}

	/** From the barrier at [start] along connected barriers to the highest x, then y, then z (SkyHanni). */
	fun walkBarriers(reader: ChBlockReader, start: BlockPos): BlockPos {
		var x = start.x
		var y = start.y
		var z = start.z
		var steps = 0
		while (steps++ < MAX_WALK && reader.state(x + 1, y, z).block === Blocks.BARRIER) x++
		steps = 0
		while (steps++ < MAX_WALK && reader.state(x, y + 1, z).block === Blocks.BARRIER) y++
		steps = 0
		while (steps++ < MAX_WALK && reader.state(x, y, z + 1).block === Blocks.BARRIER) z++
		return BlockPos(x, y, z)
	}

	/** How many of [spots] look like treasure spots: a gold block with two air blocks above it (for the status line). */
	fun countGoldSpots(reader: ChBlockReader, spots: LongArray): Int = spots.count { spot ->
		val x = BlockPos.getX(spot)
		val y = BlockPos.getY(spot)
		val z = BlockPos.getZ(spot)
		reader.state(x, y, z).block === Blocks.GOLD_BLOCK && reader.state(x, y + 1, z).isAir && reader.state(x, y + 2, z).isAir
	}

	private const val STAIRS_TO_BARRIER = 13
	private const val SEARCH_RADIUS = 20
	private const val SEARCH_BELOW = 20
	private const val SEARCH_ABOVE = 5
	private const val MAX_WALK = 32

	/**
	 * The treasure candidates across readings (Skyblocker): a reading is taken only when it and the feet are unchanged
	 * since the previous action-bar line (the player stands still, so the server's reading belongs to this position).
	 * The first such reading keeps every spot whose expected reading lies within [TOLERANCE]; later ones keep only those
	 * of the remaining candidates that match again. A reading nothing matches any more starts over with every spot (the
	 * treasure moved after a find). [ignored] spots never count.
	 */
	class Candidates(private val spots: LongArray) {
		private val alive = BooleanArray(spots.size)
		var count = 0
			private set
		/** Readings applied (see the class doc) since the last [reset]. */
		var samples = 0
			private set
		private var lastDistance = Double.NaN
		private var lastX = Double.NaN
		private var lastY = Double.NaN
		private var lastZ = Double.NaN

		/** The one spot left (an index into the spots), or -1. */
		val solved: Int
			get() = if (count == 1) alive.indexOfFirst { it } else -1

		fun reset() {
			alive.fill(false)
			count = 0
			samples = 0
			lastDistance = Double.NaN
			lastX = Double.NaN
		}

		/** The candidates' indices into the spots. */
		fun indices(): IntArray {
			val out = IntArray(count)
			var next = 0
			for (index in alive.indices) if (alive[index]) out[next++] = index
			return out
		}

		fun isCandidate(index: Int): Boolean = alive.getOrElse(index) { false }

		/** Drops a candidate (a spot found or given up on). */
		fun drop(index: Int) {
			if (index !in alive.indices || !alive[index]) return
			alive[index] = false
			count--
		}

		/** One action-bar [distance] with the feet at [x], [y], [z]; true when it was applied (see the class doc). */
		fun onReading(distance: Double, x: Double, y: Double, z: Double, ignored: (Int) -> Boolean = { false }): Boolean {
			val still = distance == lastDistance && abs(x - lastX) < STILL_EPSILON && abs(y - lastY) < STILL_EPSILON && abs(z - lastZ) < STILL_EPSILON
			lastDistance = distance
			lastX = x
			lastY = y
			lastZ = z
			if (!still) return false
			samples++
			if (count > 0) {
				for (index in alive.indices) {
					if (alive[index] && (ignored(index) || abs(readingAt(spots[index], x, y, z) - distance) >= TOLERANCE)) {
						alive[index] = false
						count--
					}
				}
				if (count > 0) return true
			}
			for (index in spots.indices) {
				if (!ignored(index) && abs(readingAt(spots[index], x, y, z) - distance) < TOLERANCE) {
					alive[index] = true
					count++
				}
			}
			return true
		}

		private companion object {
			const val STILL_EPSILON = 1.0E-3
		}
	}
}

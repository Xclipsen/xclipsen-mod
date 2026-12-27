package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.AutoMinerScoring
import de.xclipsen.ircbridge.PickobulusHelperFeature
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.autominer.walk.OreSpots
import de.xclipsen.ircbridge.autominer.walk.PickobulusPolicy
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor

/**
 * How much ore a Pickobulus takes from places along a [VeinLine] (pure): the live ore of the blast around the best block a
 * throw from there reaches. It says whether a ready throw should wait for a denser spot further on ([ahead]).
 */
internal class VeinThrows(private val cells: WarpCells, private val map: VeinMap, private val line: VeinLine) {
	/** A place further on: the [ore] a throw takes there, [gain] of it more than here, and the [ticks] until the feet come by. */
	class Spot(val ore: Int, val gain: Int, val ticks: Double)

	/** How long the last [ahead] took. */
	var millis = 0.0
		private set

	private val values = DoubleArray(SIDE * SIDE * SIDE)
	private var sums: DoubleArray? = null
	private var ranked = LongArray(0)
	/** The lowest corner of the counted cube. */
	private var fromX = 0
	private var fromY = 0
	private var fromZ = 0

	/**
	 * The place the feet of [walk] come by next that is worth the most, when a throw takes [now] ore here and every tick until
	 * then costs [lossPerTick] ore; null on a line without a way.
	 */
	fun ahead(walk: VeinWalk, now: Int, lossPerTick: Double): Spot? {
		if (walk.s.isNaN()) return null
		val began = System.nanoTime()
		countOre(walk.s)
		// The same estimate for here and there: it takes a little more than the throws really do.
		val here = maxOf(now, ore(walk.s))
		var best: Spot? = null
		var away = STATION
		while (away <= MAX_AWAY) {
			// Beyond the end of the line they come back.
			var s = walk.s + walk.pass.direction * away
			if (s > line.length) s = 2 * line.length - s else if (s < 0.0) s = -s
			if (s in 0.0..line.length) {
				val ore = ore(s)
				val spot = Spot(ore, ore - here, away * TICKS_PER_BLOCK)
				if (best == null || spot.ore - lossPerTick * spot.ticks > best.ore - lossPerTick * best.ticks) best = spot
			}
			away += STATION
		}
		millis = (System.nanoTime() - began) / 1.0E6
		return best
	}

	/** The most ore one throw from [s] takes now. */
	fun best(s: Double): Int {
		countOre(s)
		return ore(s)
	}

	private fun ore(s: Double): Int {
		val x = line.x(s)
		val y = eyeY(s)
		val z = line.z(s)
		if (ranked.size < map.size) ranked = LongArray(map.size + map.size / 4)
		var count = 0
		for (block in 0 until map.size) {
			val pos = map.position(block)
			if (abs(BlockPos.getX(pos) - floor(x)) > RADIUS || abs(BlockPos.getY(pos) - floor(y)) > RADIUS || abs(BlockPos.getZ(pos) - floor(z)) > RADIUS) continue
			val ore = blast(pos)
			if (ore > 0) ranked[count++] = (ore.toLong() shl 32) or block.toLong()
		}
		ranked.sort(0, count)
		for (rank in count - 1 downTo maxOf(0, count - MAX_LOOKS)) {
			if (OreSpots.visibleFrom(cells, x, y, z, map.position(ranked[rank].toInt()))) return (ranked[rank] ushr 32).toInt()
		}
		return 0
	}

	/** Live ore of the vein in the blast of a throw on the block at [pos]. */
	private fun blast(pos: Long): Int {
		val x = BlockPos.getX(pos) - fromX
		val y = BlockPos.getY(pos) - fromY
		val z = BlockPos.getZ(pos) - fromZ
		return AutoMinerScoring.boxSum(
			checkNotNull(sums), SIDE,
			x + PickobulusPolicy.BLAST_LOW, y + PickobulusPolicy.BLAST_LOW, z + PickobulusPolicy.BLAST_LOW,
			x + PickobulusPolicy.BLAST_HIGH, y + PickobulusPolicy.BLAST_HIGH, z + PickobulusPolicy.BLAST_HIGH,
		).toInt()
	}

	/** Where a throw starts with the feet at [s]. */
	private fun eyeY(s: Double): Double = line.feetY(s) + EtherwarpRays.SNEAK_EYE_HEIGHT + PickobulusHelperFeature.RAYCAST_HEIGHT_OFFSET

	/** Counts the live ore the throws from [s] and the places ahead of it reach. */
	private fun countOre(s: Double) {
		fromX = floor(line.x(s)).toInt() - AROUND
		fromY = floor(eyeY(s)).toInt() - AROUND
		fromZ = floor(line.z(s)).toInt() - AROUND
		values.fill(0.0)
		for (block in 0 until map.size) {
			if (!map.isAlive(block)) continue
			val pos = map.position(block)
			val x = BlockPos.getX(pos) - fromX
			val y = BlockPos.getY(pos) - fromY
			val z = BlockPos.getZ(pos) - fromZ
			if (x in 0 until SIDE && y in 0 until SIDE && z in 0 until SIDE) values[(x * SIDE + y) * SIDE + z] = 1.0
		}
		sums = AutoMinerScoring.prefixSums(values, SIDE, sums)
	}

	companion object {
		/** Blocks within this many of the player on each axis are thrown at. */
		const val RADIUS = 12
		/** Places this far apart are looked at, this far ahead. */
		private const val STATION = 1.0
		private const val MAX_AWAY = 3.0
		/** The counted cube reaches this far around the feet's place: the blasts of the furthest throws from the places ahead. */
		private const val AROUND = RADIUS - PickobulusPolicy.BLAST_LOW + MAX_AWAY.toInt() + 1
		private const val SIDE = 2 * AROUND + 1
		/** The feet work their way along the line at this pace, the stands between the bursts included. */
		private const val TICKS_PER_BLOCK = 23.0
		/** Blocks a place's throw is tried on, the best first. */
		private const val MAX_LOOKS = 16
	}
}

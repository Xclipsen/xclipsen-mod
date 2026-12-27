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

	private val values = DoubleArray(SIDE * SIDE * SIDE)
	private var sums: DoubleArray? = null
	private var ranked = LongArray(0)

	/**
	 * The place the feet of [walk] come by next that is worth the most, when a throw takes [now] ore here and every tick until
	 * then costs [lossPerTick] ore; null on a line without a way.
	 */
	fun ahead(walk: VeinWalk, now: Int, lossPerTick: Double): Spot? {
		if (walk.s.isNaN()) return null
		countOre()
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
		return best
	}

	/** The most ore one throw from [s] takes now. */
	fun best(s: Double): Int {
		countOre()
		return ore(s)
	}

	private fun ore(s: Double): Int {
		val x = line.x(s)
		val y = line.feetY(s) + EtherwarpRays.SNEAK_EYE_HEIGHT + PickobulusHelperFeature.RAYCAST_HEIGHT_OFFSET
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
		val x = BlockPos.getX(pos) - BlockPos.getX(map.start) + VeinMap.RADIUS
		val y = BlockPos.getY(pos) - BlockPos.getY(map.start) + VeinMap.RADIUS
		val z = BlockPos.getZ(pos) - BlockPos.getZ(map.start) + VeinMap.RADIUS
		return AutoMinerScoring.boxSum(
			checkNotNull(sums), SIDE,
			x + PickobulusPolicy.BLAST_LOW, y + PickobulusPolicy.BLAST_LOW, z + PickobulusPolicy.BLAST_LOW,
			x + PickobulusPolicy.BLAST_HIGH, y + PickobulusPolicy.BLAST_HIGH, z + PickobulusPolicy.BLAST_HIGH,
		).toInt()
	}

	private fun countOre() {
		values.fill(0.0)
		for (block in 0 until map.size) {
			if (!map.isAlive(block)) continue
			val pos = map.position(block)
			val x = BlockPos.getX(pos) - BlockPos.getX(map.start) + VeinMap.RADIUS
			val y = BlockPos.getY(pos) - BlockPos.getY(map.start) + VeinMap.RADIUS
			val z = BlockPos.getZ(pos) - BlockPos.getZ(map.start) + VeinMap.RADIUS
			values[(x * SIDE + y) * SIDE + z] = 1.0
		}
		sums = AutoMinerScoring.prefixSums(values, SIDE, sums)
	}

	companion object {
		/** Blocks within this many of the player on each axis are thrown at. */
		const val RADIUS = 12
		private const val SIDE = 2 * VeinMap.RADIUS + 1
		/** Places this far apart are looked at, this far ahead. */
		private const val STATION = 1.0
		private const val MAX_AWAY = 3.0
		/** The feet work their way along the line at this pace, the stands between the bursts included. */
		private const val TICKS_PER_BLOCK = 23.0
		/** Blocks a place's throw is tried on, the best first. */
		private const val MAX_LOOKS = 16
	}
}

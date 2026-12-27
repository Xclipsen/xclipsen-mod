package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.autominer.walk.PickobulusPolicy
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState

/**
 * The blocks within [reach] of the player on each axis, ranked by what a Pickobulus thrown at them takes: every ore with a
 * face touching air in the blast around the hit block (the fixed rule of [PickobulusHelperFeature.calculate]). Whether a throw
 * can land there is the caller's question. Pure; the arrays are used again for every look, so one thread at a time.
 */
internal class PickobulusCube(val reach: Int) {
	private val radius = reach - PickobulusPolicy.BLAST_LOW
	/** The world around the player, with the blasts of the furthest throws; filled before [rank]. */
	val snapshot = MiningSnapshot(radius)
	private val side = snapshot.side
	private val values = DoubleArray(side * side * side)
	private var sums: DoubleArray? = null
	private val across = 2 * reach + 1
	private val ranks = LongArray(across * across * across)

	/** How many blocks have a blast that takes anything. */
	var count = 0
		private set

	/** Ranks the blocks of the [snapshot] by the summed worth of their blast ([valueOf] a block), without the [excluded] ore. */
	fun rank(excluded: Set<BlockPos>, valueOf: (BlockState) -> Double) {
		weigh(valueOf)
		for (pos in excluded) snapshot.index(pos).let { if (it >= 0) values[it] = 0.0 }
		sums = AutoMinerScoring.prefixSums(values, side, sums).also(::rankPlaces)
	}

	private fun weigh(valueOf: (BlockState) -> Double) {
		for (at in values.indices) {
			val worth = snapshot.state(at)?.let(valueOf) ?: 0.0
			values[at] = if (worth != 0.0 && touchesAir(at)) worth else 0.0
		}
	}

	private fun rankPlaces(sums: DoubleArray) {
		count = 0
		for (place in ranks.indices) {
			val x = place / across / across - reach + radius
			val y = place / across % across - reach + radius
			val z = place % across - reach + radius
			val total = AutoMinerScoring.boxSum(
				sums, side,
				x + PickobulusPolicy.BLAST_LOW, y + PickobulusPolicy.BLAST_LOW, z + PickobulusPolicy.BLAST_LOW,
				x + PickobulusPolicy.BLAST_HIGH, y + PickobulusPolicy.BLAST_HIGH, z + PickobulusPolicy.BLAST_HIGH,
			)
			if (total > 0.0) ranks[count++] = (total.toFloat().toRawBits().toLong() shl 32) or place.toLong()
		}
		ranks.sort(0, count)
	}

	/** The block of [rank] (0 the best). */
	fun place(rank: Int): BlockPos {
		val place = ranks[count - 1 - rank].toInt()
		return snapshot.origin.offset(place / across / across - reach, place / across % across - reach, place % across - reach)
	}

	/** What the blast of [rank] takes. */
	fun total(rank: Int): Double = Float.fromBits((ranks[count - 1 - rank] ushr 32).toInt()).toDouble()

	/** What Pickobulus gets for the block at [pos]. */
	fun value(pos: BlockPos): Double = snapshot.index(pos).let { if (it < 0) 0.0 else values[it] }

	private fun touchesAir(at: Int): Boolean {
		val x = at / side / side
		val y = at / side % side
		val z = at % side
		return x > 0 && isAir(at - side * side) || x < side - 1 && isAir(at + side * side) ||
			y > 0 && isAir(at - side) || y < side - 1 && isAir(at + side) || z > 0 && isAir(at - 1) || z < side - 1 && isAir(at + 1)
	}

	private fun isAir(at: Int): Boolean = snapshot.state(at)?.isAir == true
}

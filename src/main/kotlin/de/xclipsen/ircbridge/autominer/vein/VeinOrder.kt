package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.AutoMinerTargeting
import net.minecraft.core.BlockPos

/**
 * The order in which a miner on a [VeinWalk] takes the ore in reach, as ticks on top of what a block costs anyway (pure): first
 * what the feet are about to leave behind, Titanium always, light blue Mithril a little sooner, a single block and one
 * already left behind only when nothing else is there.
 */
internal class VeinOrder(private val map: VeinMap, private val walk: VeinWalk) : AutoMinerTargeting.PlannedOrder {
	override fun contains(pos: BlockPos): Boolean = map.indexOf(pos.asLong()) >= 0

	override fun extraTicks(pos: BlockPos): Double {
		val block = map.indexOf(pos.asLong())
		if (block < 0) return OUTSIDE_TICKS
		val kind = map.kind(block)
		if (kind == VeinMap.TITANIUM) return -TITANIUM_TICKS
		var ticks = if (kind == VeinMap.LIGHT_BLUE) -LIGHT_BLUE_TICKS else 0.0
		val ahead = walk.aheadOf(pos)
		// NaN before the feet have a place on the line: no order along it yet.
		if (ahead < -LEFT_BEHIND) ticks += LEFT_TICKS else if (ahead >= -LEFT_BEHIND) ticks += (TICKS_PER_BLOCK * (ahead + LEFT_BEHIND)).coerceAtMost(MAX_AHEAD_TICKS)
		if (!map.hasNeighbour(block)) ticks += SINGLE_TICKS
		return ticks
	}

	/** The densest spot ahead: one the feet have passed is worth half, they mine it on the way back anyway. */
	override fun throwShare(center: BlockPos): Double = if (walk.aheadOf(center) < -LEFT_BEHIND) PASSED_SHARE else 1.0

	private companion object {
		const val TITANIUM_TICKS = 4.0
		const val LIGHT_BLUE_TICKS = 1.0
		const val SINGLE_TICKS = 3.0
		/** Every block further ahead along the line waits this much longer. */
		const val TICKS_PER_BLOCK = 0.5
		const val MAX_AHEAD_TICKS = 4.0
		/** Further behind the feet than this a block is left where it is. */
		const val LEFT_BEHIND = 1.5
		const val LEFT_TICKS = 6.0
		const val OUTSIDE_TICKS = 3.0
		const val PASSED_SHARE = 0.5
	}
}

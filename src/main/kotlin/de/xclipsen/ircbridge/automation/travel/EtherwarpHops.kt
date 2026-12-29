package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import kotlin.math.sqrt

/**
 * Etherwarp hops for a walk (Walk to Ore's travel): the cell furthest along a [WalkPath] that the player can etherwarp
 * onto from where the eye is, so a long walk becomes one warp and the short rest of the way. Only cells of the path are
 * tried: the walker already knows the way on from each of them. A cell counts when its floor block (the block under the
 * open feet cell, or a thin snow cover in the feet cell) is the first block a robust etherwarp ray stops at ([EtherwarpRays.aimAt], [EtherwarpRays.hitsRobustly]:
 * top two cells free, clear line of sight, within range) and the warp lands on that cell.
 *
 * [findTransmission] does the same for the AOTV's plain right click (instant transmission, 8 blocks plus Tuned
 * Transmission straight ahead): the path cell furthest along that a transmission from the standing eye lands on under
 * both of Hypixel's close-floor outcomes ([Transmission.landsOn]). Pure, unit-tested.
 */
internal object EtherwarpHops {
	/**
	 * A warp onto [target] (the floor block), landing on path cell [pathIndex] ([landing], the feet cell right after the
	 * warp: the path cell, or the one above it when its thin snow cover takes the warp).
	 */
	class Hop(
		val target: Long,
		val landing: Long,
		val pathIndex: Int,
		val yaw: Float,
		val pitch: Float,
		/** Path blocks the warp saves (walked length from the feet to the landing cell). */
		val saved: Double,
		/** Straight distance from the eye to the target block's centre. */
		val distance: Double,
		/**
		 * Set for an instant transmission (no sneak): the point the camera aims at, from which the step aims again once
		 * the feet stopped ([Transmission.aimOnto]); [target] and [landing] are then both the landing cell.
		 */
		val aimPoint: DoubleArray? = null,
		/** In place of a climb, a leap or a drop of the way: the way needs it, however little it saves. */
		val replaces: Boolean = false,
	) {
		val isTransmission: Boolean get() = aimPoint != null
	}

	/**
	 * The hop furthest along [path] from the path cell [fromIndex] (the one the feet stand at or head for) that saves at
	 * least [minSaved] blocks of walking, seen from the sneaking eye ([eyeX], [eyeY], [eyeZ]) within [range]; null when
	 * none does. Cells whose top middle the eye sees get a full aim (a few hundred short rays), of the hidden ones only the
	 * [maxChecks] furthest; [skip] leaves targets out (ones the server turned down before). What the way costs beyond its
	 * length from each cell on ([extra], [WaterWay.extra]) counts as saved too. With [warps] those the way itself warps to
	 * ([EtherwarpWay]) are always looked at in full.
	 */
	fun find(
		cells: WarpCells,
		eyeX: Double,
		eyeY: Double,
		eyeZ: Double,
		path: WalkPath,
		fromIndex: Int,
		range: Double,
		minSaved: Double,
		maxChecks: Int = MAX_CHECKS,
		warps: Boolean = false,
		extra: DoubleArray? = null,
		skip: ((Long) -> Boolean)? = null,
	): Hop? {
		val size = path.cells.size
		if (fromIndex !in 0 until size - 1) return null
		val remaining = remainingLengths(path)
		val left = remaining[fromIndex]
		val most = extra?.get(fromIndex) ?: 0.0
		if (left + most < minSaved) return null
		val out = FloatArray(2)
		val look = DoubleArray(3)
		val rays = LadderRays.of(cells)
		var checks = 0
		for (index in size - 1 downTo fromIndex + 1) {
			val saved = left - remaining[index]
			if (saved + most - (extra?.get(index) ?: 0.0) < minSaved) return null
			val cell = path.cells[index]
			val target = floorTarget(cells, cell)
			if (target == EtherwarpRays.NONE || skip?.invoke(target) == true) continue
			val tx = BlockPos.getX(target) + 0.5 - eyeX
			val ty = BlockPos.getY(target) + 0.5 - eyeY
			val tz = BlockPos.getZ(target) + 0.5 - eyeZ
			val distance = sqrt(tx * tx + ty * ty + tz * tz)
			if (distance > range) continue
			// Cells whose middle is in plain sight always get their full aim; of the others only the first few.
			val inPlainSight = EtherwarpRays.sees(rays, eyeX, eyeY, eyeZ, tx, BlockPos.getY(target) + TOP_MIDDLE - eyeY, tz, target, range)
			if (!inPlainSight && !(warps && path.kindAt(index) == WalkWarp.WARP) && ++checks > maxChecks) continue
			if (!shows(rays, eyeX, eyeY, eyeZ, target, range, out, look)) continue
			return Hop(target, EtherwarpRays.etherwarpLanding(cells, target), index, out[0], out[1], saved, distance, replaces = path.movesBetween(fromIndex, index))
		}
		return null
	}

	/** The eye has a robust aim on the block [target] ([out]: its yaw and pitch). */
	fun shows(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, target: Long, range: Double, out: FloatArray = FloatArray(2), look: DoubleArray = DoubleArray(3),
	): Boolean {
		if (EtherwarpRays.grazes(cells, eyeX, eyeY, eyeZ, target)) return false
		val rays = LadderRays.of(cells)
		return EtherwarpRays.aimAtInto(rays, eyeX, eyeY, eyeZ, target, range, 0L, out, look) && EtherwarpRays.hitsRobustly(rays, eyeX, eyeY, eyeZ, out[0], out[1], target, range)
	}

	/**
	 * The transmission hop furthest along [path] from path cell [fromIndex] that saves at least [minSaved] blocks of
	 * walking, from the feet ([feetX], [feetY], [feetZ]) standing (not sneaking) with transmission [range]; null when none
	 * does. A path cell counts when it stands on a full block, lies within the range and a rotation towards it (or a
	 * little above or below its middle) lands on it under both close-floor outcomes: at the end of the range, or in
	 * front of the wall a straight stretch runs into. Checks at most [maxChecks] cells; [skip] leaves cells out, [extra] as in [find].
	 */
	fun findTransmission(
		cells: WarpCells,
		feetX: Double,
		feetY: Double,
		feetZ: Double,
		path: WalkPath,
		fromIndex: Int,
		range: Double,
		minSaved: Double,
		maxChecks: Int = MAX_TRANSMISSION_CHECKS,
		extra: DoubleArray? = null,
		skip: ((Long) -> Boolean)? = null,
	): Hop? {
		val size = path.cells.size
		if (fromIndex !in 0 until size - 1) return null
		val remaining = remainingLengths(path)
		val left = remaining[fromIndex]
		val most = extra?.get(fromIndex) ?: 0.0
		if (left + most < minSaved) return null
		val rotation = FloatArray(2)
		var checks = 0
		for (index in size - 1 downTo fromIndex + 1) {
			val saved = left - remaining[index]
			if (saved + most - (extra?.get(index) ?: 0.0) < minSaved) return null
			val cell = path.cells[index]
			if (skip?.invoke(cell) == true) continue
			val distance = transmissionDistance(cells, feetX, feetY, feetZ, cell, range)
			if (distance.isNaN()) continue
			if (++checks > maxChecks) return null
			val aim = aimTransmission(cells, feetX, feetY, feetZ, cell, range, rotation) ?: continue
			return Hop(cell, cell, index, rotation[0], rotation[1], saved, distance, aim, path.movesBetween(fromIndex, index))
		}
		return null
	}

	/** Blocks from the standing eye to where a transmission onto [cell] aims; NaN when it is out of [range] or stands on no full block. */
	fun transmissionDistance(cells: WarpCells, feetX: Double, feetY: Double, feetZ: Double, cell: Long, range: Double): Double {
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		val dx = x + 0.5 - feetX
		val dy = y + TRANSMISSION_AIM_HEIGHT - feetY - EtherwarpRays.STAND_EYE_HEIGHT
		val dz = z + 0.5 - feetZ
		val distance = sqrt(dx * dx + dy * dy + dz * dz)
		if (distance > range + TRANSMISSION_BEYOND || LiquidCells.wet(cells, x, y, z)) return Double.NaN
		val floor = cells.info(x, y - 1, z)
		return if (floor.aotv and TransmissionFlags.PASSABLE != 0 || floor.aotv and TransmissionFlags.FULL_CUBE == 0) Double.NaN else distance
	}

	/** The point a transmission from the feet onto [cell] aims at, its look written into [rotation]; null when none lands there. */
	fun aimTransmission(cells: WarpCells, feetX: Double, feetY: Double, feetZ: Double, cell: Long, range: Double, rotation: FloatArray): DoubleArray? {
		val aim = doubleArrayOf(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell) + TRANSMISSION_AIM_HEIGHT, BlockPos.getZ(cell) + 0.5)
		return aim.takeIf { Transmission.aimOnto(cells, feetX, feetY, feetZ, aim[0], aim[1], aim[2], range, cell, rotation) }
	}

	/**
	 * The floor block an etherwarp onto walk cell [cell] targets: the block under an open feet cell when the warp lands
	 * exactly on [cell] (not a fence or wall, which lands a block higher, nor a block a click would interact with), or the
	 * thin cover (one or two snow layers, a carpet) in the feet cell itself: the warp lands on top of it and the feet drop
	 * into [cell]. [EtherwarpRays.NONE] otherwise (a floor too high to stand in, an unknown cell, blocks in the way, water).
	 */
	fun floorTarget(cells: WarpCells, cell: Long): Long {
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		if (EtherwarpRays.coverOf(cells, BlockPos.asLong(x, y - 1, z)) == cell) {
			val above = cells.flags(x, y + 1, z) or cells.flags(x, y + 2, z)
			return if (above and (WarpBlocks.CLEARANCE_BLOCK or WarpBlocks.UNKNOWN) != 0) EtherwarpRays.NONE else cell
		}
		val feet = cells.flags(x, y, z)
		val head = cells.flags(x, y + 1, z)
		if (LiquidCells.wet(cells, x, y, z) || feet and WarpBlocks.ETHER_PASS == 0 || (feet or head) and (WarpBlocks.CLEARANCE_BLOCK or WarpBlocks.UNKNOWN) != 0) return EtherwarpRays.NONE
		val floor = cells.flags(x, y - 1, z)
		if (floor and (WarpBlocks.ETHER_PASS or WarpBlocks.NO_TARGET or WarpBlocks.UNKNOWN or WarpBlocks.TALL) != 0) return EtherwarpRays.NONE
		return BlockPos.asLong(x, y - 1, z)
	}

	/** Grid length from each path cell to the end. */
	fun remainingLengths(path: WalkPath): DoubleArray {
		val size = path.cells.size
		val remaining = DoubleArray(size)
		for (index in size - 2 downTo 0) remaining[index] = remaining[index + 1] + path.stepLength(index + 1)
		return remaining
	}

	/**
	 * The path cell nearest the feet ([x], [z]) between [from] and [to] (cell indices, e.g. the follower's last and next
	 * waypoint): where the remaining walk is measured from.
	 */
	fun nearestIndex(path: WalkPath, x: Double, z: Double, from: Int, to: Int): Int {
		var best = from.coerceIn(0, path.cells.size - 1)
		var bestDistance = Double.MAX_VALUE
		for (index in from.coerceAtLeast(0)..to.coerceAtMost(path.cells.size - 1)) {
			val cell = path.cells[index]
			val dx = BlockPos.getX(cell) + 0.5 - x
			val dz = BlockPos.getZ(cell) + 0.5 - z
			val distance = dx * dx + dz * dz
			if (distance < bestDistance) {
				bestDistance = distance
				best = index
			}
		}
		return best
	}

	/** Full aims tried per search on cells that are not in plain sight, the furthest first. */
	const val MAX_CHECKS = 24
	/** Just below the top face, so the ray ends in the block and not in the air above it. */
	private const val TOP_MIDDLE = 0.999
	/** Fewer for transmissions: each tries several aims, and the search runs on the client tick. */
	const val MAX_TRANSMISSION_CHECKS = 12
	/** A transmission aims at this height above a landing cell's floor: the middle of the band that lands on it. */
	const val TRANSMISSION_AIM_HEIGHT = 1.0
	/** The middle of the cell a transmission lands in lies at most so many blocks beyond its range. */
	const val TRANSMISSION_BEYOND = 1.0
}

package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks.CLEARANCE_BLOCK
import de.xclipsen.ircbridge.automation.WarpBlocks.ETHER_PASS
import de.xclipsen.ircbridge.automation.WarpBlocks.NO_TARGET
import de.xclipsen.ircbridge.automation.WarpBlocks.PASSABLE
import de.xclipsen.ircbridge.automation.WarpBlocks.SNAG
import de.xclipsen.ircbridge.automation.WarpBlocks.SUPPORT
import de.xclipsen.ircbridge.automation.WarpBlocks.SWIM_LID
import de.xclipsen.ircbridge.automation.WarpBlocks.TALL
import de.xclipsen.ircbridge.automation.WarpBlocks.UNKNOWN
import de.xclipsen.ircbridge.automation.WarpBlocks.WATER
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sqrt

/** Block-based ray models for etherwarp, instant transmission, line of sight and standing checks. */
internal object TravelRays {
	/** [edgeColumns] result: a neighbour column without any known block to stop a fall. */
	const val VOID_EDGE = -1

	/** Precomputed etherwarp fan: pitch -90..90 in 7° steps, yaw in 6°/cos(pitch) steps. */
	val FAN: List<FanRay> = buildFan(7, 6.0)

	/**
	 * Coarse fan for planner nodes after the start (pitch 10°, yaw 10°/cos(pitch), about 40 % of [FAN]): goal-directed
	 * and vantage rays cover the long hops there, the fan only has to find stepping stones.
	 */
	val COARSE_FAN: List<FanRay> = buildFan(10, 10.0)

	class FanRay(val yaw: Float, val pitch: Float, val dx: Double, val dy: Double, val dz: Double) {
		private val horizontal = sqrt(dx * dx + dz * dz)
		val hx = if (horizontal > 1.0E-6) dx / horizontal else 0.0
		val hz = if (horizontal > 1.0E-6) dz / horizontal else 0.0
	}

	/**
	 * Debug self-check: the etherwarp outcome of a click from the eye with the given rotation, worded like the sim's
	 * log ("hit x,y,z <block> d=… landing …", or the sim-like failure reason), followed by the inputs.
	 */
	fun describeEtherwarp(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, range: Double): String {
		val direction = EtherwarpRays.look(yaw, pitch)
		val context = "eye ${vec(eyeX, eyeY, eyeZ)} yaw ${fmt(Mth.wrapDegrees(yaw).toDouble(), 2)} pitch ${fmt(pitch.toDouble(), 2)} " +
			"range ${fmt(range, 0)}"
		val outcome = EtherwarpRays.traceEtherwarp(cells, eyeX, eyeY, eyeZ, direction[0], direction[1], direction[2], range) { status, x, y, z ->
			val info = cells.info(x, y, z)
			val distance = fmt(distance(eyeX, eyeY, eyeZ, x + 0.5, y + 0.5, z + 0.5), 2)
			val feetY = y + if (info.flags and TALL != 0) 2 else 1
			when (status) {
				EtherwarpRays.RAY_TARGET -> "hit $x,$y,$z ${info.name} d=$distance landing ${vec(x + 0.5, feetY.toDouble(), z + 0.5)}"
				EtherwarpRays.RAY_BLOCKED -> "Blocked: hit $x,$y,$z ${info.name} d=$distance, feet ${cells.info(x, feetY, z).name} " +
					"head ${cells.info(x, feetY + 1, z).name}"
				EtherwarpRays.RAY_INTERACTABLE -> if (info.flags and ETHER_PASS != 0) {
					"interactable ${info.name} at $x,$y,$z d=$distance within use reach would take the click"
				} else {
					"bot skips interactable target $x,$y,$z ${info.name} d=$distance " +
						"(server would land at ${vec(x + 0.5, feetY.toDouble(), z + 0.5)})"
				}
				EtherwarpRays.RAY_UNKNOWN -> "unknown cell at $x,$y,$z d=$distance (not captured or unloaded)"
				EtherwarpRays.RAY_NO_SOLID -> "NoTarget: ray ended at $x,$y,$z (${info.name}) after ${fmt(range, 1)} blocks without a solid block"
				else -> "NoTarget: ray gave up after ${EtherwarpRays.MAX_RAY_STEPS} voxels"
			}
		}
		return "$outcome | $context"
	}

	/** Standing y after falling from (x, y, z), or null when the fall hits something odd or unknown or in a [noGo] column. */
	fun settle(cells: WarpCells, x: Int, y: Int, z: Int, maxFall: Int = MAX_SETTLE_FALL, noGo: NoGoColumns): Int? {
		if (noGo.contains(x, z)) return null
		var feetY = y
		repeat(maxFall + 1) {
			val feet = cells.flags(x, feetY, z)
			val head = cells.flags(x, feetY + 1, z)
			if ((feet or head) and UNKNOWN != 0) return null
			if (feet and PASSABLE == 0 || head and PASSABLE == 0) return null
			val below = cells.flags(x, feetY - 1, z)
			if (below and UNKNOWN != 0) return null
			if (below and SUPPORT != 0) return feetY
			if (below and PASSABLE == 0) return null
			feetY--
		}
		return null
	}

	/** Feet (x, y, z) stand on support with room for the head, outside every [noGo] column. */
	fun isStandable(cells: WarpCells, x: Int, y: Int, z: Int, noGo: NoGoColumns): Boolean {
		if (noGo.contains(x, z)) return false
		val feet = cells.flags(x, y, z)
		val head = cells.flags(x, y + 1, z)
		val below = cells.flags(x, y - 1, z)
		if ((feet or head or below) and UNKNOWN != 0) return false
		return feet and PASSABLE != 0 && head and PASSABLE != 0 && below and SUPPORT != 0
	}

	/**
	 * A plant without collision whose outline catches the crosshair ([WarpBlocks.SNAG]: sugar cane, tall grass, vines) fills
	 * the feet or head cell of a stand at ([x], [y], [z]): every left click from there would hit the plant. Never a fight
	 * stand.
	 */
	fun isSnagged(cells: WarpCells, x: Int, y: Int, z: Int): Boolean =
		(cells.flags(x, y, z) or cells.flags(x, y + 1, z)) and SNAG != 0

	/**
	 * A lily pad ([SWIM_LID]) one or two cells above the feet cell (x, y, z): a body floating in water there cannot
	 * swim up or climb out over a bank (live 18:39 at -737,118,3: the swim-out walk stalled under one forever).
	 */
	fun swimCapped(cells: WarpCells, x: Int, y: Int, z: Int): Boolean =
		(cells.flags(x, y + 1, z) or cells.flags(x, y + 2, z)) and SWIM_LID != 0

	/**
	 * A lily pad ([SWIM_LID]) in a column beside (x, y, z), at the feet's level or one below: a transmission landing
	 * there, predicted only to about half a block, may come down a block off, through the lily pad into the water.
	 */
	fun besideSwimLid(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
		for (dx in -1..1) {
			for (dz in -1..1) {
				if (dx == 0 && dz == 0) continue
				if ((cells.flags(x + dx, y, z + dz) or cells.flags(x + dx, y - 1, z + dz)) and SWIM_LID != 0) return true
			}
		}
		return false
	}

	/**
	 * A collision box of [info] spans the whole cell footprint: feet that step onto the block stand on it wherever they
	 * are in the cell (slabs, snow layers, stairs, beds), unlike a small block they may pass or slide off (pots, candles).
	 */
	fun hasFullFloor(info: WarpBlockInfo): Boolean {
		val boxes = info.boxes
		var index = 0
		while (index + 5 < boxes.size) {
			if (boxes[index] <= FLOOR_EPSILON && boxes[index + 2] <= FLOOR_EPSILON &&
				boxes[index + 3] >= 1.0 - FLOOR_EPSILON && boxes[index + 5] >= 1.0 - FLOOR_EPSILON
			) {
				return true
			}
			index += 6
		}
		return false
	}

	/** Neither the feet nor the head cell holds water (a wet landing makes the player swim and stalls every aim). */
	fun isDry(cells: WarpCells, x: Int, y: Int, z: Int): Boolean =
		(cells.flags(x, y, z) or cells.flags(x, y + 1, z)) and WATER == 0

	/**
	 * Edge check around a player standing in feet cell (x, [standY], z): for each of the 8 neighbour columns, finds the
	 * first known block that stops a fall (support or a tall wall) from the head cell down to [voidDepth] below the
	 * floor. Returns [VOID_EDGE] when a column has none at all (a void gap or unknown cells right beside the landing),
	 * otherwise the number of columns whose stop lies deeper than [edgeDepth] below the floor (a cliff edge).
	 */
	fun edgeColumns(cells: WarpCells, x: Int, standY: Int, z: Int, edgeDepth: Int, voidDepth: Int): Int {
		var edges = 0
		for (dx in -1..1) {
			for (dz in -1..1) {
				if (dx == 0 && dz == 0) continue
				val depth = stopDepth(cells, x + dx, standY, z + dz, voidDepth)
				if (depth == Int.MAX_VALUE) return VOID_EDGE
				if (depth > edgeDepth) edges++
			}
		}
		return edges
	}

	/** Cells below the floor of [standY] to the first known fall-stopping block in column (x, z), or Int.MAX_VALUE. */
	private fun stopDepth(cells: WarpCells, x: Int, standY: Int, z: Int, maxDepth: Int): Int {
		var y = standY + 1
		val bottom = standY - 1 - maxDepth
		while (y >= bottom) {
			val flags = cells.flags(x, y, z)
			if (flags and UNKNOWN != 0) return Int.MAX_VALUE
			if (flags and (SUPPORT or TALL) != 0) return standY - 1 - y
			y--
		}
		return Int.MAX_VALUE
	}

	/**
	 * True when a known fall-stopping block lies within [depth] cells below feet at ([x], [y], [z]) under any corner of
	 * a 0.6-wide body (or in the feet cell itself).
	 */
	fun supportBelow(cells: WarpCells, x: Double, y: Double, z: Double, depth: Int): Boolean {
		val top = floor(y).toInt()
		val minX = floor(x - BODY_HALF_WIDTH).toInt()
		val maxX = floor(x + BODY_HALF_WIDTH).toInt()
		val minZ = floor(z - BODY_HALF_WIDTH).toInt()
		val maxZ = floor(z + BODY_HALF_WIDTH).toInt()
		for (bx in minX..maxX) {
			for (bz in minZ..maxZ) {
				var cy = top
				while (cy >= top - depth) {
					val flags = cells.flags(bx, cy, bz)
					if (flags and UNKNOWN != 0) break
					if (flags and (SUPPORT or TALL) != 0) return true
					cy--
				}
			}
		}
		return false
	}

	/**
	 * Real feet height of a player standing in feet cell (x, y, z): on the collision top of the block below (a bottom
	 * slab gives y - 0.5, mud y - 0.125) or on a thin passable layer in the feet cell itself (carpet, snow layer).
	 * Planner, bot and debug output must all use this instead of the integer cell y, or every eye-based prediction
	 * from a slab is half a block off. Air and plants in the feet cell have no collision and lift nothing.
	 */
	fun feetY(cells: WarpCells, x: Int, y: Int, z: Int): Double {
		val below = cells.info(x, y - 1, z)
		val floor = y - 1 + if (below.flags and SUPPORT != 0) below.top.coerceIn(0.0, 1.0) else 1.0
		val layer = cells.info(x, y, z)
		return if (layer.flags and PASSABLE != 0 && layer.top > 0.0) max(floor, y + layer.top.coerceAtMost(1.0)) else floor
	}

	/** [feetY] of a packed feet cell. */
	fun feetY(cells: WarpCells, cell: Long): Double = feetY(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/**
	 * Feet cell of a player whose feet are at (x, y, z): the cell containing the feet, or the one above when the feet
	 * rest inside the top part of a non-passable block (standing on a bottom slab at 138.5 is cell 139, not the slab).
	 */
	fun feetCell(cells: WarpCells, x: Double, y: Double, z: Double): Long {
		val bx = floor(x).toInt()
		val by = floor(y + FEET_EPSILON).toInt()
		val bz = floor(z).toInt()
		val flags = cells.flags(bx, by, bz)
		val inside = flags and UNKNOWN == 0 && flags and PASSABLE == 0
		return BlockPos.asLong(bx, if (inside) by + 1 else by, bz)
	}

	/** True when the straight line between the two points only crosses ray-passable cells (end cells excluded). */
	fun lineOfSight(cells: WarpCells, x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double): Boolean {
		val dx = x1 - x0
		val dy = y1 - y0
		val dz = z1 - z0
		val length = sqrt(dx * dx + dy * dy + dz * dz)
		if (length < 1.0E-6) return true
		val steps = (length * 4).toInt().coerceAtLeast(1)
		val endX = floor(x1).toInt()
		val endY = floor(y1).toInt()
		val endZ = floor(z1).toInt()
		var lastX = Int.MIN_VALUE
		var lastY = Int.MIN_VALUE
		var lastZ = Int.MIN_VALUE
		for (step in 1 until steps) {
			val t = step.toDouble() / steps
			val x = floor(x0 + dx * t).toInt()
			val y = floor(y0 + dy * t).toInt()
			val z = floor(z0 + dz * t).toInt()
			if (x == lastX && y == lastY && z == lastZ) continue
			lastX = x
			lastY = y
			lastZ = z
			if (x == endX && y == endY && z == endZ) return true
			val flags = cells.flags(x, y, z)
			if (flags and UNKNOWN != 0) return false
			if (flags and ETHER_PASS == 0 && flags and PASSABLE == 0) return false
		}
		return true
	}

	private fun buildFan(pitchStep: Int, yawDegrees: Double): List<FanRay> {
		val rays = ArrayList<FanRay>(1200)
		var pitch = -90
		while (pitch <= 90) {
			val cos = cos(Math.toRadians(pitch.toDouble()))
			if (cos < 0.01) {
				val direction = EtherwarpRays.look(0.0f, pitch.toFloat())
				rays += FanRay(0.0f, pitch.toFloat(), direction[0], direction[1], direction[2])
			} else {
				val yawStep = (yawDegrees / cos).coerceAtMost(180.0)
				var yaw = -180.0
				while (yaw < 180.0) {
					val direction = EtherwarpRays.look(yaw.toFloat(), pitch.toFloat())
					rays += FanRay(yaw.toFloat(), pitch.toFloat(), direction[0], direction[1], direction[2])
					yaw += yawStep
				}
			}
			pitch += if (pitch < 90 && pitch + pitchStep > 90) 90 - pitch else pitchStep
		}
		return rays
	}

	private fun distance(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double): Double {
		val dx = x1 - x0
		val dy = y1 - y0
		val dz = z1 - z0
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	private fun fmt(value: Double, decimals: Int): String = String.format(Locale.ROOT, "%.${decimals}f", value)

	private fun vec(x: Double, y: Double, z: Double): String = "(${fmt(x, 2)}, ${fmt(y, 2)}, ${fmt(z, 2)})"

	private const val MAX_SETTLE_FALL = 24
	private const val FEET_EPSILON = 1.0E-3
	/** Slack when a box counts as spanning the cell footprint ([hasFullFloor]). */
	private const val FLOOR_EPSILON = 1.0E-3
	/** Slightly under the player's 0.3 half width, so a body flush against a wall does not count that wall's column. */
	private const val BODY_HALF_WIDTH = 0.299
}

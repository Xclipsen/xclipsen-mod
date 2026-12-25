package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A player body with vanilla's movement (26.3) in water, in lava, on the ground and in the air on a [WarpCells] world,
 * driven by key states tick by tick: `Entity.baseTick` (liquid heights, currents, swimming), `LocalPlayer.aiStep`
 * (sprint rules, sinking with sneak), `LivingEntity.aiStep` (jump key) and `travelInWater` / `travelInLava` /
 * `travelInAir`, `Entity.collide` with the step-up, and the lift out of a liquid against a bank. Collides with the
 * blocks' real boxes. Left out: bubble columns, blocks that slow (soul sand, honey), climbing, entities.
 *
 * [speedAttribute] is the movement-speed attribute without the sprint's 1.3 (0.4 at SkyBlock Speed 400), [depthStrider]
 * the enchantment's level (0..3, a third of `water_movement_efficiency` each).
 */
internal class LiquidBody(
	private val cells: WarpCells,
	var x: Double,
	var y: Double,
	var z: Double,
	private val speedAttribute: Double,
	private val stepHeight: Double = 1.2,
	private val jumpSpeed: Double = 0.42,
	private val gravity: Double = 0.08,
	depthStrider: Int = 0,
) {
	var vx = 0.0
	var vy = 0.0
	var vz = 0.0
	var yaw = 0.0f
	var pitch = 0.0f
	var onGround = false
	var horizontalCollision = false
		private set
	var sprinting = false
		private set
	var swimming = false
		private set
	var eyesInWater = false
		private set
	/** Liquid above the feet, in blocks (0 outside it). */
	var waterHeight = 0.0
		private set
	var lavaHeight = 0.0
		private set
	var lavaTicks = 0
		private set
	/** Fall since the last ground or water, halved every tick in lava, and the deepest that ended on the ground. */
	var fall = 0.0
		private set
	var landedFall = 0.0
		private set
	private val efficiency = depthStrider / 3.0
	private var height = STANDING
	private var eye = STANDING_EYE
	private var crouching = false
	private var sneakBefore = false
	private var jumpDelay = 0

	val inWater: Boolean get() = waterHeight > 0.0
	val inLava: Boolean get() = lavaHeight > 0.0
	private val speed: Double get() = speedAttribute * if (sprinting) WalkSteering.SPRINT_FACTOR else 1.0

	fun tick(forward: Int = 0, left: Int = 0, jump: Boolean = false, sprint: Boolean = false, sneak: Boolean = false) {
		val underWater = eyesInWater
		readLiquids()
		swimming = sprinting && inWater && (swimming || (underWater && flags(x, y, z) and WarpBlocks.WATER != 0))
		if (inWater) fall = 0.0
		if (inLava) {
			lavaTicks++
			fall *= 0.5
		}
		crouching = sneakBefore && !swimming && fits(CROUCHING)
		sneakBefore = sneak
		val shallow = inWater && !underWater
		if (sprint && forward > 0 && !shallow && (!crouching || underWater)) sprinting = true
		if (sprinting) {
			val stop = if (swimming) !inWater || (forward <= 0 && !onGround && !sneak) else shallow || forward <= 0 || horizontalCollision
			if (stop) sprinting = false
		}
		if (inWater && sneak) vy -= LIQUID_KEY
		if (vx * vx + vz * vz < 9.0E-6) {
			vx = 0.0
			vz = 0.0
		}
		if (abs(vy) < 0.003) vy = 0.0
		jumpKey(jump)
		if (swimming) {
			val lookY = -sin(Math.toRadians(pitch.toDouble()))
			if (lookY <= 0.0 || jump || liquidAt(x, y + 0.9, z)) vy += (lookY - vy) * if (lookY < -0.2) 0.085 else 0.06
		}
		val input = TravelKeys.keyInputScale(forward, left, crouching, 0.3)
		when {
			inWater -> travelInWater(forward, left, input, sneak)
			inLava -> travelInLava(forward, left, input, sneak)
			else -> travelInAir(forward, left, input, sneak)
		}
		val wanted = if (swimming) SWIMMING else if (sneak) CROUCHING else STANDING
		height = if (fits(wanted)) wanted else if (fits(CROUCHING)) CROUCHING else SWIMMING
		eye = when (height) {
			STANDING -> STANDING_EYE
			CROUCHING -> CROUCHING_EYE
			else -> SWIMMING_EYE
		}
	}

	private fun jumpKey(jump: Boolean) {
		if (jumpDelay > 0) jumpDelay--
		if (!jump) {
			jumpDelay = 0
			return
		}
		val depth = if (inLava) lavaHeight else waterHeight
		if ((inWater || inLava) && !(onGround && depth <= JUMP_DEPTH)) {
			vy += LIQUID_KEY
			return
		}
		if (!onGround || jumpDelay > 0) return
		vy = maxOf(jumpSpeed, vy)
		if (sprinting) push(1, 0, 0.2)
		jumpDelay = 10
	}

	private fun travelInWater(forward: Int, left: Int, input: Double, sneak: Boolean) {
		val falling = vy <= 0.0
		val oldY = y
		val share = if (onGround) efficiency else efficiency * 0.5
		var keep = if (sprinting) 0.9 else 0.8
		keep += (0.546 - keep) * share
		push(forward, left, (LIQUID_PUSH + (speed - LIQUID_PUSH) * share) * input)
		move(sneak)
		vx *= keep
		vz *= keep
		vy *= 0.8
		sinkSlowly(falling)
		liftOut(oldY)
	}

	private fun travelInLava(forward: Int, left: Int, input: Double, sneak: Boolean) {
		val falling = vy <= 0.0
		val oldY = y
		push(forward, left, LIQUID_PUSH * input)
		move(sneak)
		vx *= 0.5
		vz *= 0.5
		if (lavaHeight <= JUMP_DEPTH) {
			vy *= 0.8
			sinkSlowly(falling)
		} else {
			vy *= 0.5
		}
		vy -= gravity / 4.0
		liftOut(oldY)
	}

	private fun travelInAir(forward: Int, left: Int, input: Double, sneak: Boolean) {
		val ground = onGround
		push(forward, left, input * if (ground) speed else if (sprinting) 0.025999999 else 0.02)
		move(sneak)
		val keep = (if (ground) 0.6 else 1.0) * 0.91
		vx *= keep
		vz *= keep
		vy = (vy - gravity) * 0.98
	}

	private fun sinkSlowly(falling: Boolean) {
		if (sprinting) return
		vy = if (falling && abs(vy - 0.005) >= 0.003 && abs(vy - gravity / 16.0) < 0.003) -0.003 else vy - gravity / 16.0
	}

	/** Pressed against a bank whose top the body, moved up 0.6, is clear of (no block and no liquid): it is lifted out. */
	private fun liftOut(oldY: Double) {
		if (!horizontalCollision) return
		val up = vy + 0.6 - y + oldY
		if (free(x + vx, y + up, z + vz, height) && !anyLiquid(x + vx, y + up, z + vz)) vy = LIFT
	}

	private fun push(forward: Int, left: Int, amount: Double) {
		val keys = TravelKeys.keyPush(yaw, forward, left, amount)
		vx += keys[0]
		vz += keys[1]
	}

	private fun move(sneak: Boolean) {
		var dx = vx
		var dz = vz
		if (sneak && onGround && vy <= 0.0) {
			while (dx != 0.0 && overEdge(dx, 0.0)) dx = shorter(dx)
			while (dz != 0.0 && overEdge(0.0, dz)) dz = shorter(dz)
			while (dx != 0.0 && dz != 0.0 && overEdge(dx, dz)) {
				dx = shorter(dx)
				dz = shorter(dz)
			}
		}
		val moved = collide(dx, vy, dz, y)
		var rise = moved[1]
		val blockedDown = vy < 0.0 && moved[1] != vy
		if ((onGround || blockedDown) && (moved[0] != dx || moved[2] != dz)) {
			val from = if (blockedDown) y + moved[1] else y
			for (step in steps(dx, dz, from)) {
				val stepped = collide(dx, step, dz, from)
				if (sq(stepped[0]) + sq(stepped[2]) <= sq(moved[0]) + sq(moved[2])) continue
				moved[0] = stepped[0]
				moved[2] = stepped[2]
				rise = from - y + stepped[1]
				break
			}
		}
		if (sq(moved[0]) + sq(rise) + sq(moved[2]) >= 1.0 && waterOnTheWay(moved[0], rise, moved[2])) fall = 0.0
		x += moved[0]
		z += moved[2]
		y += rise
		horizontalCollision = abs(moved[0] - dx) > EPS || abs(moved[2] - dz) > EPS
		if (rise < 0.0) fall -= rise else if (rise > 0.0) fall = 0.0
		onGround = vy < 0.0 && rise != vy
		if (onGround) {
			landedFall = maxOf(landedFall, fall)
			fall = 0.0
		}
		if (rise != vy) vy = 0.0
		if (abs(moved[0] - dx) > EPS) vx = 0.0
		if (abs(moved[2] - dz) > EPS) vz = 0.0
	}

	/** A long move looks for water on its line, so that a fast fall into one shallow cell counts as one into water. */
	private fun waterOnTheWay(dx: Double, dy: Double, dz: Double): Boolean =
		(0..40).any { flags(x + dx * it / 40, y + dy * it / 40, z + dz * it / 40) and WarpBlocks.WATER != 0 }

	private fun shorter(value: Double): Double = if (abs(value) <= 0.05) 0.0 else value - 0.05 * sign(value)

	/** Nothing within a step below the feet holds the body there: liquids count as nothing, like in vanilla. */
	private fun overEdge(dx: Double, dz: Double): Boolean {
		var free = true
		boxes(x + dx - HALF, y - stepHeight - EPS, z + dz - HALF, x + dx + HALF, y, z + dz + HALF) { _, _, _, _, _, _ -> free = false }
		return free
	}

	/** The move ([dx], [dy], [dz]) from feet height [from] cut short by the blocks, y first, then the longer axis. */
	private fun collide(dx: Double, dy: Double, dz: Double, from: Double): DoubleArray {
		var my = dy
		boxes(x - HALF, from + minOf(dy, 0.0), z - HALF, x + HALF, from + height + maxOf(dy, 0.0), z + HALF) { _, y0, _, _, y1, _ ->
			if (dy > 0.0 && y0 >= from + height - EPS) my = minOf(my, y0 - from - height)
			if (dy < 0.0 && y1 <= from + EPS) my = maxOf(my, y1 - from)
		}
		if (abs(my) < EPS) my = 0.0
		val feet = from + my
		val xFirst = abs(dx) >= abs(dz)
		var mx = 0.0
		var mz = 0.0
		if (xFirst) mx = alongX(dx, feet, 0.0)
		mz = alongZ(dz, feet, mx)
		if (!xFirst) mx = alongX(dx, feet, mz)
		return doubleArrayOf(mx, my, mz)
	}

	private fun alongX(dx: Double, feet: Double, mz: Double): Double {
		var mx = dx
		boxes(x - HALF + minOf(dx, 0.0), feet, z + mz - HALF, x + HALF + maxOf(dx, 0.0), feet + height, z + mz + HALF) { x0, _, _, x1, _, _ ->
			if (dx > 0.0 && x0 >= x + HALF - EPS) mx = minOf(mx, x0 - x - HALF)
			if (dx < 0.0 && x1 <= x - HALF + EPS) mx = maxOf(mx, x1 - x + HALF)
		}
		return if (abs(mx) < EPS) 0.0 else mx
	}

	private fun alongZ(dz: Double, feet: Double, mx: Double): Double {
		var mz = dz
		boxes(x + mx - HALF, feet, z - HALF + minOf(dz, 0.0), x + mx + HALF, feet + height, z + HALF + maxOf(dz, 0.0)) { _, _, z0, _, _, z1 ->
			if (dz > 0.0 && z0 >= z + HALF - EPS) mz = minOf(mz, z0 - z - HALF)
			if (dz < 0.0 && z1 <= z - HALF + EPS) mz = maxOf(mz, z1 - z + HALF)
		}
		return if (abs(mz) < EPS) 0.0 else mz
	}

	/** The rises within the step height that a block top on the way offers, lowest first. */
	private fun steps(dx: Double, dz: Double, from: Double): List<Double> {
		val rises = sortedSetOf<Double>()
		boxes(
			x - HALF + minOf(dx, 0.0), from, z - HALF + minOf(dz, 0.0), x + HALF + maxOf(dx, 0.0), from + height + stepHeight, z + HALF + maxOf(dz, 0.0),
		) { _, y0, _, _, y1, _ ->
			for (rise in doubleArrayOf(y0 - from, y1 - from)) if (rise > EPS && rise <= stepHeight + EPS) rises += rise
		}
		return rises.toList()
	}

	private fun fits(tall: Double): Boolean = free(x, y, z, tall)

	private fun free(px: Double, py: Double, pz: Double, tall: Double): Boolean {
		var free = true
		boxes(px - HALF, py, pz - HALF, px + HALF, py + tall, pz + HALF) { _, _, _, _, _, _ -> free = false }
		return free
	}

	/** Every collision box that overlaps the given one. */
	private inline fun boxes(
		x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double, each: (Double, Double, Double, Double, Double, Double) -> Unit,
	) {
		for (cx in floor(x0).toInt()..floor(x1).toInt()) for (cy in floor(y0).toInt() - 1..floor(y1).toInt()) for (cz in floor(z0).toInt()..floor(z1).toInt()) {
			val boxes = cells.info(cx, cy, cz).boxes
			var i = 0
			while (i + 5 < boxes.size) {
				if (cx + boxes[i] < x1 - EPS && cx + boxes[i + 3] > x0 + EPS && cy + boxes[i + 1] < y1 - EPS && cy + boxes[i + 4] > y0 + EPS &&
					cz + boxes[i + 2] < z1 - EPS && cz + boxes[i + 5] > z0 + EPS
				) {
					each(cx + boxes[i], cy + boxes[i + 1], cz + boxes[i + 2], cx + boxes[i + 3], cy + boxes[i + 4], cz + boxes[i + 5])
				}
				i += 6
			}
		}
	}

	private fun flags(px: Double, py: Double, pz: Double): Int = cells.flags(floor(px).toInt(), floor(py).toInt(), floor(pz).toInt())

	private fun liquidAt(px: Double, py: Double, pz: Double): Boolean = flags(px, py, pz) and LIQUID != 0

	private fun anyLiquid(px: Double, py: Double, pz: Double): Boolean {
		for (cx in floor(px - HALF).toInt() until ceil(px + HALF).toInt()) for (cy in floor(py).toInt() until ceil(py + height).toInt()) {
			for (cz in floor(pz - HALF).toInt() until ceil(pz + HALF).toInt()) if (cells.flags(cx, cy, cz) and LIQUID != 0) return true
		}
		return false
	}

	/** Liquid heights over the feet, the eyes and the push of the currents (`EntityFluidInteraction`). */
	private fun readLiquids() {
		waterHeight = 0.0
		lavaHeight = 0.0
		eyesInWater = false
		var flowX = 0.0
		var flowZ = 0.0
		var count = 0
		for (cx in floor(x - HALF + MARGIN).toInt()..ceil(x + HALF - MARGIN).toInt() - 1) for (cy in floor(y + MARGIN).toInt()..ceil(y + height - MARGIN).toInt() - 1) {
			for (cz in floor(z - HALF + MARGIN).toInt()..ceil(z + HALF - MARGIN).toInt() - 1) {
				val kind = cells.flags(cx, cy, cz) and LIQUID
				if (kind == 0) continue
				val top = cy + surface(cx, cy, cz, kind)
				if (top < y + MARGIN) continue
				if (kind == WarpBlocks.WATER) {
					waterHeight = maxOf(waterHeight, top - y)
					if (cx == floor(x).toInt() && cz == floor(z).toInt() && y + eye >= cy && y + eye <= top) eyesInWater = true
				} else {
					lavaHeight = maxOf(lavaHeight, top - y)
				}
				val deep = maxOf(waterHeight, lavaHeight)
				val flow = flow(cx, cy, cz, kind)
				flowX += flow[0] * if (deep < JUMP_DEPTH) deep else 1.0
				flowZ += flow[1] * if (deep < JUMP_DEPTH) deep else 1.0
				count++
			}
		}
		if (count == 0 || flowX * flowX + flowZ * flowZ < 1.0E-5) return
		val scale = (if (inWater) WATER_FLOW else LAVA_FLOW) / count
		vx += flowX * scale
		vz += flowZ * scale
	}

	private fun surface(cx: Int, cy: Int, cz: Int, kind: Int): Double =
		if (cells.flags(cx, cy + 1, cz) and kind != 0) 1.0 else cells.info(cx, cy, cz).fluidHeight

	/** Direction a liquid cell pulls to: from the higher to the lower neighbours (`FlowingFluid.getFlow`, without the pull down). */
	private fun flow(cx: Int, cy: Int, cz: Int, kind: Int): DoubleArray {
		val own = cells.info(cx, cy, cz).fluidHeight
		var fx = 0.0
		var fz = 0.0
		for ((dx, dz) in SIDES) {
			val side = cells.info(cx + dx, cy, cz + dz)
			val difference = when {
				side.flags and kind != 0 -> own - side.fluidHeight
				side.boxes.isNotEmpty() || side.flags and LIQUID != 0 -> 0.0
				cells.flags(cx + dx, cy - 1, cz + dz) and kind != 0 -> own - (cells.info(cx + dx, cy - 1, cz + dz).fluidHeight - SOURCE)
				else -> 0.0
			}
			fx += dx * difference
			fz += dz * difference
		}
		val length = sqrt(fx * fx + fz * fz)
		return if (length < 1.0E-4) doubleArrayOf(0.0, 0.0) else doubleArrayOf(fx / length, fz / length)
	}

	private fun sq(value: Double): Double = value * value

	companion object {
		private const val LIQUID = WarpBlocks.WATER or WarpBlocks.LAVA
		private const val HALF = 0.3
		private const val EPS = 1.0E-7
		private const val MARGIN = 0.001
		private const val STANDING = 1.8
		private const val CROUCHING = 1.5
		private const val SWIMMING = 0.6
		private const val STANDING_EYE = 1.62
		private const val CROUCHING_EYE = 1.27
		private const val SWIMMING_EYE = 0.4
		private const val LIQUID_PUSH = 0.02
		private const val LIQUID_KEY = 0.04
		private const val LIFT = 0.3
		private const val JUMP_DEPTH = 0.4
		private const val SOURCE = 8.0 / 9.0
		private const val WATER_FLOW = 0.014
		private const val LAVA_FLOW = 0.0023333333333333335
		private val SIDES = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
	}
}

/** Liquid cells as [WarpBlocks] classifies the real blocks (a flowing one with its level 1..7). */
internal object Liquids {
	val WATER = water(8)
	val LAVA = lava(8)
	val LILY_PAD = WarpBlockInfo(
		WarpBlocks.AIR or WarpBlocks.SWIM_LID, 0, doubleArrayOf(1.0 / 16, 0.0, 1.0 / 16, 15.0 / 16, 1.5 / 16, 15.0 / 16), "lily_pad",
	)

	fun water(level: Int): WarpBlockInfo =
		WarpBlockInfo(WarpBlocks.AIR or WarpBlocks.WATER, TransmissionFlags.PASSABLE, DoubleArray(0), "water", level / 9.0)

	fun lava(level: Int): WarpBlockInfo = WarpBlockInfo(
		WarpBlocks.ETHER_PASS or WarpBlocks.HARMFUL or WarpBlocks.LAVA, TransmissionFlags.PASSABLE, DoubleArray(0), "lava", level / 9.0,
	)
}

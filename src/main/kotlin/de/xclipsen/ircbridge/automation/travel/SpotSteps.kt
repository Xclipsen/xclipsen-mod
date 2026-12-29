package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot

/**
 * The last centimetres to an exact spot, for feet that arrived in its cell or beside it (pure, unit-tested): one tick of a key
 * at a time, always sneaking, so that no edge lets the body fall. Every tick it looks ahead with the body itself
 * ([WalkMotion]) to where each of the keys brings it to rest and takes the one that ends at a good place, or else nearest to
 * the spot. A sneaked tick is a quarter of a block with Speed 400: which places the feet can come to rest at depends on where
 * the camera looks. So where no key helps any more it has to turn a little ([isStuck], [turn]), for a key to lead right to the
 * spot, or first to where the next one does. One of these for every spot.
 */
internal class SpotSteps {
	/** The feet rest at a good place. */
	var isThere = false
		private set

	/** The feet rest, and with the camera like this no key brings them closer: it has to [turn] first. */
	var isStuck = false
		private set

	/** By how many degrees. */
	var turn = 0.0f
		private set

	/** No key brought them closer before: from then on every step is the one the camera turned for ([next]). */
	private var isExact = false
	private var next: PadKeys.Keys? = null

	private class Rest(val x: Double, val y: Double, val z: Double, val away: Double)

	private class Step(val keys: PadKeys.Keys, val turn: Float)

	/**
	 * The keys for the next tick of the [body], which crouches already and whose camera rests, to the spot at ([toX], [toZ]) or
	 * to any place where [isGood] says it will do as well.
	 */
	fun keys(cells: WarpCells, body: WalkSteering.Body, toX: Double, toZ: Double, isGood: (x: Double, y: Double, z: Double) -> Boolean): PadKeys.Keys {
		val rests = body.onGround && hypot(body.vx, body.vz) * WalkFollower.coastFactor(body.friction) < WalkEdges.AT_REST
		isThere = rests && isGood(body.x, body.y, body.z)
		isStuck = false
		if (isThere || isExact && !rests) return NONE
		val still = rest(cells, body, null, NO_PUSH, toX, toZ)
		if (still != null && !rests && isGood(still.x, still.y, still.z)) return NONE
		val ways = WAYS.mapNotNull { keys -> rest(cells, body, null, push(body, body.yaw, keys), toX, toZ)?.let { keys to it } }.sortedBy { it.second.away }
		ways.firstOrNull { (_, end) -> isGood(end.x, end.y, end.z) }?.let { return it.first }
		if (!isExact) {
			val (keys, end) = ways.firstOrNull() ?: (NONE to null)
			if (end != null && (still == null || end.away < still.away - LEAST_GAIN)) return keys
			if (!rests) return NONE
			isExact = true
		}
		next?.let { keys ->
			next = null
			if (ways.any { it.first === keys }) return keys
		}
		val step = exactStep(cells, body, toX, toZ)
		next = step?.keys
		turn = step?.turn ?: 0.0f
		isStuck = true
		return NONE
	}

	/** The key and the least turn for it that lead a [body] at rest right to the spot, or else to where one more key ends there. */
	private fun exactStep(cells: WarpCells, body: WalkSteering.Body, toX: Double, toZ: Double): Step? {
		fun after(step: Step) = rest(cells, body, null, push(body, body.yaw + step.turn, step.keys), toX, toZ)
		val away = hypot(toX - body.x, toZ - body.z)
		val towards = EtherwarpRays.yawOf(toX - body.x, toZ - body.z)
		WAYS.map { step(body, it, towards) }.sortedBy { abs(it.turn) }.firstOrNull { step -> after(step)?.let { it.away < CLOSE } == true }?.let { return it }
		// Around a corner: two keys in a row, each as long as it is.
		fun afterTwo(step: Step): Double {
			val corner = after(step) ?: return Double.MAX_VALUE
			val straight = EtherwarpRays.yawOf(toX - corner.x, toZ - corner.z)
			return LENGTHS.minOf { rest(cells, body, corner, TravelKeys.keyPush(straight, 1, 0, pushOf(body, it)), toX, toZ)?.away ?: Double.MAX_VALUE }
		}
		val corners = ArrayList<Step>()
		for (first in WAYS) for (then in LENGTHS) {
			val a = length(body, first)
			val b = length(body, then)
			val aside = Math.toDegrees(acos((away * away + a * a - b * b) / (2 * away * a))).toFloat()
			if (!aside.isNaN()) SIDES.mapTo(corners) { step(body, first, towards + it * aside) }
		}
		corners.sortBy { abs(it.turn) }
		// Where something stands in the way of all those, whatever gets nearest.
		return corners.firstOrNull { afterTwo(it) < CLOSE } ?: AROUND.flatMap { turn -> WAYS.map { Step(it, turn) } }.minByOrNull(::afterTwo)
	}

	/** The turn for [keys] to push towards the yaw [heading]. */
	private fun step(body: WalkSteering.Body, keys: PadKeys.Keys, heading: Float) = Step(keys, Mth.wrapDegrees(heading - TravelKeys.keyDirection(body.yaw, keys.forward, keys.left)))

	/** Blocks one tick of [keys] brings a [body] at rest forward on open ground. */
	private fun length(body: WalkSteering.Body, keys: PadKeys.Keys): Double =
		pushOf(body, keys) * body.physics.speed * WalkMotion.groundPush(body.friction) / (1.0 - body.friction * WalkMotion.AIR_KEEP)

	private fun push(body: WalkSteering.Body, yaw: Float, keys: PadKeys.Keys): DoubleArray = TravelKeys.keyPush(yaw, keys.forward, keys.left, pushOf(body, keys))

	private fun pushOf(body: WalkSteering.Body, keys: PadKeys.Keys): Double = TravelKeys.keyInputScale(keys.forward, keys.left, body.sneaking, body.sneakSpeed)

	/**
	 * Where one tick of the keys' [push] and none after it bring the [body] to rest, sneaking, from where it is or from rest at
	 * [from]; null where that falls, hurts or never ends.
	 */
	private fun rest(cells: WarpCells, body: WalkSteering.Body, from: Rest?, push: DoubleArray, toX: Double, toZ: Double): Rest? {
		val motion = WalkMotion(CrouchCells(cells, body.y))
		motion.place(body)
		if (from != null) {
			motion.place(from.x, from.y, from.z)
			motion.vx = 0.0
			motion.vz = 0.0
		}
		val lowest = motion.y - WalkCells.STEP_HEIGHT - EPSILON
		for (tick in 0 until MAX_TICKS) {
			if (tick == 0) motion.tick(push[0], push[1], sneak = true) else motion.tick(0.0, 0.0, sneak = true)
			if (motion.y < lowest) return null
			if (WalkEdges.touched(cells, motion, over = false) and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) return null
			if (motion.onGround && hypot(motion.vx, motion.vz) * WalkFollower.coastFactor(motion.friction) < WalkEdges.AT_REST) {
				return Rest(motion.x, motion.y, motion.z, hypot(motion.x - toX, motion.z - toZ))
			}
		}
		return null
	}

	companion object {
		private val NONE = PadKeys.Keys(0, 0, sneak = true)
		private val WAYS = (-1..1).flatMap { forward -> (-1..1).map { PadKeys.Keys(forward, it, sneak = true) } }.filter { it.forward != 0 || it.left != 0 }
		private val NO_PUSH = DoubleArray(2)

		/** Two keys at once push farther than one. */
		private val LENGTHS = listOf(PadKeys.Keys(1, 0, sneak = true), PadKeys.Keys(1, 1, sneak = true))

		/** Less than this (blocks) is not worth a key. */
		private const val LEAST_GAIN = 0.01

		/** This near is at the spot. */
		private const val CLOSE = 0.02

		private val SIDES = floatArrayOf(-1.0f, 1.0f).toList()

		/** Turns (degrees) all over what lies between two of the eight ways the keys go. */
		private val AROUND = floatArrayOf(0.0f, -10.0f, 10.0f, -20.0f, 20.0f).toList()
		private const val MAX_TICKS = 80
		private const val EPSILON = 1.0E-3
	}
}

/** The blocks as a crouching body with its feet at [feet] meets them: what only an upright one would bump its head at is not in its way. */
private class CrouchCells(private val cells: WarpCells, private val feet: Double) : WarpCells {
	override fun info(x: Int, y: Int, z: Int): WarpBlockInfo {
		val info = cells.info(x, y, z)
		// The lowest edge of a box in this cell that is over the head already.
		val head = feet + HEIGHT - y - EPSILON
		if (head <= 0.0 || head >= 1.0 || (1 until info.boxes.size step BOX).none { info.boxes[it] >= head }) return info
		val low = info.boxes.asList().chunked(BOX).filter { it[1] < head }.flatten().toDoubleArray()
		return WarpBlockInfo(info.flags, info.aotv, low, info.name, info.fluidHeight, info.friction, info.speedFactor)
	}

	override fun flags(x: Int, y: Int, z: Int): Int = cells.flags(x, y, z)

	private companion object {
		const val HEIGHT = 1.5
		const val BOX = 6
		const val EPSILON = 1.0E-3
	}
}

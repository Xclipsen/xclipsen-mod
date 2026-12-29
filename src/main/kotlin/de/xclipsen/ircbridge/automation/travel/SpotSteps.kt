package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.math.hypot

/**
 * The last centimetres to an exact spot, for feet that arrived in its cell or beside it (pure, unit-tested): one tick of a key
 * at a time, always sneaking, so that no edge lets the body fall. Every tick it looks ahead with the body itself
 * ([WalkMotion]) to where each of the keys brings it to rest and takes the one that ends at a good place, or else nearest to
 * the spot. A sneaked tick is a quarter of a block with Speed 400: which places the feet can come to rest at depends on where
 * the camera looks, so where no key helps any more, it has to turn a little ([isStuck]).
 */
internal class SpotSteps {
	/** The feet rest at a good place. */
	var isThere = false
		private set

	/** The feet rest, and with the camera like this no key brings them closer. */
	var isStuck = false
		private set

	private class Rest(val keys: PadKeys.Keys, val x: Double, val y: Double, val z: Double, val away: Double)

	/**
	 * The keys for the next tick of the [body], which crouches already and whose camera rests, to the spot at ([toX], [toZ]) or
	 * to any place where [isGood] says it will do as well.
	 */
	fun keys(cells: WarpCells, body: WalkSteering.Body, toX: Double, toZ: Double, isGood: (x: Double, y: Double, z: Double) -> Boolean): PadKeys.Keys {
		val rests = body.onGround && hypot(body.vx, body.vz) * WalkFollower.coastFactor(body.friction) < WalkEdges.AT_REST
		isThere = rests && isGood(body.x, body.y, body.z)
		isStuck = false
		if (isThere) return NONE
		val still = rest(cells, body, NONE, toX, toZ)
		if (still != null && !rests && isGood(still.x, still.y, still.z)) return NONE
		val ways = WAYS.mapNotNull { rest(cells, body, it, toX, toZ) }.sortedBy { it.away }
		ways.firstOrNull { isGood(it.x, it.y, it.z) }?.let { return it.keys }
		val nearest = ways.firstOrNull()
		if (nearest != null && (still == null || nearest.away < still.away - LEAST_GAIN)) return nearest.keys
		isStuck = rests
		return NONE
	}

	/** Where one tick of [keys] and none after it bring the [body] to rest, sneaking; null where that falls, hurts or never ends. */
	private fun rest(cells: WarpCells, body: WalkSteering.Body, keys: PadKeys.Keys, toX: Double, toZ: Double): Rest? {
		val motion = WalkMotion(cells)
		motion.place(body)
		val push = TravelKeys.keyPush(body.yaw, keys.forward, keys.left, TravelKeys.keyInputScale(keys.forward, keys.left, body.sneaking, body.sneakSpeed))
		for (tick in 0 until MAX_TICKS) {
			if (tick == 0) motion.tick(push[0], push[1], sneak = true) else motion.tick(0.0, 0.0, sneak = true)
			if (motion.y < body.y - WalkCells.STEP_HEIGHT - EPSILON) return null
			if (WalkEdges.touched(cells, motion, over = false) and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) return null
			if (motion.onGround && hypot(motion.vx, motion.vz) * WalkFollower.coastFactor(motion.friction) < WalkEdges.AT_REST) {
				return Rest(keys, motion.x, motion.y, motion.z, hypot(motion.x - toX, motion.z - toZ))
			}
		}
		return null
	}

	companion object {
		private val NONE = PadKeys.Keys(0, 0, sneak = true)
		private val WAYS = (-1..1).flatMap { forward -> (-1..1).map { PadKeys.Keys(forward, it, sneak = true) } }.filter { it.forward != 0 || it.left != 0 }

		/** Less than this (blocks) is not worth a key. */
		private const val LEAST_GAIN = 0.01
		private const val MAX_TICKS = 80
		private const val EPSILON = 1.0E-3
	}
}

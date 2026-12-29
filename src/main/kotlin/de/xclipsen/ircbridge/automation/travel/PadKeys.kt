package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongArrayList
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.floor
import kotlin.math.hypot

/**
 * The last word on the keys near the pads of a [guard]: no slide ends on one (pure, unit-tested). Every tick it lets the
 * body slide through the live world with one tick of the wanted keys and none after it ([WalkMotion]): along walls, down
 * steps, over an edge and onto what lies below. Keys whose slide touches no pad stay as they are; whether they may
 * leave an edge is up to [WalkSteering]. Else the keys whose slide ends best go down, in the order of [End].
 */
internal class PadKeys(private val guard: PadGuard) {
	/** Movement keys: [forward] (+1) / back (-1), [left] (+1) / right (-1). */
	class Keys(val forward: Int, val left: Int, val sprint: Boolean = false, val sneak: Boolean = false, val jump: Boolean = false)

	/**
	 * What a slide meets, best first; the worst thing on its way counts. This order is the whole rule for a body no key can
	 * keep safe: the edge goes before a pad that stays on the island, an exit is worse than a hop down.
	 */
	enum class End {
		/** Comes to rest on the ground, or sneaking at its edge. */
		STAYS,

		/** Touches a pad to another place of this island: a detour, nothing else. */
		RIDE,

		/** Leaves its ground for harmless ground or water at most [SHORT_DROP] below. */
		DROP,

		/** Touches a pad that leaves the island, or slime nobody knows: the trip is over. */
		EXIT,

		/** Falls deeper, touches something harmful, or leaves the world that is loaded. */
		FALL,
	}

	private val columns = LongArrayList()

	/** The last look ([keys]) found a pad within [REACH]. */
	val isNear: Boolean get() = !columns.isEmpty

	/** The keys for the next tick, never a jump, or null when the [wanted] ones may go down. */
	fun keys(cells: WarpCells, body: WalkSteering.Body, wanted: Keys): Keys? {
		val height = floor(body.y + EPSILON).toInt()
		guard.columns(floor(body.x).toInt(), height, floor(body.z).toInt(), REACH, columns)
		if (columns.isEmpty) return null
		val motion = WalkMotion(cells)
		val now = Slide(cells, body, motion)
		now.touch(body.x, height, body.z)
		// On it already: whatever it does, it does now.
		if (now.closest <= WalkCells.BODY_HALF_WIDTH) return null
		// The camera turns on until the keys are read.
		val turned = if (body.targetYaw.isNaN()) body.yaw else body.yaw + Mth.wrapDegrees(body.targetYaw - body.yaw).coerceIn(-MAX_TURN, MAX_TURN)
		fun slide(keys: Keys, slow: Boolean) = Slide(cells, body, motion).also {
			it.run(body.yaw, keys, slow)
			if (turned != body.yaw) it.run(turned, keys, slow)
		}
		if (slide(wanted, body.sneaking).closest >= TOUCH) return null
		var best: Keys? = null
		var slid = now
		// The sneak the walk wants stays; without one it goes down only where nothing else keeps the body on its ground.
		for (sneak in booleanArrayOf(wanted.sneak, !wanted.sneak)) {
			for (way in WAYS) {
				val keys = Keys(way[0], way[1], sneak = sneak)
				val next = slide(keys, body.sneaking || sneak)
				if (best != null && (next.end > slid.end || (next.end == slid.end && next.clearance <= slid.clearance))) continue
				best = keys
				slid = next
			}
			if (slid.end == End.STAYS) break
		}
		return best
	}

	/** One or more slides of the [body] ([motion]): the worst [end], and how close its middle comes to a pad and stays to it. */
	private inner class Slide(private val cells: WarpCells, private val body: WalkSteering.Body, private val motion: WalkMotion) {
		var end = End.STAYS
			private set
		var closest = Double.MAX_VALUE
			private set

		/** What tells slides with the same [end] apart: the distance they end in, and how close they came when they touch a pad anyway. */
		val clearance: Double get() = if (closest < TOUCH) closest else rest
		private var rest = Double.MAX_VALUE

		/** One tick of [keys] read at [yaw], [slow]: at the pace of a sneak, then none until the body rests; a sneak stays down. */
		fun run(yaw: Float, keys: Keys, slow: Boolean) {
			motion.place(body)
			// Vanilla sprints on as long as the forward key is down and nothing is in the way.
			motion.sprinting = keys.forward > 0 && !motion.stopsSprint && (keys.sprint || body.sprinting)
			val input = TravelKeys.keyPush(yaw, keys.forward, keys.left, TravelKeys.keyInputScale(keys.forward, keys.left, slow, body.sneakSpeed))
			val jumps = keys.jump && motion.onGround
			val sneak = keys.sneak && !jumps
			var ground = body.y + if (body.onGround) 0.0 else body.fallen
			for (tick in 0 until MAX_TICKS) {
				if (tick == 0) move(input[0], input[1], jumps, yaw, sneak) else move(0.0, 0.0, false, yaw, sneak)
				motion.sprinting = false
				val touched = WalkEdges.touched(cells, motion, over = false)
				if (touched and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) return meet(End.FALL)
				if (!motion.onGround) {
					if (touched and WarpBlocks.WATER != 0) return meet(End.DROP)
					if (ground - motion.y > LOOK_DOWN) return meet(End.FALL)
					continue
				}
				if (ground - motion.y > SHORT_DROP + EPSILON) meet(End.FALL) else if (ground - motion.y > WalkCells.STEP_HEIGHT + EPSILON) meet(End.DROP)
				ground = motion.y
				if (hypot(motion.vx, motion.vz) * WalkFollower.coastFactor(motion.friction) < WalkEdges.AT_REST) {
					rest = minOf(rest, touch(motion.x, floor(motion.y + EPSILON).toInt(), motion.z))
					return
				}
			}
			if (!motion.onGround) meet(End.FALL)
		}

		private fun meet(what: End) {
			if (what > end) end = what
		}

		/** One tick of the body and what it touches on the way: as vanilla moves it, up or down first and then across. */
		private fun move(inputX: Double, inputZ: Double, jump: Boolean, yaw: Float, sneak: Boolean) {
			val fromX = motion.x
			val fromZ = motion.z
			val from = floor(motion.y + EPSILON).toInt()
			motion.tick(inputX, inputZ, jump, yaw, sneak)
			val feet = floor(motion.y + EPSILON).toInt()
			for (height in minOf(from, feet)..maxOf(from, feet)) touch(fromX, height, fromZ)
			val parts = (hypot(motion.x - fromX, motion.z - fromZ) / PART).toInt() + 1
			for (part in 1..parts) touch(fromX + (motion.x - fromX) * part / parts, feet, fromZ + (motion.z - fromZ) * part / parts)
		}

		/** Notes how close the middle of a body at ([px], [pz]) with its feet in height [height] is to the pads it would touch there; returns it. */
		fun touch(px: Double, height: Int, pz: Double): Double {
			var near = Double.MAX_VALUE
			for (index in 0 until columns.size) {
				val cx = BlockPos.getX(columns.getLong(index))
				val cz = BlockPos.getZ(columns.getLong(index))
				val distance = hypot(maxOf(cx - px, 0.0, px - cx - 1), maxOf(cz - pz, 0.0, pz - cz - 1))
				if (distance >= near && distance >= TOUCH) continue
				val pad = guard.touched(cells, cx, height, cz) ?: continue
				near = minOf(near, distance)
				if (distance < TOUCH) meet(if (pad.leaves) End.EXIT else End.RIDE)
			}
			closest = minOf(closest, near)
			return near
		}
	}

	companion object {
		/** Blocks below the feet at which a pad under a ledge still counts; deeper falls end as [End.FALL] anyway. */
		const val LOOK_DOWN = 32

		/** A fall this deep hurts nobody. */
		const val SHORT_DROP = WalkPhysics.VANILLA_SAFE_FALL_DISTANCE

		/** Blocks across in which pads count: a run at Speed 500 flies 9 blocks off an edge while it falls 5. */
		private const val REACH = 12

		/** A slide keeps the middle of the body this far from a pad's column: half a body and a little more. */
		private const val TOUCH = 0.4

		/** Degrees the camera may turn until the keys are read. */
		private const val MAX_TURN = 30.0f

		/** The keys tried, forward and left, of equal ones the first: none, back, then sideways and on. */
		private val WAYS = listOf(0 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 0, -1 to 1, -1 to -1, 1 to 1, 1 to -1).map { intArrayOf(it.first, it.second) }

		/** Longest way between two looks at the pads. */
		private const val PART = 0.25
		private const val MAX_TICKS = 80
		private const val EPSILON = 1.0E-3
	}
}

package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongArrayList
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/**
 * The last word on the keys near the pads of a [guard]: no slide ends on one (pure, unit-tested). Every tick it lets the
 * body slide through the live world with one tick of the wanted keys and none after it, by vanilla's rules: along walls,
 * down steps, over an edge and onto what lies below. Keys whose slide touches no pad stay as they are; whether they may
 * leave an edge is up to [WalkSteering]. Else the keys whose slide ends best go down, in the order of [End].
 */
internal class PadKeys(private val guard: PadGuard) {
	/** The body at the end of a tick, on the ground or in the air. */
	class Body {
		var x = 0.0
		var y = 0.0
		var z = 0.0
		/** The motion kept for the next tick. */
		var vx = 0.0
		var vy = 0.0
		var vz = 0.0
		var onGround = true
		var friction = WalkFollower.NORMAL_FRICTION
		var gravity = WalkPhysics.VANILLA_GRAVITY
		var jumpStrength = WalkPhysics.VANILLA_JUMP_STRENGTH
		/** The movement-speed attribute without the sprint. */
		var speed = 0.1
		var sprinting = false
		/** It crouches now; the keys count [sneakSpeed] of their push then. */
		var sneaking = false
		var sneakSpeed = 0.3
		/** Camera yaw now and where it turns to (NaN: nowhere): it moves on before the keys are read. */
		var yaw = 0.0f
		var aim = Float.NaN
	}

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

	/** The keys for the next tick, never a jump, or null when the [wanted] ones may go down. */
	fun keys(cells: WarpCells, body: Body, wanted: Keys): Keys? {
		val height = floor(body.y + EPSILON).toInt()
		guard.columns(floor(body.x).toInt(), height, floor(body.z).toInt(), REACH, columns)
		if (columns.isEmpty) return null
		val now = Slide(cells, body)
		now.touch(body.x, height, body.z)
		// On it already: whatever it does, it does now.
		if (now.closest <= WalkCells.BODY_HALF_WIDTH) return null
		val turned = if (body.aim.isNaN()) body.yaw else body.yaw + Mth.wrapDegrees(body.aim - body.yaw).coerceIn(-MAX_TURN, MAX_TURN)
		fun slide(keys: Keys, slow: Boolean) = Slide(cells, body).also {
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

	/** One or more slides from where the [body] is now: the worst [end], and how close the middle of the body comes to a pad and stays to it. */
	private inner class Slide(private val cells: WarpCells, private val body: Body) {
		var end = End.STAYS
			private set
		var closest = Double.MAX_VALUE
			private set

		/** What tells slides with the same [end] apart: the distance they end in, and how close they came when they touch a pad anyway. */
		val clearance: Double get() = if (closest < TOUCH) closest else rest
		private var rest = Double.MAX_VALUE
		private var x = 0.0
		private var y = 0.0
		private var z = 0.0
		private var vx = 0.0
		private var vz = 0.0
		private var onGround = true

		/** One tick of [keys] read at [yaw], [slow]: at the pace of a sneak, then none until the body rests. */
		fun run(yaw: Float, keys: Keys, slow: Boolean) {
			x = body.x
			y = body.y
			z = body.z
			onGround = body.onGround
			val grip = (WalkFollower.NORMAL_FRICTION / body.friction).coerceAtMost(1.0)
			// Vanilla sprints on as long as the forward key is down.
			val sprints = keys.forward > 0 && (keys.sprint || body.sprinting)
			val pace = (if (onGround) body.speed * grip * grip * grip else AIR_PUSH) * if (sprints) WalkSteering.SPRINT_FACTOR else 1.0
			val push = TravelKeys.keyPush(yaw, keys.forward, keys.left, pace * TravelKeys.keyInputScale(keys.forward, keys.left, slow, body.sneakSpeed))
			vx = body.vx + push[0]
			vz = body.vz + push[1]
			val jumps = keys.jump && onGround
			if (jumps && sprints) {
				val leap = TravelKeys.keyPush(yaw, 1, 0, SPRINT_LEAP)
				vx += leap[0]
				vz += leap[1]
			}
			slide(if (jumps) -body.jumpStrength else if (onGround) body.gravity * FALL_KEEP else -body.vy, keys.sneak && !jumps)
			rest = minOf(rest, touch(x, floor(y + EPSILON).toInt(), z))
		}

		/** Until the body rests; the first tick takes it [falling] down (up when negative). */
		private fun slide(falling: Double, sneak: Boolean) {
			var ground = y
			var fall = falling
			repeat(MAX_TICKS) {
				val keep = AIR_KEEP * if (onGround) body.friction else 1.0
				val parts = (maxOf(abs(vx), abs(vz)) / PART).toInt() + 1
				repeat(parts) {
					across(vx / parts, 0.0, sneak)
					across(0.0, vz / parts, sneak)
				}
				vx *= keep
				vz *= keep
				val floor = if (fall < 0.0) Double.NaN else floorBelow(x, y, z, fall)
				if (!down(if (floor.isNaN()) y - fall else floor)) return
				onGround = !floor.isNaN()
				fall = ((if (onGround) 0.0 else fall) + body.gravity) * FALL_KEEP
				if (onGround) {
					if (ground - y > SHORT_DROP + EPSILON) meet(End.FALL) else if (ground - y > WalkCells.STEP_HEIGHT + EPSILON) meet(End.DROP)
					ground = y
					if (hypot(vx, vz) * WalkFollower.coastFactor(body.friction) < AT_REST) return
				} else if (ground - y > LOOK_DOWN) {
					return meet(End.FALL)
				}
			}
			if (!onGround) meet(End.FALL)
		}

		private fun meet(what: End) {
			if (what > end) end = what
		}

		/** A part of a tick's way across: up a step, against a wall, or no further than the edge for a sneaking body. */
		private fun across(dx: Double, dz: Double, sneak: Boolean) {
			if (dx == 0.0 && dz == 0.0) return
			val nx = x + dx
			val nz = z + dz
			touch(nx, floor(y + EPSILON).toInt(), nz)
			if (sneak && onGround && floorBelow(nx, y, nz, WalkCells.STEP_HEIGHT).isNaN()) return
			if (hits(nx, y, nz)) {
				val step = floorBelow(nx, y + WalkCells.STEP_HEIGHT, nz, WalkCells.STEP_HEIGHT)
				if (!onGround || step.isNaN() || hits(nx, step, nz)) {
					if (dx != 0.0) vx = 0.0 else vz = 0.0
					return
				}
				y = step
			}
			x = nx
			z = nz
		}

		/** Down to feet at [to]; false when the slide ends there in something. */
		private fun down(to: Double): Boolean {
			val from = floor(y + EPSILON).toInt()
			val falls = !onGround
			y = to
			val feet = floor(to + EPSILON).toInt()
			for (height in minOf(from, feet)..maxOf(from, feet)) touch(x, height, z)
			for (height in floor(to - EPSILON).toInt()..from + 1) {
				val flags = met(height, to)
				if (flags and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) {
					meet(End.FALL)
					return false
				}
				if (falls && flags and WarpBlocks.WATER != 0) {
					meet(End.DROP)
					return false
				}
			}
			return true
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

		/** The highest floor under a body at ([px], [pz]) from [feet] down to [depth] below, NaN without one. */
		private fun floorBelow(px: Double, feet: Double, pz: Double, depth: Double): Double {
			var best = Double.NaN
			boxes(px, pz, floor(feet - depth).toInt() - 1..floor(feet + EPSILON).toInt()) { _, top ->
				if (top <= feet + EPSILON && top >= feet - depth - EPSILON && (best.isNaN() || top > best)) best = top
			}
			return best
		}

		/** A block is in the way of a body with its feet at ([px], [feet], [pz]). */
		private fun hits(px: Double, feet: Double, pz: Double): Boolean {
			boxes(px, pz, floor(feet).toInt() - 1..floor(feet + HEIGHT).toInt()) { bottom, top ->
				if (bottom < feet + HEIGHT - EPSILON && top > feet + EPSILON) return true
			}
			return false
		}

		/** Bottom and top of every collision box in the cells of [heights] that the outline of a body at ([px], [pz]) overlaps. */
		private inline fun boxes(px: Double, pz: Double, heights: IntRange, each: (Double, Double) -> Unit) {
			for (cx in floor(px - HALF).toInt()..floor(px + HALF).toInt()) for (cz in floor(pz - HALF).toInt()..floor(pz + HALF).toInt()) {
				for (cy in heights) {
					val shape = cells.info(cx, cy, cz).boxes
					for (at in 0 until shape.size - 5 step 6) {
						if (cx + shape[at] < px + HALF && cx + shape[at + 3] > px - HALF && cz + shape[at + 2] < pz + HALF && cz + shape[at + 5] > pz - HALF) {
							each(cy + shape[at + 1], cy + shape[at + 4])
						}
					}
				}
			}
		}

		/** Flags of the blocks at [height] the body is in, or stands on with its feet at [feet]. */
		private fun met(height: Int, feet: Double): Int {
			var flags = 0
			for (cx in floor(x - HALF).toInt()..floor(x + HALF).toInt()) for (cz in floor(z - HALF).toInt()..floor(z + HALF).toInt()) {
				val info = cells.info(cx, height, cz)
				if (height + 1 > feet + EPSILON || height + info.top > feet - EPSILON) flags = flags or info.flags
			}
			return flags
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

		private const val HALF = WalkCells.BODY_HALF_WIDTH - 1.0E-6
		private const val HEIGHT = 1.8
		/** Vanilla in the air: the run keeps this share per tick, the fall that one. */
		private const val AIR_KEEP = 0.91
		private const val FALL_KEEP = 0.98
		/** What the keys push in the air, and what a jump adds to a sprint. */
		private const val AIR_PUSH = 0.02
		private const val SPRINT_LEAP = 0.2
		/** Longest way between two looks at the pads and the ground, and the slide that is as good as over. */
		private const val PART = 0.25
		private const val AT_REST = 0.001
		private const val MAX_TICKS = 80
		private const val EPSILON = 1.0E-3
	}
}

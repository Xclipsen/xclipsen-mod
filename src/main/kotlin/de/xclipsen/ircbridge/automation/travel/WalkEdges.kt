package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/**
 * What the ground under a moving body does (pure, unit-tested): whether it still stands after its next move, and where it
 * comes to rest once the keys are up ([WalkMotion]). Feet positions are exact, not cells.
 */
internal object WalkEdges {
	/**
	 * The body at feet ([x], [y], [z]) stands: right under it is a floor within a step below the feet, or a block it would step on
	 * or run into. By their real shapes: between two cocoa pods there is nothing under it.
	 */
	fun supported(cells: WarpCells, x: Double, y: Double, z: Double): Boolean {
		val half = WalkCells.BODY_HALF_WIDTH - TOUCH
		return overColumns(x, z, half) { cx, cz ->
			floorUnder(cells, cx, y, cz) { it.topUnder(x - half - cx, z - half - cz, x + half - cx, z + half - cz) }
		}
	}

	/** The middle of the body is over ground or the next step of a slope: it does not hang over an edge by more than half. */
	fun centred(cells: WarpCells, x: Double, y: Double, z: Double): Boolean =
		floorUnder(cells, floor(x).toInt(), y, floor(z).toInt(), WalkCells.SLOPE_STEP) { it.top }

	/** A block of column ([x], [z]) whose [top] (0: nothing to stand on, as lava and unknown cells) is at the feet or within [step] below them. */
	private inline fun floorUnder(cells: WarpCells, x: Int, y: Double, z: Int, step: Double = WalkCells.STEP_HEIGHT, top: (WarpBlockInfo) -> Double): Boolean {
		val cell = floor(y + EPSILON).toInt()
		for (at in cell downTo floor(y - step - EPSILON).toInt()) {
			val info = cells.info(x, at, z)
			val height = if (info.flags and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) 0.0 else top(info)
			if (height > 0.0 && (at == cell || at + height >= y - step - EPSILON)) return true
		}
		return false
	}

	/** The body still stands all along a move of ([dx], [dz]) from ([x], [y], [z]). */
	fun staysOn(cells: WarpCells, x: Double, y: Double, z: Double, dx: Double, dz: Double): Boolean {
		val samples = (hypot(dx, dz) / SAMPLE).toInt() + 1
		for (sample in 1..samples) {
			val t = sample.toDouble() / samples
			if (!supported(cells, x + dx * t, y, z + dz * t)) return false
		}
		return true
	}

	/** What a body does with the keys up ([slide]). */
	enum class Rest { STAYS, LANDS, FALLS, HARMS }

	/**
	 * Where [body] comes to rest with the keys up, [from] the height of the last ground it stood on: it [Rest.STAYS] on the
	 * ground (steps down within [WalkCells.STEP_HEIGHT] included), [Rest.LANDS] after a fall no deeper than a planned drop
	 * ([WalkPhysics.maxDrop]) where [way] goes on ([WalkFollower.onWay]: over the steps of a slope, off a drop), or [Rest.FALLS]
	 * elsewhere or deeper, also when it slides on off a ledge beside the way and only then comes down on it. [Rest.HARMS]:
	 * something harmful or unloaded touches it on the way, or water it falls into where [way] does not lead through it
	 * ([WalkFollower.throughWater]). With a [landing] the keys push it there through the fall ([fallKeys], camera at [yaw]).
	 * [grazes] is called where it slides up onto something higher than [way] ([WalkFollower.above], from where [body] was
	 * placed) or brushes something harmful ([brushesHarm]).
	 */
	fun slide(
		cells: WarpCells, body: WalkMotion, from: Double, way: WalkFollower?, landing: DoubleArray? = null, yaw: Float = 0.0f,
		grazes: ((harms: Boolean) -> Unit)? = null,
	): Rest {
		var ground = from
		var fell = false
		var beside = false
		var before = body.y
		val deepest = (way?.physics?.maxDrop ?: 0) + DEEPER
		repeat(MAX_TICKS) {
			// Nothing falls on a turn: harm below the feet counts only where a move ends.
			if (grazes != null) {
				val harms = brushesHarm(cells, body)
				if (harms || body.y > before + RISE && way?.above(body.y, body.gone) == true) grazes(harms)
			}
			val fall = ground - body.y
			val touched = touched(cells, body, before)
			val near = if (fall > WalkPhysics.SHORT_DROP) touched(cells, body, before, HARM_MARGIN) else touched
			if (near and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) return Rest.HARMS
			if (touched and WarpBlocks.WATER != 0 && (fell || !body.onGround)) return if (way?.throughWater(body.x, body.y, body.z) == true) Rest.LANDS else Rest.HARMS
			before = body.y
			if (fall > deepest) return Rest.FALLS
			if (body.onGround) {
				if (fall > WalkCells.STEP_HEIGHT + EPSILON) {
					fell = true
					// Off a ledge beside the way is another fall, even when it ends on the way: the trip plans again up there.
					if (beside) return Rest.FALLS
					beside = fall > WalkPhysics.SHORT_DROP && way?.onWay(body.x, body.y, body.z, from) != true
				}
				ground = body.y
				// The tick that leaves an edge still ends on the ground: only the next one falls.
				if (hypot(body.vx, body.vz) * WalkFollower.coastFactor(body.friction) < AT_REST && supported(cells, body.x, body.y, body.z)) {
					return if (!fell) Rest.STAYS else if (way?.onWay(body.x, body.y, body.z, from) == true) Rest.LANDS else Rest.FALLS
				}
			}
			val keys = if (landing != null && !body.onGround) fallKeys(body.x, body.y, body.z, body.vx, body.vy, body.vz, body.gravity, landing, yaw) else null
			if (keys == null) {
				body.tick(0.0, 0.0)
			} else {
				val push = TravelKeys.keyPush(yaw, keys[0], keys[1], TravelKeys.keyInputScale(keys[0], keys[1], sneaking = false, 1.0))
				body.tick(push[0], push[1])
			}
		}
		return if (fell || !body.onGround) Rest.FALLS else Rest.STAYS
	}

	/** The body is in or on something harmful or unloaded, or [falling] into water, on its way down from height [before] too. */
	fun harmful(cells: WarpCells, body: WalkMotion, before: Double, falling: Boolean): Boolean =
		touched(cells, body, before, 0.0) and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN or if (falling) WarpBlocks.WATER else 0) != 0

	/**
	 * How far a body in the air slides on across per block/tick of its motion until it rests on ground at height [to], keys up:
	 * the fall from [y] at vertical speed [vy] ([grounded]: off an edge in the next tick), then the slide on normal ground.
	 */
	fun fallReach(y: Double, vy: Double, gravity: Double, to: Double, grounded: Boolean = false): Double {
		var height = y
		var fall = vy
		var keep = if (grounded) WalkFollower.NORMAL_FRICTION else 1.0
		// The tick that leaves the ground moves the whole speed and keeps the ground's friction.
		var reach = if (grounded) 1.0 - keep else 0.0
		var ticks = 0
		while (height > to + EPSILON && ticks++ < MAX_TICKS) {
			reach += keep
			keep *= WalkMotion.AIR_KEEP
			height += fall
			fall = (fall - gravity) * WalkMotion.FALL_KEEP
		}
		return reach + keep * WalkFollower.coastFactor(WalkFollower.NORMAL_FRICTION)
	}

	/**
	 * The keys (forward and left for a camera at [yaw]) that bring a falling body to rest nearest to the [landing] (x, height, z);
	 * null while it gets there by itself.
	 */
	fun fallKeys(x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, gravity: Double, landing: DoubleArray, yaw: Float): IntArray? {
		val reach = fallReach(y, vy, gravity, landing[1])
		val dx = landing[0] - x - vx * reach
		val dz = landing[2] - z - vz * reach
		val distance = hypot(dx, dz)
		return if (distance < LANDING_NEAR) null else TravelKeys.keyAxes(yaw, dx, dz, distance * TravelKeys.KEY_DEADZONE)
	}

	/**
	 * The flags of all blocks the body is in or on or within [margin] of, on its way down from height [before] too; [over]: also
	 * of those it is right above (the surface of lava beside a floor). Without a margin lava or fire below the feet counts only
	 * once the body's middle comes near it ([RIM]): on the rim of a block it hangs over it unharmed, as over any other edge.
	 * Water has to reach over the feet: beside a floor it lies lower.
	 */
	fun touched(cells: WarpCells, body: WalkMotion, before: Double = body.y, margin: Double = 0.0, over: Boolean = true): Int {
		var flags = 0
		val feet = if (margin == 0.0) floor(body.y + EPSILON).toInt() else Int.MIN_VALUE
		overColumns(body.x, body.z, WalkCells.BODY_HALF_WIDTH - EPSILON + margin) { cx, cz ->
			for (cy in floor(body.y - EPSILON).toInt()..floor(maxOf(body.y, before) + 1.0).toInt()) {
				val info = cells.info(cx, cy, cz)
				if (!over && cy + 1 <= body.y + EPSILON && cy + info.top <= body.y - EPSILON) continue
				val beside = cy < feet && info.top == 0.0 && maxOf(abs(body.x - cx - 0.5), abs(body.z - cz - 0.5)) > 0.5 + RIM
				val dry = info.flags and WarpBlocks.WATER != 0 && cy + info.fluidHeight <= body.y
				flags = flags or if (beside) info.flags and WarpBlocks.HARMFUL.inv() else if (dry) info.flags and WarpBlocks.WATER.inv() else info.flags
			}
			false
		}
		return flags
	}

	/** [harmful], or the last move of [body] went through something harmful before it ended: on its turn from one axis to the other. */
	fun meetsHarm(cells: WarpCells, body: WalkMotion, before: Double = body.y, falling: Boolean = false): Boolean = harmful(cells, body, before, falling) ||
		body.cameThrough { x, y, z -> brushesHarm(cells, x, y, z, WalkCells.BODY_HALF_WIDTH - EPSILON) }

	/** A body that goes straight from ([x], [z]) to ([toX], [toZ]) with its feet at [y] goes through something harmful on the way. */
	fun harmBetween(cells: WarpCells, x: Double, y: Double, z: Double, toX: Double, toZ: Double): Boolean {
		val steps = ceil(hypot(toX - x, toZ - z) / SAMPLE).toInt().coerceAtLeast(1)
		return (0..steps).any { brushesHarm(cells, x + (toX - x) * it / steps, y, z + (toZ - z) * it / steps, WalkCells.BODY_HALF_WIDTH - EPSILON) }
	}

	/** The last move of [body] came close ([BRUSH]) to something harmful, wherever it went through ([WalkMotion.cameThrough]). */
	private fun brushesHarm(cells: WarpCells, body: WalkMotion): Boolean {
		val half = WalkCells.BODY_HALF_WIDTH + BRUSH * (body.gone + BRUSH_FROM).coerceAtMost(if (body.flew) BRUSH_FLOWN else 1.0)
		return body.cameThrough { x, y, z -> brushesHarm(cells, x, y, z, half) }
	}

	/** A full block (magma) hurts from above only. */
	private fun brushesHarm(cells: WarpCells, x: Double, y: Double, z: Double, half: Double): Boolean =
		overColumns(x, z, half) { cx, cz ->
			(floor(y + EPSILON).toInt()..floor(y + 1.0).toInt()).any {
				val info = cells.info(cx, it, cz)
				info.flags and WarpBlocks.HARMFUL != 0 && info.aotv and TransmissionFlags.FULL_CUBE == 0
			}
		}

	/** Whether [test] holds for a column under a body of [half] width around ([x], [z]). */
	private inline fun overColumns(x: Double, z: Double, half: Double, test: (Int, Int) -> Boolean): Boolean {
		for (cx in floor(x - half).toInt()..floor(x + half).toInt()) for (cz in floor(z - half).toInt()..floor(z + half).toInt()) {
			if (test(cx, cz)) return true
		}
		return false
	}

	/** A planned drop counts whole cells: the floors in them may lie this much further apart. */
	private const val DEEPER = 0.6
	/** A fall that comes to rest this close to its landing needs no keys. */
	private const val LANDING_NEAR = 0.25
	/** A deep fall keeps this far from what would hurt or hold the body: the look ahead is a little off over many ticks. */
	private const val HARM_MARGIN = 0.15
	private const val EPSILON = 1.0E-3
	/** The middle of the body keeps this far (blocks) from lava or fire below its feet: half of what hangs over the rim then. */
	private const val RIM = 0.15
	/** A sneaking body hangs on to its edge by a hair (vanilla). */
	private const val TOUCH = 1.0E-7
	/** The camera is not quite where the keys were looked at for: a move of a block or more keeps this far (blocks) from harm, a shorter one less, but as after [BRUSH_FROM] blocks at least. */
	private const val BRUSH = 0.05
	private const val BRUSH_FROM = 0.1
	/** Off an edge what is a little off adds up over the fall and the slide after it: so many blocks count there. */
	private const val BRUSH_FLOWN = 3.0
	private const val SAMPLE = 0.25
	private const val MAX_TICKS = 70
	/** Up by more than this in a tick is a step (into one while falling, less than its height). */
	const val RISE = 0.05
	/** A slide this short is over: vanilla drops the motion. On an edge the last hundredth of a block decides. */
	const val AT_REST = 0.005
}

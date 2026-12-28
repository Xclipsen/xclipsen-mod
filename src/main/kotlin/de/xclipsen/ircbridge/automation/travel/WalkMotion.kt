package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sign

/**
 * A player body on a [WarpCells] world that moves by vanilla's rules (26.3, LivingEntity.travelInAir and Entity.move), one
 * [tick] at a time: push and friction on the ground and in the air, gravity, jumps, collisions with the blocks' real boxes
 * (height first, then the longer way across, as vanilla sorts them), steps up to [stepHeight] and the sneak that holds the
 * body at an edge. The walk looks ahead with it ([WalkEdges.slide]) and its tests run on it. Pure, one thread.
 */
internal open class WalkMotion(private val cells: WarpCells) {
	var x = 0.0
		private set
	var y = 0.0
		private set
	var z = 0.0
		private set
	/** The motion kept for the next tick (vanilla's deltaMovement). */
	var vx = 0.0
	var vy = 0.0
	var vz = 0.0
	var onGround = true
	/** How far the feet came down since the last ground (vanilla's fallDistance). */
	var fallen = 0.0
	/** Friction of the ground under the feet: the player's own at first, then read from the blocks after every tick on them. */
	var friction = WalkFollower.NORMAL_FRICTION
	/** The movement-speed attribute without the sprint. */
	var speed = 0.1
	var sprinting = false
	var stepHeight = WalkPhysics.VANILLA_STEP_HEIGHT
	var gravity = WalkPhysics.VANILLA_GRAVITY
	/** Vertical speed of a jump, Jump Boost included. */
	var jumpStrength = WalkPhysics.VANILLA_JUMP_STRENGTH
	/** The sneak key stays down: an edge holds the body in every tick, with keys or without. */
	var holds = false
	/** The last move ran into something across. */
	var collided = false
		private set
	/** So it did, and not only along it: the next tick has no sprint, whatever the keys say (vanilla's horizontalCollision without the minor one). */
	var stopsSprint = false
	/** Where the last move turned: it goes one axis after the other, and what the body touches there counts too (fire). */
	var turnX = 0.0
		private set
	var turnZ = 0.0
		private set
	/** It went about as far along one axis as along the other: the least turn of the camera makes the other one the first. */
	var diagonal = false
		private set
	/** Where the last move began: up or down it goes there, before it goes across. */
	var leftX = 0.0
		private set
	var leftY = 0.0
		private set
	var leftZ = 0.0
		private set

	private var fromX = 0.0
	private var fromZ = 0.0
	/** How far it is across from where it was [place]d. */
	val gone: Double get() = hypot(x - fromX, z - fromZ)
	/** Ticks since then until it was in the air for the first time. */
	var stood = 0
		private set
	/** It was in the air since then. */
	var flew = false
		private set

	private var boxes = DoubleArray(6 * 32)
	private var boxCount = 0
	/** The body's box as minimum x, y, z and maximum x, y, z, moved along the axes of one [collide]. */
	private val body = DoubleArray(6)
	private val moved = DoubleArray(3)

	/** Takes the body to ([x], [y], [z]) without a move. */
	fun place(x: Double, y: Double, z: Double) {
		this.x = x
		this.y = y
		this.z = z
		turnX = x
		turnZ = z
		diagonal = false
		leftX = x
		leftY = y
		leftZ = z
		fromX = x
		fromZ = z
		stood = 0
		flew = false
	}

	/** The body is where [other] is, moves like it and came the same way. */
	fun become(other: WalkMotion) {
		x = other.x
		y = other.y
		z = other.z
		vx = other.vx
		vy = other.vy
		vz = other.vz
		onGround = other.onGround
		fallen = other.fallen
		friction = other.friction
		speed = other.speed
		sprinting = other.sprinting
		stopsSprint = other.stopsSprint
		stepHeight = other.stepHeight
		gravity = other.gravity
		jumpStrength = other.jumpStrength
		holds = other.holds
		collided = other.collided
		turnX = other.turnX
		turnZ = other.turnZ
		diagonal = other.diagonal
		leftX = other.leftX
		leftY = other.leftY
		leftZ = other.leftZ
		fromX = other.fromX
		fromZ = other.fromZ
		stood = other.stood
		flew = other.flew
	}

	/**
	 * The last move came through a place that [test] holds for: where it began, its turn (both where it is [diagonal]) or its end,
	 * at the height where it ended. The turn of a step up counts from the height before: a little off, the feet miss the step.
	 */
	inline fun cameThrough(test: (x: Double, y: Double, z: Double) -> Boolean): Boolean = y != leftY && test(leftX, y, leftZ) ||
		test(turnX, minOf(y, leftY), turnZ) || diagonal && test(leftX + x - turnX, minOf(y, leftY), leftZ + z - turnZ) || test(x, y, z)

	/** The body begins where the player's [body] is now, without a sprint. */
	fun place(body: WalkSteering.Body) {
		place(body.x, body.y, body.z)
		vx = body.vx
		vy = body.vy
		vz = body.vz
		onGround = body.onGround
		fallen = body.fallen
		friction = body.friction
		// The Autostep talisman's step goes a moment after the sneak key went down: from then on the edge of a full block holds the body too.
		stepHeight = if (body.sneaks) minOf(body.stepHeight, WalkPhysics.VANILLA_STEP_HEIGHT) else body.stepHeight
		gravity = body.physics.gravity
		jumpStrength = body.physics.jumpStrength
		speed = body.physics.speed
		sprinting = false
		stopsSprint = body.stopsSprint
		holds = body.sneaks
	}

	/** One tick with the movement input ([inputX], [inputZ]) (length [TravelKeys.keyInputScale]); a sprinting [jump] also leaps along [yaw]. */
	fun tick(inputX: Double, inputZ: Double, jump: Boolean = false, yaw: Float = 0.0f, sneak: Boolean = false) {
		if (hypot(vx, vz) < STILL) {
			vx = 0.0
			vz = 0.0
		}
		if (abs(vy) < STILL) vy = 0.0
		if (jump && onGround) {
			vy = max(jumpStrength, vy)
			if (sprinting) {
				val leap = TravelKeys.keyPush(yaw, 1, 0, SPRINT_LEAP)
				vx += leap[0]
				vz += leap[1]
			}
		}
		val push = when {
			!onGround -> if (sprinting) SPRINT_AIR_PUSH else AIR_PUSH
			else -> speed * (if (sprinting) WalkSteering.SPRINT_FACTOR else 1.0) * groundPush(friction)
		}
		vx += inputX * push
		vz += inputZ * push
		val keep = if (onGround) friction * AIR_KEEP else AIR_KEEP
		var dx = vx
		var dz = vz
		if ((sneak || holds) && vy <= 0.0 && (onGround || (fallen < stepHeight && held(0.0, 0.0, stepHeight - fallen)))) {
			while (dx != 0.0 && !held(dx, 0.0)) dx = shorter(dx)
			while (dz != 0.0 && !held(0.0, dz)) dz = shorter(dz)
			while (dx != 0.0 && dz != 0.0 && !held(dx, dz)) {
				dx = shorter(dx)
				dz = shorter(dz)
			}
		}
		collide(dx, vy, dz)
		leftX = x
		leftY = y
		leftZ = z
		val alongZ = abs(dx) < abs(dz)
		diagonal = abs(abs(dx) - abs(dz)) < DIAGONAL * abs(dx)
		turnX = if (alongZ) x else x + moved[0]
		turnZ = if (alongZ) z + moved[2] else z
		x += moved[0]
		y += moved[1]
		z += moved[2]
		val hitX = abs(moved[0] - dx) > SAME
		val hitZ = abs(moved[2] - dz) > SAME
		collided = hitX || hitZ
		stopsSprint = collided && !grazes(inputX, inputZ)
		if (hitX) vx = 0.0
		if (hitZ) vz = 0.0
		val hitY = moved[1] != vy
		onGround = hitY && vy < 0.0
		if (!onGround) flew = true else if (!flew) stood++
		if (hitY) vy = 0.0
		fallen = if (onGround) 0.0 else fallen + max(0.0, -moved[1])
		vy = (vy - gravity) * FALL_KEEP
		val below = below()
		if (onGround) friction = below.friction
		val slows = slows(cells.info(floor(x).toInt(), floor(y).toInt(), floor(z).toInt()), below)
		vx *= keep * slows
		vz *= keep * slows
	}

	/** The last move went on nearly where the keys lead ([inputX], [inputZ]). */
	private fun grazes(inputX: Double, inputZ: Double): Boolean {
		val across = hypot(moved[0], moved[2])
		return across > STILL && inputX * moved[0] + inputZ * moved[2] > GRAZING * hypot(inputX, inputZ) * across
	}

	/**
	 * The block half a block below the feet: on the ground in the column nearest to them of those that carry the body, and in the
	 * tick that leaves an edge of those that carried it before (vanilla), so soul sand or ice below that edge does not count yet.
	 */
	private fun below(): WarpBlockInfo =
		(if (onGround) carrier(x, z) ?: carrier(leftX, leftZ) else null) ?: cells.info(floor(x).toInt(), floor(y - FRICTION_DEPTH).toInt(), floor(z).toInt())

	/** The one nearest to the feet of the columns that carry a body around ([atX], [atZ]). */
	private fun carrier(atX: Double, atZ: Double): WarpBlockInfo? {
		gather(atX - HALF_WIDTH, y, atZ - HALF_WIDTH, atX + HALF_WIDTH, y, atZ + HALF_WIDTH)
		var nearest = Double.MAX_VALUE
		var found: WarpBlockInfo? = null
		for (at in 0 until boxCount * 6 step 6) {
			if (abs(boxes[at + 4] - y) > SAME || boxes[at] >= atX + HALF_WIDTH || boxes[at + 3] <= atX - HALF_WIDTH ||
				boxes[at + 2] >= atZ + HALF_WIDTH || boxes[at + 5] <= atZ - HALF_WIDTH
			) {
				continue
			}
			val cx = floor((boxes[at] + boxes[at + 3]) / 2.0)
			val cz = floor((boxes[at + 2] + boxes[at + 5]) / 2.0)
			val distance = hypot(cx + 0.5 - x, cz + 0.5 - z)
			if (distance < nearest) {
				nearest = distance
				found = cells.info(cx.toInt(), floor(y - FRICTION_DEPTH).toInt(), cz.toInt())
			}
		}
		return found
	}

	private fun shorter(value: Double): Double = if (abs(value) <= SNEAK_STEP) 0.0 else value - SNEAK_STEP * sign(value)

	/** Something within [depth] below the feet holds the body moved by ([dx], [dz]) (Player.canFallAtLeast). */
	private fun held(dx: Double, dz: Double, depth: Double = stepHeight): Boolean {
		val half = HALF_WIDTH - TOUCH
		gather(x + dx - half, y - depth - TOUCH, z + dz - half, x + dx + half, y, z + dz + half)
		for (at in 0 until boxCount * 6 step 6) {
			if (boxes[at] < x + dx + half && boxes[at + 3] > x + dx - half && boxes[at + 2] < z + dz + half && boxes[at + 5] > z + dz - half &&
				boxes[at + 1] < y && boxes[at + 4] > y - depth - TOUCH
			) {
				return true
			}
		}
		return false
	}

	/** How far a move of ([dx], [dy], [dz]) gets, stepping up where that brings it further ([moved], Entity.collide). */
	private fun collide(dx: Double, dy: Double, dz: Double) {
		gather(
			x - HALF_WIDTH + minOf(dx, 0.0), y + minOf(dy, 0.0), z - HALF_WIDTH + minOf(dz, 0.0),
			x + HALF_WIDTH + maxOf(dx, 0.0), y + HEIGHT + maxOf(dy, stepHeight), z + HALF_WIDTH + maxOf(dz, 0.0),
		)
		slideAlong(y, dx, dy, dz)
		val mx = moved[0]
		val my = moved[1]
		val mz = moved[2]
		val landing = my != dy && dy < 0.0
		if (stepHeight <= 0.0 || !(landing || onGround) || (mx == dx && mz == dz)) return
		val ground = if (landing) y + my else y
		var last = Double.NEGATIVE_INFINITY
		while (true) {
			// The lowest edge above the last one tried: vanilla takes the first step that brings the body further.
			var rise = Double.POSITIVE_INFINITY
			for (at in 0 until boxCount * 6 step 6) for (edge in 1..4 step 3) {
				val height = boxes[at + edge] - ground
				if (height >= 0.0 && height <= stepHeight + SAME && height > last + SAME && height < rise && abs(height - my) > SAME) rise = height
			}
			if (rise == Double.POSITIVE_INFINITY) break
			last = rise
			slideAlong(ground, dx, rise, dz)
			if (moved[0] * moved[0] + moved[2] * moved[2] > mx * mx + mz * mz) {
				moved[1] += ground - y
				return
			}
		}
		moved[0] = mx
		moved[1] = my
		moved[2] = mz
	}

	/** [moved]: the way ([dx], [dy], [dz]) of the body with its feet at [feet] past [boxes], one axis after the other. */
	private fun slideAlong(feet: Double, dx: Double, dy: Double, dz: Double) {
		body[0] = x - HALF_WIDTH
		body[1] = feet
		body[2] = z - HALF_WIDTH
		body[3] = x + HALF_WIDTH
		body[4] = feet + HEIGHT
		body[5] = z + HALF_WIDTH
		moved[1] = clip(1, dy)
		if (abs(dx) < abs(dz)) {
			moved[2] = clip(2, dz)
			moved[0] = clip(0, dx)
		} else {
			moved[0] = clip(0, dx)
			moved[2] = clip(2, dz)
		}
	}

	/** Moves [body] along [axis] by at most [distance] up to the first box in its way; returns how far it got. */
	private fun clip(axis: Int, distance: Double): Double {
		if (abs(distance) < TOUCH) return 0.0
		val second = (axis + 1) % 3
		val third = (axis + 2) % 3
		var left = distance
		for (at in 0 until boxCount * 6 step 6) {
			if (boxes[at + second] >= body[second + 3] - TOUCH || boxes[at + second + 3] <= body[second] + TOUCH) continue
			if (boxes[at + third] >= body[third + 3] - TOUCH || boxes[at + third + 3] <= body[third] + TOUCH) continue
			if (distance > 0.0) {
				val gap = boxes[at + axis] - body[axis + 3]
				if (gap >= -TOUCH && gap < left) left = gap
			} else {
				val gap = boxes[at + axis + 3] - body[axis]
				if (gap <= TOUCH && gap > left) left = gap
			}
		}
		if (abs(left) < TOUCH) left = 0.0
		body[axis] += left
		body[axis + 3] += left
		return left
	}

	/** The collision boxes of the blocks in reach of an area, into [boxes] (fences reach up out of the cell below). */
	private fun gather(minX: Double, minY: Double, minZ: Double, maxX: Double, maxY: Double, maxZ: Double) {
		boxCount = 0
		for (cx in floor(minX).toInt()..floor(maxX).toInt()) for (cz in floor(minZ).toInt()..floor(maxZ).toInt()) {
			for (cy in floor(minY - TOUCH).toInt() - 1..floor(maxY).toInt()) {
				val shape = cells.info(cx, cy, cz).boxes
				var at = 0
				while (at + 5 < shape.size) {
					if (boxCount * 6 == boxes.size) boxes = boxes.copyOf(boxes.size * 2)
					val to = boxCount++ * 6
					boxes[to] = cx + shape[at]
					boxes[to + 1] = cy + shape[at + 1]
					boxes[to + 2] = cz + shape[at + 2]
					boxes[to + 3] = cx + shape[at + 3]
					boxes[to + 4] = cy + shape[at + 4]
					boxes[to + 5] = cz + shape[at + 5]
					at += 6
				}
			}
		}
	}

	companion object {
		private const val HALF_WIDTH = WalkCells.BODY_HALF_WIDTH
		private const val HEIGHT = 1.8

		/** Vanilla in the air: the run keeps this share per tick (times the friction on the ground), the keys push this much, the fall keeps this share. */
		const val AIR_KEEP = 0.91
		private const val GROUND_ACCELERATION = 0.21600002
		private const val AIR_PUSH = 0.02
		private const val SPRINT_AIR_PUSH = 0.026
		const val FALL_KEEP = 0.98
		private const val SPRINT_LEAP = 0.2
		private const val SNEAK_STEP = 0.05
		private const val FRICTION_DEPTH = 0.500001

		/** What a tick of keys on the ground adds to the motion, per point of speed: less on ice. */
		fun groundPush(friction: Double): Double =
			if (friction > WalkFollower.NORMAL_FRICTION) GROUND_ACCELERATION / (friction * friction * friction) else 1.0

		/** What the floor leaves of the speed each tick: the block in the feet, or else the one [below] them (0.4 on soul sand and honey). */
		private fun slows(inside: WarpBlockInfo, below: WarpBlockInfo): Double = if (inside.speedFactor == 1.0) below.speedFactor else inside.speedFactor

		/** A floor of [block] leaves a body all of its speed: it does so itself, and is too high for the one below it to count. */
		fun isQuick(block: WarpBlockInfo): Boolean = block.speedFactor == 1.0 && block.top > FRICTION_DEPTH

		/**
		 * How much longer than over other ground a body runs over the floor that holds its feet at height [feet] in column ([x], [z]), as a
		 * share: 0.72 on soul sand and honey, under a carpet or a bottom slab too.
		 */
		fun slowness(cells: WarpCells, x: Int, feet: Double, z: Int): Double {
			val slows = slows(cells.info(x, floor(feet).toInt(), z), cells.info(x, floor(feet - FRICTION_DEPTH).toInt(), z))
			if (slows == 1.0) return 0.0
			// The keys add the same every tick, and this much of the rest stays: the speed where the two are even.
			val keep = WalkFollower.NORMAL_FRICTION * AIR_KEEP
			return (1.0 - keep * slows) / (1.0 - keep) - 1.0
		}

		/** Slower than this vanilla stops the motion. */
		private const val STILL = 0.003
		/** Cosine of the 8 degrees between the keys and the move up to which a sprint lives on along a wall. */
		private const val GRAZING = 0.99027
		private const val TOUCH = 1.0E-7
		/** Share of the way along x: the camera is up to six degrees off the one looked ahead with. */
		private const val DIAGONAL = 0.2
		private const val SAME = 1.0E-5
	}
}

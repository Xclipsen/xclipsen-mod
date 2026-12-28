package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.client.player.LocalPlayer
import net.minecraft.tags.FluidTags
import net.minecraft.util.Mth
import net.minecraft.world.entity.ai.attributes.Attributes
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The keys of a walk for the next tick (pure, unit-tested): from the [WalkFollower.Steer], the body and the camera the
 * nearest of the eight WASD directions, sprint and jump. Before they go down it looks ahead with the body itself
 * ([WalkEdges.slide]): with one more tick of the keys and then none the feet must still come to rest on the ground or, after
 * a fall, on the way ([WalkFollower.onWay]). So stairs, slopes and drops are run down at full speed as long as the flight ends
 * on them, and a run slows down just in time where it would leave the way. Then
 * - the keys go up: the run slides on, off the edge of a drop too if that lands well; in the air over a planned drop they push
 *   the feet back or aside to its landing instead where they would miss it ([WalkEdges.fallKeys]);
 * - [sneak] goes down where even that leaves the ground, or where the feet have to get closer to a narrow drop: vanilla stops
 *   a sneaking body at the edge by itself.
 *
 * The camera comes first, as with a player: feet that stand wait until it has turned onto their way ([startAngle]), set off
 * with the forward key alone and sprint once they see where they go ([sprintAngle]); a run never goes sideways or backwards
 * in place of a turn nor round a hairpin it does not see yet, it slides on until the camera is round. A camera at rest holds
 * up nothing: the few steps back onto an edge or to a block's middle are taken with whatever keys lead there.
 */
internal class WalkSteering(private val cells: WarpCells, private val random: java.util.Random = java.util.Random()) {
	/** The body at the end of a tick: feet, the motion kept for the next tick, and what moves it. */
	class Body {
		var x = 0.0
		var y = 0.0
		var z = 0.0
		var vx = 0.0
		var vy = 0.0
		var vz = 0.0
		var onGround = true
		/** Blocks the feet are below the last ground they stood on, in the air ([WalkFalls.depth]). */
		var fallen = 0.0
		var sprinting = false
		/** The last move ran into something: a sprint neither goes on nor begins in the next tick ([WalkMotion.stopsSprint]). */
		var stopsSprint = false
		/** It crouches now, and the share of their push the keys have then. */
		var sneaking = false
		var sneakSpeed = 0.3
		var friction = WalkFollower.NORMAL_FRICTION
		/** The step height in force now: the Autostep talisman's is gone for a sneak and a few ticks after it. */
		var stepHeight = WalkPhysics.VANILLA_STEP_HEIGHT
		var physics = WalkPhysics.VANILLA
		/** Water over the feet (blocks), the eyes under it, and the game's swimming pose. */
		var water = 0.0
		var eyesUnder = false
		var swimming = false
		/** The sneak key is down for a warp: the steps are slow and held at every edge, whatever the steering wants. */
		var sneaks = false
		/** Ticks the air lasts under water ([AirGauge]). */
		var air = Double.MAX_VALUE
		/** Camera yaw now, its speed (degrees per second) and where it turns to. */
		var yaw = 0.0f
		var yawSpeed = 0.0
		var targetYaw = Float.NaN

		/** The [player] now, planned for as [physics], on ground of [friction]. */
		fun read(player: LocalPlayer, physics: WalkPhysics, friction: Double, fallen: Double, yawSpeed: Double, targetYaw: Float) {
			val motion = player.deltaMovement
			x = player.x
			y = player.y
			z = player.z
			vx = motion.x
			vy = motion.y
			vz = motion.z
			onGround = player.onGround()
			sprinting = player.isSprinting
			stopsSprint = player.horizontalCollision && !player.minorHorizontalCollision
			sneaking = player.isCrouching
			sneakSpeed = player.getAttributeValue(Attributes.SNEAKING_SPEED)
			stepHeight = player.maxUpStep().toDouble()
			water = player.getFluidHeight(FluidTags.WATER)
			eyesUnder = player.isEyeInFluid(FluidTags.WATER)
			swimming = player.isSwimming
			yaw = player.yRot
			this.physics = physics
			this.friction = friction
			this.fallen = fallen
			this.yawSpeed = yawSpeed
			this.targetYaw = targetYaw
		}

		/** The Autostep talisman takes the steps ahead, but only once the server gives its height back after a sneak. */
		val waitsForAutostep: Boolean get() = stepHeight < physics.stepHeight
	}

	/** Forward (+1) / back (-1), left (+1) / right (-1). */
	var forward = 0
		private set
	var left = 0
		private set
	var sprint = false
		private set
	var jump = false
		private set
	var sneak = false
		private set

	/** No keys: the camera has to come round first. */
	var waits = false
		private set

	/** The feet are falling to where the path does not go. */
	var lost = false
		private set

	private val ahead = WalkMotion(cells)
	private var pace: WalkPace? = null

	/** How far (degrees) the way may be off the camera for the first step and for the sprint; drawn for every start. */
	private var startAngle = 0.0
	private var sprintAngle = 0.0
	/** The keys are up until the camera has come round a hairpin. */
	private var hairpin = false
	/** The feet stand and wait for the camera, or take their first steps while it still turns. */
	private var starts = false
	/** How far (degrees) the way is off the camera when the keys are read. */
	var aside = 0.0
		private set

	init {
		drawStart()
	}

	/** The last push aside out of harm, for how many ticks it counts, and how often in a row the next one took it back ([goesToAndFro]). */
	private var asideX = 0.0
	private var asideZ = 0.0
	private var asideTicks = 0
	private var turnsBack = 0
	/** Ticks the feet wanted to go on and no full step did, since the last one that did. */
	private var heldTicks = 0

	/**
	 * With the keys of the last [rest] or in the coast after them the body steps up onto something higher than the way goes or
	 * brushes something harmful ([WalkEdges.slide]): a tick moves it along one axis after the other, so it catches a stair, a block
	 * or a fire beside a corner that a straight line there misses.
	 */
	private var grazes = false
	private var touchesHarm = false
	/** The keys go down without the sprint: its step is too long here. */
	private var walks = false
	private val graze = { harmful: Boolean ->
		grazes = true
		touchesHarm = touchesHarm || harmful
	}
	/** The keys of the last [rest] push against a block. */
	private var blocked = false
	/** The keys of the last [rest] move the body across the gap ahead more than along it. */
	private var straight = false
	/** Where the body is after one tick of them. */
	private var nextX = 0.0
	private var nextZ = 0.0
	/** The keys of the tick before. */
	private var lastForward = 0
	private var lastLeft = 0
	private var lastSprint = false
	private var lastSneak = false
	private var warpSneak = false

	/** Where the planned drop at the feet or below them is to land ([WalkFollower.landing]), if there is one. */
	private val landing = DoubleArray(3)
	private var drops = false
	/** The body of the last [rest] only lands there with the keys through the fall. */
	private var steered = false
	/** In a sprint jump of a row ([sprintJump]), and the key stays down for the next one. */
	private var jumping = false
	private var jumpsOn = false

	/** In the air off a planned drop, and it comes down on the way: whatever lies below on the way there is passed. */
	var landsBelow = false
		private set

	/**
	 * The keys along [steer] ([release]: none of them, the body only slides on); [aims]: the camera is on a warp's target, not on
	 * its turn along the way. [sprintJumps]: it may go on in sprint jumps where that is faster.
	 */
	fun update(steer: WalkFollower.Steer, body: Body, release: Boolean = false, aims: Boolean = false, sprintJumps: Boolean = false) {
		remember(body)
		val inRow = jumping
		jumping = false
		sneak = false
		walks = false
		lost = false
		if (asideTicks > 0) asideTicks--
		jump = steer.jump && !release
		drops = !release && steer.way?.landing(body, landing) == true
		landsBelow = false
		val slippery = body.friction > WalkFollower.NORMAL_FRICTION + 0.01
		// On ice the feet slide on: the keys push towards the target from where the slide takes them.
		val lead = if (slippery) ICE_LEAD_TICKS else 0.0
		val dx = steer.targetX - body.x - body.vx * lead
		val dz = steer.targetZ - body.z - body.vz * lead
		val distance = hypot(dx, dz)
		val keyYaw = TravelKeys.keyYaw(body.yaw, body.yawSpeed, body.targetYaw)
		val speed = hypot(body.vx, body.vz)
		val slow = speed < CREEP_SPEED
		aside = abs(Mth.wrapDegrees(EtherwarpRays.yawOf(dx, dz) - keyYaw)).toDouble()
		val wanted = !release && !steer.brake && distance > MIN_DISTANCE
		waits = wanted && looksFirst(steer, body, speed, slippery, aims)
		if (waits) jump = false
		if (!jump && wanted && !waits && !starts && !aims && steer.leaps && leap(steer, body, keyYaw, dx, dz)) return
		if (steer.endsBelow && speed < SETTLE_SPEED && !release && !waits && settles(steer, body, keyYaw)) return
		var bend = if (!wanted || waits || starts || jump || aims) 0.0f else pace(steer)?.turn(body, this) ?: 0.0f
		// Right before a gap in the floor nobody lets go of W: the slide would end in it.
		if (bend.isNaN() && steer.crosses && !holds(rest(steer, body, null))) bend = 0.0f
		val moves = wanted && !waits && !bend.isNaN()
		var ending = if (moves) set(steer, body, keyYaw, dx, dz, bend) else if (jump) rest(steer, body, keyYaw) else WalkEdges.Rest.STAYS
		// A bend taken wider is no reason to stop, to let go of W, to step up beside the way or to touch harm.
		if (moves && bend != 0.0f && (forward <= 0 || grazes || !holds(ending))) ending = set(steer, body, keyYaw, dx, dz, 0.0f)
		if (moves && !(jump && slow) && (grazes || ending == WalkEdges.Rest.HARMS)) {
			// Up beside the way, around harm or into it: of the directions beside (out of harm sideways too) that are neither the one that
			// gets nearest. Between harm on both sides a step of a sprint may be too long and one without it fits. Between harm and a
			// block beside the way rather up onto that.
			val harm = ending == WalkEdges.Rest.HARMS || touchesHarm
			var best = 0.0f
			var nearest = Double.MAX_VALUE
			var slower = false
			for (walk in 0..if (harm && !body.sprinting) 1 else 0) for (index in 0 until if (harm) ASIDE.size else 2) {
				walks = walk == 1
				val turn = ASIDE[index]
				if (!holds(press(steer, body, keyYaw, dx, dz, turn)) || touchesHarm || (grazes && !harm)) continue
				val away = hypot(steer.targetX - nextX, steer.targetZ - nextZ) + if (grazes) UP_BESIDE else 0.0
				if (away >= nearest) continue
				best = turn
				nearest = away
				slower = walks
			}
			walks = slower
			// Where every step touches it the slide alone may not, and at less speed one fits. Beside a doorway the slide still brings the
			// feet in front of it when all that is left leads away from there.
			val slides = (if (harm) nearest == Double.MAX_VALUE else nearest < Double.MAX_VALUE && nearest >= distance) && speed >= STANDS && slidesClear(steer, body)
			ending = press(steer, body, keyYaw, dx, dz, best)
			if (slides) {
				forward = 0
				left = 0
				jump = false
			} else if (harm && body.onGround && goesToAndFro(keyYaw)) {
				if (slow && !creep(steer, body, keyYaw, dx, dz)) {
					turnsBack = 0
					ending = press(steer, body, keyYaw, dx, dz, best)
				} else {
					ending = WalkEdges.Rest.HARMS
				}
			}
		} else if (asideTicks == 0) {
			turnsBack = 0
		}
		val pressed = jump || forward != 0 || left != 0
		steer.held = pressed && !holds(ending)
		if (jump && slow) {
			// Beside the block or over an edge with the keys: straight up, and onto it from there.
			if (!holds(ending)) {
				forward = 0
				left = 0
				sprint = false
			}
			return
		}
		// The camera turns on until the keys are read: both the direction it has now and the one expected then count.
		if (pressed && holds(ending) && keyYaw != body.yaw) ending = rest(steer, body, body.yaw)
		val pressedY = ahead.y
		val needsKeys = steered
		val coasting = rest(steer, body, null)
		val restY = ahead.y
		val rests = ahead.onGround
		landsBelow = drops && !body.onGround && (holds(coasting) || pressed && holds(ending))
		if (drops && !body.onGround && !(pressed && holds(ending)) && (steered || !holds(coasting))) return steerFall(body, keyYaw)
		// Where the way goes down a drop, that is where the keys are to take it, over the last steps before the drop too.
		val down = drops && pressedY < landing[1] + WalkCells.STEP_HEIGHT
		// Creeping off an edge the keys would carry it past the ground right below, onto the way far further down. At a planned drop
		// they are to, unless that ground is on the way as well.
		val past = pressed && speed < 2.0 * CREEP_SPEED && coasting != WalkEdges.Rest.STAYS && coasting != WalkEdges.Rest.HARMS &&
			restY > pressedY + PAST_LEDGE && (!drops || holds(coasting) && !down)
		// Nor pushed off so that only keys in the air bring it to a landing it falls onto by itself without them.
		val lets = pressed && needsKeys && !steered && coasting == WalkEdges.Rest.LANDS && body.onGround && restY < landing[1] + WalkCells.STEP_HEIGHT
		// The slide alone goes down a hole the next step of the keys would lead past: from one side of it to the other and back.
		val sinks = pressed && drops && body.onGround && ending == WalkEdges.Rest.STAYS && coasting == WalkEdges.Rest.LANDS && steer.way?.sinks() == true
		if (pressed && holds(ending) && !past && !lets && !sinks) {
			heldTicks = 0
			if (sprintJumps && moves && !jump && !aims && !drops && bend == 0.0f) jump = sprintJump(steer, body, inRow)
			return
		}
		if (moves) heldTicks++
		when {
			past || lets || sinks -> Unit
			// Over the edge already no sneak holds it any more, right above the ground (a warp set it down) it does.
			!holds(coasting) && ((!body.onGround && body.vy > 0.0) || !WalkEdges.supported(cells, body.x, body.y + body.fallen, body.z)) -> {
				lost = true
				// Where it comes down on ground by itself the keys go up all the same: they lead it off that ground, or no higher.
				// Not over a gap, where only they can still get it to the other side.
				if (!pressed || !rests || steer.crosses || coasting == WalkEdges.Rest.HARMS || restY < pressedY - WalkEdges.RISE) {
					if (moves) lost = !holdsAside(steer, body, keyYaw, dx, dz)
					return
				}
			}
			// The sneak before a warp's click holds the feet at an edge, and the slide along it may lead into a cactus or a fire beside that.
			(drops || body.sneaks && coasting == WalkEdges.Rest.HARMS) && !slow && body.onGround && !holds(coasting) && brakes(steer, body, keyYaw) -> return
			// With the feet past the edge already nothing holds them: a sneak only stops them over the hole they still slide across.
			!holds(coasting) || (pressed && slow && coasting == WalkEdges.Rest.STAYS && overGround(body)) -> {
				sneak = true
				jump = false
				// The first step with it is a full one, and until the server takes the talisman's step height away no edge with ground a block
				// below holds it: down there it is too fast for a narrow ledge, and on it goes. Where that leads deep down the sneak goes
				// first, and the keys follow once it holds.
				if (pressed && body.onGround && ending != WalkEdges.Rest.HARMS && pressedY < body.y - WalkPhysics.SHORT_DROP &&
					(!lastSneak || heldTicks <= HELD_TICKS) && !stopsSneaking(steer, body, keyYaw)
				) {
					forward = 0
					left = 0
					sprint = false
					return
				}
				// It holds at an edge, but not in front of a cactus: there only as far as a sneaking step stays clear, and only when no
				// turn of the camera makes a full one possible first. The body crouches a tick after the key: until then a step is a full
				// one. Feet that touch harm already must go on.
				if (ending != WalkEdges.Rest.HARMS || (slow && (coasting == WalkEdges.Rest.HARMS || (lastSneak && (heldTicks > HELD_TICKS || !turns(body)) && creep(steer, body, keyYaw, dx, dz))))) {
					sprint = false
					return
				}
			}
		}
		forward = 0
		left = 0
		sprint = false
		jump = false
	}

	/**
	 * The jump key of a run that gets on faster in sprint jumps ([WalkPace.jumps]). It begins them only for a whole row, straight ahead with the
	 * forward key alone and the camera along the way, and each one of it ([inRow]) only as long as the next is good too. As with a player's hand
	 * the key stays down from one to the next, and goes up in the air before the last one lands.
	 */
	private fun sprintJump(steer: WalkFollower.Steer, body: Body, inRow: Boolean): Boolean {
		val row = body.physics.sprintJumps ?: return false
		if (!body.onGround) {
			jumping = inRow
			return inRow && (jumpsOn || body.vy > 0.0)
		}
		if (starts || !body.sprinting || !isStraight(steer, body)) return false
		val pace = pace(steer)?.takeIf { it.jumps(body, this, if (inRow) 1 else row.count) } ?: return false
		jumping = true
		jumpsOn = !inRow || pace.jumps(body, this, 2)
		return true
	}

	/** The keys sprint straight ahead with the camera about along the way, where a sprint jump would go. */
	fun isStraight(steer: WalkFollower.Steer, body: Body): Boolean {
		val yaw = TravelKeys.keyYaw(body.yaw, body.yawSpeed, body.targetYaw)
		return forward == 1 && left == 0 && sprint && steer.clear && abs(Mth.wrapDegrees(EtherwarpRays.yawOf(steer.targetX - body.x, steer.targetZ - body.z) - yaw)) <= JUMP_ASIDE
	}

	/** The sneak key has something to hold on to: ground within a step below the feet, or in the air below where they left it. */
	private fun overGround(body: Body): Boolean =
		WalkEdges.supported(cells, body.x, if (body.onGround) body.y else body.y + body.fallen, body.z)

	/** One tick of the keys as they are now together with the sneak key, and then that alone, leave the body at the height of its ground. */
	private fun stopsSneaking(steer: WalkFollower.Steer, body: Body, yaw: Float): Boolean {
		fun stops(yaw: Float): Boolean {
			ahead.place(body)
			ahead.holds = true
			push(body, yaw, creeps = lastSneak, held = true, jumps = false)
			return WalkEdges.slide(cells, ahead, body.y, steer.way) == WalkEdges.Rest.STAYS
		}
		return stops(yaw) && (yaw == body.yaw || stops(body.yaw))
	}

	/** Without a key the body stays on its ground, or comes down on the way, and touches nothing harmful on that. */
	private fun slidesClear(steer: WalkFollower.Steer, body: Body): Boolean {
		touchesHarm = false
		move(steer, body, null, creeps = false, held = false, later = false, ticks = 0, back = 0.0)
		return holds(WalkEdges.slide(cells, ahead, body.y, steer.way, grazes = graze)) && !touchesHarm
	}

	/** Takes the first keys beside those now that still end on the way or its ground; without any they stay as they are. */
	private fun holdsAside(steer: WalkFollower.Steer, body: Body, yaw: Float, dx: Double, dz: Double): Boolean {
		val keys = intArrayOf(forward, left)
		val sprints = sprint
		if (ASIDE.any { holds(press(steer, body, yaw, dx, dz, it)) }) return true
		forward = keys[0]
		left = keys[1]
		sprint = sprints
		return false
	}

	/**
	 * The last step in front of a planned drop, too fast to come down on its landing: takes the keys against the run where they
	 * still bring it to rest on its ground or off the edge onto the way. False where they do not.
	 */
	private fun brakes(steer: WalkFollower.Steer, body: Body, yaw: Float): Boolean {
		val keys = intArrayOf(forward, left)
		val sprints = sprint
		if (holds(press(steer, body, yaw, -body.vx, -body.vz)) && (yaw == body.yaw || holds(rest(steer, body, body.yaw)))) return true
		forward = keys[0]
		left = keys[1]
		sprint = sprints
		return false
	}

	/** In the air over a planned drop: the keys that bring the feet to its landing. */
	private fun steerFall(body: Body, yaw: Float) {
		val keys = WalkEdges.fallKeys(body.x, body.y, body.z, body.vx, body.vy, body.vz, body.physics.gravity, landing, yaw)
		forward = keys?.get(0) ?: 0
		left = keys?.get(1) ?: 0
		sprint = forward > 0 && lastSprint
		jump = false
	}

	/**
	 * The camera has to turn first: feet at rest wait until they see their way, a run only slides on while nothing but the side
	 * and back keys would keep it there or its way turns back right ahead ([HAIRPIN]). Not without a way (backing off), in a
	 * flight, on ice or in harm, where the feet need them, and never for a camera that is about where it wants to be, unless
	 * that is where it [aims].
	 */
	private fun looksFirst(steer: WalkFollower.Steer, body: Body, speed: Double, slippery: Boolean, aims: Boolean): Boolean {
		// A warp sets the feet down from a hair above the ground; on the way up a jump needs its keys, stopped by a block's side or not.
		val free = steer.way != null && (body.onGround || (speed < STANDS && body.fallen < HOVER && body.vy <= 0.0))
		val turns = free && turns(body)
		val stands = speed < STANDS && !aims
		val view = viewAside(steer, body, TravelKeys.keyYaw(body.yaw, body.yawSpeed, body.targetYaw))
		// A bend right behind the first step is seen before that step, too.
		if (stands) aside = maxOf(aside, view)
		// A run into a hairpin slides on until the view is round, in one go and not a tick at a time; never into a wall or past harm
		// it brushes, where the keys still lead it around, nor in front of a planned drop, where they aim for its landing.
		hairpin = turns && !aims && !slippery && !steer.crosses && !drops && speed >= STANDS && view > (if (hairpin) COMES_ROUND else HAIRPIN)
		if (hairpin && holds(rest(steer, body, null)) && slidesClear(steer, body)) {
			if (hypot(ahead.x - body.x, ahead.z - body.z) > speed * WalkFollower.coastFactor(body.friction) - HITS) return true
		}
		if (turns && stands && aside > startAngle) starts = true
		if (starts && (!turns || aims || aside <= sprintAngle)) {
			starts = false
			drawStart()
		}
		if (!free || !(turns || aims) || aside <= (if (stands) startAngle else if (aims) AIMS_BESIDE else BESIDE) || (slippery && speed >= STANDS)) return false
		val coasting = rest(steer, body, null)
		return coasting != WalkEdges.Rest.HARMS && (coasting != WalkEdges.Rest.FALLS || !steer.crosses)
	}

	/** The camera still has some way to turn. */
	private fun turns(body: Body): Boolean = !body.targetYaw.isNaN() && abs(Mth.wrapDegrees(body.targetYaw - body.yaw)) > TURN_LEFT

	/** Degrees between a view of [yaw] and the way right ahead ([WalkFollower.Steer.viewX]), 0 where that ends here. */
	private fun viewAside(steer: WalkFollower.Steer, body: Body, yaw: Float): Double {
		val dx = steer.viewX - body.x
		val dz = steer.viewZ - body.z
		return if (hypot(dx, dz) < 1.0) 0.0 else abs(Mth.wrapDegrees(EtherwarpRays.yawOf(dx, dz) - yaw)).toDouble()
	}

	private fun drawStart() {
		startAngle = START_ANGLE + (random.nextDouble() * 2.0 - 1.0) * START_SPREAD
		sprintAngle = SPRINT_ANGLE + (random.nextDouble() * 2.0 - 1.0) * SPRINT_SPREAD
	}

	/**
	 * The keys towards ([dx], [dz]), [turn] degrees aside for a bend: the forward key alone for the first steps, on the way itself
	 * those of the tick before while they still fit ([keep]) and push against nothing, else the nearest direction.
	 */
	private fun set(steer: WalkFollower.Steer, body: Body, yaw: Float, dx: Double, dz: Double, turn: Float): WalkEdges.Rest {
		if (starts) {
			forward = 1
			left = 0
			val ending = take(steer, body, yaw)
			if (holds(ending) && !grazes) return ending
		}
		if (turn == 0.0f && keep(yaw, dx, dz)) {
			val ending = take(steer, body, yaw)
			if (holds(ending) && !grazes && !blocked) return ending
		}
		return press(steer, body, yaw, dx, dz, turn)
	}

	private fun pace(steer: WalkFollower.Steer): WalkPace? {
		val way = steer.way ?: return null
		return pace?.takeIf { it.way === way } ?: WalkPace(cells, way).also { pace = it }
	}

	/**
	 * Takes off for the next jump of the way where [WalkPace.leap] says so, with exactly the keys it ran ahead with: other ones
	 * land where nobody looked. Where those miss the way or touch harm there is no jump in this tick.
	 */
	private fun leap(steer: WalkFollower.Steer, body: Body, yaw: Float, dx: Double, dz: Double): Boolean {
		val turn = pace(steer)?.leap(body, this) ?: return false
		jump = true
		runKeys(steer, yaw, dx, dz, turn)
		if (holds(rest(steer, body, yaw)) && (yaw == body.yaw || holds(rest(steer, body, body.yaw)))) {
			steer.held = false
			turnsBack = 0
			heldTicks = 0
			return true
		}
		jump = false
		forward = 0
		left = 0
		sprint = false
		return false
	}

	/**
	 * Only the keys of a run along [steer], without a look at where they lead ([WalkPace] runs ahead with them): turned by [turn]
	 * degrees where the forward key stays among them, none for [WalkPace.LET_GO] and until the camera is round.
	 */
	fun head(steer: WalkFollower.Steer, body: Body, turn: Float) {
		remember(body)
		val lead = if (body.friction > WalkFollower.NORMAL_FRICTION + 0.01) ICE_LEAD_TICKS else 0.0
		val dx = steer.targetX - body.x - body.vx * lead
		val dz = steer.targetZ - body.z - body.vz * lead
		val yaw = TravelKeys.keyYaw(body.yaw, body.yawSpeed, body.targetYaw)
		if (!steer.brake) runKeys(steer, yaw, dx, dz, turn)
	}

	private fun runKeys(steer: WalkFollower.Steer, yaw: Float, dx: Double, dz: Double, turn: Float) {
		if (turn.isNaN() || hypot(dx, dz) <= MIN_DISTANCE || abs(Mth.wrapDegrees(EtherwarpRays.yawOf(dx, dz) - yaw)) > BESIDE) return
		if (turn != 0.0f || !keep(yaw, dx, dz)) turnKeys(yaw + turn, dx, dz)
		if (forward <= 0) turnKeys(yaw, dx, dz)
		sprint = sprints(steer)
	}

	/** Goes on ([head]) from the keys that were down before the tick [other] is in. */
	fun resume(other: WalkSteering) {
		forward = other.lastForward
		left = other.lastLeft
		sprint = other.lastSprint
	}

	/** The keys of a tick others steered ([WaterSteering], [WalkRescue], [PadGuard.keys]) or let go of: the walk goes on from them. */
	fun takeOver(forward: Int, left: Int = 0, sprint: Boolean = false) {
		this.forward = forward
		this.left = left
		this.sprint = sprint
		if (forward <= 0) jumping = false
	}

	/** A new tick: the keys are those of the one before, and none so far. */
	private fun remember(body: Body) {
		lastForward = forward
		lastLeft = left
		lastSprint = sprint
		lastSneak = sneak || warpSneak
		warpSneak = body.sneaks
		forward = 0
		left = 0
		sprint = false
	}

	/**
	 * Takes the keys of the tick before as long as they lead about towards ([dx], [dz]) ([KEEP_ANGLE]): a hand does not let go of
	 * a key for a single tick because the camera went past the middle between two directions.
	 */
	private fun keep(yaw: Float, dx: Double, dz: Double): Boolean {
		if (lastForward == 0 && lastLeft == 0) return false
		if (abs(Mth.wrapDegrees(TravelKeys.keyDirection(yaw, lastForward, lastLeft) - EtherwarpRays.yawOf(dx, dz))) >= KEEP_ANGLE) return false
		forward = lastForward
		left = lastLeft
		return true
	}

	/** The sprint key stays down until the forward key goes up: vanilla runs on until then, so letting go of it earlier only flickers. */
	private fun sprints(steer: WalkFollower.Steer): Boolean = forward > 0 && !walks && (lastSprint || (steer.sprint && !starts))

	/** Takes the keys towards ([dx], [dz]), [turn] degrees aside, and looks where one tick of them ends ([rest]). */
	private fun press(steer: WalkFollower.Steer, body: Body, yaw: Float, dx: Double, dz: Double, turn: Float = 0.0f): WalkEdges.Rest {
		turnKeys(yaw + turn, dx, dz)
		return take(steer, body, yaw)
	}

	/** Where one tick of the direction keys as they are now, with their sprint, ends ([rest]). */
	private fun take(steer: WalkFollower.Steer, body: Body, yaw: Float): WalkEdges.Rest {
		sprint = sprints(steer)
		return rest(steer, body, yaw)
	}

	private fun turnKeys(yaw: Float, dx: Double, dz: Double) {
		val keys = TravelKeys.keyAxes(yaw, dx, dz, hypot(dx, dz) * TravelKeys.KEY_DEADZONE)
		forward = keys[0]
		left = keys[1]
	}

	/**
	 * Out of harm the keys go aside; once is a corner, but when they take it back again and again ([TO_AND_FRO]), it goes on so
	 * for good. Then the feet creep straight on, until a full step of them has been safe for a while.
	 */
	private fun goesToAndFro(yaw: Float): Boolean {
		val push = TravelKeys.keyPush(yaw, forward, left, 1.0)
		if (push[0] * asideX + push[1] * asideZ < 0.0 && asideTicks > 0) turnsBack++
		asideX = push[0]
		asideZ = push[1]
		asideTicks = ASIDE_TICKS
		return turnsBack >= TO_AND_FRO
	}

	/**
	 * Takes the keys that bring a sneaking body nearest to the point ([dx], [dz]) from here and leave it on its ground and out of
	 * harm, or [down] at the end of that way: straight on, or aside where that is not possible. False without any.
	 */
	private fun creep(steer: WalkFollower.Steer, body: Body, yaw: Float, dx: Double, dz: Double, down: WalkFollower? = null): Boolean {
		var best = Float.NaN
		var nearest = hypot(dx, dz) - CREEP_GAIN
		for (turn in CREEPS) {
			if (turn != 0.0f && best == 0.0f) break
			turnKeys(yaw + turn, dx, dz)
			if (!creeps(steer, body, body.yaw, down)) continue
			val away = hypot(body.x + dx - nextX, body.z + dz - nextZ)
			if (away >= nearest) continue
			if (yaw != body.yaw && !creeps(steer, body, yaw, down)) continue
			best = turn
			nearest = away
		}
		if (best.isNaN()) return false
		turnKeys(yaw + best, dx, dz)
		return true
	}

	private fun creeps(steer: WalkFollower.Steer, body: Body, yaw: Float, down: WalkFollower?): Boolean {
		val rest = rest(steer, body, yaw, creeps = true)
		return !touchesHarm && (rest == WalkEdges.Rest.STAYS || down != null && holds(rest) && down.isDown(ahead.x, ahead.y, ahead.z))
	}

	/** With the keys as they are now for one more tick and none after it the body stays on its ground and out of harm, or gets down a planned drop. */
	fun holds(steer: WalkFollower.Steer, body: Body): Boolean {
		drops = steer.way?.landing(body, landing) == true
		return holds(rest(steer, body, body.yaw))
	}

	/**
	 * Right above the end of the way, a single block down at the water's edge say, a full step of a fast body goes past it and
	 * the feet would dance around it: takes the keys, if any, that take the body over the edge now and to rest down there. Where
	 * no full step does, a slow one: the body crouches a tick after the key went down and rises a tick after it went up, so in the
	 * tick that lets go of sneak a step is still slow and nothing holds it at the edge. False without any.
	 */
	private fun settles(steer: WalkFollower.Steer, body: Body, yaw: Float): Boolean {
		val way = steer.way ?: return false
		val dx = way.endX - body.x
		val dz = way.endZ - body.z
		val crouched = lastSneak
		jump = false
		if (comesDown(way, rest(steer, body, null))) return true
		val turn = stepDown(steer, way, body, yaw, dx, dz, crouched, later = false)
		if (!turn.isNaN()) {
			turnKeys(yaw + turn, dx, dz)
			return true
		}
		// Nearer than a full step goes, or crouched already, the feet creep until one does.
		val creeps = crouched || hypot(dx, dz) < body.physics.speed * WalkFollower.coastFactor(body.friction)
		sneak = !crouched && !stepDown(steer, way, body, yaw, dx, dz, slowly = true, later = true).isNaN() || creeps && creep(steer, body, yaw, dx, dz, down = way)
		if (!sneak || !crouched) {
			forward = 0
			left = 0
		}
		return sneak
	}

	/** The turn of the keys off ([dx], [dz]) whose step comes to rest nearest to the end of the way, NaN when none gets down there. */
	private fun stepDown(
		steer: WalkFollower.Steer, way: WalkFollower, body: Body, yaw: Float, dx: Double, dz: Double, slowly: Boolean, later: Boolean,
	): Float {
		var best = Float.NaN
		var nearest = Double.MAX_VALUE
		for (turn in SETTLES) {
			turnKeys(yaw + turn, dx, dz)
			if (yaw != body.yaw && !comesDown(way, rest(steer, body, body.yaw, slowly, held = false, later))) continue
			if (!comesDown(way, rest(steer, body, yaw, slowly, held = false, later))) continue
			val off = hypot(ahead.x - way.endX, ahead.z - way.endZ)
			if (off >= nearest) continue
			nearest = off
			best = turn
		}
		return best
	}

	/** The body of the last [rest] went over the edge at once and lies at the end of the way. */
	private fun comesDown(way: WalkFollower, rest: WalkEdges.Rest): Boolean = holds(rest) && ahead.stood <= OVER_TICKS && way.isDown(ahead.x, ahead.y, ahead.z)

	private fun holds(rest: WalkEdges.Rest): Boolean = rest == WalkEdges.Rest.STAYS || rest == WalkEdges.Rest.LANDS

	/**
	 * Where the body comes to rest with one more tick of the keys read at [yaw] (null: without it) and none after it: a crouched
	 * one ([creeps], and in the tick after the sneak key went up), [held] at edges by the sneak key or not, and [later] after a
	 * tick without. Over a gap of the way ([WalkFollower.Steer.crosses]) they may stay down until it is behind the feet, as long
	 * as those go across it more than along it: a run that still turns there ends in it. And they have to get over from up to
	 * [CROSS_SPARE] further back too: the camera turns on until they are read, and a body that is short by a hair hangs in front of
	 * the next floor and falls. Over the gap already nothing else holds it.
	 */
	private fun rest(
		steer: WalkFollower.Steer, body: Body, yaw: Float?, creeps: Boolean = false, held: Boolean = creeps, later: Boolean = false,
	): WalkEdges.Rest {
		if (yaw == null || creeps || !steer.crosses) return rest(steer, body, yaw, creeps, held, later, 1)
		val spare = if (WalkEdges.supported(cells, body.x, body.y, body.z)) (body.physics.runSpeed - SLOW_RUN).coerceIn(0.0, CROSS_SPARE) else 0.0
		for (ticks in 1..CROSS_TICKS) {
			if (!holds(rest(steer, body, yaw, false, held, later, ticks, spare))) continue
			val over = rest(steer, body, yaw, false, held, later, ticks)
			if (over == WalkEdges.Rest.HARMS || holds(over) && (straight || ticks <= 2)) return over
		}
		val ending = rest(steer, body, yaw, false, held, later, 1)
		return if (holds(ending)) WalkEdges.Rest.FALLS else ending
	}

	/**
	 * The same with [ticks] more of these keys, for a body [back] blocks further away from the gap. Off a planned drop also with
	 * the keys that steer its fall, but no key in the air that only such ones make good again. A run that would carry it over the
	 * drop onto ground behind it counts as one that ends beside the way.
	 */
	private fun rest(
		steer: WalkFollower.Steer, body: Body, yaw: Float?, creeps: Boolean, held: Boolean, later: Boolean, ticks: Int, back: Double = 0.0,
	): WalkEdges.Rest {
		val from = if (body.onGround) body.y else body.y + body.fallen
		steered = false
		// Up in a jump is none of it.
		val watch = if (yaw != null && !jump && body.vy <= 0.0) graze else null
		move(steer, body, yaw, creeps, held, later, ticks, back)
		val free = WalkEdges.slide(cells, ahead, from, steer.way, grazes = watch)
		if (!drops || (yaw != null && !body.onGround)) return free
		if (holds(free)) return if (free == WalkEdges.Rest.STAYS && body.onGround && steer.way?.overruns(ahead, body) == true) WalkEdges.Rest.FALLS else free
		move(steer, body, yaw, creeps, held, later, ticks, back)
		// Off the edge only with some of the way the keys could still take the body to spare.
		steered = holds(WalkEdges.slide(cells, ahead, from, steer.way, landing, yaw ?: body.yaw, watch)) &&
			(!body.onGround || hypot(ahead.x - landing[0], ahead.z - landing[2]) < STEERED_NEAR)
		return if (steered) WalkEdges.Rest.LANDS else free
	}

	/**
	 * A warp that puts the feet down at ([x], [y], [z]) in the next tick leaves them on the ground along [way]: the keys set last
	 * push once more there, from rest, before the walk steers, and with a floor only a little below nothing brakes that push
	 * until they are down on it. [sneaks]: with the sneak key.
	 */
	fun landsOn(x: Double, y: Double, z: Double, way: WalkFollower, body: Body, sneaks: Boolean): Boolean {
		fun stays(yaw: Float): Boolean {
			ahead.place(body)
			ahead.place(x, y, z)
			ahead.vx = 0.0
			ahead.vy = 0.0
			ahead.vz = 0.0
			ahead.onGround = true
			ahead.fallen = 0.0
			ahead.friction = WalkFollower.NORMAL_FRICTION
			ahead.holds = false
			push(body, yaw, creeps = sneaks, held = sneaks, jumps = jump)
			return holds(WalkEdges.slide(cells, ahead, y, way))
		}
		// The camera may turn a good way in a tick.
		return stays(body.yaw) && stays(TravelKeys.keyYaw(body.yaw, body.yawSpeed, body.targetYaw))
	}

	/** [ahead] is the body after [ticks] more of the keys read at [yaw] as in [rest], or as it is now (null). */
	private fun move(steer: WalkFollower.Steer, body: Body, yaw: Float?, creeps: Boolean, held: Boolean, later: Boolean, ticks: Int, back: Double) {
		ahead.place(body)
		if (back > 0.0) ahead.place(body.x - steer.crossX * back, body.y, body.z - steer.crossZ * back)
		if (later) ahead.tick(0.0, 0.0)
		if (yaw != null) {
			touchesHarm = false
			// Not at a planned drop: where only a full step leads into it the feet would stay crouched at its edge, and a slow one is made up for in the air.
			push(body, yaw, creeps || lastSneak && !drops, held, jump)
			blocked = ahead.collided
			nextX = ahead.x
			nextZ = ahead.z
			grazes = !jump && body.vy <= 0.0 && ahead.y > body.y + WalkEdges.RISE && steer.way?.above(ahead.y, ahead.gone) == true
			repeat(ticks - 1) { push(body, yaw, creeps || body.sneaks, held = false, jumps = false) }
			straight = ahead.vx * steer.crossX + ahead.vz * steer.crossZ >= abs(ahead.vx * steer.crossZ) + abs(ahead.vz * steer.crossX)
		}
		ahead.sprinting = false
	}

	/** One tick of [ahead] with the keys read at [yaw]. */
	private fun push(body: Body, yaw: Float, creeps: Boolean, held: Boolean, jumps: Boolean) {
		val input = TravelKeys.keyPush(yaw, forward, left, TravelKeys.keyInputScale(forward, left, creeps, body.sneakSpeed))
		// Vanilla keeps sprinting as long as the forward key is down and nothing is in the way.
		ahead.sprinting = !creeps && forward > 0 && !ahead.stopsSprint && (sprint || body.sprinting)
		ahead.tick(input[0], input[1], jumps, yaw, held)
	}

	companion object {
		const val SPRINT_FACTOR = 1.3
		private const val MIN_DISTANCE = 0.05
		private const val ICE_LEAD_TICKS = 3.0
		/** Slower than this the feet stand or creep: a step too risky from here is taken sneaking. */
		private const val CREEP_SPEED = 0.15
		/** Slower than this (blocks per tick, the motion kept for the next one) the feet stand. */
		private const val STANDS = 0.05
		/** [startAngle] and [sprintAngle]: their middle and how far around it they are drawn (degrees). */
		private const val START_ANGLE = 35.0
		private const val START_SPREAD = 7.0
		private const val SPRINT_ANGLE = 18.0
		private const val SPRINT_SPREAD = 4.0
		/** A run into a bend lets go when the way 2.5 blocks on is this far off the view (degrees), and until it is only that far. */
		private const val HAIRPIN = 55.0
		private const val COMES_ROUND = 40.0
		/** A slide that ends this much (blocks) short of its length runs into something. */
		private const val HITS = 0.1
		/** A sprint jump goes where the camera looks: the way may lie so many degrees off that. */
		private const val JUMP_ASIDE = 12.0
		/** A camera with less than this left to turn (degrees) holds nothing up. */
		private const val TURN_LEFT = 20.0
		/** A way further off the camera than this (degrees) takes the side or back keys alone. */
		const val BESIDE = 67.5
		/** The same for a view on a warp's target: it stays there, so the feet would go on like that until the click. */
		const val AIMS_BESIDE = 45.0
		/**
		 * Keys that lead less than this (degrees) past the way stay down; the nearest of the eight is never more than 22.5 off.
		 * At 30 the slow feet of Speed 100 drift into the edges beside a narrow way.
		 */
		private const val KEEP_ANGLE = 26.0f
		/** The other directions of the keys (degrees) where one steps up beside the way: only the first two there, around harm all of them. */
		private val ASIDE = floatArrayOf(45.0f, -45.0f, 90.0f, -90.0f, 0.0f)
		/** Keys that step up beside the way count as so much further off (blocks): only where all others touch harm. */
		private const val UP_BESIDE = 100.0
		/** Feet less than this above the ground stand on it. */
		private const val HOVER = 0.1
		/** Feet slower than this step down onto the end of the way ([settles]). */
		private const val SETTLE_SPEED = 0.3
		/** A step down there leaves the ground within this many ticks: slower the feet only slide towards the edge. */
		private const val OVER_TICKS = 3
		private val SETTLES = floatArrayOf(0.0f, 45.0f, -45.0f, 90.0f, -90.0f, 135.0f, -135.0f, 180.0f)
		private val CREEPS = floatArrayOf(0.0f, 45.0f, -45.0f, 90.0f, -90.0f)
		/** A sneaking step that gets less far than this towards the target (blocks) pushes against something or goes away from it. */
		private const val CREEP_GAIN = 0.005
		/** So long a push aside out of harm counts as the last one. */
		private const val ASIDE_TICKS = 6
		private const val TO_AND_FRO = 3
		/** The camera gets this long (ticks) to turn a full step out of harm before the feet creep, and the server to take a step height away. */
		private const val HELD_TICKS = 6
		/** Keys that take a falling body this much deeper (blocks) than none miss the ground it is to land on. */
		private const val PAST_LEDGE = 2.5
		/** So long (ticks) keys may have to stay down for a gap: a start from standing right before it included. */
		private const val CROSS_TICKS = 6
		/** And so many blocks more than the gap they have to be good for, as far as a run is faster than one at Speed 100 (blocks per tick): that has nothing to spare. */
		private const val CROSS_SPARE = 0.05
		private const val SLOW_RUN = 0.28
		/** Steered falls are started only when they end this close (blocks) to their landing. */
		private const val STEERED_NEAR = 1.0
	}
}

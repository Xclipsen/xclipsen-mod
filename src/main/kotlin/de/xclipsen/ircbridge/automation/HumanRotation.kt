package de.xclipsen.ircbridge.automation

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Camera rotation applied once per frame, with continuous speed. One base rotation (yaw/pitch) and its angular velocity
 * are driven towards the target by a smooth third-order pursuit: a lead point eases towards the goal and a critically
 * damped spring pulls the camera after the lead, under a speed and an acceleration cap. A new target only moves where
 * the pursuit heads; the camera keeps its speed, so a retarget mid-turn, per-tick target updates or a switch between
 * aims never restart a turn from rest or jump in speed, and every turn starts and ends softly (bell-shaped speed).
 *
 * Every larger move draws its own stiffness, pitch lag, a slight perpendicular arc and, on large turns, now and then an
 * over- or undershoot (boxed aims more often from 20° on: they stay inside their box, so they cost no time). A session
 * tempo ([tempo]) speeds every move up or slows it down by a few percent, wandering over the minutes. Arc and miss are offsets of the pursued goal that are dropped part way, so the spring curves and
 * corrects through them without a stop. Yaw stays continuous (the target is unwrapped relative to the current yaw) so
 * the sent rotation never jumps by 360°; it is never folded back, so yaw may leave [-180, 180] (like vanilla mouse
 * turning; every consumer wraps it where needed).
 *
 * Precise aims (`slack == 0`, etherwarp/AOTV clicks) end with a short minimum-jerk settle that starts at the current
 * speed and acceleration and lands exactly on the target; only then do they count as settled ([isSettledPrecise] is
 * the gate for every teleport click). Loose aims (`slack > 0`: walking, watching the shulker, looking around) keep a
 * slow drift with occasional micro-saccades within `slack` degrees around the target; a changed slack only eases the
 * drift amplitude, and loose aims never qualify for a click.
 *
 * A loose aim may carry an [AimBox]: angular bounds the camera never leaves once it got inside (the face of a block being
 * dug, which the crosshair must not leave). Goal, over-/undershoot and drift are kept inside it, and the camera is clamped
 * to it as a last resort.
 *
 * A point that slides (over a block's face, or past a moving eye) is a [glide]: every tick moves only the goal, and the
 * goal may lie ahead of the box, because the camera follows a moving goal [lagSeconds] behind.
 *
 * [speedFactor] runs every move faster or slower as a whole (the Hideonleaf macro's Look Speed); 1 is the motion above.
 */
internal object HumanRotation {
	/** Drift around the walk direction; the walk turn limit is 30° and more. */
	const val WALK_SLACK = 1.5f
	/**
	 * Drift around the shulker during the fight between bullets: roughly on it, far inside the 60° deflect cone. Small,
	 * so its micro-saccades (20–50 % of the slack) stay below a degree and never read as looking away.
	 */
	const val FIGHT_SLACK = 2.0f
	/** Drift while the fight look follows an incoming bullet: tighter than [FIGHT_SLACK], but never dead-still. */
	const val FIGHT_WATCH_SLACK = 0.5f
	/** Drift while looking around at a scouting vantage. */
	const val LOOK_SLACK = 1.2f
	/** Drift while idling between hops (planning, waiting for mana): the camera never rests dead-still. */
	const val IDLE_SLACK = 0.8f

	/**
	 * Absolute yaw/pitch bounds (degrees) of a loose aim: once the camera got inside, it stays inside (the part of a block
	 * face the crosshair may wander over while the block is dug). Yaw bounds are taken relative to the aim's yaw, so they
	 * may use any wrap; a box spans less than 180°.
	 */
	class AimBox(val yawMin: Float, val yawMax: Float, val pitchMin: Float, val pitchMax: Float)

	private const val MS = 1_000_000L
	private const val YAW = 0
	private const val PITCH = 1
	/** Speed cap (degrees/second): about the peak of a quick human flick. */
	private const val MAX_SPEED = 900.0
	/** Acceleration cap (degrees/second²). */
	private const val MAX_ACCEL = 16_000.0
	/** Frames are integrated in steps of at most this (seconds), so the motion does not depend on the frame rate. */
	private const val STEP_SECONDS = 0.002
	/**
	 * Longest frame integrated: down to 4 fps the camera turns in real time (the fixed [STEP_SECONDS] keeps the motion
	 * the same), only a real stall (loading, a GC pause) is cut short so it does not fling the camera.
	 */
	private const val MAX_FRAME_SECONDS = 0.25
	/** A client tick (ns): when no frame stepped the rotation for this long, [onTick] steps it (frames slower than ticks). */
	private const val TICK_NS = 50L * MS
	/**
	 * Stiffness (1/s) of a move of D degrees: sqrt(STIFFNESS_BUDGET / D) within [MIN_STIFFNESS]..[MAX_STIFFNESS]. Peak
	 * acceleration (about 0.23·D·ω²) then stays near the cap and peak speed (about 0.27·D·ω) below it: a 90° turn takes
	 * about 0.35 s, 20° about 0.18 s, 5° about 0.12 s including the settle.
	 */
	private const val STIFFNESS_BUDGET = 70_000.0
	private const val MIN_STIFFNESS = 16.0
	private const val MAX_STIFFNESS = 60.0
	/** Stiffness times duration for a move given a duration (the pursuit is then within the settle window). */
	private const val STIFFNESS_TIMES_SECONDS = 7.0
	private const val MAX_DURATION_STIFFNESS = 260.0
	/** With a given duration, the settle takes at most this share of its longest duration (a 25..40 ms correction stays within a tick or two). */
	private const val DURATION_SETTLE_SHARE = 0.4
	/** A target farther than this (degrees) from the previous one is a new move (fresh profile); a closer one only moves the goal. */
	private const val NEW_MOVE_ANGLE = 6.0
	/** A precise aim hands over to the exact settle this close (degrees) to the target and below [SETTLE_ENTRY_SPEED] (deg/s). */
	private const val SETTLE_ANGLE = 1.2
	private const val SETTLE_ENTRY_SPEED = 160.0
	private const val SETTLE_MIN_SECONDS = 0.045
	private const val SETTLE_MAX_SECONDS = 0.12
	/** A settle moved onto a shifted target ends no sooner than this (seconds). */
	private const val RESETTLE_MIN_SECONDS = 0.03
	/** Slower (deg/s) and closer (degrees) than this, the pursuit rests on its target: any new target starts a new move. */
	private const val RESTING_SPEED = 5.0
	private const val RESTING_ANGLE = 0.5
	/** Closer and slower than this, a precise aim is on target at once. */
	private const val SNAP_ANGLE = 0.002
	private const val SNAP_SPEED = 0.5
	/** A loose aim counts as settled this close (degrees) and slow (deg/s). */
	private const val LOOSE_SETTLED_ANGLE = 1.0
	private const val LOOSE_SETTLED_SPEED = 25.0
	/** Default over-/undershoot: only big turns, now and then. */
	private const val DEFAULT_MISS_MIN_ANGLE = 60.0
	private const val DEFAULT_MISS_CHANCE = 0.15
	/** `overshoot = true`: turns of a few degrees already miss, often. */
	private const val FORCED_MISS_MIN_ANGLE = 8.0
	private const val FORCED_MISS_CHANCE = 0.55
	/** Boxed aims (a block face): the miss stays inside the box, so medium turns already miss, now and then. */
	private const val BOXED_MISS_MIN_ANGLE = 20.0
	private const val BOXED_MISS_CHANCE = 0.3
	/** The session tempo: two slow waves (periods in seconds) with these amplitudes, about ±8 % together. */
	private const val TEMPO_SLOW_AMPLITUDE = 0.05
	private const val TEMPO_SLOW_MIN_PERIOD = 240.0
	private const val TEMPO_SLOW_MAX_PERIOD = 540.0
	private const val TEMPO_FAST_AMPLITUDE = 0.03
	private const val TEMPO_FAST_MIN_PERIOD = 50.0
	private const val TEMPO_FAST_MAX_PERIOD = 150.0
	/** Arc and miss offsets are dropped after this long even when the camera never got near them. */
	private const val OFFSET_MAX_NS = 900L * MS
	/** Tolerance (degrees) of the box checks against float rounding of the camera rotation. */
	private const val BOX_EPSILON = 1.0E-4
	/** A box that moved on by at most this (degrees) takes a camera that was inside along; farther, the camera has left it. */
	private const val BOX_CARRY = 2.5
	/** Time constant (seconds) of the drift amplitude following a changed slack. */
	private const val DRIFT_SCALE_SECONDS = 0.25
	/** Bounds of [speedFactor] (the Hideonleaf macro passes 0.5..1.5; far beyond, the fixed integration step gets coarse). */
	private const val MIN_SPEED_FACTOR = 0.25
	private const val MAX_SPEED_FACTOR = 2.0

	/**
	 * Factor on the turn speed of every move: the pursuit runs this much faster (its stiffness, speed and acceleration
	 * caps and its settle times scale together, a pure change of the time scale), while the settle still lands exactly on
	 * the target (the angle thresholds stay) and the idle drift keeps its own pace. 1 is the normal speed and changes
	 * nothing. The Hideonleaf macro sets its Look Speed here while it runs and resets it to 1 when it stops, so the
	 * etherwarp waypoint assist (which never runs at the same time) always turns at 1. A change applies to the running
	 * move as well (its stiffness and settle cap, fixed when it started, are rescaled); setting the current value again
	 * changes nothing.
	 */
	var speedFactor = 1.0
		set(value) {
			val next = if (value.isFinite()) value.coerceIn(MIN_SPEED_FACTOR, MAX_SPEED_FACTOR) else 1.0
			if (next == field) return
			stiffness *= next / field
			settleCapSeconds *= field / next
			field = next
		}

	private val random = java.util.Random()
	/** Periods (seconds) and phases of the session tempo's two waves ([tempo]). */
	private val tempoPeriods = DoubleArray(2)
	private val tempoPhases = DoubleArray(2)

	init {
		drawTempo()
	}
	private var active = false
	/** Longest settle (seconds) of the current move: shorter when the caller gave a duration. */
	private var settleCapSeconds = SETTLE_MAX_SECONDS
	private var slack = 0.0f

	var targetYaw = 0.0f
		private set
	var targetPitch = 0.0f
		private set

	// The base rotation (without drift), its speed (deg/s) and acceleration (deg/s²), and the lead point of the pursuit.
	private val position = DoubleArray(2)
	private val velocity = DoubleArray(2)
	private val acceleration = DoubleArray(2)
	private val lead = DoubleArray(2)
	// Goal offsets of the running move: a perpendicular arc and an over-/undershoot along it.
	private val arc = DoubleArray(2)
	private val miss = DoubleArray(2)
	private var arcClearAngle = 0.0
	private var missClearAngle = 0.0
	private var moveStartNs = 0L
	private var stiffness = 30.0
	private var pitchFactor = 1.0

	// Precise aims: the exact settle (quintic per axis from the current state to the target at rest).
	private var settling = false
	private var settled = false
	private var settleStartNs = 0L
	private var settleSeconds = 0.0
	private val settleCoefficients = DoubleArray(12)

	// Frame clock and the camera rotation last written (or seen), to notice rotations made by anything else.
	private var lastFrameNs = 0L
	private var cameraYaw = 0.0f
	private var cameraPitch = 0.0f
	/** The camera rotation of the last [step]. */
	internal var outYaw = 0.0f
		private set
	internal var outPitch = 0.0f
		private set

	// Loose aims: the drift, as a unit offset (slack 1) times [driftScale], which eases towards the slack.
	private var driftScale = 0.0
	private var driftYaw = 0.0f
	private var driftPitch = 0.0f
	private var driftFromYaw = 0.0f
	private var driftFromPitch = 0.0f
	private var driftToYaw = 0.0f
	private var driftToPitch = 0.0f
	private var driftStartNs = 0L
	private var driftMoveNs = 1L
	private var driftHoldNs = 0L

	// The box of a loose aim ([AimBox]), unwrapped like the target, and whether the camera has been inside it.
	private var boxed = false
	private var boxEntered = false
	/** The goal of a [glide] may lie outside its box; only the camera is kept inside. */
	private var freeGoal = false
	private var boxYawMin = 0.0
	private var boxYawMax = 0.0
	private var boxPitchMin = 0.0
	private var boxPitchMax = 0.0
	/** Frames the camera had to be clamped back into the box (diagnostics; the goal and drift normally keep it inside). */
	internal var boxClamps = 0
		private set

	val isActive: Boolean
		get() = active

	/**
	 * Aims at the absolute [yaw]/[pitch]. A target close to the current one only moves the goal of the running pursuit;
	 * a farther one is a new move with its own profile. Either way the camera keeps its current speed. [track] (a moving
	 * aim) never misses and arcs less; [slack] > 0 makes the aim loose (see the class doc); [pace] scales the duration
	 * (> 1 is slower). [durationMs] replaces the angle-based stiffness by one that reaches the target in a random time
	 * of that range (larger turns lean towards its upper end; the caps still apply); [overshoot] null keeps the default
	 * miss on large turns, false disables it, true lets turns of a few degrees miss and correct often. [snappy] is a
	 * little stiffer (a deliberate flick). [box] bounds a loose aim ([AimBox]; ignored by precise ones); [fresh] makes
	 * even a small change of the target a move of its own (the next block after a slow lean on the last one).
	 */
	fun setTarget(
		player: LocalPlayer,
		yaw: Float,
		pitch: Float,
		track: Boolean = false,
		slack: Float = 0.0f,
		pace: Float = 1.0f,
		durationMs: IntRange? = null,
		overshoot: Boolean? = null,
		snappy: Boolean = false,
		box: AimBox? = null,
		fresh: Boolean = false,
	) {
		aim(player.yRot, player.xRot, yaw, pitch, System.nanoTime(), track, slack, pace, durationMs, overshoot, snappy, box, fresh)
	}

	/** [setTarget] for a camera at [currentYaw]/[currentPitch] at [now] (nanoseconds). */
	internal fun aim(
		currentYaw: Float,
		currentPitch: Float,
		yaw: Float,
		pitch: Float,
		now: Long,
		track: Boolean = false,
		slack: Float = 0.0f,
		pace: Float = 1.0f,
		durationMs: IntRange? = null,
		overshoot: Boolean? = null,
		snappy: Boolean = false,
		box: AimBox? = null,
		fresh: Boolean = false,
	) {
		val wasActive = active
		sync(currentYaw, currentPitch, now)
		setSlack(slack, now)
		freeGoal = false
		var unwrappedYaw = (position[YAW] + wrapDegrees(yaw - position[YAW])).toFloat()
		var clampedPitch = pitch.coerceIn(-90.0f, 90.0f)
		if (setBox(if (slack > 0.0f) box else null, yaw, unwrappedYaw)) {
			unwrappedYaw = unwrappedYaw.toDouble().coerceIn(boxYawMin, boxYawMax).toFloat()
			clampedPitch = clampedPitch.toDouble().coerceIn(boxPitchMin, boxPitchMax).toFloat()
		}
		val change = if (wasActive) hypot(wrapDegrees((unwrappedYaw - targetYaw).toDouble()), (clampedPitch - targetPitch).toDouble()) else Double.MAX_VALUE
		if (change < 0.001 && durationMs == null) return
		// Resting on the old target (settled, or converged and slow): even a small change is a move of its own.
		val resting = settled || (!settling && speed < RESTING_SPEED * speedFactor && distanceToTarget() < RESTING_ANGLE)
		targetYaw = unwrappedYaw
		targetPitch = clampedPitch
		settled = false
		val distance = distanceToTarget()
		if (resting || fresh || change > NEW_MOVE_ANGLE || durationMs != null) startMove(distance, track, pace, durationMs, overshoot, snappy, now)
		if (settling) {
			if (slack == 0.0f && distance <= SETTLE_ANGLE) resettle(now) else leaveSettle()
		}
	}

	/** How far (seconds) the camera trails a goal that moves steadily, with the running move's stiffness. */
	val lagSeconds: Double
		get() = 3.0 / stiffness

	/**
	 * One tick of a point that slides: only the goal of the running loose aim moves, never a new move, so the camera follows
	 * without a jump in speed. The goal is [yaw]/[pitch], kept inside [box] (from the eye now), plus [aheadYaw]/[aheadPitch]:
	 * the turn the point still makes for a moving eye until the camera gets there ([lagSeconds]). Without a running aim it
	 * is an ordinary [setTarget].
	 */
	fun glide(player: LocalPlayer, yaw: Float, pitch: Float, aheadYaw: Float, aheadPitch: Float, slack: Float, box: AimBox?) =
		glide(player.yRot, player.xRot, yaw, pitch, aheadYaw, aheadPitch, slack, box, System.nanoTime())

	/** [glide] for a camera at [currentYaw]/[currentPitch] at [now] (nanoseconds). */
	internal fun glide(
		currentYaw: Float,
		currentPitch: Float,
		yaw: Float,
		pitch: Float,
		aheadYaw: Float,
		aheadPitch: Float,
		slack: Float,
		box: AimBox?,
		now: Long,
	) {
		if (!active) return aim(currentYaw, currentPitch, yaw, pitch, now, slack = slack, overshoot = false, box = box)
		sync(currentYaw, currentPitch, now)
		setSlack(slack, now)
		var goalYaw = position[YAW] + wrapDegrees(yaw - position[YAW])
		var goalPitch = pitch.toDouble()
		if (setBox(box, yaw, goalYaw.toFloat(), carry = true)) {
			goalYaw = goalYaw.coerceIn(boxYawMin, boxYawMax)
			goalPitch = goalPitch.coerceIn(boxPitchMin, boxPitchMax)
		}
		freeGoal = true
		targetYaw = (goalYaw + aheadYaw).toFloat()
		targetPitch = (goalPitch + aheadPitch).toFloat().coerceIn(-90.0f, 90.0f)
	}

	/**
	 * Takes [box] for an aim at [yaw] (unwrapped to [unwrappedYaw]), or drops the box when null; true when a box is set.
	 * The camera counts as entered when it is inside the new box now; with [carry] (the same face from a moved eye) also when
	 * it was inside the old one and lies at most [BOX_CARRY] beside the new.
	 */
	private fun setBox(box: AimBox?, yaw: Float, unwrappedYaw: Float, carry: Boolean = false): Boolean {
		if (box == null) {
			boxed = false
			boxEntered = false
			return false
		}
		boxYawMin = unwrappedYaw + wrapDegrees((box.yawMin - yaw).toDouble())
		boxYawMax = unwrappedYaw + wrapDegrees((box.yawMax - yaw).toDouble())
		boxPitchMin = box.pitchMin.toDouble().coerceIn(-90.0, 90.0)
		boxPitchMax = box.pitchMax.toDouble().coerceIn(-90.0, 90.0)
		if (boxYawMax < boxYawMin || boxPitchMax < boxPitchMin) {
			// A box turned inside out: nothing but its middle.
			boxYawMin = (boxYawMin + boxYawMax) / 2.0
			boxYawMax = boxYawMin
			boxPitchMin = (boxPitchMin + boxPitchMax) / 2.0
			boxPitchMax = boxPitchMin
		}
		boxed = true
		boxEntered = inBox(cameraYaw.toDouble(), cameraPitch.toDouble(), if (carry && boxEntered) BOX_CARRY else BOX_EPSILON)
		// The drift heads somewhere new from where it is: its next point is drawn inside this box.
		if (driftScale > 0.0 && !carry) driftStartNs = Long.MIN_VALUE / 4
		return true
	}

	private fun inBox(yaw: Double, pitch: Double, margin: Double = BOX_EPSILON): Boolean =
		yaw >= boxYawMin - margin && yaw <= boxYawMax + margin && pitch >= boxPitchMin - margin && pitch <= boxPitchMax + margin

	/** A new move from the current state: fresh stiffness, pitch lag, arc and miss. */
	private fun startMove(distance: Double, track: Boolean, pace: Float, durationMs: IntRange?, overshoot: Boolean?, snappy: Boolean, now: Long) {
		val baseStiffness = if (durationMs != null) {
			val lean = (distance / 120.0).coerceAtMost(1.0) * 0.55 + random.nextDouble() * 0.45
			val seconds = (durationMs.first + (durationMs.last - durationMs.first) * lean) / 1000.0
			(STIFFNESS_TIMES_SECONDS / seconds.coerceAtLeast(0.01)).coerceAtMost(MAX_DURATION_STIFFNESS)
		} else {
			stiffnessFor(distance) *
				(0.85 + random.nextDouble() * 0.3) * (if (track) 1.1 else 1.0)
		}
		stiffness = (baseStiffness * (if (snappy) 1.2 else 1.0) / pace.coerceAtLeast(0.1f)).coerceIn(4.0, MAX_DURATION_STIFFNESS) * speedFactor * tempo(now)
		settleCapSeconds = (if (durationMs != null) (durationMs.last / 1000.0 * DURATION_SETTLE_SHARE).coerceIn(0.015, SETTLE_MAX_SECONDS) else SETTLE_MAX_SECONDS) / speedFactor
		pitchFactor = if (track) 0.92 + random.nextDouble() * 0.16 else 0.8 + random.nextDouble() * 0.35
		moveStartNs = now
		val dy = targetYaw - position[YAW]
		val dp = targetPitch - position[PITCH]
		// A slight arc perpendicular to the move, dropped about halfway.
		if (distance > 6.0) {
			val amplitude = (distance * (0.03 + random.nextDouble() * 0.06)).coerceAtMost(5.0) *
				(if (random.nextBoolean()) 1.0 else -1.0) * (if (track) 0.4 else 1.0)
			arc[YAW] = -dp / distance * amplitude
			arc[PITCH] = dy / distance * amplitude
			arcClearAngle = distance * (0.45 + random.nextDouble() * 0.15)
		} else {
			arc[YAW] = 0.0
			arc[PITCH] = 0.0
		}
		// Now and then a big turn over- or undershoots by a few degrees; the spring corrects through it.
		val missMin = if (overshoot == true) FORCED_MISS_MIN_ANGLE else if (boxed) BOXED_MISS_MIN_ANGLE else DEFAULT_MISS_MIN_ANGLE
		val missChance = if (overshoot == true) FORCED_MISS_CHANCE else if (boxed) BOXED_MISS_CHANCE else DEFAULT_MISS_CHANCE
		var missAmount = 0.0
		if (!track && overshoot != false && distance > missMin && random.nextDouble() < missChance) {
			missAmount = if (random.nextDouble() < 0.6) 1.0 + random.nextDouble() * 2.5 else -(0.8 + random.nextDouble() * 1.7)
			missClearAngle = (abs(missAmount) * 0.4).coerceAtLeast(0.35)
		}
		miss[YAW] = if (distance > 0.0) dy / distance * missAmount else 0.0
		miss[PITCH] = if (distance > 0.0) dp / distance * missAmount else 0.0
		if (boxed) {
			// A boxed aim over- or undershoots only within its box (into the face, never past its edge).
			miss[YAW] = (targetYaw + miss[YAW]).coerceIn(boxYawMin, boxYawMax) - targetYaw
			miss[PITCH] = (targetPitch + miss[PITCH]).coerceIn(boxPitchMin, boxPitchMax) - targetPitch
		}
		val text = {
			"ROT ${AutomationDebug.d2(distance)}deg w=${AutomationDebug.d2(stiffness)} pitch=${AutomationDebug.d2(pitchFactor)} " +
				"arc=${AutomationDebug.d2(hypot(arc[YAW], arc[PITCH]))} miss=${AutomationDebug.d2(missAmount)} " +
				"speed=${AutomationDebug.d2(speed)} slack=${AutomationDebug.a1(slack)}${if (track) " track" else ""}"
		}
		if (track) AutomationDebug.throttled("rotTrack", 20) { text() } else AutomationDebug.log { text() }
	}

	fun clear() {
		active = false
		settling = false
		settled = false
		boxed = false
		boxEntered = false
	}

	/**
	 * Keeps the camera on an aim that shifts a little every tick (the fight look on the shulker while the player walks
	 * or sneaks, or an incoming bullet). The same continuous pursuit as [setTarget] with `track`: small shifts only move
	 * its goal, so the camera speed never restarts.
	 */
	fun follow(player: LocalPlayer, yaw: Float, pitch: Float, slack: Float = 0.0f, box: AimBox? = null) {
		setTarget(player, yaw, pitch, track = true, slack = slack, box = box)
	}

	/** About the ticks a precise aim [degrees] away takes from rest at [pace] until it is settled. */
	fun ticksFor(degrees: Double, pace: Float): Double = settleSeconds(degrees, stiffnessFor(degrees) / pace) * 1.0E9 / TICK_NS

	/** Nanoseconds until a precise aim is expected to be settled (an estimate while the pursuit runs); 0 when settled or inactive. */
	fun remainingNanos(): Long = remainingNanos(System.nanoTime())

	internal fun remainingNanos(now: Long): Long {
		if (!active || settled) return 0L
		if (settling) return (settleStartNs + (settleSeconds * 1.0E9).toLong() - now).coerceAtLeast(0L)
		val error = distanceToTarget() + hypot(miss[YAW], miss[PITCH])
		return (settleSeconds(error, stiffness) * 1.0E9).toLong()
	}

	private fun stiffnessFor(distance: Double): Double = sqrt(STIFFNESS_BUDGET / distance.coerceAtLeast(1.0)).coerceIn(MIN_STIFFNESS, MAX_STIFFNESS)

	private fun settleSeconds(error: Double, stiffness: Double): Double = (1.8 + 1.45 * ln(1.0 + error / SETTLE_ANGLE)) / stiffness + 0.07 / speedFactor

	/**
	 * Moves the target of a running precise aim to [yaw]/[pitch] (a moving aim followed while the camera turns), keeping
	 * the move's profile. False when no precise aim is running any more (settled or none).
	 */
	fun retarget(yaw: Float, pitch: Float): Boolean {
		if (!active || slack != 0.0f || settled) return false
		val now = System.nanoTime()
		targetYaw += wrapDegrees((yaw - targetYaw).toDouble()).toFloat()
		targetPitch = pitch.coerceIn(-90.0f, 90.0f)
		if (settling) {
			if (distanceToTarget() <= SETTLE_ANGLE) resettle(now) else leaveSettle()
		}
		return true
	}

	/** A precise aim on the current camera rotation that is settled right away (no move). */
	fun hold(player: LocalPlayer) {
		val now = System.nanoTime()
		sync(player.yRot, player.xRot, now)
		setSlack(0.0f, now)
		targetYaw = player.yRot
		targetPitch = player.xRot
		for (axis in 0..1) {
			velocity[axis] = 0.0
			acceleration[axis] = 0.0
			arc[axis] = 0.0
			miss[axis] = 0.0
		}
		position[YAW] = targetYaw.toDouble()
		position[PITCH] = targetPitch.toDouble()
		lead[YAW] = position[YAW]
		lead[PITCH] = position[PITCH]
		settling = false
		settled = true
		boxed = false
		boxEntered = false
	}

	/**
	 * Turns a precise (or no) aim into a loose one around the same target, so an idling camera keeps a small drift
	 * instead of resting dead-still. A running move goes on as it is (only its drift fades in); a running loose aim is
	 * kept. The next precise [setTarget] starts from wherever the drift has taken the camera.
	 */
	fun loosen(player: LocalPlayer, slack: Float) {
		if (active && this.slack > 0.0f) return
		if (!active) {
			setTarget(player, player.yRot, player.xRot, slack = slack)
			return
		}
		setSlack(slack, System.nanoTime())
	}

	/** True when the aim has arrived: a precise aim exactly on its target after the settle, a loose one close and slow. */
	fun isSettled(player: LocalPlayer): Boolean = settledOn(player.yRot, player.xRot)

	internal fun settledOn(yaw: Float, pitch: Float): Boolean {
		if (!active) return false
		if (slack == 0.0f) return settled && yaw == targetYaw && pitch == targetPitch
		return distanceToTarget() < LOOSE_SETTLED_ANGLE && speed < LOOSE_SETTLED_SPEED * speedFactor
	}

	/** The last sent rotation ([onRotationSent]); NaN, equal to no camera, until the first one. */
	@Volatile
	private var sentYaw = Float.NaN
	@Volatile
	private var sentPitch = Float.NaN

	/**
	 * Gate for teleport clicks: a precise aim whose settle is over, whose camera sits exactly on the target and whose
	 * rotation the server already has ([rotationSent]).
	 */
	fun isSettledPrecise(player: LocalPlayer): Boolean = slack == 0.0f && isSettled(player) && rotationSent(player)

	/**
	 * The last packet with a rotation carried the current camera. A click on a block (an AOTV click looking at the ground)
	 * carries no rotation, so the server aims it with the last one it got. Below 20 fps [onTick] steps the camera after
	 * this tick's movement packet, and the click then waits a tick for the next one (sim at 4 fps: an exit aim turned from
	 * pitch 50 to 34 the tick before its click, and the server cast the teleport at 50). Tracked on the send path
	 * ([onRotationSent]) rather than through [LocalPlayer]'s last sent rotation, which a teleport confirmation or a
	 * passenger's rotation leaves unchanged. Without a loaded client or with another camera entity no movement packet goes
	 * out, so there is nothing to wait for.
	 */
	fun rotationSent(player: LocalPlayer): Boolean {
		if (!player.connection.hasClientLoaded() || Minecraft.getInstance().cameraEntity !== player) return true
		// Numeric equality, as vanilla decides whether to resend (-0.0 equals 0.0).
		return sentYaw == player.yRot && sentPitch == player.xRot
	}

	/** Yaw and pitch the server has (the last sent ones) into [out]; the camera's before the first packet. */
	fun lastSent(player: LocalPlayer, out: FloatArray) {
		out[0] = if (sentYaw.isNaN()) player.yRot else sentYaw
		out[1] = if (sentPitch.isNaN()) player.xRot else sentPitch
	}

	/** Records the rotation of a sent movement or teleport confirmation packet; called from the network send path. */
	fun onRotationSent(yaw: Float, pitch: Float) {
		sentYaw = yaw
		sentPitch = pitch
	}

	/** A precise aim is active (its move may still be running). */
	val isPrecise: Boolean
		get() = active && slack == 0.0f

	/** Base target pitch (without drift) of the active aim, for holding it while only the yaw steers; NaN when inactive. */
	val baseTargetPitch: Float
		get() = if (active) targetPitch else Float.NaN

	/** Current angular speed of the base rotation (degrees/second). */
	internal val speed: Double
		get() = hypot(velocity[YAW], velocity[PITCH])

	/** Current yaw speed of the base rotation (degrees/second, positive turns right); 0 while inactive. */
	internal val yawSpeed: Double
		get() = if (active) velocity[YAW] else 0.0

	internal val isSettling: Boolean
		get() = settling

	/** Seeds the profile randomness (tests). */
	internal fun seed(value: Long) {
		random.setSeed(value)
		drawTempo()
	}

	private fun drawTempo() {
		tempoPeriods[0] = TEMPO_SLOW_MIN_PERIOD + random.nextDouble() * (TEMPO_SLOW_MAX_PERIOD - TEMPO_SLOW_MIN_PERIOD)
		tempoPeriods[1] = TEMPO_FAST_MIN_PERIOD + random.nextDouble() * (TEMPO_FAST_MAX_PERIOD - TEMPO_FAST_MIN_PERIOD)
		tempoPhases[0] = random.nextDouble() * 2.0 * PI
		tempoPhases[1] = random.nextDouble() * 2.0 * PI
	}

	/**
	 * The session tempo at [now] (nanoseconds): the factor on every move's stiffness, about 0.92..1.08 and 1 on average,
	 * nearly the same for moves seconds apart and drifting over the minutes, as a player gets quicker or more relaxed.
	 */
	internal fun tempo(now: Long): Double {
		val seconds = now / 1.0E9
		return 1.0 + TEMPO_SLOW_AMPLITUDE * sin(2.0 * PI * seconds / tempoPeriods[0] + tempoPhases[0]) +
			TEMPO_FAST_AMPLITUDE * sin(2.0 * PI * seconds / tempoPeriods[1] + tempoPhases[1])
	}

	fun onFrame(player: LocalPlayer) {
		if (!step(player.yRot, player.xRot, System.nanoTime())) return
		val deltaYaw = outYaw - player.yRot
		val deltaPitch = outPitch - player.xRot
		if (deltaYaw != 0.0f || deltaPitch != 0.0f) {
			player.setYRot(outYaw)
			player.setXRot(outPitch)
			// Like Entity.turn: shift the previous rotation too, so frame interpolation does not snap back.
			player.yRotO += deltaYaw
			player.xRotO += deltaPitch
		}
	}

	/**
	 * Per client tick, before the tick's aim checks: when frames come slower than ticks (below 20 fps), steps the
	 * rotation here as well, so [isSettledPrecise] and the clicks after it see the camera as of now and not as of the
	 * last frame. At normal frame rates a frame stepped it within the tick and this does nothing.
	 */
	fun onTick(player: LocalPlayer) {
		if (needsTickStep(System.nanoTime())) onFrame(player)
	}

	internal fun needsTickStep(now: Long): Boolean = active && now - lastFrameNs >= TICK_NS

	/** One frame at [now] for a camera at [currentYaw]/[currentPitch]: the new camera is in [outYaw]/[outPitch]; false when inactive. */
	internal fun step(currentYaw: Float, currentPitch: Float, now: Long): Boolean {
		if (!active) return false
		sync(currentYaw, currentPitch, now)
		val dt = ((now - lastFrameNs) / 1.0E9).coerceIn(0.0, MAX_FRAME_SECONDS)
		lastFrameNs = now
		if (settling) {
			evaluateSettle(now)
		} else if (!settled) {
			integrate(dt, now)
			if (slack == 0.0f && arc[YAW] == 0.0 && arc[PITCH] == 0.0 && miss[YAW] == 0.0 && miss[PITCH] == 0.0 &&
				distanceToTarget() <= SETTLE_ANGLE && speed < SETTLE_ENTRY_SPEED * speedFactor
			) {
				beginSettle(now)
				if (settling) evaluateSettle(now)
			}
		}
		var yaw = if (settled) targetYaw else position[YAW].toFloat()
		var pitch = if (settled) targetPitch else position[PITCH].toFloat()
		driftScale += (slack - driftScale) * (1.0 - exp(-dt / DRIFT_SCALE_SECONDS))
		if (slack == 0.0f) driftScale = 0.0
		if (driftScale > 0.0) {
			updateDrift(now)
			yaw += (driftYaw * driftScale).toFloat()
			pitch += (driftPitch * driftScale).toFloat()
		}
		if (boxed) {
			if (!boxEntered) {
				boxEntered = inBox(yaw.toDouble(), pitch.toDouble())
			} else if (!inBox(yaw.toDouble(), pitch.toDouble())) {
				// Last resort: goal, miss and drift keep the camera inside, but a spring may still swing out by a hair.
				yaw = yaw.toDouble().coerceIn(boxYawMin, boxYawMax).toFloat()
				pitch = pitch.toDouble().coerceIn(boxPitchMin, boxPitchMax).toFloat()
				boxClamps++
			}
		}
		outYaw = yaw
		outPitch = pitch.coerceIn(-90.0f, 90.0f)
		cameraYaw = outYaw
		cameraPitch = outPitch
		return true
	}

	/**
	 * Starts from the camera when inactive; when anything else turned the camera since the last frame (a server
	 * rotation, another feature), the base follows it and the pursuit restarts from rest there.
	 */
	private fun sync(currentYaw: Float, currentPitch: Float, now: Long) {
		if (!active) {
			active = true
			slack = 0.0f
			settling = false
			settled = false
			driftScale = 0.0
			resetDrift(now)
			for (axis in 0..1) {
				velocity[axis] = 0.0
				acceleration[axis] = 0.0
				arc[axis] = 0.0
				miss[axis] = 0.0
			}
			position[YAW] = currentYaw.toDouble()
			position[PITCH] = currentPitch.toDouble()
			lead[YAW] = position[YAW]
			lead[PITCH] = position[PITCH]
			targetYaw = currentYaw
			targetPitch = currentPitch
			cameraYaw = currentYaw
			cameraPitch = currentPitch
			lastFrameNs = now
			return
		}
		if (currentYaw == cameraYaw && currentPitch == cameraPitch) return
		// A server rotation arrives wrapped to -180..180: only the real difference counts, never a full extra turn.
		val dy = Mth.wrapDegrees(currentYaw - cameraYaw).toDouble()
		val dp = (currentPitch - cameraPitch).toDouble()
		position[YAW] += dy
		position[PITCH] = (position[PITCH] + dp).coerceIn(-90.0, 90.0)
		for (axis in 0..1) {
			lead[axis] = position[axis]
			velocity[axis] = 0.0
			acceleration[axis] = 0.0
		}
		settling = false
		settled = false
		cameraYaw = currentYaw
		cameraPitch = currentPitch
	}

	/** Switches the slack: a precise aim takes the drift into its base (no jump), a loose one lets the drift fade in. */
	private fun setSlack(slack: Float, now: Long) {
		if (slack == this.slack) return
		if (slack == 0.0f) {
			if (driftScale > 0.0) {
				val dy = driftYaw * driftScale
				val dp = driftPitch * driftScale
				position[YAW] += dy
				position[PITCH] = (position[PITCH] + dp).coerceIn(-90.0, 90.0)
				lead[YAW] += dy
				lead[PITCH] += dp
			}
			driftScale = 0.0
			resetDrift(now)
		} else {
			if (this.slack == 0.0f) resetDrift(now)
			if (settling) leaveSettle()
			settled = false
		}
		this.slack = slack
	}

	/** One frame of the pursuit ending at [now], in fixed small steps. */
	private fun integrate(dt: Double, now: Long) {
		if (dt <= 0.0) return
		val steps = ceil(dt / STEP_SECONDS).toInt().coerceAtLeast(1)
		val h = dt / steps
		val yawStiffness = stiffness
		val pitchStiffness = stiffness * pitchFactor
		val yawLead = 1.0 - exp(-yawStiffness * h)
		val pitchLead = 1.0 - exp(-pitchStiffness * h)
		// The caps scale with the speed factor like the stiffness (speed by it, acceleration by its square).
		val maxAccel = MAX_ACCEL * speedFactor * speedFactor
		val maxSpeed = MAX_SPEED * speedFactor
		var accelYaw = 0.0
		var accelPitch = 0.0
		for (index in 1..steps) {
			dropOffsets(now - ((steps - index) * h * 1.0E9).toLong())
			var goalYaw = targetYaw + arc[YAW] + miss[YAW]
			var goalPitch = (targetPitch + arc[PITCH] + miss[PITCH]).coerceIn(-90.0, 90.0)
			if (boxEntered && !freeGoal) {
				goalYaw = goalYaw.coerceIn(boxYawMin, boxYawMax)
				goalPitch = goalPitch.coerceIn(boxPitchMin, boxPitchMax)
			}
			lead[YAW] += (goalYaw - lead[YAW]) * yawLead
			lead[PITCH] += (goalPitch - lead[PITCH]) * pitchLead
			accelYaw = yawStiffness * yawStiffness * (lead[YAW] - position[YAW]) - 2.0 * yawStiffness * velocity[YAW]
			accelPitch = pitchStiffness * pitchStiffness * (lead[PITCH] - position[PITCH]) - 2.0 * pitchStiffness * velocity[PITCH]
			val accel = hypot(accelYaw, accelPitch)
			if (accel > maxAccel) {
				accelYaw *= maxAccel / accel
				accelPitch *= maxAccel / accel
			}
			velocity[YAW] += accelYaw * h
			velocity[PITCH] += accelPitch * h
			val speed = hypot(velocity[YAW], velocity[PITCH])
			if (speed > maxSpeed) {
				velocity[YAW] *= maxSpeed / speed
				velocity[PITCH] *= maxSpeed / speed
			}
			position[YAW] += velocity[YAW] * h
			position[PITCH] += velocity[PITCH] * h
			if (position[PITCH] > 90.0 || position[PITCH] < -90.0) {
				position[PITCH] = position[PITCH].coerceIn(-90.0, 90.0)
				velocity[PITCH] = 0.0
			}
		}
		acceleration[YAW] = accelYaw
		acceleration[PITCH] = accelPitch
	}

	/** Drops the arc about halfway and the miss once the camera got near it (or both after [OFFSET_MAX_NS]). */
	private fun dropOffsets(now: Long) {
		if (arc[YAW] == 0.0 && arc[PITCH] == 0.0 && miss[YAW] == 0.0 && miss[PITCH] == 0.0) return
		val expired = now - moveStartNs > (OFFSET_MAX_NS / speedFactor).toLong()
		if (arc[YAW] != 0.0 || arc[PITCH] != 0.0) {
			if (expired || distanceToTarget() <= arcClearAngle) {
				arc[YAW] = 0.0
				arc[PITCH] = 0.0
			}
		}
		if (miss[YAW] != 0.0 || miss[PITCH] != 0.0) {
			val toMiss = hypot(targetYaw + miss[YAW] - position[YAW], targetPitch + miss[PITCH] - position[PITCH])
			if (expired || toMiss <= missClearAngle) {
				miss[YAW] = 0.0
				miss[PITCH] = 0.0
			}
		}
	}

	/**
	 * Starts the exact settle of a precise aim: per axis a quintic from the current position, speed and acceleration to
	 * the target at rest (minimum jerk for these ends), over a time that fits the remaining distance and speed.
	 */
	private fun beginSettle(now: Long, fixedSeconds: Double = Double.NaN) {
		val dy = targetYaw - position[YAW]
		val dp = targetPitch - position[PITCH]
		val error = hypot(dy, dp)
		if (error < SNAP_ANGLE && speed < SNAP_SPEED * speedFactor) {
			finishSettle()
			return
		}
		// Speed towards the target: about twice the distance over it is how long a natural stop takes.
		val towards = if (error > 0.0) (velocity[YAW] * dy + velocity[PITCH] * dp) / error else 0.0
		val natural = if (towards > speedFactor) 2.0 * error / towards else SETTLE_MAX_SECONDS / speedFactor
		val seconds = if (!fixedSeconds.isNaN()) fixedSeconds else (natural * (0.9 + random.nextDouble() * 0.3)).coerceIn(minOf(SETTLE_MIN_SECONDS / speedFactor, settleCapSeconds), settleCapSeconds)
		val t2 = seconds * seconds
		val t3 = t2 * seconds
		val t4 = t3 * seconds
		val t5 = t4 * seconds
		for (axis in 0..1) {
			val p0 = position[axis]
			val v0 = velocity[axis]
			val a0 = acceleration[axis]
			val d = (if (axis == YAW) targetYaw else targetPitch) - p0
			val base = axis * 6
			settleCoefficients[base] = p0
			settleCoefficients[base + 1] = v0
			settleCoefficients[base + 2] = a0 / 2.0
			settleCoefficients[base + 3] = (20.0 * d - 12.0 * v0 * seconds - 3.0 * a0 * t2) / (2.0 * t3)
			settleCoefficients[base + 4] = (-30.0 * d + 16.0 * v0 * seconds + 3.0 * a0 * t2) / (2.0 * t4)
			settleCoefficients[base + 5] = (12.0 * d - 6.0 * v0 * seconds - a0 * t2) / (2.0 * t5)
		}
		settleStartNs = now
		settleSeconds = seconds
		settling = true
		settled = false
	}

	/**
	 * The target moved a little during the settle: a new settle from the current state onto it that keeps the old end
	 * (at least [RESETTLE_MIN_SECONDS] away), so targets shifted every tick cannot keep a precise aim from settling.
	 */
	private fun resettle(now: Long) {
		val t = (now - settleStartNs) / 1.0E9
		evaluateQuintic(t.coerceAtMost(settleSeconds))
		beginSettle(now, (settleSeconds - t).coerceAtLeast(RESETTLE_MIN_SECONDS / speedFactor))
	}

	private fun evaluateSettle(now: Long) {
		val t = (now - settleStartNs) / 1.0E9
		if (t >= settleSeconds) {
			finishSettle()
			return
		}
		evaluateQuintic(t)
	}

	/** Position, speed and acceleration of the running settle [t] seconds after its start. */
	private fun evaluateQuintic(t: Double) {
		for (axis in 0..1) {
			val c = axis * 6
			val c1 = settleCoefficients[c + 1]
			val c2 = settleCoefficients[c + 2]
			val c3 = settleCoefficients[c + 3]
			val c4 = settleCoefficients[c + 4]
			val c5 = settleCoefficients[c + 5]
			position[axis] = settleCoefficients[c] + t * (c1 + t * (c2 + t * (c3 + t * (c4 + t * c5))))
			velocity[axis] = c1 + t * (2.0 * c2 + t * (3.0 * c3 + t * (4.0 * c4 + t * 5.0 * c5)))
			acceleration[axis] = 2.0 * c2 + t * (6.0 * c3 + t * (12.0 * c4 + t * 20.0 * c5))
		}
	}

	private fun finishSettle() {
		position[YAW] = targetYaw.toDouble()
		position[PITCH] = targetPitch.toDouble()
		for (axis in 0..1) {
			lead[axis] = position[axis]
			velocity[axis] = 0.0
			acceleration[axis] = 0.0
		}
		settling = false
		settled = slack == 0.0f
	}

	/** Back from the settle to the pursuit, with the lead placed so the acceleration carries on without a jump. */
	private fun leaveSettle() {
		settling = false
		for (axis in 0..1) {
			val w = if (axis == YAW) stiffness else stiffness * pitchFactor
			lead[axis] = position[axis] + (acceleration[axis] + 2.0 * w * velocity[axis]) / (w * w)
		}
	}

	private fun distanceToTarget(): Double = hypot(targetYaw - position[YAW], targetPitch - position[PITCH])

	private fun wrapDegrees(degrees: Double): Double {
		var wrapped = degrees % 360.0
		if (wrapped >= 180.0) wrapped -= 360.0
		if (wrapped < -180.0) wrapped += 360.0
		return wrapped
	}

	private fun resetDrift(now: Long) {
		driftYaw = 0.0f
		driftPitch = 0.0f
		driftFromYaw = 0.0f
		driftFromPitch = 0.0f
		driftToYaw = 0.0f
		driftToPitch = 0.0f
		driftStartNs = now
		driftMoveNs = 1L
		driftHoldNs = (100L + random.nextInt(400)) * MS
	}

	/** Slow wander to random points within the unit slack ellipse, with pauses and occasional quick micro-saccades. */
	private fun updateDrift(now: Long) {
		if (now - driftStartNs >= driftMoveNs + driftHoldNs) {
			driftFromYaw = driftYaw
			driftFromPitch = driftPitch
			val direction = random.nextDouble() * 2.0 * PI
			if (random.nextDouble() < 0.15) {
				val jump = 0.2 + random.nextDouble() * 0.3
				driftToYaw = (driftYaw + cos(direction) * jump).toFloat().coerceIn(-1.0f, 1.0f)
				driftToPitch = (driftPitch + sin(direction) * jump * 0.7).toFloat().coerceIn(-0.7f, 0.7f)
				driftMoveNs = (60L + random.nextInt(60)) * MS
				driftHoldNs = (150L + random.nextInt(450)) * MS
			} else {
				val radius = sqrt(random.nextDouble())
				driftToYaw = (cos(direction) * radius).toFloat()
				driftToPitch = (sin(direction) * radius * 0.7).toFloat()
				driftMoveNs = (450L + random.nextInt(1050)) * MS
				driftHoldNs = (80L + random.nextInt(820)) * MS
			}
			if (boxed && !freeGoal) {
				// Wander only where the box lets it (the target lies inside it); the full slack counts, as the drift grows to it.
				val scale = maxOf(driftScale, slack.toDouble())
				if (scale > 0.0) {
					driftToYaw = driftToYaw.toDouble().coerceIn((boxYawMin - targetYaw) / scale, (boxYawMax - targetYaw) / scale).toFloat()
					driftToPitch = driftToPitch.toDouble().coerceIn((boxPitchMin - targetPitch) / scale, (boxPitchMax - targetPitch) / scale).toFloat()
				}
			}
			driftStartNs = now
		}
		val eased = 0.5 - 0.5 * cos(PI * ((now - driftStartNs).toDouble() / driftMoveNs).coerceIn(0.0, 1.0))
		driftYaw = (driftFromYaw + (driftToYaw - driftFromYaw) * eased).toFloat()
		driftPitch = (driftFromPitch + (driftToPitch - driftFromPitch) * eased).toFloat()
	}
}

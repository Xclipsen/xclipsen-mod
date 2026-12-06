package de.xclipsen.ircbridge.automation

import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Camera rotation applied once per frame. Every move draws its own profile (duration jitter, easing curve, pitch
 * leading or lagging the yaw, a slight perpendicular arc, and on large turns an occasional overshoot or undershoot
 * with a short correction), so no two turns look alike. Yaw stays continuous (the target is unwrapped relative to the
 * current yaw) so the sent rotation never jumps by 360°; it is never folded back, so yaw may leave [-180, 180] (like
 * vanilla mouse turning; every consumer wraps it where needed).
 *
 * Precise aims (`slack == 0`, etherwarp/AOTV clicks) always end exactly on the target and only then count as settled
 * ([isSettledPrecise] is the gate for every teleport click). Loose aims (`slack > 0`: walking, watching the shulker,
 * looking around) settle when the move is over and keep a slow drift with occasional micro-saccades within `slack`
 * degrees around the target; they never qualify for a click.
 *
 * Follow aims ([follow]) keep the camera on a target that shifts a little every tick: after one tracking turn a
 * critically damped pursuit with continuous speed takes over, instead of a new eased move per tick.
 */
internal object HumanRotation {
	/** Drift around the walk direction; the walk turn limit is 30° and more. */
	const val WALK_SLACK = 1.5f
	/**
	 * Drift around the shulker during the fight between bullets: roughly on it, far inside the 60° deflect cone. Small,
	 * so its micro-saccades (20–50 % of the slack) stay below a degree and never read as looking away.
	 */
	const val FIGHT_SLACK = 2.0f
	/** Drift while looking around at a scouting vantage. */
	const val LOOK_SLACK = 1.2f
	/** Drift while idling between hops (planning, waiting for mana): the camera never rests dead-still. */
	const val IDLE_SLACK = 0.8f

	private const val EASE_CUBIC = 0
	private const val EASE_QUINT = 1
	private const val EASE_SINE = 2
	private const val EASE_MIN_JERK = 3
	private const val EASE_FAST_START = 4
	private const val EASE_TRACK = 5
	private const val EASE_KINDS = 5
	private const val MS = 1_000_000L
	private const val DEFAULT_MISS_MIN_ANGLE = 30.0
	private const val DEFAULT_MISS_CHANCE = 0.35
	private const val OVERSHOOT_MIN_ANGLE = 8.0
	private const val OVERSHOOT_CHANCE = 0.55
	/** A follow target that jumps farther than this (degrees) from the followed one gets a fresh tracking turn instead. */
	private const val FOLLOW_REAIM_ANGLE = 8.0
	/** Smoothing time of the follow pursuit, drawn per follow (seconds; the lag behind a steadily moving aim is about twice it). */
	private const val FOLLOW_SMOOTH_MIN_SECONDS = 0.055
	private const val FOLLOW_SMOOTH_SPREAD_SECONDS = 0.025
	/** A precise follow pursues faster (it aims a click). */
	private const val FOLLOW_PRECISE_FACTOR = 0.75
	/** Longest frame step the pursuit integrates (a stalled frame must not fling the camera). */
	private const val FOLLOW_MAX_FRAME_NS = 50L * MS
	/** The pursuit snaps onto the target once this close (degrees) and this slow (degrees/second), so a precise follow can settle. */
	private const val FOLLOW_SNAP_ANGLE = 0.002
	private const val FOLLOW_SNAP_SPEED = 0.05

	private val random = java.util.Random()
	private var active = false
	private var slack = 0.0f

	// The base move (without drift): start -> waypoint over mainNs, then waypoint -> target over correctNs.
	private var startYaw = 0.0f
	private var startPitch = 0.0f
	private var waypointYaw = 0.0f
	private var waypointPitch = 0.0f
	var targetYaw = 0.0f
		private set
	var targetPitch = 0.0f
		private set
	private var startNs = 0L
	private var mainNs = 1L
	private var correctNs = 0L
	private var easing = EASE_CUBIC
	private var trackExponent = 3.0
	private var pitchSkew = 1.0
	private var arcYaw = 0.0
	private var arcPitch = 0.0

	// Loose aims: the drift offset added on top of the base rotation.
	private var driftYaw = 0.0f
	private var driftPitch = 0.0f
	private var driftFromYaw = 0.0f
	private var driftFromPitch = 0.0f
	private var driftToYaw = 0.0f
	private var driftToPitch = 0.0f
	private var driftStartNs = 0L
	private var driftMoveNs = 1L
	private var driftHoldNs = 0L

	// Follow aims: the pursued base rotation (without drift), its speed in degrees/second (yaw, pitch) and the frame clock.
	private var following = false
	private var pursuing = false
	private var followYaw = 0.0
	private var followPitch = 0.0
	private val followVelocity = DoubleArray(2)
	private var followSmoothSeconds = FOLLOW_SMOOTH_MIN_SECONDS
	private var lastFrameNs = 0L

	val isActive: Boolean
		get() = active

	/**
	 * Starts (or retargets) a move to the absolute [yaw]/[pitch]. [track] uses short ease-out moves for moving aims;
	 * [slack] > 0 makes the aim loose (see the class doc); [pace] scales the duration (> 1 is slower).
	 * [durationMs] replaces the bot's angle-based duration with a random one in that range (larger turns lean towards
	 * its upper end); [overshoot] null keeps the default over/undershoot on large turns, false disables it, true lets
	 * every turn of a few degrees miss and correct now and then. [snappy] uses a quick flick that starts fast and eases
	 * into the target (like a deliberate mouse flick) with a shorter correction, instead of a slow start.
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
	) {
		// A loose retarget keeps the running drift; anything else starts from the actual camera without drift.
		val keepDrift = slack > 0.0f && active && this.slack > 0.0f
		val currentYaw = if (keepDrift) player.yRot - driftYaw else player.yRot
		val currentPitch = if (keepDrift) player.xRot - driftPitch else player.xRot
		val unwrappedYaw = currentYaw + Mth.wrapDegrees(yaw - currentYaw)
		val clampedPitch = pitch.coerceIn(-90.0f, 90.0f)
		if (active && slack == this.slack && abs(unwrappedYaw - targetYaw) < 0.001f && abs(clampedPitch - targetPitch) < 0.001f) return
		val now = System.nanoTime()
		following = false
		pursuing = false
		if (!keepDrift) resetDrift(now)

		val dy = (unwrappedYaw - currentYaw).toDouble()
		val dp = (clampedPitch - currentPitch).toDouble()
		val angle = hypot(dy, dp)
		val jitter = 0.82 + random.nextDouble() * 0.33
		var moveMs = if (durationMs != null && !track) {
			val lean = (angle / 120.0).coerceAtMost(1.0) * 0.55 + random.nextDouble() * 0.45
			durationMs.first + (durationMs.last - durationMs.first) * lean
		} else if (track) {
			((45.0 + angle * 1.1) * jitter).coerceIn(40.0, 170.0)
		} else {
			// Short enough that aim + 2 settled ticks + click stay well under half a second per hop.
			((60.0 + angle * 0.95) * jitter).coerceIn(55.0, 230.0)
		} * pace
		easing = when {
			track -> EASE_TRACK
			snappy -> if (random.nextBoolean()) EASE_TRACK else EASE_FAST_START
			else -> random.nextInt(EASE_KINDS)
		}
		trackExponent = 2.0 + random.nextDouble() * 1.5
		pitchSkew = if (track) 0.9 + random.nextDouble() * 0.2 else 0.8 + random.nextDouble() * 0.45
		// Slight arc perpendicular to the move, peaking halfway.
		if (angle > 4.0) {
			val amplitude = (angle * (0.015 + random.nextDouble() * 0.055)).coerceAtMost(3.5) *
				(if (random.nextBoolean()) 1.0 else -1.0) * (if (track) 0.4 else 1.0)
			arcYaw = -dp / angle * amplitude
			arcPitch = dy / angle * amplitude
		} else {
			arcYaw = 0.0
			arcPitch = 0.0
		}
		// Large turns sometimes over- or undershoot by a few degrees and correct with a short second move; the main
		// move is faster then, so the average turn does not get longer.
		var miss = 0.0
		val missAngle = if (overshoot == true) OVERSHOOT_MIN_ANGLE else DEFAULT_MISS_MIN_ANGLE
		val missChance = if (overshoot == true) OVERSHOOT_CHANCE else DEFAULT_MISS_CHANCE
		if (!track && overshoot != false && angle > missAngle && random.nextDouble() < missChance) {
			miss = if (random.nextDouble() < 0.65) 1.0 + random.nextDouble() * 2.0 else -(0.8 + random.nextDouble() * 1.7)
			moveMs *= 0.8
			val correctMs = if (snappy) 25.0 + random.nextDouble() * 30.0 else 45.0 + random.nextDouble() * 45.0
			correctNs = (correctMs * pace * MS).toLong()
		} else {
			correctNs = 0L
		}
		startYaw = currentYaw
		startPitch = currentPitch
		targetYaw = unwrappedYaw
		targetPitch = clampedPitch
		waypointYaw = if (miss == 0.0) unwrappedYaw else (unwrappedYaw + dy / angle * miss).toFloat()
		waypointPitch = if (miss == 0.0) clampedPitch else (clampedPitch + dp / angle * miss).toFloat().coerceIn(-90.0f, 90.0f)
		startNs = now
		mainNs = (moveMs * MS).toLong().coerceAtLeast(1L)
		this.slack = slack
		active = true
		if (track) {
			AutomationDebug.throttled("rotTrack", 20) { "ROT track ${profileText(angle, miss)}" }
		} else {
			AutomationDebug.log { "ROT ${profileText(angle, miss)}" }
		}
	}

	private fun profileText(angle: Double, miss: Double): String {
		val kind = when (easing) {
			EASE_CUBIC -> "cubic"
			EASE_QUINT -> "quint"
			EASE_SINE -> "sine"
			EASE_MIN_JERK -> "minjerk"
			EASE_FAST_START -> "faststart"
			else -> "out^${AutomationDebug.d2(trackExponent)}"
		}
		return "${AutomationDebug.d2(angle)}deg ${mainNs / MS}+${correctNs / MS}ms $kind skew=${AutomationDebug.d2(pitchSkew)} " +
			"arc=${AutomationDebug.d2(hypot(arcYaw, arcPitch))} miss=${AutomationDebug.d2(miss)} slack=${AutomationDebug.a1(slack)}"
	}

	fun clear() {
		active = false
		following = false
		pursuing = false
	}

	/**
	 * Keeps the camera on an aim that shifts a little every tick (the fight look on the shulker while the player walks
	 * or sneaks, or the bullet-line aim while the bullet flies). A [setTarget] per tick would start a new eased move from
	 * zero speed with a fresh random curve, arc and duration twenty times a second, which shows as a twitch. Here a
	 * change of at most [FOLLOW_REAIM_ANGLE] only moves the target of a critically damped pursuit of the base rotation
	 * (continuous speed, smoothing time drawn once per follow); a larger jump, or no follow running, starts one
	 * ordinary tracking turn, and the pursuit takes over where it ends. [slack] as in [setTarget]; switching between
	 * loose and precise while pursuing keeps the camera where it is.
	 */
	fun follow(player: LocalPlayer, yaw: Float, pitch: Float, slack: Float = 0.0f) {
		if (active && following) {
			val now = System.nanoTime()
			val moveRunning = now - startNs < mainNs + correctNs
			if (!moveRunning && !pursuing) startPursuit()
			val unwrappedYaw = targetYaw + Mth.wrapDegrees(yaw - targetYaw)
			val clampedPitch = pitch.coerceIn(-90.0f, 90.0f)
			val deltaYaw = unwrappedYaw - targetYaw
			val deltaPitch = clampedPitch - targetPitch
			if (hypot(deltaYaw.toDouble(), deltaPitch.toDouble()) <= FOLLOW_REAIM_ANGLE && (pursuing || slack == this.slack)) {
				if (slack != this.slack) {
					// Only while pursuing: the drift becomes part of the base, so the camera does not jump.
					if (this.slack > 0.0f) {
						followYaw += driftYaw
						followPitch += driftPitch
					}
					resetDrift(now)
					this.slack = slack
				}
				targetYaw = unwrappedYaw
				targetPitch = clampedPitch
				if (moveRunning) {
					waypointYaw += deltaYaw
					waypointPitch = (waypointPitch + deltaPitch).coerceIn(-90.0f, 90.0f)
				}
				return
			}
		}
		setTarget(player, yaw, pitch, track = true, slack = slack)
		if (following) return
		// setTarget started a new turn (or kept an identical non-follow aim): the pursuit takes over after it.
		following = true
		pursuing = false
		followSmoothSeconds = FOLLOW_SMOOTH_MIN_SECONDS + random.nextDouble() * FOLLOW_SMOOTH_SPREAD_SECONDS
	}

	/** The running move is over: the pursuit starts at rest on its end (the current target). */
	private fun startPursuit() {
		pursuing = true
		followYaw = targetYaw.toDouble()
		followPitch = targetPitch.toDouble()
		followVelocity[0] = 0.0
		followVelocity[1] = 0.0
	}

	/** Nanoseconds until the running move (including its correction) is over; 0 when none runs. */
	fun remainingNanos(): Long = if (!active) 0L else (startNs + mainNs + correctNs - System.nanoTime()).coerceAtLeast(0L)

	/**
	 * Shifts the target of a running precise move to [yaw]/[pitch] without restarting it (same timing and curve), so a
	 * moving aim can be followed smoothly. False when no precise move is running any more.
	 */
	fun retarget(yaw: Float, pitch: Float): Boolean {
		if (!active || slack != 0.0f || remainingNanos() == 0L) return false
		val unwrappedYaw = targetYaw + Mth.wrapDegrees(yaw - targetYaw)
		val clampedPitch = pitch.coerceIn(-90.0f, 90.0f)
		val deltaYaw = unwrappedYaw - targetYaw
		val deltaPitch = clampedPitch - targetPitch
		targetYaw = unwrappedYaw
		targetPitch = clampedPitch
		waypointYaw += deltaYaw
		waypointPitch = (waypointPitch + deltaPitch).coerceIn(-90.0f, 90.0f)
		return true
	}

	/** A precise aim on the current camera rotation that is settled right away (no move). */
	fun hold(player: LocalPlayer) {
		val now = System.nanoTime()
		following = false
		pursuing = false
		resetDrift(now)
		startYaw = player.yRot
		startPitch = player.xRot
		targetYaw = player.yRot
		targetPitch = player.xRot
		waypointYaw = targetYaw
		waypointPitch = targetPitch
		arcYaw = 0.0
		arcPitch = 0.0
		startNs = now - 1L
		mainNs = 1L
		correctNs = 0L
		slack = 0.0f
		active = true
	}

	/**
	 * Turns a precise (or no) aim into a loose one around the same base rotation, so an idling camera keeps its small
	 * drift instead of resting dead-still. A running loose aim is kept as it is. The next precise [setTarget] starts
	 * from wherever the drift has taken the camera.
	 */
	fun loosen(player: LocalPlayer, slack: Float) {
		if (active && this.slack > 0.0f) return
		setTarget(player, if (active) targetYaw else player.yRot, if (active) targetPitch else player.xRot, slack = slack)
	}

	/** True when the move has finished; a precise aim additionally needs the camera exactly on the target. */
	fun isSettled(player: LocalPlayer): Boolean =
		active && System.nanoTime() - startNs >= mainNs + correctNs &&
			(slack > 0.0f || (player.yRot == targetYaw && player.xRot == targetPitch))

	/** Gate for teleport clicks: a precise aim whose move is over and whose camera sits exactly on the target. */
	fun isSettledPrecise(player: LocalPlayer): Boolean = slack == 0.0f && isSettled(player)

	/** A precise aim is active (its move may still be running). */
	val isPrecise: Boolean
		get() = active && slack == 0.0f

	/** Base target pitch (without drift) of the active move, for holding it while only the yaw steers; NaN when inactive. */
	val baseTargetPitch: Float
		get() = if (active) targetPitch else Float.NaN

	fun onFrame(player: LocalPlayer) {
		if (!active) return
		val now = System.nanoTime()
		val elapsed = now - startNs
		var yaw: Float
		var pitch: Float
		val done = elapsed >= mainNs + correctNs
		val frameNanos = (now - lastFrameNs).coerceIn(0L, FOLLOW_MAX_FRAME_NS)
		lastFrameNs = now
		if (done && following) {
			if (!pursuing) startPursuit()
			val smooth = followSmoothSeconds * (if (slack > 0.0f) 1.0 else FOLLOW_PRECISE_FACTOR)
			val dt = frameNanos / 1.0E9
			followYaw = smoothDamp(followYaw, targetYaw.toDouble(), followVelocity, 0, smooth, dt)
			followPitch = smoothDamp(followPitch, targetPitch.toDouble(), followVelocity, 1, smooth, dt)
			if (abs(followYaw - targetYaw) < FOLLOW_SNAP_ANGLE && abs(followPitch - targetPitch) < FOLLOW_SNAP_ANGLE &&
				abs(followVelocity[0]) < FOLLOW_SNAP_SPEED && abs(followVelocity[1]) < FOLLOW_SNAP_SPEED
			) {
				followYaw = targetYaw.toDouble()
				followPitch = targetPitch.toDouble()
				followVelocity[0] = 0.0
				followVelocity[1] = 0.0
			}
			yaw = followYaw.toFloat()
			pitch = followPitch.toFloat()
		} else if (done) {
			yaw = targetYaw
			pitch = targetPitch
		} else if (elapsed >= mainNs) {
			val eased = 0.5 - 0.5 * cos(PI * (elapsed - mainNs).toDouble() / correctNs)
			yaw = (waypointYaw + (targetYaw - waypointYaw) * eased).toFloat()
			pitch = (waypointPitch + (targetPitch - waypointPitch) * eased).toFloat()
		} else {
			val eased = ease(elapsed.toDouble() / mainNs)
			val pitchEased = if (eased <= 0.0) 0.0 else Math.pow(eased, pitchSkew)
			val arc = sin(PI * eased)
			yaw = (startYaw + (waypointYaw - startYaw) * eased + arcYaw * arc).toFloat()
			pitch = (startPitch + (waypointPitch - startPitch) * pitchEased + arcPitch * arc).toFloat()
		}
		if (slack > 0.0f) {
			updateDrift(now)
			yaw += driftYaw
			pitch += driftPitch
		}
		pitch = pitch.coerceIn(-90.0f, 90.0f)
		val deltaYaw = yaw - player.yRot
		val deltaPitch = pitch - player.xRot
		if (deltaYaw != 0.0f || deltaPitch != 0.0f) {
			player.setYRot(yaw)
			player.setXRot(pitch)
			// Like Entity.turn: shift the previous rotation too, so frame interpolation does not snap back.
			player.yRotO += deltaYaw
			player.xRotO += deltaPitch
		}
	}

	private fun ease(progress: Double): Double {
		val p = progress.coerceIn(0.0, 1.0)
		return when (easing) {
			EASE_QUINT -> if (p < 0.5) 16.0 * p * p * p * p * p else 1.0 - Math.pow(-2.0 * p + 2.0, 5.0) / 2.0
			EASE_SINE -> 0.5 - 0.5 * cos(PI * p)
			EASE_MIN_JERK -> p * p * p * (10.0 - 15.0 * p + 6.0 * p * p)
			EASE_FAST_START -> cubicInOut(Math.pow(p, 0.75))
			EASE_TRACK -> 1.0 - Math.pow(1.0 - p, trackExponent)
			else -> cubicInOut(p)
		}
	}

	/**
	 * One frame of a critically damped pursuit of [target] (the smooth-damp spring of Game Programming Gems 4, 1.10):
	 * continuous speed, no overshoot from rest, about [smoothSeconds] to cover most of a step. [velocity] at [index]
	 * holds the speed in units/second and is updated in place.
	 */
	internal fun smoothDamp(current: Double, target: Double, velocity: DoubleArray, index: Int, smoothSeconds: Double, dtSeconds: Double): Double {
		if (dtSeconds <= 0.0) return current
		val omega = 2.0 / smoothSeconds
		val x = omega * dtSeconds
		val decay = 1.0 / (1.0 + x + 0.48 * x * x + 0.235 * x * x * x)
		val change = current - target
		val temp = (velocity[index] + omega * change) * dtSeconds
		velocity[index] = (velocity[index] - omega * temp) * decay
		return target + (change + temp) * decay
	}

	private fun cubicInOut(p: Double): Double =
		if (p < 0.5) 4.0 * p * p * p else 1.0 - Math.pow(-2.0 * p + 2.0, 3.0) / 2.0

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

	/** Slow wander to random points within the slack ellipse, with pauses and occasional quick micro-saccades. */
	private fun updateDrift(now: Long) {
		if (now - driftStartNs >= driftMoveNs + driftHoldNs) {
			driftFromYaw = driftYaw
			driftFromPitch = driftPitch
			val pitchSlack = slack * 0.7f
			val direction = random.nextDouble() * 2.0 * PI
			if (random.nextDouble() < 0.15) {
				val jump = slack * (0.2 + random.nextDouble() * 0.3)
				driftToYaw = (driftYaw + cos(direction) * jump).toFloat().coerceIn(-slack, slack)
				driftToPitch = (driftPitch + sin(direction) * jump * 0.7).toFloat().coerceIn(-pitchSlack, pitchSlack)
				driftMoveNs = (60L + random.nextInt(60)) * MS
				driftHoldNs = (150L + random.nextInt(450)) * MS
			} else {
				val radius = slack * sqrt(random.nextDouble())
				driftToYaw = (cos(direction) * radius).toFloat()
				driftToPitch = (sin(direction) * radius * 0.7).toFloat()
				driftMoveNs = (450L + random.nextInt(1050)) * MS
				driftHoldNs = (80L + random.nextInt(820)) * MS
			}
			driftStartNs = now
		}
		val eased = 0.5 - 0.5 * cos(PI * ((now - driftStartNs).toDouble() / driftMoveNs).coerceIn(0.0, 1.0))
		driftYaw = (driftFromYaw + (driftToYaw - driftFromYaw) * eased).toFloat()
		driftPitch = (driftFromPitch + (driftToPitch - driftFromPitch) * eased).toFloat()
	}
}

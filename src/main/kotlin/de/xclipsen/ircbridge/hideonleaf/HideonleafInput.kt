package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.mixin.KeyMappingAccessor
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The bot's genuine client inputs: KeyMapping isDown/consumeClick overrides for movement, the use-key click and the
 * hotbar keys. Only active while the bot runs; every override returns -1 (vanilla) otherwise.
 */
internal object HideonleafInput {
	var active = false
		private set
	var forward = false
	var back = false
	var left = false
	var right = false
	var jump = false
	var sneak = false
	var sprint = false
	private var pendingUseClicks = 0
	private var pendingHotbarSlot = -1
	private var hotbarRequestTick = -1L
	private var useClickTick = -1L

	/** [HotbarSwapGuard] tick of the last queued use click (teleports and bullet returns), or -1. */
	val lastUseClickTick: Long
		get() = useClickTick

	fun activate() {
		releaseMovement()
		pendingUseClicks = 0
		pendingHotbarSlot = -1
		active = true
	}

	fun deactivate() {
		releaseMovement()
		pendingUseClicks = 0
		pendingHotbarSlot = -1
		active = false
	}

	fun releaseMovement() {
		forward = false
		back = false
		left = false
		right = false
		jump = false
		sneak = false
		sprint = false
	}

	/** Queues one use-key click through the bound use key; consumed by vanilla's keybind handling next tick. */
	fun clickUse(client: Minecraft): Boolean {
		if (!canClickThisTick()) return false
		pendingUseClicks = 1
		useClickTick = HotbarSwapGuard.currentTick()
		val key = KeyMappingHelper.getBoundKeyOf(client.options.keyUse)
		if (key != InputConstants.UNKNOWN) KeyMapping.click(key)
		return true
	}

	/** Presses hotbar key [slot] once. At most one slot change per tick and never in a tick with a use click. */
	fun selectHotbar(player: LocalPlayer, slot: Int): Boolean {
		if (player.inventory.selectedSlot == slot) return true
		val tick = HotbarSwapGuard.currentTick()
		if (hotbarRequestTick == tick || useClickTick == tick || pendingUseClicks > 0 || pendingHotbarSlot >= 0) return false
		pendingHotbarSlot = slot
		hotbarRequestTick = tick
		HideonleafDebug.log { "HOTBAR swap requested ${player.inventory.selectedSlot + 1} -> ${slot + 1}" }
		return false
	}

	/** A use click may be queued once the held slot has been stable and sent for at least one full tick. */
	fun canClickThisTick(): Boolean {
		val tick = HotbarSwapGuard.currentTick()
		return pendingHotbarSlot < 0 && pendingUseClicks == 0 &&
			tick - hotbarRequestTick >= 2 && tick - HotbarSwapGuard.lastSlotPacketTick() >= 1
	}

	fun hasPendingClick(): Boolean = pendingUseClicks > 0

	fun overrideIsDown(mapping: KeyMapping): Int {
		if (!active) return -1
		val options = Minecraft.getInstance().options
		return when {
			mapping === options.keyUp -> forward.toOverride()
			mapping === options.keyDown -> back.toOverride()
			mapping === options.keyLeft -> left.toOverride()
			mapping === options.keyRight -> right.toOverride()
			mapping === options.keyJump -> jump.toOverride()
			mapping === options.keyShift -> sneak.toOverride()
			mapping === options.keySprint -> sprint.toOverride()
			mapping === options.keyUse || mapping === options.keyAttack -> 0
			else -> -1
		}
	}

	fun overrideConsumeClick(mapping: KeyMapping): Int {
		if (!active) return -1
		val options = Minecraft.getInstance().options
		if (mapping === options.keyUse) {
			drain(mapping)
			if (pendingUseClicks <= 0) return 0
			pendingUseClicks--
			return 1
		}
		if (mapping === options.keyAttack) {
			drain(mapping)
			return 0
		}
		val hotbar = options.keyHotbarSlots
		for (index in hotbar.indices) {
			if (hotbar[index] !== mapping) continue
			drain(mapping)
			if (pendingHotbarSlot != index) return 0
			pendingHotbarSlot = -1
			return 1
		}
		return -1
	}

	private fun drain(mapping: KeyMapping) {
		(mapping as KeyMappingAccessor).xclipsenSetClickCount(0)
	}

	private fun Boolean.toOverride(): Int = if (this) 1 else 0
}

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
 */
internal object HideonleafRotation {
	/** Drift around the walk direction; the walk turn limit is 30° and more. */
	const val WALK_SLACK = 1.5f
	/** Drift around the shulker during the fight: roughly on it, far inside the 60° deflect cone. */
	const val FIGHT_SLACK = 4.0f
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

	val isActive: Boolean
		get() = active

	/**
	 * Starts (or retargets) a move to the absolute [yaw]/[pitch]. [track] uses short ease-out moves for moving aims;
	 * [slack] > 0 makes the aim loose (see the class doc); [pace] scales the duration (> 1 is slower).
	 */
	fun setTarget(player: LocalPlayer, yaw: Float, pitch: Float, track: Boolean = false, slack: Float = 0.0f, pace: Float = 1.0f) {
		// A loose retarget keeps the running drift; anything else starts from the actual camera without drift.
		val keepDrift = slack > 0.0f && active && this.slack > 0.0f
		val currentYaw = if (keepDrift) player.yRot - driftYaw else player.yRot
		val currentPitch = if (keepDrift) player.xRot - driftPitch else player.xRot
		val unwrappedYaw = currentYaw + Mth.wrapDegrees(yaw - currentYaw)
		val clampedPitch = pitch.coerceIn(-90.0f, 90.0f)
		if (active && slack == this.slack && abs(unwrappedYaw - targetYaw) < 0.001f && abs(clampedPitch - targetPitch) < 0.001f) return
		val now = System.nanoTime()
		if (!keepDrift) resetDrift(now)

		val dy = (unwrappedYaw - currentYaw).toDouble()
		val dp = (clampedPitch - currentPitch).toDouble()
		val angle = hypot(dy, dp)
		val jitter = 0.82 + random.nextDouble() * 0.33
		var durationMs = if (track) {
			((45.0 + angle * 1.1) * jitter).coerceIn(40.0, 170.0)
		} else {
			// Short enough that aim + 2 settled ticks + click stay well under half a second per hop.
			((60.0 + angle * 0.95) * jitter).coerceIn(55.0, 230.0)
		} * pace
		easing = if (track) EASE_TRACK else random.nextInt(EASE_KINDS)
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
		if (!track && angle > 30.0 && random.nextDouble() < 0.35) {
			miss = if (random.nextDouble() < 0.65) 1.0 + random.nextDouble() * 2.0 else -(0.8 + random.nextDouble() * 1.7)
			durationMs *= 0.8
			correctNs = ((45.0 + random.nextDouble() * 45.0) * pace * MS).toLong()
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
		mainNs = (durationMs * MS).toLong().coerceAtLeast(1L)
		this.slack = slack
		active = true
		if (track) {
			HideonleafDebug.throttled("rotTrack", 20) { "ROT track ${profileText(angle, miss)}" }
		} else {
			HideonleafDebug.log { "ROT ${profileText(angle, miss)}" }
		}
	}

	private fun profileText(angle: Double, miss: Double): String {
		val kind = when (easing) {
			EASE_CUBIC -> "cubic"
			EASE_QUINT -> "quint"
			EASE_SINE -> "sine"
			EASE_MIN_JERK -> "minjerk"
			EASE_FAST_START -> "faststart"
			else -> "out^${HideonleafDebug.d2(trackExponent)}"
		}
		return "${HideonleafDebug.d2(angle)}deg ${mainNs / MS}+${correctNs / MS}ms $kind skew=${HideonleafDebug.d2(pitchSkew)} " +
			"arc=${HideonleafDebug.d2(hypot(arcYaw, arcPitch))} miss=${HideonleafDebug.d2(miss)} slack=${HideonleafDebug.a1(slack)}"
	}

	fun clear() {
		active = false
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
		if (done) {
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
